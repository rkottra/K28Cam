package io.github.rkottra.k28cam.core

import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketTimeoutException

/*
 * Az üzenetek szerkezete a go2rtc projekt nyilvános TUTK-megvalósítását követi:
 * https://github.com/AlexxIT/go2rtc/tree/master/pkg/tutk
 * Copyright (c) 2022 Alexey Khit, MIT licenc. Lásd: THIRD_PARTY.md.
 */

/**
 * Vezérlés TUTK-kapcsolaton, UDP-n, csak a helyi hálózaton. A gyártó felhőjéhez nem kapcsolódik.
 * A kamera azonosítóját a hálózaton kérdezi le, a naplóba nem írja be.
 */
class TutkControlLink(
    private val host: String,
    private val port: Int,
    private val timeoutSeconds: Double,
    private val user: String,
    private val password: String,
    private val log: ControlLog,
    private val newSocket: () -> DatagramSocket,
    /** További címek a kereséshez, például a hálózat körcíme. */
    private val searchHosts: List<String> = emptyList(),
    /** Az élőkép képkockái, ha a kamera küld ilyet. */
    private val onFrame: (TutkFrame) -> Unit = {},
) : ControlLink {
    @Volatile private var socket: DatagramSocket? = null
    @Volatile private var closed = false
    private val sendLock = Any()
    private var session = ByteArray(8)
    private var open = false

    private lateinit var camera: InetAddress
    private var cameraPort = port
    private var heard = 0L

    /** A parancsok három ismert formája. A bejelentkezési válasz utal rá, melyiket érti a kamera, a biztos jel a nyugta. */
    private enum class Format { CLASSIC, MODERN, EXTENDED }
    private var formats = Format.entries.toList()
    private var format = Format.CLASSIC
    private var confirmed = false
    private var newLogin = false

    // Csatornánkénti csomagsorszámok.
    private val sequence = IntArray(2)
    private var sentCommands = 0
    private var sentCounted = 0
    private val media = TutkMedia()

    /** A kamera protokollja és SDK-változata, csatlakozás után. */
    var version = ""
        private set

    // Egyszerre egy parancs van úton, amíg a kamera nem nyugtázza.
    private class Pending(val type: Int, val payload: ByteArray, var packet: ByteArray, var sentAt: Long = 0, var tries: Int = 0)
    private val waiting = ArrayDeque<Pair<Int, ByteArray>>()
    private var pending: Pending? = null
    private val recent = ArrayDeque<Int>()

    /** Az utolsó hiánytalanul megkapott kameraüzenet sorszáma. A kamera csak ennek visszaigazolása után küld újat. */
    private var received = NOTHING

    /** Szól a kamerának is, különben az még egy ideig foglaltnak tartja a kapcsolatot. Hálózati szálon kell hívni. */
    override fun close() {
        closed = true
        runCatching { if (open) sendGoodbye() }
        runCatching { socket?.close() }
    }

    // --- Csatlakozás ---

    override fun connect() {
        val opened = newSocket()
        socket = opened
        if (closed) throw IOException("closed")
        opened.broadcast = true
        opened.soTimeout = TICK_MS
        camera = InetAddress.getByName(host)

        val uid = findCamera()
        // A kamera nem mindig fogadja elsőre a bejelentkezést. Ilyenkor tisztán, új kapcsolattal próbáljuk újra.
        val until = millis() + maxOf((timeoutSeconds * 2000).toLong(), MIN_CONNECT_MS)
        var round = 0
        while (millis() < until) {
            val reply = startSession(uid)
            if (reply != null) {
                newLogin = reply[29].toInt() == NEW_LOGIN
                formats = if (newLogin) listOf(Format.MODERN, Format.EXTENDED, Format.CLASSIC) else Format.entries.toList()
                format = formats.first()
                log.note("bejelentkezve (${++round}. kör), válasz ${reply.copyOfRange(28, reply.size).hex(60)}")
                heard = millis()
                if (newLogin) writeOn(0, counters())
                return
            }
            log.note("${++round}. kör: nincs válasz a bejelentkezésre")
            sendGoodbye()
        }
        throw CameraException(Problem.CONTROL_LOGIN, host)
    }

    private fun startSession(uid: ByteArray): ByteArray? {
        val seed = System.nanoTime() xor (System.currentTimeMillis() shl 20)
        session = ByteArray(8).apply { putIntLe(0, seed.toInt()); putIntLe(4, (seed shr 32).toInt()) }
        sequence.fill(0)
        val found = exchange({ it.isType(FOUND) && it.size >= 36 }, 2_000) { listOf(hello(uid, DIRECT_SEARCH)) }
            ?: throw CameraException(Problem.CONTROL_PORT, host, "UDP $port")
        if (version.isEmpty()) {
            version = "${found[2].toInt() and 0xff}, SDK ${sdkOf(found)}"
            log.note("TUTK protokoll $version")
        }
        open = true
        // A kapcsolatkérés csak egyszer mehet ki: az ismétlése a kamerán újrakezdené a folyamatot.
        write(hello(uid, DIRECT_CONNECT))
        return exchange(
            { it.size >= 60 && it[8].toInt() == 8 && it[14].toInt() == 0 && it[28].toInt() == 0 && it[29].toInt() in LOGIN_REPLIES },
            LOGIN_MS,
        ) { attempt -> if (attempt == 0) emptyList() else listOf(login(first = true), login(first = false)) }
    }

    private fun sendGoodbye() {
        open = false
        val packet = ByteArray(24)
        packet.putBytes(0, 0x04, 0x02, 0x19, 0x0a, 0x08)
        packet.putBytes(8, 0x17, 0x04, 0x21)
        session.copyInto(packet, 16)
        repeat(3) { write(packet) }
    }

    /** A kamera azonosítója 20 bájt. A régi és az új keresőüzenetet is elküldi, mert nem tudni, melyiket érti. */
    private fun findCamera(): ByteArray {
        val hosts = (listOf(host) + searchHosts).distinct()
        val found: (ByteArray) -> Boolean = { it.isType(FOUND) && it.size >= 36 && it[16].toInt() != 0 }
        val reply = exchange(found, (timeoutSeconds * 1000).toLong()) { attempt ->
            for (target in hosts) {
                runCatching { write(searchNew(attempt), InetAddress.getByName(target), port) }
                    .onFailure { log.note("keresés, $target: ${it.message}") }
                runCatching { write(hello(ByteArray(20), SEARCH), InetAddress.getByName(target), port) }
            }
            emptyList()
        } ?: throw CameraException(Problem.CONTROL_PORT, host, "UDP $port")
        log.note("kamera megtalálva, ${reply.size} bájt, port $cameraPort")
        return reply.copyOfRange(16, 36)
    }

    /** Rendszeresen ismétli a kérést, amíg a várt válasz meg nem jön vagy le nem jár az idő. */
    private fun exchange(expected: (ByteArray) -> Boolean, limit: Long, request: (Int) -> List<ByteArray>): ByteArray? {
        val until = millis() + limit
        var next = 0L
        var attempt = 0
        while (millis() < until) {
            if (closed) throw IOException("closed")
            if (millis() >= next) {
                request(attempt++).forEach { write(it) }
                next = millis() + RETRY_MS
            }
            val packet = read() ?: continue
            if (expected(packet)) return packet
            // A keresésre több válasz is jön, ezek nem érdekesek.
            if (!packet.isType(FOUND)) log.note("? ${describe(packet)}")
            answerPing(packet)
        }
        return null
    }

    // --- Üzenetek ---

    override fun send(type: Int, payload: ByteArray) {
        if (type == LIVE_STOP) log.note("élőkép: ${pictureSummary()}")
        log.note("> $type [${payload.size}] ${payload.hex()}")
        synchronized(sendLock) {
            waiting.addLast(type to payload)
            pushNext()
        }
    }

    override fun receive(): ControlMessage? {
        val packet = read()
        val time = millis()
        val message = if (packet == null) null else {
            heard = time
            handle(packet)
        }
        if (time - heard > SILENCE_MS) throw CameraException(Problem.CONNECTION_LOST)
        synchronized(sendLock) {
            pending?.let { current ->
                if (time - current.sentAt > RESEND_MS) {
                    if (current.tries >= RESENDS) throw CameraException(Problem.CONTROL_NO_ANSWER)
                    if (!confirmed && current.tries % 2 == 0) {
                        format = formats[(formats.indexOf(format) + 1) % formats.size]
                        log.note("nincs nyugta, másik forma: $format")
                        current.packet = command(current.type, current.payload)
                    }
                    log.note("> ${current.type} újra (${current.tries + 1}.)")
                    transmit(current)
                }
            }
            pushNext()
        }
        return message
    }

    private fun pushNext() {
        if (pending != null) return
        val (type, payload) = waiting.removeFirstOrNull() ?: return
        pending = Pending(type, payload, command(type, payload)).also(::transmit)
    }

    private fun transmit(item: Pending) {
        item.sentAt = millis()
        item.tries++
        writeOn(0, item.packet)
    }

    /** A [certain] nyugta azt is igazolja, hogy a kamera érti a használt formát. */
    private fun acknowledge(certain: Boolean) = synchronized(sendLock) {
        if (certain && !confirmed && pending != null) {
            confirmed = true
            log.note("a kamera érti ezt a formát: $format")
        }
        if (confirmed) pending = null
    }

    private fun handle(packet: ByteArray): ControlMessage? {
        if (answerPing(packet)) return null
        if (packet.isType(GOODBYE)) throw CameraException(Problem.CONNECTION_LOST)
        if (packet.size < 28 + 16 || packet[8].toInt() != 8) return null
        if (packet[14].toInt() == 5 && packet.size == 48) {
            packet.putBytes(8, 0x07)
            packet.putBytes(10, 0x21)
            packet.putBytes(32, 0x41)
            write(packet)
            return null
        }
        val body = packet.copyOfRange(28, packet.size)
        return when (packet[14].toInt()) {
            0 -> handleMain(body)
            1 -> {
                handleSecond(body)
                null
            }
            else -> null
        }
    }

    /** Új üzenet-e. A kamera addig ismétli, amíg a nyugta meg nem érkezik. */
    private fun isNew(number: Int): Boolean {
        if (number in recent) return false
        recent.addLast(number)
        if (recent.size > 32) recent.removeFirst()
        // Ha közben egy üzenet elveszett, a nyugta megáll előtte, és a kamera megismétli.
        if (received == NOTHING) received = number
        while (((received + 1) and 0xffff) in recent) received = (received + 1) and 0xffff
        return true
    }

    private fun handleMain(body: ByteArray): ControlMessage? {
        if (body.size < 24) {
            if (body[0].toInt() == 0x0a) {
                val ack = packet(20)
                ack.putBytes(28, 0x0b, 0x00, 0x0b, 0x00)
                body.copyInto(ack, 36, 8, 10)
                writeOn(0, ack)
            }
            return null
        }
        when (body.shortBe(0)) {
            0x0103, 0x0104 -> media.classic(body)?.let(onFrame)
            0x0070 -> {
                if (body.shortBe(8) == 0x0070) {
                    return incoming(body, 28, body.shortLe(10)).also { writeOn(0, counters()) }
                }
                val ack = packet(24)
                ack.putBytes(28, 0x00, 0x71)
                body.copyInto(ack, 30, 2, 6)
                body.copyInto(ack, 48, 20, 24)
                writeOn(0, ack)
                return incoming(body, 24, body.shortLe(4))
            }
            0x0071 -> acknowledge(certain = true)
            0x0012 -> {
                val ack = packet(24 + 20)
                ack.putBytes(28, 0x00, 0x13, 0x0b, 0x00)
                ack.putBytes(28 + 16, 20)
                body.copyInto(ack, 28 + 24, 24, minOf(body.size, 24 + 20))
                writeOn(0, ack)
            }
            0x0c00, 0x0b00 -> {
                media.seen(body.shortLe(4))
                val message = if (body.shortBe(16) == 0x0070) incoming(body, 36, body.shortLe(18)) else null
                if (body.shortBe(16) == 0x0071) acknowledge(certain = true)
                writeOn(0, counters())
                return message
            }
            0x0900 -> acknowledge(certain = false)
            else -> when (body[0].toInt()) {
                0x03, 0x05, 0x07 -> {
                    var due = false
                    media.modern(body, millis()) { frame ->
                        due = true
                        frame?.let(onFrame)
                    }
                    // Hiánynál azonnal szólunk, de nem minden csomagnál, hogy a kamera ne küldje ugyanazt többször.
                    val wait = if (media.missing().isEmpty()) ACK_MS else GAP_ACK_MS
                    if (due || millis() - countedAt >= wait) writeOn(0, counters())
                }
                0x00 -> if (newLogin) writeOn(0, counters())
            }
        }
        return null
    }

    /** A második csatornán a kamera a saját beállításait és az órák egyeztetését küldi. Válasz nélkül bontana. */
    private fun handleSecond(body: ByteArray) {
        if (body.size < 24) return
        when (body.shortBe(0)) {
            0x0000 -> if (!newLogin && body.size >= 56) {
                val ack = packet(24 + 32)
                ack.putBytes(28, 0x00, 0x14, 0x0b, 0x00)
                ack.putBytes(28 + 16, 32)
                body.copyInto(ack, 28 + 20, 20, 24)
                body.copyInto(ack, 28 + 24, body.size - 32)
                writeOn(1, ack)
                val start = packet(24 + 12)
                start.putBytes(28, 0x00, 0x12, 0x0b, 0x00)
                start.putBytes(28 + 16, 12)
                start.putBytes(28 + 24, 2, 0, 0, 0, 1, 0, 0, 0, 0, 1)
                writeOn(1, start)
            }
            0x0020 -> if (newLogin) {
                val ack = packet(28 + 36)
                ack.putBytes(28, 0x00, 0x21, 0x0b, 0x00)
                ack.putBytes(28 + 16, 36)
                body.copyInto(ack, 28 + 20, 20, 24)
                ack.putBytes(56 + 4, 0, 1, 0, 1, 1)
                ack.putBytes(56 + 12, 4)
                ack.putBytes(56 + 16, 0xfb, 0x07, 0x1f)
                ack.putBytes(56 + 30, 3, 0, 1)
                writeOn(1, ack)
            }
            0x0007 -> {
                val ack = packet(28)
                ack.putBytes(28, 0x01, 0x0a, 0x0b, 0x00)
                ack.putBytes(28 + 20, 1)
                writeOn(1, ack)
            }
            0x0008 -> if (!newLogin) {
                val ack = packet(28)
                ack.putBytes(28, 0x01, 0x09, 0x0b, 0x00)
                body.copyInto(ack, 28 + 20, 20, minOf(body.size, 28))
                writeOn(1, ack)
            }
        }
    }

    /** Vezérlőüzenet a kamerától. A várt válasz egyben nyugta is, az ismétléseket eldobja. */
    private fun incoming(body: ByteArray, at: Int, number: Int): ControlMessage? {
        if (body.size < at + 4) return null
        val type = body.intLe(at)
        if (synchronized(sendLock) { pending?.type } == type - 1) acknowledge(certain = true)
        if (!isNew(number)) return null
        val payload = body.copyOfRange(at + 4, body.size)
        // A felvétel idejét jelző üzenetekből tizedenként egy elég, különben kiszorítanák a napló többi részét.
        val tick = type == 1638 && payload.size >= 8 && payload.intLe(0) == 6 && payload.intLe(4) % 10 != 0
        if (!tick) log.note("< $type [${payload.size}] ${payload.hex()}")
        return ControlMessage(type, payload)
    }

    private fun answerPing(packet: ByteArray): Boolean {
        if (packet.size != 24 || packet[8].toInt() != 0x28) return false
        packet.putBytes(8, 0x27)
        packet.putBytes(10, 0x21)
        write(packet)
        return true
    }

    // --- Csomagok ---

    /** Kereső- és kapcsolatkérő csomag. A [stage] mondja meg, melyik lépésnél tartunk. */
    private fun hello(uid: ByteArray, stage: Int) = ByteArray(68).apply {
        putBytes(0, 0x04, 0x02, 0x19, 0x02)
        putShortLe(4, size - 16)
        putBytes(8, 0x01, 0x06, 0x21)
        if (stage == SEARCH) putBytes(15, 1)
        uid.copyInto(this, 16)
        putBytes(52, 0x06, 0x00, 0x03, 0x03)
        if (stage != SEARCH) session.copyInto(this, 56)
        putBytes(64, stage)
    }

    /** Az újabb kiadások keresőüzenete. Az ismétlések más típussal és sorszámmal mennek. */
    private fun searchNew(attempt: Int) = ByteArray(88).apply {
        val repeat = attempt and 0xf
        putBytes(0, 0x04, 0x02, 0x1d, 0x02)
        putShortLe(4, size - 16)
        putBytes(8, if (repeat == 0) 0x01 else 0x03, 0x06, 0x21)
        putBytes(15, 1)
        putBytes(52, 0x01, 0x08, 0x03, 0x04)
        putBytes(68, repeat)
    }

    /** Üres csomag az élő kapcsolathoz, [bodySize] bájtnyi hellyel a 28 bájtos fejléc után. */
    private fun packet(bodySize: Int) = ByteArray(28 + bodySize).apply {
        putBytes(0, 0x04, 0x02, 0x19, 0x0a)
        putShortLe(4, size - 16)
        putBytes(8, 0x07, 0x04, 0x21)
        session.copyInto(this, 12, 0, 2)
        putBytes(16, 0x0c)
        session.copyInto(this, 20)
    }

    private fun login(first: Boolean): ByteArray {
        val packet = packet(24 + 546)
        packet.putBytes(28, 0x00, if (first) 0x00 else 0x20, 0x0b, 0x00)
        packet.putShortLe(28 + 16, packet.size - 52)
        if (first) packet.putBytes(28 + 18, 1)
        packet.putIntLe(28 + 20, clock())
        val at = 28 + 24
        user.toByteArray().copyInto(packet, at)
        password.toByteArray().copyInto(packet, at + 257)
        packet.putBytes(at + 514 + 4, 4)
        packet.putBytes(at + 514 + 8, 0xfb, 0x07, 0x1f)
        packet.putBytes(at + 514 + 22, 3)
        return packet
    }

    /** Parancs a jelenlegi formában. A forma váltásakor újra össze kell rakni. */
    private fun command(type: Int, payload: ByteArray): ByteArray {
        val header = when (format) {
            Format.CLASSIC -> 24
            Format.MODERN -> 28
            Format.EXTENDED -> 36
        }
        val packet = packet(header + 4 + payload.size)
        when (format) {
            Format.CLASSIC -> {
                packet.putBytes(28, 0x00, 0x70, 0x0b, 0x00)
                // Ebben a formában az első parancs sorszáma 1.
                packet.putShortLe(28 + 4, ++sentCommands)
                packet.putShortLe(28 + 16, 4 + payload.size)
                packet.putIntLe(28 + 20, clock())
            }
            Format.MODERN -> {
                packet.putBytes(28, 0x00, 0x70, 0x0b, 0x00)
                packet.putShortLe(28 + 4, sentCommands++)
                packet.putBytes(28 + 9, 0x70)
                packet.putShortLe(28 + 10, sentCounted)
                packet.putBytes(28 + 12, 1)
                packet.putShortLe(28 + 16, packet.size - 52)
                packet.putShortLe(28 + 20, sentCounted++)
            }
            Format.EXTENDED -> {
                packet.putBytes(28, 0x0c, 0x00, 0x0c, 0x00)
                packet.putIntLe(28 + 4, sentCommands++)
                packet.putBytes(28 + 17, 0x70)
                packet.putShortLe(28 + 18, sentCounted)
                packet.putBytes(28 + 20, 1)
                packet.putIntLe(28 + 24, 4 + payload.size)
                packet.putIntLe(28 + 28, sentCounted++)
            }
        }
        packet.putIntLe(28 + header, type)
        payload.copyInto(packet, 28 + header + 4)
        return packet
    }

    /** Az élőkép minősége a hibajelentéshez. */
    fun pictureSummary() = "pótolt csomag: ${media.recovered}, kimaradt képkocka: ${media.lostFrames}"

    private var counterNumber = 0

    private var countedAt = 0L

    /** Mit kapott meg eddig a telefon. A végén a hiányzó képcsomagok állnak, az utolsó hiánytalanhoz képest. */
    private fun counters(): ByteArray {
        val missing = media.missing()
        val complete = media.completeUntil
        val packet = packet(maxOf(24, 22 + missing.size * 2))
        countedAt = millis()
        packet.putBytes(28, 0x09, 0x00, 0x0b, 0x00)
        synchronized(sendLock) { packet.putShortLe(28 + 4, sentCommands++) }
        packet.putShortLe(28 + 8, complete)
        packet.putShortLe(28 + 10, media.newestChunk)
        packet.putShortLe(28 + 12, received)
        packet.putShortLe(28 + 18, counterNumber++)
        packet.putShortLe(28 + 20, clock())
        packet.putShortLe(28 + 14, missing.size)
        missing.forEachIndexed { i, number -> packet.putShortLe(28 + 22 + i * 2, number - complete) }
        return packet
    }

    // --- Hálózat ---

    private fun writeOn(channel: Int, packet: ByteArray) = synchronized(sendLock) {
        packet.putShortLe(6, sequence[channel]++)
        packet[14] = channel.toByte()
        write(packet)
    }

    private fun write(packet: ByteArray, target: InetAddress = camera, targetPort: Int = cameraPort) {
        val open = socket ?: throw IOException("closed")
        val data = TutkCodec.encode(packet)
        open.send(DatagramPacket(data, data.size, target, targetPort))
    }

    /** A következő csomag a kamerától, visszafejtve. Más címről érkezőt nem fogad el. */
    private fun read(): ByteArray? {
        val open = socket ?: throw IOException("closed")
        val received = DatagramPacket(ByteArray(2048), 2048)
        try {
            open.receive(received)
        } catch (e: SocketTimeoutException) {
            return null
        }
        if (received.address != camera || received.length < 16) return null
        val packet = received.data.copyOf(received.length)
        TutkCodec.decode(packet.copyOf(16)).copyInto(packet)
        // A fejléc jelzi, ha csak az első 64 bájt van megkeverve.
        val scrambled = if (packet[3].toInt() and 1 != 0) minOf(packet.size, 64) else packet.size
        TutkCodec.decode(packet.copyOfRange(16, scrambled)).copyInto(packet, 16)
        if (packet[0].toInt() != 4 || packet[1].toInt() != 2) return null
        cameraPort = received.port
        return packet
    }

    private fun ByteArray.isType(type: Int) = size >= 10 && shortLe(8) == type

    private fun ByteArray.shortBe(at: Int) = ((this[at].toInt() and 0xff) shl 8) or (this[at + 1].toInt() and 0xff)

    // Az azonosító a 16. bájttól kezdődhet, ezért csak a fejléc kerül a naplóba.
    private fun describe(packet: ByteArray) = "[${packet.size}] ${packet.copyOf(12).hex()}"

    private fun sdkOf(reply: ByteArray): String {
        val at = reply.size - 16
        return (3 downTo 0).joinToString(".") { (reply[at + it].toInt() and 0xff).toString() }
    }

    private companion object {
        const val FOUND = 0x0602
        val LOGIN_REPLIES = setOf(0x14, NEW_LOGIN)
        const val NEW_LOGIN = 0x21
        const val GOODBYE = 0x0418
        const val NOTHING = 0xffff

        const val SEARCH = 0
        const val DIRECT_SEARCH = 1
        const val DIRECT_CONNECT = 2

        const val TICK_MS = 250
        const val RETRY_MS = 400L
        const val LOGIN_MS = 3_000L
        const val MIN_CONNECT_MS = 10_000L
        const val RESEND_MS = 700L
        const val LIVE_STOP = 0x2FF
        const val ACK_MS = 100L
        const val GAP_ACK_MS = 15L
        const val RESENDS = 8
        const val SILENCE_MS = 30_000L

        fun millis() = System.nanoTime() / 1_000_000
        fun clock() = System.currentTimeMillis().toInt()
    }
}

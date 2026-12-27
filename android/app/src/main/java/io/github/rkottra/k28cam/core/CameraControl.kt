package io.github.rkottra.k28cam.core

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.IOException
import java.net.ConnectException
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.nio.ByteOrder

enum class CameraMode(val code: Int, val isPhoto: Boolean, val canStop: Boolean) {
    VIDEO(0, false, true), SLOW_MOTION(1, false, true), LOOP(2, false, true), TIME_LAPSE(3, false, true),
    PHOTO(4, true, false), AUTO_PHOTO(5, true, true), BURST(6, true, false), TIMER(7, true, false),
}

enum class CardState { OK, UNFORMATTED, ERROR, WRONG_FORMAT, SLEEPING, MISSING, FORMATTING, UNKNOWN }

data class ControlState(
    /** Megjött az első értelmezhető állapotjelentés. Addig semmit sem lehet indítani. */
    val ready: Boolean = false,
    /** Null, ha a kamera nem felvételi módban van, például a menüjében. */
    val mode: CameraMode? = null,
    val battery: Int? = null,
    val charging: Boolean = false,
    val card: CardState? = null,
    val freeMb: Int = 0,
    val totalMb: Int = 0,
    val photosLeft: Int? = null,
    val running: Boolean = false,
    /** Felvételnél az eltelt, időzítésnél a hátralévő idő. */
    val seconds: Int? = null,
    /** Parancs után a kamera válaszára vár. */
    val busy: Boolean = false,
    /** Az elkészült felvételek száma a csatlakozás óta. */
    val finished: Int = 0,
) {
    val hasSpace: Boolean get() = totalMb > 0 && freeMb > 100
    val canPress: Boolean get() = ready && !busy && mode != null && if (running) mode.canStop else hasSpace
}

/**
 * A kamera vezérlő kapcsolata. Csak az itt felsorolt parancsokat tudja elküldeni:
 * formázás, törlés, gyári visszaállítás és wifi-átnevezés szándékosan nincs köztük.
 */
class CameraControl(
    private val host: String,
    private val port: Int,
    private val timeoutSeconds: Double,
    private val user: String,
    private val password: String,
    private val newSocket: () -> Socket,
    /** Keresőüzenet a kamerának. A gyári app is ezzel kezd, a hibája nem végzetes. */
    private val announce: (ByteArray) -> Unit = {},
    private val onState: (ControlState) -> Unit,
    private val onRefused: () -> Unit = {},
) : AutoCloseable {

    private enum class Command(val request: Int, val reply: Int) {
        CARD(1607, 1608), MODE(1613, 1614), PHOTO(1632, 1633), RECORD(1634, 1635), STATUS(1636, 1637),
    }

    private class Message(val type: Int, val payload: ByteArray) {
        /** Little-endian egész a tartalom adott helyén, vagy null, ha a válasz rövidebb. */
        fun int(offset: Int): Int? =
            if (payload.size < offset + 4) null else ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN).getInt(offset)
    }

    private val lock = Any()
    private val entries = ArrayDeque<String>()
    private val started = System.nanoTime()

    @Volatile private var socket: Socket? = null
    @Volatile private var closed = false
    private var state = ControlState()

    // Időpontok ezredmásodpercben, a [now] szerint. A 0 azt jelenti, hogy nincs ilyen teendő.
    private var busyUntil = 0L
    private var answered = true
    private var refreshAt = 0L
    private var requested = 0
    /** Leállítás után egy elkésett időjelzés ne mutasson újra futó felvételt. */
    private var quietUntil = 0L

    val log: List<String> get() = synchronized(entries) { entries.toList() }

    /** Csatlakozik, majd a [close] hívásáig vagy a kapcsolat végéig figyeli a kamerát. Háttérszálon kell hívni. */
    fun run() {
        try {
            val input = connect()
            send(Command.STATUS)
            send(Command.CARD, valueAt4(0))
            watch(input)
        } catch (e: IOException) {
            if (!closed) throw explain(e)
        } finally {
            close()
        }
    }

    override fun close() {
        closed = true
        runCatching { socket?.close() }
    }

    /** Kioldó: fotót készít, vagy elindítja, illetve leállítja a felvételt. */
    fun press() {
        val current = synchronized(lock) { state }
        val mode = current.mode
        if (!current.canPress || mode == null) return
        val value = if (current.running) 0 else 1
        begin(value)
        send(if (mode.isPhoto) Command.PHOTO else Command.RECORD, valueAt4(value))
    }

    fun changeMode(mode: CameraMode) {
        val current = synchronized(lock) { state }
        if (!current.ready || current.busy || current.running || current.mode == mode) return
        begin(mode.code)
        send(Command.MODE, valueAt4(mode.code))
    }

    private fun begin(value: Int) {
        synchronized(lock) {
            requested = value
            answered = false
            busyUntil = now() + ANSWER_MS
        }
        update { it.copy(busy = true) }
    }

    // --- Kapcsolat ---

    private fun connect(): DataInputStream {
        var attempt = 0
        while (true) {
            runCatching { announce(frame(SEARCH, ByteArray(72))) }.onFailure { note("keresés: ${it.message}") }
            val candidate = newSocket()
            socket = candidate
            if (closed) throw IOException("closed")
            try {
                candidate.connect(InetSocketAddress(host, port), (timeoutSeconds * 1000).toInt())
                candidate.tcpNoDelay = true
                note("TCP $host:$port")
                val input = DataInputStream(candidate.getInputStream().buffered())
                login(input)
                return input
            } catch (e: ConnectException) {
                // A kamera a keresőüzenet után kis késéssel is megnyithatja a portot.
                candidate.close()
                note(e.message.orEmpty())
                if (++attempt >= CONNECT_ATTEMPTS || closed) throw e
                Thread.sleep(CONNECT_PAUSE_MS)
            }
        }
    }

    private fun login(input: DataInputStream) {
        val payload = ByteArray(129)
        user.toByteArray().copyInto(payload, 0)
        password.toByteArray().copyInto(payload, 64)
        write(LOGIN, payload)
        val until = now() + (timeoutSeconds * 1000).toLong()
        while (now() < until) {
            val message = read(input) ?: continue
            if (message.type == LOGIN_OK) return
            if (message.type == PING) write(PONG)
        }
        throw CameraException(Problem.CONTROL_LOGIN, host)
    }

    private fun watch(input: DataInputStream) {
        var heard = now()
        var pinged = now()
        var polled = now()
        while (!closed) {
            val message = read(input)
            if (message != null) {
                heard = now()
                handle(message)
            }
            val time = now()
            if (time - heard > SILENCE_MS) throw CameraException(Problem.CONNECTION_LOST)
            if (time - pinged > PING_MS) {
                write(PING)
                pinged = time
            }
            val (busy, expired, refresh) = synchronized(lock) {
                Triple(state.busy, state.busy && time > busyUntil, refreshAt in 1..time)
            }
            if (expired) {
                val silent = synchronized(lock) { !answered }
                update { if (it.mode?.canStop == true) it.copy(busy = false) else it.copy(busy = false, running = false, seconds = null) }
                if (silent) throw CameraException(Problem.CONTROL_NO_ANSWER)
            }
            if (refresh) {
                synchronized(lock) { refreshAt = 0 }
                send(Command.STATUS)
                send(Command.CARD, valueAt4(0))
                polled = time
            } else if (!busy && time - polled > POLL_MS) {
                send(Command.STATUS)
                polled = time
            }
        }
    }

    /** A következő vezérlőüzenet, vagy null, ha rövid ideig nem jött semmi. A videócsomagokat átugorja. */
    private fun read(input: DataInputStream): Message? {
        val connection = socket ?: throw IOException("closed")
        connection.soTimeout = TICK_MS
        val first = try {
            input.read()
        } catch (e: SocketTimeoutException) {
            return null
        }
        if (first < 0) throw EOFException("closed by camera")
        // Az üzenet már elkezdődött, a többi résznek meg kell jönnie.
        connection.soTimeout = (timeoutSeconds * 1000).toInt()
        val magic = (first shl 8) or input.readUnsignedByte()
        val length = input.readUnsignedShort()
        val type = input.readInt()
        val payload = ByteArray(length)
        if (magic != CONTROL && magic != VIDEO) {
            throw CameraException(Problem.CONTROL_PROTOCOL, "%04x %04x %08x".format(magic, length, type))
        }
        input.readFully(payload)
        if (magic == VIDEO) return null
        note("< $type [$length] ${if (type == LOGIN_OK) "" else hex(payload)}")
        return Message(type, payload)
    }

    private fun send(command: Command, payload: ByteArray = ByteArray(0)) = write(command.request, payload)

    private fun write(type: Int, payload: ByteArray = ByteArray(0)) {
        val output = socket?.getOutputStream() ?: throw IOException("closed")
        note("> $type [${payload.size}] ${if (type == LOGIN) "" else hex(payload)}")
        synchronized(output) {
            output.write(frame(type, payload))
            output.flush()
        }
    }

    // --- Válaszok ---

    private fun handle(message: Message) {
        when (message.type) {
            PING -> write(PONG)
            Command.STATUS.reply -> onStatus(message)
            Command.CARD.reply -> onCard(message)
            Command.MODE.reply -> {
                synchronized(lock) {
                    answered = true
                    refreshAt = now() + 100
                }
            }
            Command.PHOTO.reply, Command.RECORD.reply -> onShutter(message)
            EVENT -> onEvent(message)
        }
    }

    private fun onStatus(message: Message) {
        val code = message.int(0)
        val battery = message.int(12)
        if (code == null || battery == null || code !in 0..SYSTEM_MODE) {
            throw CameraException(Problem.CONTROL_PROTOCOL, "${message.type}: ${hex(message.payload)}")
        }
        val mode = CameraMode.entries.firstOrNull { it.code == code }
        val waiting = synchronized(lock) { !answered || refreshAt > 0 }
        update {
            it.copy(
                ready = true,
                mode = mode,
                battery = battery.takeIf { value -> value in 0..100 },
                charging = battery == CHARGING,
                photosLeft = message.int(20)?.takeIf { left -> left >= 0 },
                running = it.running && mode == it.mode,
                // Módváltás után az új állapot zárja le a várakozást, exponálásnál a kész esemény.
                busy = it.busy && (waiting || mode == it.mode),
            )
        }
    }

    private fun onCard(message: Message) {
        val total = message.int(0) ?: return
        val free = message.int(4) ?: return
        val card = CardState.entries.getOrNull(message.int(8) ?: -1) ?: CardState.UNKNOWN
        update { it.copy(totalMb = maxOf(total, 0), freeMb = maxOf(free, 0), card = card) }
    }

    private fun onShutter(message: Message) {
        val refused = message.int(4) == -1
        val start = synchronized(lock) {
            answered = true
            if (requested == 0) quietUntil = now() + 2000
            requested == 1
        }
        if (refused) {
            update { it.copy(busy = false, running = false, seconds = null) }
            onRefused()
            return
        }
        // Az önállóan befejeződő fotónál a kész eseményre várunk, a többinél a válasz már az új állapot.
        if (synchronized(lock) { state.mode?.canStop } == true) {
            update { it.copy(busy = false, running = start, seconds = null) }
        } else {
            synchronized(lock) { busyUntil = now() + EXPOSURE_MS }
        }
        if (!start) refreshSoon()
    }

    private fun onEvent(message: Message) {
        val value = message.int(4) ?: return
        when (message.int(0)) {
            CARD_INSERTED -> refreshSoon(2000)
            CARD_REMOVED -> {
                update { it.copy(card = CardState.MISSING, totalMb = 0, freeMb = 0, running = false, seconds = null, busy = false) }
                refreshSoon(3000)
            }
            PHOTO_DONE -> {
                update {
                    if (it.mode?.canStop == true) it.copy(finished = it.finished + 1)
                    else it.copy(finished = it.finished + 1, running = false, seconds = null, busy = false)
                }
                refreshSoon()
            }
            RECORD_DONE -> {
                update { it.copy(finished = it.finished + 1, running = false, seconds = null, busy = false) }
                refreshSoon()
            }
            RECORDING -> if (synchronized(lock) { answered && now() > quietUntil }) update { it.copy(running = true, seconds = value) }
            COUNTDOWN -> if (synchronized(lock) { now() > quietUntil }) {
                synchronized(lock) { busyUntil = now() + EXPOSURE_MS }
                update { it.copy(running = true, seconds = value) }
            }
        }
    }

    private fun refreshSoon(delay: Long = 500) = synchronized(lock) { refreshAt = now() + delay }

    private fun update(change: (ControlState) -> ControlState) {
        val next = synchronized(lock) {
            state = change(state)
            state
        }
        if (!closed) onState(next)
    }

    // --- Segédek ---

    private fun explain(e: IOException): CameraException = when (e) {
        is CameraException -> e
        is ConnectException -> CameraException(Problem.CONTROL_PORT, host, port, cause = e)
        is SocketTimeoutException -> CameraException(Problem.TIMEOUT, host, port, timeoutSeconds, cause = e)
        else -> CameraException(Problem.INTERRUPTED, e.message ?: e.javaClass.simpleName, cause = e)
    }

    private fun now() = (System.nanoTime() - started) / 1_000_000 + 1

    private fun note(text: String) = synchronized(entries) {
        entries.addLast("${now()} ms $text".trim())
        while (entries.size > LOG_SIZE) entries.removeFirst()
    }

    private fun hex(data: ByteArray) =
        data.take(32).joinToString("") { "%02x".format(it) } + if (data.size > 32) "…" else ""

    private companion object {
        const val CONTROL = 0xABCD
        const val VIDEO = 0xBCDE

        const val LOGIN = 0x110
        const val LOGIN_OK = 0x111
        const val PING = 0x112
        const val PONG = 0x113
        const val SEARCH = 0x114
        const val EVENT = 1638

        const val CARD_INSERTED = 0
        const val CARD_REMOVED = 1
        const val PHOTO_DONE = 4
        const val RECORD_DONE = 5
        const val RECORDING = 6
        const val COUNTDOWN = 8

        const val SYSTEM_MODE = 8
        const val CHARGING = -1

        const val TICK_MS = 250
        const val PING_MS = 5_000L
        const val POLL_MS = 5_000L
        const val SILENCE_MS = 30_000L
        const val ANSWER_MS = 8_000L
        const val EXPOSURE_MS = 15_000L
        const val CONNECT_ATTEMPTS = 6
        const val CONNECT_PAUSE_MS = 500L
        const val LOG_SIZE = 60

        fun valueAt4(value: Int): ByteArray =
            ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN).putInt(4, value).array()

        /** Fejléc big-endian számokkal, utána a tartalom. */
        fun frame(type: Int, payload: ByteArray): ByteArray = ByteArrayOutputStream(8 + payload.size).apply {
            write(ByteBuffer.allocate(8).putShort(CONTROL.toShort()).putShort(payload.size.toShort()).putInt(type).array())
            write(payload)
        }.toByteArray()
    }
}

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

/** Az Allwinner-kamerák régebbi vezérlése: saját üzenetek TCP-n. A K28 ezt nem használja, a rokon kamerák igen. */
class TcpControlLink(
    private val host: String,
    private val port: Int,
    private val timeoutSeconds: Double,
    private val user: String,
    private val password: String,
    private val log: ControlLog,
    private val newSocket: () -> Socket,
    /** Keresőüzenet a kamerának. A hibája nem végzetes. */
    private val announce: (ByteArray) -> Unit = {},
) : ControlLink {
    @Volatile private var socket: Socket? = null
    @Volatile private var closed = false
    private lateinit var input: DataInputStream
    private var heard = 0L
    private var pinged = 0L

    override fun close() {
        closed = true
        runCatching { socket?.close() }
    }

    override fun connect() {
        var attempt = 0
        while (true) {
            runCatching { announce(frame(SEARCH, ByteArray(72))) }.onFailure { log.note("keresés: ${it.message}") }
            val candidate = newSocket()
            socket = candidate
            if (closed) throw IOException("closed")
            try {
                candidate.connect(InetSocketAddress(host, port), (timeoutSeconds * 1000).toInt())
                candidate.tcpNoDelay = true
                log.note("TCP $host:$port")
                input = DataInputStream(candidate.getInputStream().buffered())
                login()
                return
            } catch (e: ConnectException) {
                // A kamera a keresőüzenet után kis késéssel is megnyithatja a portot.
                candidate.close()
                log.note(e.message.orEmpty())
                if (++attempt >= ATTEMPTS || closed) throw CameraException(Problem.CONTROL_PORT, host, "TCP $port", cause = e)
                Thread.sleep(PAUSE_MS)
            } catch (e: SocketTimeoutException) {
                throw CameraException(Problem.TIMEOUT, host, port, timeoutSeconds, cause = e)
            }
        }
    }

    private fun login() {
        val payload = ByteArray(129)
        user.toByteArray().copyInto(payload, 0)
        password.toByteArray().copyInto(payload, 64)
        send(LOGIN, payload)
        heard = millis()
        pinged = millis()
        val until = millis() + (timeoutSeconds * 1000).toLong()
        while (millis() < until) {
            if (read()?.type == LOGIN_OK) return
        }
        throw CameraException(Problem.CONTROL_LOGIN, host)
    }

    override fun receive(): ControlMessage? {
        val message = read()
        val time = millis()
        if (time - heard > SILENCE_MS) throw CameraException(Problem.CONNECTION_LOST)
        if (time - pinged > PING_MS) {
            send(PING, ByteArray(0))
            pinged = time
        }
        return message
    }

    /** A videócsomagokat átugorja, az életjelekre válaszol. */
    private fun read(): ControlMessage? {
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
        if (magic != CONTROL && magic != VIDEO) {
            throw CameraException(Problem.CONTROL_PROTOCOL, "%04x %04x %08x".format(magic, length, type))
        }
        val payload = ByteArray(length)
        input.readFully(payload)
        heard = millis()
        if (magic == VIDEO) return null
        log.note("< $type [$length] ${if (type == LOGIN_OK) "" else payload.hex()}")
        if (type == PING) {
            send(PONG, ByteArray(0))
            return null
        }
        return ControlMessage(type, payload)
    }

    override fun send(type: Int, payload: ByteArray) {
        val output = socket?.getOutputStream() ?: throw IOException("closed")
        log.note("> $type [${payload.size}] ${if (type == LOGIN) "" else payload.hex()}")
        synchronized(output) {
            output.write(frame(type, payload))
            output.flush()
        }
    }

    private companion object {
        const val CONTROL = 0xABCD
        const val VIDEO = 0xBCDE

        const val LOGIN = 0x110
        const val LOGIN_OK = 0x111
        const val PING = 0x112
        const val PONG = 0x113
        const val SEARCH = 0x114

        const val TICK_MS = 250
        const val PING_MS = 5_000L
        const val SILENCE_MS = 30_000L
        const val ATTEMPTS = 6
        const val PAUSE_MS = 500L

        fun millis() = System.nanoTime() / 1_000_000

        /** Fejléc big-endian számokkal, utána a tartalom. */
        fun frame(type: Int, payload: ByteArray): ByteArray = ByteArrayOutputStream(8 + payload.size).apply {
            write(ByteBuffer.allocate(8).putShort(CONTROL.toShort()).putShort(payload.size.toShort()).putInt(type).array())
            write(payload)
        }.toByteArray()
    }
}

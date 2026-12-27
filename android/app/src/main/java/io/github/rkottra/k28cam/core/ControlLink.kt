package io.github.rkottra.k28cam.core

import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder

class ControlMessage(val type: Int, val payload: ByteArray) {
    /** Little-endian egész a tartalom adott helyén, vagy null, ha a válasz rövidebb. */
    fun int(offset: Int): Int? =
        if (payload.size < offset + 4) null else ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN).getInt(offset)
}

/** Egy út, amelyen a vezérlőüzenetek eljutnak a kameráig. A hibákat [IOException] jelzi. */
interface ControlLink : AutoCloseable {
    /** Csatlakozik és bejelentkezik. */
    fun connect()

    /** A következő üzenet, vagy null, ha rövid ideig nem jött semmi. A kapcsolat életben tartása is itt történik. */
    fun receive(): ControlMessage?

    fun send(type: Int, payload: ByteArray)

    /** Hiba nélkül többször is hívható, másik szálról is. */
    override fun close()
}

/** A vezérlés naplója a hibajelentéshez. Jelszó és egyedi azonosító nem kerülhet bele. */
class ControlLog {
    private val entries = ArrayDeque<String>()
    private val started = System.nanoTime()

    val lines: List<String> get() = synchronized(entries) { entries.toList() }

    fun note(text: String) = synchronized(entries) {
        entries.addLast("${(System.nanoTime() - started) / 1_000_000} ms $text".trim())
        while (entries.size > SIZE) entries.removeFirst()
    }

    private companion object {
        const val SIZE = 80
    }
}

internal fun ByteArray.hex(limit: Int = 32): String =
    take(limit).joinToString("") { "%02x".format(it) } + if (size > limit) "…" else ""

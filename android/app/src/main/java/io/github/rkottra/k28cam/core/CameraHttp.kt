package io.github.rkottra.k28cam.core

import java.io.IOException
import java.io.InputStream
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException

/**
 * Csak olvasó HTTP-kliens. Az [open] a kiválasztott hálózaton nyit kapcsolatot,
 * így a forgalom mobilnet vagy másik wifi mellett is a kamerához megy.
 */
class CameraHttp(
    private val host: String,
    private val port: Int,
    private val timeoutSeconds: Double,
    private val retries: Int,
    /** Puszta kapcsolódás. Az Android HTTP-hibái elhallgatják a pontos okot, ez megmondja. */
    private val probe: () -> Unit = {},
    private val open: (URL) -> HttpURLConnection,
) {
    private val entries = ArrayDeque<String>()

    /** A legutóbbi kérések, a hibajelentéshez. */
    val log: List<String> get() = synchronized(entries) { entries.toList() }

    fun get(path: String, limit: Int = MAX_IN_MEMORY): ByteArray = request(path) { stream, _ ->
        val body = stream.readUpTo(limit + 1)
        if (body.size > limit) throw CameraException(Problem.TOO_LARGE, path)
        body
    }

    /** A fájl eleje. Elég a fotóba ágyazott bélyegképhez, és nem kell hozzá a teljes letöltés. */
    fun head(path: String, bytes: Int): ByteArray = request(path) { stream, _ -> stream.readUpTo(bytes) }

    /** A [sink] megkapja a várható hosszt (vagy -1-et), és visszaadja, hova kerüljenek a bájtok. */
    fun download(path: String, onProgress: (Long, Long) -> Unit, sink: (Long) -> Sink) {
        request(path) { stream, length ->
            sink(length).use { target ->
                val buffer = ByteArray(CHUNK)
                var total = 0L
                while (true) {
                    val count = stream.read(buffer)
                    if (count < 0) break
                    target.write(buffer, count)
                    total += count
                    onProgress(total, length)
                }
                if (length >= 0 && total != length) throw CameraException(Problem.INCOMPLETE, total, length)
                target.commit()
            }
        }
    }

    interface Sink : AutoCloseable {
        fun write(buffer: ByteArray, count: Int)

        /** Csak teljes letöltés után hívódik. Nélküle a [close] eldobja a félkész fájlt. */
        fun commit()
    }

    private fun <T> request(path: String, read: (InputStream, Long) -> T): T {
        if (FORBIDDEN.any { it in path.lowercase() }) throw CameraException(Problem.NOT_FOUND, path)
        var attempt = 0
        while (true) {
            try {
                return once(path, read)
            } catch (e: CameraException) {
                if (e.problem !in RETRYABLE || attempt >= retries) throw e
                attempt++
                Thread.sleep(minOf(300L * attempt, 1000L))
            }
        }
    }

    private fun <T> once(path: String, read: (InputStream, Long) -> T): T {
        val started = System.nanoTime()
        fun note(result: Any) = synchronized(entries) {
            entries.addLast("GET $host:$port$path -> $result (${(System.nanoTime() - started) / 1_000_000} ms)")
            while (entries.size > LOG_SIZE) entries.removeFirst()
        }

        val connection = open(URL("http", host, port, encoded(path)))
        try {
            connection.connectTimeout = (timeoutSeconds * 1000).toInt()
            connection.readTimeout = (timeoutSeconds * 1000).toInt()
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.setRequestProperty("Connection", "close")
            connection.setRequestProperty("Accept-Encoding", "identity")
            val status = connection.responseCode
            note(status)
            if (status == 404) throw CameraException(Problem.NOT_FOUND, path)
            if (status != 200) throw CameraException(Problem.HTTP_STATUS, status, path)
            val length = connection.contentLengthLong
            val stream = connection.inputStream.buffered(CHUNK)
            // Egyes kamerák 200-as kóddal, szövegben jelzik a hiányzó fájlt.
            if (length in -1 until MISSING_LIMIT) {
                stream.mark(MISSING_LIMIT)
                val start = stream.readUpTo(MISSING_TEXT.length)
                stream.reset()
                if (String(start, Charsets.ISO_8859_1).equals(MISSING_TEXT, ignoreCase = true)) {
                    throw CameraException(Problem.NOT_FOUND, path)
                }
            }
            return read(stream, length)
        } catch (e: CameraException) {
            throw e
        } catch (e: IOException) {
            val failure = classify(preciseCause(e))
            note(failure.message ?: failure.problem)
            throw failure
        } finally {
            connection.disconnect()
        }
    }

    private fun preciseCause(e: IOException): IOException {
        if (e !is ConnectException) return e
        return try {
            probe()
            e
        } catch (exact: IOException) {
            exact
        }
    }

    private fun classify(e: IOException): CameraException {
        val text = generateSequence<Throwable>(e) { it.cause }.take(5).joinToString(" / ") { it.message ?: it.javaClass.simpleName }
        fun has(vararg parts: String) = parts.any { text.contains(it, ignoreCase = true) }
        return when {
            has("ECONNREFUSED", "Connection refused") -> CameraException(Problem.REFUSED, host, port, cause = e)
            has("EPERM", "EACCES") -> CameraException(Problem.VPN_BLOCKED, text, cause = e)
            has("ENETUNREACH", "EHOSTUNREACH", "unreachable", "No route") -> CameraException(Problem.UNREACHABLE, host, cause = e)
            e is UnknownHostException -> CameraException(Problem.BAD_HOST, host, cause = e)
            e is SocketTimeoutException || has("ETIMEDOUT") -> CameraException(Problem.TIMEOUT, host, port, timeoutSeconds, cause = e)
            else -> CameraException(Problem.INTERRUPTED, text, cause = e)
        }
    }

    private companion object {
        const val MAX_IN_MEMORY = 32 * 1024 * 1024
        const val CHUNK = 64 * 1024
        const val LOG_SIZE = 40
        const val MISSING_LIMIT = 512
        const val MISSING_TEXT = "error 404"

        // Ezeken az utakon a kamera állapota is megváltozhat, GET kéréssel is.
        val FORBIDDEN = listOf("/api/set", "cmd=")
        val RETRYABLE = setOf(Problem.TIMEOUT, Problem.REFUSED, Problem.UNREACHABLE, Problem.INTERRUPTED, Problem.INCOMPLETE)
    }
}

private fun encoded(path: String): String = buildString {
    for (byte in path.toByteArray()) {
        val char = (byte.toInt() and 0xff).toChar()
        if (char in 'a'..'z' || char in 'A'..'Z' || char in '0'..'9' || char in "/-._~+,;=@&?:") {
            append(char)
        } else {
            append("%%%02X".format(byte.toInt() and 0xff))
        }
    }
}

private fun InputStream.readUpTo(limit: Int): ByteArray {
    val out = java.io.ByteArrayOutputStream(minOf(limit, 64 * 1024))
    val buffer = ByteArray(16 * 1024)
    while (out.size() < limit) {
        val count = read(buffer, 0, minOf(buffer.size, limit - out.size()))
        if (count < 0) break
        out.write(buffer, 0, count)
    }
    return out.toByteArray()
}

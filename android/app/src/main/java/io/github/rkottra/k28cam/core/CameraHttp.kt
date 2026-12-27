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

    /**
     * Folyamatos olvasás a [position] bájttól, lejátszáshoz. Ha a kamera nem tud a fájl közepétől küldeni,
     * a rövid részt átugorja, hosszabbnál [Problem.NO_STREAMING] hibát jelez.
     */
    fun openAt(path: String, position: Long): RemoteFile {
        refuseChanging(path)
        return guarded(path) { connection, note ->
            if (position > 0) connection.setRequestProperty("Range", "bytes=$position-")
            val status = connection.responseCode
            note("$status, $position-")
            if (status == 416) return@guarded RemoteFile(connection, "".byteInputStream(), 0)
            val length = connection.contentLengthLong
            val stream = checkedStream(connection, status, path, length)
            if (position == 0L || status == 206) return@guarded RemoteFile(connection, stream, length)
            if (position > SKIP_LIMIT) throw CameraException(Problem.NO_STREAMING, path)
            var left = position
            while (left > 0) {
                val skipped = stream.skip(left)
                if (skipped <= 0) throw CameraException(Problem.INCOMPLETE, position - left, position)
                left -= skipped
            }
            RemoteFile(connection, stream, if (length < 0) -1 else length - position)
        }
    }

    /** Megnyitott fájl. A [remaining] a hátralévő bájtok száma, vagy -1, ha a kamera nem közli. */
    inner class RemoteFile(
        private val connection: HttpURLConnection,
        private val stream: InputStream,
        remaining: Long,
    ) : AutoCloseable {
        var remaining = remaining
            private set

        /** -1 a fájl végén. A túl korán megszakadt kapcsolat hiba. */
        fun read(buffer: ByteArray, offset: Int, count: Int): Int {
            if (remaining == 0L) return -1
            val wanted = if (remaining < 0) count else minOf(count.toLong(), remaining).toInt()
            val received = try {
                stream.read(buffer, offset, wanted)
            } catch (e: IOException) {
                throw classify(e)
            }
            if (received < 0) {
                if (remaining > 0) throw CameraException(Problem.INTERRUPTED, "-$remaining")
                return -1
            }
            if (remaining > 0) remaining -= received
            return received
        }

        // A disconnect nem várja meg a fájl hátralévő részét, a stream bezárása viszont igen.
        override fun close() = connection.disconnect()
    }

    interface Sink : AutoCloseable {
        fun write(buffer: ByteArray, count: Int)

        /** Csak teljes letöltés után hívódik. Nélküle a [close] eldobja a félkész fájlt. */
        fun commit()
    }

    private fun <T> request(path: String, read: (InputStream, Long) -> T): T {
        refuseChanging(path)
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

    private fun refuseChanging(path: String) {
        if (FORBIDDEN.any { it in path.lowercase() }) throw CameraException(Problem.NOT_FOUND, path)
    }

    private fun <T> once(path: String, read: (InputStream, Long) -> T): T {
        var used: HttpURLConnection? = null
        try {
            return guarded(path) { connection, note ->
                used = connection
                val status = connection.responseCode
                note(status)
                val length = connection.contentLengthLong
                read(checkedStream(connection, status, path, length), length)
            }
        } finally {
            used?.disconnect()
        }
    }

    /** Előkészíti a kapcsolatot, és a hibákat érthetővé teszi. Hiba esetén bontja is. */
    private fun <T> guarded(path: String, action: (HttpURLConnection, (Any) -> Unit) -> T): T {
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
            return action(connection, ::note)
        } catch (e: CameraException) {
            connection.disconnect()
            throw e
        } catch (e: IOException) {
            connection.disconnect()
            val failure = classify(preciseCause(e))
            note(failure.message ?: failure.problem)
            throw failure
        }
    }

    private fun checkedStream(connection: HttpURLConnection, status: Int, path: String, length: Long): InputStream {
        if (status == 404) throw CameraException(Problem.NOT_FOUND, path)
        if (status != 200 && status != 206) throw CameraException(Problem.HTTP_STATUS, status, path)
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
        return stream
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
        const val SKIP_LIMIT = 1024 * 1024L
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

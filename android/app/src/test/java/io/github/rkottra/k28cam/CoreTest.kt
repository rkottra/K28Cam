package io.github.rkottra.k28cam

import io.github.rkottra.k28cam.core.CameraClient
import io.github.rkottra.k28cam.core.CameraException
import io.github.rkottra.k28cam.core.CameraHttp
import io.github.rkottra.k28cam.core.MediaItem
import io.github.rkottra.k28cam.core.Problem
import io.github.rkottra.k28cam.core.Profile
import io.github.rkottra.k28cam.core.sameSubnet
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread

class CoreTest {
    private val photo = MediaItem("/mnt/extsd/DCIM/100MEDIA/ANMP0006.jpg")
    private val video = MediaItem("/mnt/extsd/DCIM/100MEDIA/VID_0001.mp4")
    private val k28 = Profile.fromJson(JSONObject(File("../../k28cam/profiles/k28.json").readText()))
    private val servers = mutableListOf<Server>()

    @After
    fun stop() = servers.forEach { it.close() }

    /** Kis HTTP-kiszolgáló. A [cut] félbeszakítja a választ, a [failFirst] első kérésekre nem válaszol. */
    private inner class Server(
        val files: Map<String, ByteArray>,
        val missingStatus: Int = 404,
        val cut: Boolean = false,
        var failFirst: Int = 0,
    ) {
        private val socket = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
        val requests = mutableListOf<String>()
        val port get() = socket.localPort

        init {
            servers += this
            thread(isDaemon = true) {
                while (!socket.isClosed) {
                    val client = runCatching { socket.accept() }.getOrNull() ?: break
                    client.use {
                        val lines = it.getInputStream().bufferedReader()
                        val path = lines.readLine()?.split(" ")?.get(1) ?: return@use
                        while (!lines.readLine().isNullOrEmpty()) Unit
                        requests += path
                        if (failFirst > 0) {
                            failFirst--
                            return@use
                        }
                        val body = files[path]
                        val data = body ?: "Error 404: Not Found".toByteArray()
                        val out = it.getOutputStream()
                        out.write("HTTP/1.1 ${if (body == null) missingStatus else 200} X\r\nContent-Length: ${data.size}\r\n\r\n".toByteArray())
                        out.write(data, 0, if (cut) data.size / 2 else data.size)
                        out.flush()
                    }
                }
            }
        }

        fun close() = socket.close()
    }

    private fun http(port: Int, retries: Int = 0, timeout: Double = 2.0) =
        CameraHttp("127.0.0.1", port, timeout, retries) { it.openConnection() as HttpURLConnection }

    private fun client(server: Server, retries: Int = 0) =
        CameraClient(http(server.port, retries), "127.0.0.1", k28.parsedOptions()) { _, _ -> listOf(photo.path, video.path) }

    private class MemorySink : CameraHttp.Sink {
        val out = ByteArrayOutputStream()
        var committed = false
        var closed = false
        override fun write(buffer: ByteArray, count: Int) = out.write(buffer, 0, count)
        override fun commit() { committed = true }
        override fun close() { closed = true }
    }

    private fun problemOf(action: () -> Unit) = assertThrows(CameraException::class.java, action).problem

    @Test
    fun sharedProfileIsReadAndSurvivesSaving() {
        assertEquals("192.168.10.1", k28.host)
        assertEquals(8082, k28.port)
        val again = Profile.fromJson(JSONObject(k28.toJson().toString()))
        assertEquals(k28.copy(options = ""), again.copy(options = ""))
        assertEquals(k28.parsedOptions().databasePaths, again.parsedOptions().databasePaths)
    }

    @Test
    fun wrongProfileValuesAreRejected() {
        for (bad in listOf(
            k28.copy(port = 0), k28.copy(host = " "), k28.copy(host = "http://x"), k28.copy(timeoutSeconds = 0.0),
            k28.copy(retries = 11), k28.copy(options = "{"), k28.copy(options = "{}"), k28.copy(adapter = "x"),
        )) assertEquals(Problem.PROFILE_INVALID, problemOf { bad.validated() })
    }

    @Test
    fun pathsMatchTheRealCamera() {
        val options = k28.parsedOptions()
        // Ez az út egy valódi K28-on működött.
        assertEquals("/file/media//mnt/extsd/DCIM/100MEDIA/ANMP0006.jpg", options.urlPathsFor(photo.path).first())
        assertEquals("/mnt/extsd/DCIM/.thumb/ANMP0006a.thm", options.thumbnailFor(photo))
        assertEquals("/mnt/extsd/DCIM/.thumb/VID_0001.thm", options.thumbnailFor(video))
        assertEquals("/mnt/extsd/DCIM/.thumb/X1b.thm", options.thumbnailFor(MediaItem("/mnt/extsd/DCIM/101MEDIA/X1.jpg")))
    }

    @Test
    fun columnByNameOrNumber() {
        val columns = listOf("id", "group_id", "file")
        fun index(value: Any) = k28.copy(options = JSONObject(k28.options).put("path_column", value).toString())
            .parsedOptions().columnIndex(columns)
        assertEquals(2, index("file"))
        assertEquals(2, index(2))
        assertEquals(-1, index("nincs"))
        assertEquals(-1, index(9))
    }

    @Test
    fun recognisesTheCamera() {
        val server = Server(mapOf("/usr/share/app/sdv/build_info.lua" to "app_info = {\n  version = \"v1\",\n}".toByteArray()))
        assertEquals("v1", client(server).identify()["version"])
        assertEquals(Problem.NOT_A_CAMERA, problemOf { client(Server(emptyMap())).identify() })
        assertEquals(Problem.NOT_A_CAMERA, problemOf { client(Server(emptyMap(), missingStatus = 200)).identify() })
    }

    @Test
    fun findsTheSecondDatabase() {
        val server = Server(mapOf("/tmp/.data/sqlite/sunxi.db" to "SQLite format 3\u0000".toByteArray()))
        assertEquals(listOf(photo, video), client(server).listMedia())
        assertEquals(Problem.NO_DATABASE, problemOf { client(Server(emptyMap())).listMedia() })
    }

    @Test
    fun downloadsTheWholeFile() {
        val data = ByteArray(300_000) { it.toByte() }
        val server = Server(mapOf("/file/media/" + photo.path to data))
        val sink = MemorySink()
        var last = 0L
        client(server).download(photo, { bytes, _ -> last = bytes }) { length ->
            assertEquals(data.size.toLong(), length)
            sink
        }
        assertTrue(sink.committed && sink.closed)
        assertTrue(data.contentEquals(sink.out.toByteArray()))
        assertEquals(data.size.toLong(), last)
    }

    @Test
    fun brokenDownloadIsNotKept() {
        val sink = MemorySink()
        val server = Server(mapOf("/file/media/" + photo.path to ByteArray(300_000)), cut = true)
        assertTrue(problemOf { client(server).download(photo, { _, _ -> }) { sink } } in setOf(Problem.INCOMPLETE, Problem.INTERRUPTED))
        assertFalse(sink.committed)
        assertTrue(sink.closed)
    }

    @Test
    fun missingFileIsReportedEvenWithStatus200() {
        val server = Server(emptyMap(), missingStatus = 200)
        assertEquals(Problem.MEDIA_NOT_FOUND, problemOf { client(server).download(photo, { _, _ -> }) { MemorySink() } })
        assertNull(client(server).thumbnail(photo))
    }

    @Test
    fun retriesAfterAnInterruption() {
        val server = Server(mapOf("/a" to "jo".toByteArray()), failFirst = 2)
        assertEquals("jo", String(http(server.port, retries = 5).get("/a")))
    }

    @Test
    fun explainsWhyTheConnectionFailed() {
        val closed = ServerSocket(0).use { it.localPort }
        assertEquals(Problem.REFUSED, problemOf { http(closed).get("/") })
        ServerSocket(0).use { silent ->
            assertEquals(Problem.TIMEOUT, problemOf { http(silent.localPort, timeout = 0.3).get("/") })
        }
    }

    @Test
    fun neverSendsAChangingRequest() {
        val server = Server(emptyMap())
        assertThrows(CameraException::class.java) { http(server.port).get("/api/set?x=1") }
        assertThrows(CameraException::class.java) { http(server.port).get("/?CMD=1") }
        assertTrue(server.requests.isEmpty())
    }

    @Test
    fun subnets() {
        fun ip(text: String) = InetAddress.getByName(text)
        assertTrue(sameSubnet(ip("192.168.10.100"), 24, ip("192.168.10.1")))
        assertFalse(sameSubnet(ip("192.168.1.20"), 24, ip("192.168.10.1")))
        assertTrue(sameSubnet(ip("10.0.2.16"), 20, ip("10.0.2.2")))
        assertFalse(sameSubnet(ip("fe80::1"), 64, ip("192.168.10.1")))
    }
}

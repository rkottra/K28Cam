package io.github.rkottra.k28cam

import io.github.rkottra.k28cam.core.CameraClient
import io.github.rkottra.k28cam.core.CameraException
import io.github.rkottra.k28cam.core.CameraHttp
import io.github.rkottra.k28cam.core.MediaItem
import io.github.rkottra.k28cam.core.Problem
import io.github.rkottra.k28cam.core.Profile
import io.github.rkottra.k28cam.core.broadcastOf
import io.github.rkottra.k28cam.core.sameSubnet
import org.json.JSONObject
import io.github.rkottra.k28cam.core.CameraControl
import io.github.rkottra.k28cam.core.SettingNames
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
        val ranges: Boolean = true,
    ) {
        private val socket = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
        val requests = mutableListOf<String>()
        val port get() = socket.localPort

        init {
            servers += this
            thread(isDaemon = true) {
                while (!socket.isClosed) {
                    val client = runCatching { socket.accept() }.getOrNull() ?: break
                    // A kliens a válasz közben is bonthatja a kapcsolatot.
                    runCatching { client.use {
                        val lines = it.getInputStream().bufferedReader()
                        val path = lines.readLine()?.split(" ")?.get(1) ?: return@use
                        val from = generateSequence { lines.readLine()?.ifEmpty { null } }.toList()
                            .firstOrNull { line -> line.startsWith("Range: bytes=") }
                            ?.removePrefix("Range: bytes=")?.removeSuffix("-")?.toInt()?.takeIf { ranges }
                        requests += path
                        if (failFirst > 0) {
                            failFirst--
                            return@use
                        }
                        val body = files[path]
                        val data = (body ?: "Error 404: Not Found".toByteArray()).let { all -> if (from == null) all else all.copyOfRange(minOf(from, all.size), all.size) }
                        val found = if (from == null) 200 else if (data.isEmpty()) 416 else 206
                        val out = it.getOutputStream()
                        out.write("HTTP/1.1 ${if (body == null) missingStatus else found} X\r\nContent-Length: ${data.size}\r\n\r\n".toByteArray())
                        out.write(data, 0, if (cut) data.size / 2 else data.size)
                        out.flush()
                    } }
                }
            }
        }

        fun close() = socket.close()
    }

    private fun http(port: Int, retries: Int = 0, timeout: Double = 2.0) =
        CameraHttp("127.0.0.1", port, timeout, retries) { it.openConnection() as HttpURLConnection }

    private fun client(server: Server, retries: Int = 0) =
        CameraClient(http(server.port, retries), "127.0.0.1", k28.parsedOptions()) { _, _ -> listOf(photo, video) }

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
        assertEquals("/mnt/extsd/DCIM/.thumb/ANMP0006.jpg", options.thumbnailFor(photo))
        assertEquals("/mnt/extsd/DCIM/.thumb/VID_0001.thm", options.thumbnailFor(video))
        assertEquals("/mnt/extsd/DCIM/.thumb/X1.jpg", options.thumbnailFor(MediaItem("/mnt/extsd/DCIM/101MEDIA/X1.jpg")))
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

    private fun CameraHttp.RemoteFile.readAll(): ByteArray = use { file ->
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(5000)
        while (true) {
            val count = file.read(buffer, 0, buffer.size)
            if (count < 0) break
            out.write(buffer, 0, count)
        }
        out.toByteArray()
    }

    @Test
    fun readsFromTheMiddleOfAFile() {
        val data = ByteArray(300_000) { (it / 7).toByte() }
        for (ranges in listOf(true, false)) {
            val camera = client(Server(mapOf("/file/media/" + video.path to data), ranges = ranges))
            for (position in listOf(0, 1, 200_000, 299_999)) {
                val file = camera.openAt(video.path, position.toLong())
                assertEquals((data.size - position).toLong(), file.remaining)
                assertTrue(data.copyOfRange(position, data.size).contentEquals(file.readAll()))
            }
        }
        assertEquals(0, client(Server(mapOf("/file/media/" + video.path to data))).openAt(video.path, 300_000).readAll().size)
    }

    @Test
    fun saysWhenTheCameraCannotSeek() {
        val server = Server(mapOf("/file/media/" + video.path to ByteArray(2_000_000)), ranges = false)
        assertEquals(Problem.NO_STREAMING, problemOf { client(server).openAt(video.path, 1_900_000) })
        assertEquals(Problem.MEDIA_NOT_FOUND, problemOf { client(server).openAt(photo.path, 0) })
    }

    @Test
    fun brokenVideoStreamIsAnError() {
        val server = Server(mapOf("/file/media/" + video.path to ByteArray(300_000)), cut = true)
        assertEquals(Problem.INTERRUPTED, problemOf { client(server).openAt(video.path, 0).readAll() })
    }

    @Test
    fun previewIsPlayedBeforeTheOriginal() {
        fun paths(mode: Int?) = k28.parsedOptions().playableVersionsOf(video.copy(mode = mode)).map { it.path }
        val preview = "/mnt/extsd/DCIM/.thumb/VID_0001.sec"
        for (mode in listOf(null, 0, 2)) assertEquals(listOf(preview, video.path), paths(mode))
        // Lassított és gyorsított felvételnél az előnézet más sebességű.
        for (mode in listOf(1, 3)) assertEquals(listOf(video.path, preview), paths(mode))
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
        assertEquals("192.168.10.255", broadcastOf(ip("192.168.10.100"), 24))
        assertEquals("10.0.15.255", broadcastOf(ip("10.0.2.16"), 20))
        assertNull(broadcastOf(ip("fe80::1"), 64))
    }

    /** A kamera fájljainak szerkezete, rövidítve. */
    @Test
    fun namesTheSettingsOfTheCamera() {
        val names = SettingNames(
            """<resources><string-array name="system_setting_keys"><item>ml_device_beep</item><!-- <item>x</item> --><item>ml_device_format</item><item>ml_uj</item></string-array></resources>""",
            """<resources><string name="ml_device_beep">keytone</string><string-array name="ml_device_beep"><item>High</item><item>Low &amp; soft</item></string-array></resources>""",
        )
        val found = names.describe(CameraControl.SYSTEM_MODE, mapOf(2 to 4, 1 to -1, 0 to 1))
        assertEquals(
            listOf(SettingNames.Setting("ml_device_beep", 0, "keytone", "Low & soft", 1, listOf("High", "Low & soft")), SettingNames.Setting("ml_uj", 2, null, null, 4)),
            found,
        )
        assertEquals(listOf(true, false), found.map { it.editable })
    }

    /** Egyenletesen felvett, de egyenetlenül érkező képek egyenletesen jelennek meg. */
    @Test
    fun smoothsTheLivePicture() {
        val pace = Pace(100_000)
        val late = listOf(0L, 60_000, 5_000, 80_000, 0, 30_000, 90_000, 10_000)
        val due = late.mapIndexed { i, extra -> pace.dueAt(5_000_000L + i * 48_000, 90_000_000L + i * 48_000 + extra) }
        due.zipWithNext { a, b -> assertEquals(48_000.0, (b - a).toDouble(), 1_500.0) }
        late.forEachIndexed { i, extra -> assertTrue(due[i] >= 90_000_000L + i * 48_000 + extra) }
        // Más kamera ezredmásodpercben számol, ez fél másodperc után derül ki.
        val coarse = Pace(100_000)
        val shown = List(60) { i -> coarse.dueAt(7_000L + i * 48, 90_000_000L + i * 48_000 + late[i % late.size]) }
        shown.drop(20).zipWithNext { a, b -> assertEquals(48_000.0, (b - a).toDouble(), 1_500.0) }
        // Ha a kamera órája nem jár, a kép akkor sem várhat egy másodpercnél többet.
        val stuck = Pace(100_000)
        repeat(200) { i -> assertTrue(stuck.dueAt(0, i * 48_000L) - i * 48_000L <= 100_000) }
    }
}

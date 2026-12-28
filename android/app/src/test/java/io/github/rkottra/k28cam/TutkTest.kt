package io.github.rkottra.k28cam

import io.github.rkottra.k28cam.core.CameraControl
import io.github.rkottra.k28cam.core.CameraException
import io.github.rkottra.k28cam.core.CameraMode
import io.github.rkottra.k28cam.core.ControlLog
import io.github.rkottra.k28cam.core.ControlState
import io.github.rkottra.k28cam.core.Problem
import io.github.rkottra.k28cam.core.TutkCodec
import io.github.rkottra.k28cam.core.TutkControlLink
import io.github.rkottra.k28cam.core.TutkFrame
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.DatagramSocket
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/** A kamerát a `tests/fake_tutk.py` utánozza, amelyet egy független kliens, a go2rtc is elfogad. */
class TutkTest {
    private val closing = mutableListOf<AutoCloseable>()
    private val commands = CopyOnWriteArrayList<String>()
    private val log = ControlLog()

    @Volatile private var state = ControlState()
    @Volatile private var problem: CameraException? = null
    private val refusals = CopyOnWriteArrayList<Problem>()

    @After
    fun stop() = closing.forEach { it.close() }

    private fun startCamera(style: String): Int {
        val process = ProcessBuilder("python3", "-m", "tests.fake_tutk", "--port", "0", "--style", style)
            .directory(File("../..")).redirectErrorStream(true).start()
        closing += AutoCloseable { process.destroy() }
        val lines = process.inputStream.bufferedReader()
        val port = lines.readLine().removePrefix("port ").toInt()
        thread(isDaemon = true) { runCatching { lines.forEachLine(commands::add) } }
        return port
    }

    private fun connect(port: Int, password: String = "123456", timeout: Double = 5.0): CameraControl {
        val link = TutkControlLink("127.0.0.1", port, timeout, "admin", password, log, { DatagramSocket() })
        val control = CameraControl(listOf(link), onState = { state = it }, onRefused = { refusals += it }).also(closing::add)
        thread(isDaemon = true) {
            try {
                control.run()
            } catch (e: CameraException) {
                problem = e
            }
        }
        return control
    }

    private fun until(what: String, seconds: Int = 10, condition: () -> Boolean) {
        repeat(seconds * 50) {
            if (condition()) return
            Thread.sleep(20)
        }
        throw AssertionError("$what; $state; $problem; $commands\n${log.lines.joinToString("\n")}")
    }

    /** Az értékeket a go2rtc saját kódja számolta. */
    @Test
    fun scramblingMatchesGo2rtc() {
        val expected = mapOf(
            7 to "4466746e4f4354",
            8 to "19486f776757424b",
            16 to "1adbe9071df6075c0c77d97d85c0d8ea",
            18 to "fa3be8211f96277c0c51399ea5c2f88ae1c1",
            24 to "9b5be89f247689dc0cef59fe05c95e6a99c8eff7e7d7c2cb",
            52 to "d8190a43c1b8c9126e331bb847ad9eacd3106353b0bec01be72312b74c5c96a5da1be84321b6c71c0c3319be45cd98aaf3ebc7e3",
        )
        expected.forEach { (size, hex) ->
            val data = ByteArray(size) { (it * 7 + size).toByte() }
            assertEquals(hex, TutkCodec.encode(data).joinToString("") { "%02x".format(it) })
            assertArrayEquals(data, TutkCodec.decode(TutkCodec.encode(data)))
        }
    }

    @Test
    fun controlsAnOlderCamera() = controls("classic")

    @Test
    fun controlsANewerCamera() = controls("modern")

    @Test
    fun findsTheRightFormatByItself() = controls("extended")

    private fun controls(style: String) {
        val control = connect(startCamera(style))
        until("állapot") { state.canPress }
        assertEquals(CameraMode.VIDEO, state.mode)
        assertEquals(76, state.battery)
        assertEquals(45210, state.freeMb)

        control.press()
        until("felvétel") { state.running && (state.seconds ?: 0) >= 1 }
        control.press()
        until("vége") { !state.running && state.finished == 1 }
        control.changeMode(CameraMode.PHOTO)
        until("mód") { state.mode == CameraMode.PHOTO && !state.busy }
        control.press()
        until("fotó") { state.finished == 2 && !state.busy }
        control.readSettings(CameraMode.PHOTO.code)
        control.readSettings(CameraControl.SYSTEM_MODE)
        until("beállítások") { state.settings.size == 2 }
        assertEquals(mapOf(0 to 1, 1 to 1, 2 to -1), state.settings[CameraControl.SYSTEM_MODE])
        for (on in listOf(true, false)) {
            control.changeSetting(0, 3, "ml_device_motor", if (on) 1 else 0)
            until("arckövetés: $on", 4) { state.settings[0]?.get(3) == (if (on) 1 else 0) && !state.busy }
        }
        assertNull(problem)

        // Az elveszett és megismételt csomag ellenére minden parancs egyszer érkezett meg.
        val changing = commands.filter { it.startsWith("parancs") }.map { it.split(" ")[1].toInt() }.filter { it !in setOf(1636, 1607, 1617, 1619) }
        assertEquals(listOf(1634, 1634, 1613, 1632, 1615, 1615), changing)
        // Mód, érték, majd a beállítás neve, összesen 76 bájton.
        val key = "ml_device_motor".toByteArray().joinToString("") { "%02x".format(it) }
        assertEquals("parancs 1615 0000000001000000" + key.padEnd(136, '0'), commands.first { it.startsWith("parancs 1615") })
        assertTrue(log.lines.none { "K28FAKE" in it || "4b3238" in it || "123456" in it })
    }

    @Test
    fun changesSettingsAndReportsRefusals() {
        val control = connect(startCamera("modern"))
        until("állapot") { state.canPress }
        fun change(mode: Int, index: Int, key: String, value: Int) = control.changeSetting(mode, index, key, value)

        change(CameraControl.SYSTEM_MODE, 0, "ml_device_beep", 0)
        until("általános beállítás", 4) { state.settings[8]?.get(0) == 0 && !state.busy }
        // A kamera videó módban van, a fotó beállítása akkor is a fotóhoz kerül.
        change(CameraMode.PHOTO.code, 0, "ml_record_resolution", 2)
        until("más mód", 4) { state.settings[4]?.get(0) == 2 && !state.busy }
        assertTrue(refusals.isEmpty())

        change(CameraControl.SYSTEM_MODE, 1, "ml_device_language", 0)
        until("át nem vett érték", 4) { refusals.size == 1 && !state.busy }
        assertEquals(1, state.settings[8]?.get(1))
        change(CameraMode.VIDEO.code, 1, "ml_record_eis", 0)
        until("válasz nélkül", 12) { refusals.size == 2 && state.settings[0]?.get(1) == 1 }
        assertEquals(setOf(Problem.SETTING_REFUSED), refusals.toSet())
        assertNull(problem)

        // Formázó és visszaállító parancs beállításként sem küldhető.
        for (key in listOf("ml_device_format", "ml_device_resetfactory", "ml_device_wireless_reset", "ml_device_time_config")) {
            assertThrows(IllegalArgumentException::class.java) { change(CameraControl.SYSTEM_MODE, 2, key, 1) }
        }
        assertTrue(commands.none { "ml_device_format".toByteArray().joinToString("") { "%02x".format(it) } in it })
    }

    /** A valódi K28 a 13. üzenete után elhallgatott, mert rossz sorszámot kapott vissza. */
    @Test
    fun aLongRecordingCanBeStopped() {
        val control = connect(startCamera("modern"))
        until("állapot") { state.canPress }
        control.changeMode(CameraMode.SLOW_MOTION)
        until("mód") { state.mode == CameraMode.SLOW_MOTION && !state.busy }
        control.press()
        until("hosszú felvétel", 20) { state.running && (state.seconds ?: 0) >= 40 }
        control.press()
        until("vége") { !state.running && state.finished == 1 }
        assertNull(problem)
        assertTrue("elakadt" !in commands)
    }

    @Test
    fun receivesTheLivePictureFromAnOlderCamera() = receivesLivePicture("classic")

    @Test
    fun receivesTheLivePictureFromANewerCamera() = receivesLivePicture("modern")

    @Test
    fun receivesTheLivePictureWithALongDescriptor() = receivesLivePicture("extended")

    private fun receivesLivePicture(style: String) {
        val expected = String(File("../../tests/data/elokep.h264").readBytes(), Charsets.ISO_8859_1).split("\u0000\u0000\u0000\u0001\u0009").drop(1).map { it.drop(1) }
        val frames = mutableListOf<TutkFrame>()
        val link = TutkControlLink("127.0.0.1", startCamera(style), 5.0, "admin", "123456", log, { DatagramSocket() }, onFrame = { frames.add(it) })
            .also(closing::add)
        link.connect()
        link.send(0x1FF, ByteArray(8))
        val until = System.nanoTime() + 4_000_000_000
        while (System.nanoTime() < until && frames.size < 32) link.receive()
        assertTrue("${frames.size}\n${log.lines.joinToString("\n")}", frames.size >= 32)
        frames.forEachIndexed { i, frame ->
            assertEquals(expected[i % expected.size], String(frame.data, Charsets.ISO_8859_1))
            assertEquals(i % 15 == 0, frame.isKey)
            assertEquals(78, frame.codec)
        }
        // Az utánzott kamera minden 23. csomagot „elveszít”, és csak kérésre küldi el.
        if (style != "classic") assertTrue(link.pictureSummary(), link.pictureSummary().endsWith(": 0") && "csomag: 0" !in link.pictureSummary())
    }

    @Test
    fun explainsAWrongPasswordAndAMissingCamera() {
        connect(startCamera("modern"), password = "rossz", timeout = 1.5)
        until("bejelentkezés", 20) { problem?.problem == Problem.CONTROL_LOGIN }
        problem = null
        connect(DatagramSocket().use { it.localPort }, timeout = 1.0)
        until("nincs kamera") { problem?.problem == Problem.CONTROL_PORT }
    }

    @Test
    fun aSecondConnectionWorksAfterTheFirst() {
        val port = startCamera("modern")
        // Elköszönés nélkül a kamera fél percig foglalt maradna.
        repeat(3) { round ->
            val control = connect(port)
            until("${round + 1}. kapcsolat") { state.ready }
            control.close()
            until("elköszönés") { commands.count { it == "elköszönt" } == round + 1 }
            state = ControlState()
        }
        assertNull(problem)
        assertTrue("foglalt" !in commands)
    }
}

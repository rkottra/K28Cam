package io.github.rkottra.k28cam

import android.content.Context
import android.graphics.Color
import android.provider.MediaStore
import android.util.Log
import androidx.annotation.StringRes
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.Configurator
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import io.github.rkottra.k28cam.probe.ProbeModel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.regex.Pattern
import kotlin.math.abs

/**
 * A teljes út egy utánzott kamerával: csatlakozás, galéria, megnézés, letöltés.
 * Kívülről kezeli az appot, mint egy felhasználó, ezért az app a saját időzítésével fut.
 * A kamerát a gazdagépen a `python -m tests.serve_fake` indítja.
 */
@RunWith(AndroidJUnit4::class)
class AppTest {
    private val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
    private val app = ApplicationProvider.getApplicationContext<K28CamApp>()
    private lateinit var scenario: ActivityScenario<MainActivity>
    private lateinit var localized: Context

    private fun text(@StringRes id: Int, vararg args: Any) = localized.getString(id, *args)

    @Before
    fun start() {
        // A forgó töltésjelző miatt a képernyő sosem lenne nyugalomban.
        Configurator.getInstance().waitForIdleTimeout = 300
        app.profiles.all().forEach { app.profiles.remove(it.id) }
    }

    @After
    fun stop() = scenario.close()

    private fun launch(host: String = "10.0.2.2", port: Int = 8082) {
        // Az emulátor az indulása után még lassú lehet, ezért a jó címre több időt adunk.
        val timeout = if (host == "10.0.2.2") 15.0 else 5.0
        app.profiles.save(app.profiles.all().first().copy(host = host, port = port, retries = 0, timeoutSeconds = timeout))
        scenario = ActivityScenario.launch(MainActivity::class.java)
        scenario.onActivity { AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags("hu")) }
        await(By.text("Csatlakozás"))
        scenario.onActivity { localized = it }
    }

    /** Az akadálymentes felület gyorsítótára néha elavul. A szolgáltatás adatainak újbóli megadása kiüríti. */
    private fun await(selector: BySelector, seconds: Int = 20): UiObject2 {
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        repeat(seconds) {
            device.wait(Until.findObject(selector), 1000L)?.let { return it }
            automation.serviceInfo = automation.serviceInfo
        }
        fail("Nem jelent meg: $selector")
    }

    private fun fail(message: String): Nothing {
        shot("hiba")
        val screen = ByteArrayOutputStream().also(device::dumpWindowHierarchy).toString()
        Regex("""(text|content-desc|resource-id)="([^"]+)"""").findAll(screen).forEach { Log.d(LOG, "${it.groupValues[1]}: ${it.groupValues[2]}") }
        Regex("""<node[^>]*checkable="true"[^>]*>""").findAll(screen).forEach { Log.d(LOG, it.value) }
        scenario.onActivity { activity ->
            Log.d(LOG, "faceTracking=${ViewModelProvider(activity)[MainViewModel::class.java].state.value.faceTracking}")
            ViewModelProvider(activity)[MainViewModel::class.java].report().lines().forEach { Log.d(LOG, it) }
        }
        throw AssertionError(message)
    }

    private fun shot(name: String) {
        Thread.sleep(500)
        device.takeScreenshot(File(app.getExternalFilesDir(null), "$name.png"))
    }

    /**
     * A képernyőképet nézi, mert az akadálymentes felület néha elavult állapotot ad vissza.
     * Az utánzott képek közepe alul sötét, az üres csempéé világos vagy szürke.
     */
    private fun awaitThumbnails() {
        val tiles = CAMERA_FILES.map { await(By.descStartsWith(it)).visibleBounds }
        var missing = tiles.size
        repeat(40) {
            val image = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
            missing = tiles.count { box ->
                val color = image.getPixel(box.centerX(), box.top + box.height() * 4 / 5)
                maxOf(Color.red(color), Color.green(color), Color.blue(color)) > 0x40
            }
            if (missing == 0) return
            Thread.sleep(500)
        }
        fail("$missing bélyegkép nem jött meg")
    }

    @Test
    fun connectBrowseAndDownload() {
        launch()
        shot("1-kezdo")
        await(By.text(text(R.string.connect))).click()
        await(By.text(text(R.string.gallery_help)))
        // Minden bélyegkép megjön, az utolsó kettő a fotóba ágyazottból.
        awaitThumbnails()
        shot("2-galeria")

        await(By.desc("ANMP0006.jpg")).click()
        await(By.text(text(R.string.download)))
        await(By.desc("ANMP0006.jpg"))
        shot("3-foto")
        await(By.text(text(R.string.download))).click()
        await(By.text(text(R.string.open)))
        shot("4-letoltve")
        await(By.desc(text(R.string.back))).click()

        await(By.text(text(R.string.gallery_help)))
        await(By.descStartsWith("ANMP0006.jpg")).longClick()
        await(By.text(text(R.string.selected_count, 1)))
        await(By.descStartsWith("VID_0007.mp4")).click()
        shot("5-kijeloles")
        await(By.text(text(R.string.download_count, 2))).click()
        await(By.text(text(R.string.gallery_help)), 40)

        // A már meglévő fotóból nem lesz második példány.
        assertEquals(1, saved("ANMP0006%"))
        assertEquals(1, saved("VID_0007%"))
    }

    /** A lejátszó közepén a várt színű videónak kell látszania. A vezérlőgombok miatt van tűrés. */
    private fun awaitVideo(expected: Int, at: Pair<Int, Int>? = null) {
        repeat(40) {
            val image = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
            val color = image.getPixel(at?.first ?: (image.width / 3), at?.second ?: (image.height / 2))
            val near = listOf<(Int) -> Int>(Color::red, Color::green, Color::blue).all { abs(it(color) - it(expected)) < 40 }
            if (near) return
            Thread.sleep(500)
        }
        fail("Nem látszik a videó")
    }

    @Test
    fun playsVideosFromTheCamera() {
        launch()
        await(By.text(text(R.string.connect))).click()
        await(By.descStartsWith("VID_0007.mp4")).click()
        await(By.text(text(R.string.video_preview_note)))
        awaitVideo(PREVIEW_COLOR)
        shot("10-elonezet")
        await(By.text(text(R.string.video_original))).click()
        awaitVideo(VIDEO_COLOR)
        await(By.desc(text(R.string.back))).click()

        // Lassított felvétel: az eredetivel indul, de az előnézet is választható.
        await(By.descStartsWith("VID_0008.mp4")).click()
        awaitVideo(VIDEO_COLOR)
        await(By.text(text(R.string.video_preview))).click()
        awaitVideo(PREVIEW_COLOR)
        await(By.desc(text(R.string.back))).click()

        // Ennek nincs előnézete, ezért az eredetit játssza.
        await(By.descStartsWith("VID_0009.mp4")).click()
        awaitVideo(VIDEO_COLOR)
        shot("11-video")
    }

    @Test
    fun explainsWhenTheCameraCannotStream() {
        launch(port = 8083)
        await(By.text(text(R.string.connect))).click()
        await(By.descStartsWith("VID_0009.mp4")).click()
        await(By.text(text(R.string.error_no_streaming)))
        await(By.text(text(R.string.download)))
    }

    @Test
    fun controlsTheCamera() {
        launch()
        await(By.text(text(R.string.connect))).click()
        await(By.text(text(R.string.remote))).click()
        await(By.text(text(R.string.battery_percent, 76)))
        await(By.text(text(R.string.card_free, "%.1f".format(45210 / 1024f), "%.1f".format(60906 / 1024f))))
        shot("12-tavkioldo")

        fun tracking(on: Boolean) = By.checkable(true).checked(on).hasDescendant(By.text(text(R.string.face_tracking)))
        await(tracking(false)).click()
        await(tracking(true))
        shot("19-arckovetes")

        await(By.text(text(R.string.live_show))).click()
        await(By.desc(text(R.string.live_picture)))
        awaitVideo(LIVE_COLOR, await(By.desc(text(R.string.live_picture))).visibleBounds.let { it.left + it.width() / 3 to it.centerY() })
        shot("17-elokep")

        await(By.desc(text(R.string.start_recording))).click()
        await(By.text(Pattern.compile("00:0[2-9]")))
        shot("13-felvetel")
        await(By.desc(text(R.string.stop))).click()
        await(By.text(text(R.string.finished_count, 1)))
        await(By.text(text(R.string.live_hide))).click()
        await(By.text(text(R.string.live_show)))

        await(By.text(text(R.string.mode_photo))).click()
        await(By.desc(text(R.string.take_photo))).click()
        await(By.text(text(R.string.finished_count, 2)))
        shot("14-foto-mod")

        await(By.desc(text(R.string.back))).click()
        await(By.text(text(R.string.gallery_help)))
    }

    @Test
    fun showsTheSettingsOfTheCamera() {
        launch()
        await(By.text(text(R.string.connect))).click()
        await(By.desc(text(R.string.camera_settings))).click()
        // A videó mód az aktuális, ezért annak a beállításai látszanak először.
        await(By.text(text(R.string.setting_record_resolution)))
        await(By.text("4K"))
        await(By.text(text(R.string.value_on)))
        shot("18-kamera-beallitasok")
        await(By.text(text(R.string.setting_record_resolution))).click()
        await(By.text("5K"))
        shot("20-beallitas-modositasa")
        await(By.text("1080P")).click()
        await(By.text("1080P"))
        check(device.wait(Until.gone(By.text("4K")), 10_000L)) { "A régi érték maradt a képernyőn." }
        await(By.text(text(R.string.settings_general))).click()
        await(By.text(text(R.string.setting_device_beep)))
        await(By.text(text(R.string.value_middle))).click()
        await(By.text(text(R.string.value_high))).click()
        await(By.text(text(R.string.value_high)))
        await(By.desc(text(R.string.back))).click()
        await(By.text(text(R.string.gallery_help)))

        // A távkioldóból nyitva oda tér vissza, a kapcsolat megmarad.
        await(By.text(text(R.string.remote))).click()
        await(By.text(text(R.string.battery_percent, 76)))
        await(By.text(text(R.string.settings))).click()
        await(By.text(text(R.string.setting_record_resolution)))
        await(By.desc(text(R.string.back))).click()
        await(By.desc(text(R.string.start_recording)))
    }

    @Test
    fun testsTheAbilitiesOfTheCamera() {
        launch()
        await(By.text(text(R.string.probe_title))).click()
        await(By.text(text(R.string.probe_run))).click()
        shot("15-tesztek")
        await(By.text(Pattern.compile("(\\d+)/\\1 .*")), 180)
        lateinit var report: String
        scenario.onActivity { report = ViewModelProvider(it)[ProbeModel::class.java].report() }
        report.lines().forEach { line -> line.chunked(3000).forEach { Log.d(LOG, it) } }
        shot("16-eredmenyek")
        val states = Regex("""\[(\w+)] ([\w.]+)""").findAll(report).associate { it.groupValues[2] to it.groupValues[1] }
        val expected = listOf(
            "http.range", "http.parallel", "http.setting_values", "http.database", "tutk.connect", "tutk.status", "tutk.card",
            "tutk.mode_settings", "tutk.system_settings", "live.start", "phone.h264", "port.tcp",
        )
        assertEquals(expected.associateWith { "YES" }, states.filterKeys { it in expected })
        for (measured in listOf("video.newest", "video.normal", "video.slow", "live.format", "http.speed")) assertEquals(measured, "INFO", states[measured])
        assertEquals(emptyList<String>(), states.filterValues { it == "ERROR" }.keys.toList())
        assertEquals(false, "K28FAKE" in report || "123456" in report)
    }

    private fun saved(pattern: String): Int = app.contentResolver.query(
        MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), null,
        "${MediaStore.MediaColumns.DISPLAY_NAME} LIKE ? AND ${MediaStore.MediaColumns.RELATIVE_PATH} = ? AND ${MediaStore.MediaColumns.SIZE} > 0",
        arrayOf(pattern, Gallery.MEDIA_FOLDER), null,
    )!!.use { it.count }

    /** A beállított cím nem él, de az app megtalálja a kamerát a wifi útválasztójának címén. */
    @Test
    fun findsTheCameraAtAnotherAddress() {
        launch(host = "192.168.77.1")
        await(By.text(text(R.string.connect))).click()
        await(By.text(text(R.string.found_elsewhere, "10.0.2.2", "192.168.77.1")), 30)
        shot("6-masik-cim")
    }

    @Test
    fun explainsARefusedConnection() {
        launch(port = 8099)
        await(By.text(text(R.string.connect))).click()
        await(By.text(text(R.string.error_refused, "10.0.2.2", "8099")), 30)
        await(By.text(text(R.string.details_show))).click()
        shot("7-hiba")
    }

    @Test
    fun settingsInHungarianAndEnglish() {
        launch()
        await(By.desc(text(R.string.settings))).click()
        await(By.text("Nyelv"))
        shot("8-beallitasok")
        await(By.text("English")).click()
        await(By.text("Language"))
        shot("9-settings")
    }

    private companion object {
        const val LOG = "K28proba"
        const val PREVIEW_COLOR = 0x1F9E5A
        const val VIDEO_COLOR = 0xB0209C
        const val LIVE_COLOR = 0x2A6FB0
        val CAMERA_FILES = (0..6).map { "ANMP000$it.jpg" } + "VID_0007.mp4" + "VID_0008.mp4" + "VID_0009.mp4"
    }
}

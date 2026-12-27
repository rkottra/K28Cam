package io.github.rkottra.k28cam

import android.graphics.Bitmap
import android.provider.MediaStore
import androidx.annotation.StringRes
import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.printToLog
import androidx.core.os.LocaleListCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * A teljes út egy utánzott kamerával: csatlakozás, galéria, megnézés, letöltés.
 * A kamerát a gazdagépen a `python -m tests.serve_fake` indítja.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class AppTest {
    @get:Rule
    val rule = createAndroidComposeRule<MainActivity>()

    private val app get() = rule.activity.application as K28CamApp
    private fun text(@StringRes id: Int, vararg args: Any) = rule.activity.getString(id, *args)

    private fun shot(name: String) {
        rule.waitForIdle()
        Thread.sleep(700)
        rule.onAllNodes(isRoot()).printToLog("K28kep-$name", maxDepth = 40)
        val image = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
        File(rule.activity.getExternalFilesDir(null), "$name.png").outputStream().use {
            image.compress(Bitmap.CompressFormat.PNG, 100, it)
        }
    }

    private fun useHost(host: String, port: Int = 8082) = rule.runOnUiThread {
        val model = androidx.lifecycle.ViewModelProvider(rule.activity)[MainViewModel::class.java]
        model.saveProfile(app.profiles.all().first().copy(host = host, port = port, retries = 0), "")
    }

    @Before
    fun hungarian() {
        app.profiles.all().forEach { app.profiles.remove(it.id) }
        rule.runOnUiThread { AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags("hu")) }
        rule.waitUntilAtLeastOneExists(hasText("Csatlakozás"), 10_000)
    }

    @Test
    fun connectBrowseAndDownload() {
        useHost("10.0.2.2")
        shot("1-kezdo")
        rule.onNodeWithText(text(R.string.connect)).performClick()
        rule.waitUntilAtLeastOneExists(hasText(text(R.string.gallery_help)), 20_000)
        // Minden bélyegkép megjön, az utolsó kettő a fotóba ágyazottból.
        rule.waitUntil(15_000) { rule.onAllNodes(hasTestTag("thumbnail"), useUnmergedTree = true).fetchSemanticsNodes().size == 8 }
        shot("2-galeria")

        rule.onNodeWithContentDescription("ANMP0006.jpg").performClick()
        rule.waitUntilAtLeastOneExists(hasText(text(R.string.download)), 5_000)
        rule.waitUntilAtLeastOneExists(hasContentDescription("ANMP0006.jpg"), 15_000)
        shot("3-foto")
        rule.onNodeWithText(text(R.string.download)).performClick()
        rule.waitUntilAtLeastOneExists(hasText(text(R.string.open)), 20_000)
        shot("4-letoltve")
        rule.onNodeWithContentDescription(text(R.string.back)).performClick()

        rule.onNodeWithContentDescription("ANMP0006.jpg").performTouchInput { longClick() }
        rule.onNodeWithContentDescription("VID_0007.mp4").performClick()
        shot("5-kijeloles")
        rule.onNodeWithText(text(R.string.download_count, 2)).performClick()
        rule.waitUntilAtLeastOneExists(hasText(text(R.string.gallery_help)), 30_000)

        // A már meglévő fotóból nem lesz második példány.
        assertEquals(1, saved("ANMP0006%"))
        assertEquals(1, saved("VID_0007%"))
    }

    private fun saved(pattern: String): Int = rule.activity.contentResolver.query(
        MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), null,
        "${MediaStore.MediaColumns.DISPLAY_NAME} LIKE ? AND ${MediaStore.MediaColumns.RELATIVE_PATH} = ? AND ${MediaStore.MediaColumns.SIZE} > 0",
        arrayOf(pattern, Gallery.MEDIA_FOLDER), null,
    )!!.use { it.count }

    /** A beállított cím nem él, de az app megtalálja a kamerát a wifi útválasztójának címén. */
    @Test
    fun findsTheCameraAtAnotherAddress() {
        useHost("192.168.77.1")
        rule.onNodeWithText(text(R.string.connect)).performClick()
        rule.waitUntilAtLeastOneExists(hasText("192.168.77.1", substring = true) and hasText("10.0.2.2", substring = true), 30_000)
        shot("6-masik-cim")
    }

    @Test
    fun explainsARefusedConnection() {
        useHost("10.0.2.2", port = 8099)
        rule.onNodeWithText(text(R.string.connect)).performClick()
        rule.waitUntilAtLeastOneExists(hasText(text(R.string.details_show)), 30_000)
        rule.onNodeWithText(text(R.string.details_show)).performClick()
        shot("7-hiba")
        rule.onNodeWithText(text(R.string.error_refused, "10.0.2.2", "8099")).assertExists()
    }

    @Test
    fun settingsInHungarianAndEnglish() {
        rule.onNodeWithContentDescription(text(R.string.settings)).performClick()
        rule.waitUntilAtLeastOneExists(hasText("Nyelv"), 5_000)
        shot("8-beallitasok")
        rule.onNodeWithText("English").performClick()
        rule.waitUntilAtLeastOneExists(hasText("Language"), 10_000)
        shot("9-settings")
    }
}

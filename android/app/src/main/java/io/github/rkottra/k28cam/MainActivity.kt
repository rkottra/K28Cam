package io.github.rkottra.k28cam

import android.os.Bundle
import android.view.WindowManager
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import io.github.rkottra.k28cam.probe.ProbeScreen
import io.github.rkottra.k28cam.ui.CameraSettingsScreen
import io.github.rkottra.k28cam.ui.ConnectScreen
import io.github.rkottra.k28cam.ui.GalleryScreen
import io.github.rkottra.k28cam.ui.K28CamTheme
import io.github.rkottra.k28cam.ui.OpeningScreen
import io.github.rkottra.k28cam.ui.RemoteScreen
import io.github.rkottra.k28cam.ui.SettingsScreen
import io.github.rkottra.k28cam.ui.ViewerScreen

class MainActivity : AppCompatActivity() {
    private val model: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContent {
            val state by model.state.collectAsState()
            // Letöltés és távkioldás közben ne aludjon el a telefon, mert megszakadna a wifi.
            val busy = state.download.running || state.screen == Screen.REMOTE || state.screen == Screen.CAMERA_SETTINGS || state.screen == Screen.PROBES
            LaunchedEffect(busy) {
                val flag = WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                if (busy) window.addFlags(flag) else window.clearFlags(flag)
            }
            K28CamTheme {
                var opened by rememberSaveable { mutableStateOf(false) }
                if (!opened) {
                    OpeningScreen { opened = true }
                    return@K28CamTheme
                }
                when (state.screen) {
                    Screen.CONNECT -> ConnectScreen(state, model)
                    Screen.GALLERY -> GalleryScreen(state, model)
                    Screen.VIEWER -> state.viewed?.let { ViewerScreen(it, state, model) }
                    Screen.REMOTE -> RemoteScreen(state, model)
                    Screen.CAMERA_SETTINGS -> CameraSettingsScreen(state, model)
                    Screen.PROBES -> ProbeScreen(state.profile, model::cameraNetwork, model::closeProbes)
                    Screen.SETTINGS -> SettingsScreen(state, model)
                }
            }
        }
    }
}

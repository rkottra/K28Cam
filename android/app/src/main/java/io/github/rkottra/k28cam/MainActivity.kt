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
import io.github.rkottra.k28cam.ui.ConnectScreen
import io.github.rkottra.k28cam.ui.GalleryScreen
import io.github.rkottra.k28cam.ui.K28CamTheme
import io.github.rkottra.k28cam.ui.SettingsScreen
import io.github.rkottra.k28cam.ui.ViewerScreen

class MainActivity : AppCompatActivity() {
    private val model: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContent {
            val state by model.state.collectAsState()
            // Letöltés közben ne aludjon el a telefon, mert megszakadna a wifi.
            LaunchedEffect(state.download.running) {
                val flag = WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                if (state.download.running) window.addFlags(flag) else window.clearFlags(flag)
            }
            K28CamTheme {
                when (state.screen) {
                    Screen.CONNECT -> ConnectScreen(state, model)
                    Screen.GALLERY -> GalleryScreen(state, model)
                    Screen.VIEWER -> state.viewed?.let { ViewerScreen(it, state, model) }
                    Screen.SETTINGS -> SettingsScreen(state, model)
                }
            }
        }
    }
}

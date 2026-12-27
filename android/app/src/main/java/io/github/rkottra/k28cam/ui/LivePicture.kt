package io.github.rkottra.k28cam.ui

import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import io.github.rkottra.k28cam.LiveState
import io.github.rkottra.k28cam.MainViewModel
import io.github.rkottra.k28cam.R

/** Az élőkép kérésre indul, mert terheli a kamera akkuját és a wifit. */
@Composable
fun LivePicture(live: LiveState, model: MainViewModel) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (!live.on) {
            if (live.failed) Text(stringResource(R.string.live_failed), color = MaterialTheme.colorScheme.error)
            Button({ model.showLive(true) }, Modifier.fillMaxWidth()) { Text(stringResource(R.string.live_show)) }
            return@Column
        }
        val description = stringResource(if (live.ratio == null) R.string.live_waiting else R.string.live_picture)
        Box(
            Modifier.fillMaxWidth().aspectRatio(live.ratio ?: (16f / 9)).background(Color.Black)
                .semantics { contentDescription = description },
            contentAlignment = Alignment.Center,
        ) {
            AndroidView(
                factory = { context ->
                    SurfaceView(context).apply {
                        holder.addCallback(object : SurfaceHolder.Callback {
                            override fun surfaceCreated(holder: SurfaceHolder) = model.startLive(holder.surface)
                            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) = Unit
                            override fun surfaceDestroyed(holder: SurfaceHolder) = model.stopLive()
                        })
                    }
                },
                modifier = Modifier.fillMaxSize(),
            )
            if (live.ratio == null) CircularProgressIndicator(color = Color.White)
        }
        TextButton({ model.showLive(false) }) { Text(stringResource(R.string.live_hide)) }
    }
}

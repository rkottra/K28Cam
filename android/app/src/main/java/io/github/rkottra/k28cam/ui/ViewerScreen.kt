package io.github.rkottra.k28cam.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.github.rkottra.k28cam.Gallery
import io.github.rkottra.k28cam.MainViewModel
import io.github.rkottra.k28cam.R
import io.github.rkottra.k28cam.UiState
import io.github.rkottra.k28cam.core.MediaItem
import io.github.rkottra.k28cam.core.asCameraException

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ViewerScreen(item: MediaItem, state: UiState, model: MainViewModel) {
    BackHandler(onBack = model::closeViewer)
    val context = LocalContext.current
    val saved = state.saved[item]
    var noViewer by remember { mutableStateOf(false) }

    fun open(uri: Uri) {
        try {
            context.startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
        } catch (_: ActivityNotFoundException) {
            noViewer = true
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(item.name) },
                navigationIcon = {
                    IconButton(model::closeViewer) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back))
                    }
                },
            )
        },
        bottomBar = {
            Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
                Column(Modifier.navigationBarsPadding().padding(16.dp)) {
                    when {
                        state.download.running -> DownloadProgress(state.download, model::cancelDownload)
                        saved != null -> {
                            Text(stringResource(if (noViewer) R.string.no_viewer else R.string.saved_to, Gallery.MEDIA_FOLDER))
                            Button({ open(saved) }, Modifier.fillMaxWidth()) { Text(stringResource(R.string.open)) }
                        }
                        else -> Button({ model.download(listOf(item)) }, Modifier.fillMaxWidth()) {
                            Text(stringResource(R.string.download))
                        }
                    }
                }
            }
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            state.problem?.let { ProblemCard(it, model::report, Modifier.padding(16.dp), model::dismissProblem) }
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                if (item.isPhoto) Photo(item, model) else Text(
                    stringResource(R.string.video_help), Modifier.padding(32.dp), textAlign = TextAlign.Center,
                )
            }
        }
    }
}

@Composable
private fun Photo(item: MediaItem, model: MainViewModel) {
    var progress by remember(item) { mutableFloatStateOf(0f) }
    val result by produceState<Result<Bitmap>?>(null, item) { value = model.preview(item) { progress = it } }
    val loaded = result
    when {
        loaded == null ->
            if (progress > 0) CircularProgressIndicator({ progress }) else CircularProgressIndicator()
        loaded.isSuccess -> Image(
            loaded.getOrThrow().asImageBitmap(), item.name, Modifier.fillMaxSize(), contentScale = ContentScale.Fit,
        )
        else -> loaded.exceptionOrNull()?.let {
            ProblemCard(it.asCameraException(), model::report, Modifier.padding(16.dp))
        }
    }
}

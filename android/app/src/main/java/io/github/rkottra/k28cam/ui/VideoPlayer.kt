package io.github.rkottra.k28cam.ui

import androidx.annotation.OptIn
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import androidx.media3.ui.PlayerView
import io.github.rkottra.k28cam.MainViewModel
import io.github.rkottra.k28cam.R
import io.github.rkottra.k28cam.core.CameraException
import io.github.rkottra.k28cam.core.MediaItem
import io.github.rkottra.k28cam.core.Problem
import androidx.media3.common.MediaItem as PlayerItem

/** Közvetlenül a kameráról játszik. Ha az előnézet nem játszható le, az eredeti videóval próbálkozik. */
@OptIn(UnstableApi::class)
@Composable
fun VideoPlayer(item: MediaItem, model: MainViewModel) {
    val context = LocalContext.current
    val sources = remember(item) { model.videoSources(item) }
    var current by remember(item) { mutableIntStateOf(0) }
    val failed = remember(item) { mutableSetOf<Int>() }
    var problem by remember(item) {
        mutableStateOf(if (sources.isEmpty()) CameraException(Problem.CONNECTION_LOST) else null)
    }
    val player = remember(item) {
        val sound = AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build()
        ExoPlayer.Builder(context).setAudioAttributes(sound, true).setHandleAudioBecomingNoisy(true).build()
    }

    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                failed += current
                val next = sources.indices.firstOrNull { it !in failed }
                if (next != null) current = next else problem = explain(error)
            }
        }
        player.addListener(listener)
        onDispose { player.release() }
    }
    LaunchedEffect(player, current) {
        val source = sources.getOrNull(current) ?: return@LaunchedEffect
        player.setMediaSource(
            ProgressiveMediaSource.Factory(source.data)
                .setLoadErrorHandlingPolicy(RetryOnlyWhenUseful)
                .createMediaSource(PlayerItem.fromUri("camera:///$current")),
        )
        player.prepare()
        player.playWhenReady = true
    }
    // A háttérbe tett app ne szóljon tovább.
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner, player) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) player.pause() }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }

    val failure = problem
    if (failure != null) {
        ProblemCard(failure, model::report, Modifier.padding(16.dp))
    } else {
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center) {
            AndroidView(
                factory = {
                    PlayerView(it).apply {
                        setShowPreviousButton(false)
                        setShowNextButton(false)
                        setShowBuffering(PlayerView.SHOW_BUFFERING_WHEN_PLAYING)
                        keepScreenOn = true
                    }
                },
                update = { it.player = player },
                modifier = Modifier.fillMaxWidth().weight(1f, fill = false),
            )
            if (sources.size > 1) VersionChooser(sources, current) { chosen ->
                failed.clear()
                current = chosen
            }
        }
    }
}

/** Az előnézet gyorsan indul, az eredeti a felvétel valódi minőségét és sebességét mutatja. */
@Composable
private fun VersionChooser(sources: List<MainViewModel.VideoSource>, current: Int, onChoose: (Int) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            sources.indices.sortedByDescending { sources[it].isPreview }.forEach { index ->
                FilterChip(
                    selected = index == current,
                    onClick = { onChoose(index) },
                    label = { Text(stringResource(if (sources[index].isPreview) R.string.video_preview else R.string.video_original)) },
                )
            }
        }
        if (sources.getOrNull(current)?.isPreview == true) {
            Text(
                stringResource(R.string.video_preview_note),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@OptIn(UnstableApi::class)
private object RetryOnlyWhenUseful : DefaultLoadErrorHandlingPolicy() {
    private val FINAL = setOf(Problem.NO_STREAMING, Problem.MEDIA_NOT_FOUND, Problem.HTTP_STATUS)

    override fun getRetryDelayMsFor(info: LoadErrorHandlingPolicy.LoadErrorInfo): Long =
        if (cameraProblem(info.exception)?.problem in FINAL) C.TIME_UNSET else super.getRetryDelayMsFor(info)
}

private fun cameraProblem(error: Throwable): CameraException? =
    generateSequence(error) { it.cause }.filterIsInstance<CameraException>().firstOrNull()

private fun explain(error: PlaybackException): CameraException =
    cameraProblem(error) ?: CameraException(Problem.CANNOT_PLAY, error.errorCodeName, cause = error)

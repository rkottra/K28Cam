package io.github.rkottra.k28cam.ui

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.rkottra.k28cam.DownloadState
import io.github.rkottra.k28cam.MainViewModel
import io.github.rkottra.k28cam.R
import io.github.rkottra.k28cam.UiState
import io.github.rkottra.k28cam.core.MediaItem

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GalleryScreen(state: UiState, model: MainViewModel) {
    val selecting = state.selected.isNotEmpty()
    BackHandler { if (selecting) model.clearSelection() else model.disconnect() }
    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = {
                    if (selecting) {
                        IconButton(model::clearSelection) { Icon(Icons.Default.Close, stringResource(R.string.clear_selection)) }
                    } else {
                        IconButton(model::disconnect) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.disconnect))
                        }
                    }
                },
                title = {
                    Text(
                        if (selecting) stringResource(R.string.selected_count, state.selected.size)
                        else pluralStringResource(R.plurals.media_count, state.media.size, state.media.size),
                    )
                },
                actions = {
                    if (selecting) {
                        TextButton(model::selectAll) { Text(stringResource(R.string.select_all)) }
                    } else {
                        if (state.hasRemote) {
                            TextButton(model::openRemote) { Text(stringResource(R.string.remote)) }
                            IconButton(model::openCameraSettings) { Icon(Icons.Default.Settings, stringResource(R.string.camera_settings)) }
                        }
                        IconButton(model::refresh, enabled = !state.refreshing) {
                            Icon(Icons.Default.Refresh, stringResource(R.string.refresh))
                        }
                    }
                },
            )
        },
        bottomBar = {
            if (state.download.running || selecting) {
                Surface(tonalElevation = 3.dp, color = MaterialTheme.colorScheme.surfaceContainer) {
                    Box(Modifier.navigationBarsPadding().padding(16.dp)) {
                        if (state.download.running) {
                            DownloadProgress(state.download, model::cancelDownload)
                        } else {
                            Button(
                                onClick = { model.download(state.media.filter { it in state.selected }) },
                                modifier = Modifier.fillMaxWidth(),
                            ) { Text(stringResource(R.string.download_count, state.selected.size)) }
                        }
                    }
                }
            }
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            if (state.refreshing) LinearProgressIndicator(Modifier.fillMaxWidth())
            state.otherHost?.let {
                Text(
                    stringResource(R.string.found_elsewhere, it, state.profile.host),
                    Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            state.problem?.let { ProblemCard(it, model::report, Modifier.padding(16.dp), model::dismissProblem) }
            if (state.media.isEmpty()) {
                Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
                    Text(stringResource(R.string.gallery_empty), textAlign = TextAlign.Center)
                }
            } else {
                if (!selecting) {
                    Text(
                        stringResource(R.string.gallery_help),
                        Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(108.dp),
                    modifier = Modifier.fillMaxSize().padding(8.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    items(state.media, key = { it.path }) { item ->
                        Tile(
                            item = item,
                            selected = item in state.selected,
                            saved = item in state.saved,
                            load = { model.thumbnail(item) },
                            onClick = { if (selecting) model.toggle(item) else model.view(item) },
                            onLongClick = { model.toggle(item) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun DownloadProgress(download: DownloadState, onCancel: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(R.string.downloading, download.done + 1, download.total, download.current?.name.orEmpty()),
                Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            TextButton(onCancel) { Text(stringResource(R.string.cancel)) }
        }
        if (download.length > 0) {
            LinearProgressIndicator({ download.bytes.toFloat() / download.length }, Modifier.fillMaxWidth())
        } else {
            LinearProgressIndicator(Modifier.fillMaxWidth())
        }
    }
}

private class Thumbnail(val bitmap: Bitmap?)

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Tile(
    item: MediaItem,
    selected: Boolean,
    saved: Boolean,
    load: suspend () -> Bitmap?,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    val thumbnail by produceState<Thumbnail?>(null, item) { value = Thumbnail(load()) }
    val shape = RoundedCornerShape(8.dp)
    Box(
        Modifier
            .aspectRatio(1f)
            .clip(shape)
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .then(if (selected) Modifier.border(4.dp, MaterialTheme.colorScheme.primary, shape) else Modifier)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .semantics {
                contentDescription = item.name
                this.selected = selected
            },
        contentAlignment = Alignment.Center,
    ) {
        val bitmap = thumbnail?.bitmap
        when {
            bitmap != null -> Image(
                bitmap.asImageBitmap(), null, Modifier.fillMaxSize().testTag("thumbnail"), contentScale = ContentScale.Crop,
            )
            thumbnail == null -> CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
            else -> Text(
                item.name, Modifier.padding(8.dp), style = MaterialTheme.typography.labelSmall, textAlign = TextAlign.Center,
            )
        }
        if (!item.isPhoto) Badge(Modifier.align(Alignment.BottomStart)) {
            Icon(Icons.Default.PlayArrow, stringResource(R.string.video), Modifier.size(18.dp))
        }
        if (selected || saved) Badge(Modifier.align(Alignment.TopEnd)) {
            Icon(
                Icons.Default.Check,
                stringResource(if (selected) R.string.is_selected else R.string.is_saved),
                Modifier.size(18.dp),
            )
        }
    }
}

@Composable
private fun Badge(modifier: Modifier, content: @Composable () -> Unit) {
    Surface(
        modifier.padding(6.dp),
        shape = CircleShape,
        color = MaterialTheme.colorScheme.primary,
        contentColor = MaterialTheme.colorScheme.onPrimary,
    ) { Box(Modifier.padding(2.dp)) { content() } }
}

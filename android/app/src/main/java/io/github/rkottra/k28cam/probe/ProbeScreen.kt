package io.github.rkottra.k28cam.probe

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Network
import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.rkottra.k28cam.R
import io.github.rkottra.k28cam.core.Profile

enum class ManualCheck(@StringRes val question: Int) {
    LENS_MOVED(R.string.manual_lens_moved), SLOW_ORIGINAL(R.string.manual_slow_original), REMOTE_ON_SCREEN(R.string.manual_remote_on_screen),
    USB_STORAGE(R.string.manual_usb_storage), USB_WEBCAM(R.string.manual_usb_webcam),
    MENU_LIVE_STREAM(R.string.manual_live_stream), FACE_TRACKING(R.string.manual_face_tracking),
    WIFI_5GHZ(R.string.manual_wifi_5ghz), WIFI_STAYS_ON(R.string.manual_wifi_stays_on),
}

/** Átmeneti oldal a kamera képességeinek felderítéséhez. A `probe` csomaggal és a két hivatkozásával együtt eltávolítható. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProbeScreen(profile: Profile, camera: suspend () -> Pair<Network, String>?, onClose: () -> Unit, model: ProbeModel = viewModel()) {
    val state by model.state.collectAsState()
    val context = LocalContext.current
    val close = {
        model.stop()
        onClose()
    }
    BackHandler(onBack = close)
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.probe_title)) },
                navigationIcon = {
                    IconButton(close) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back)) }
                },
            )
        },
        bottomBar = {
            Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
                Row(Modifier.navigationBarsPadding().padding(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (state.running) {
                        OutlinedButton(model::stop, Modifier.weight(1f)) { Text(stringResource(R.string.cancel)) }
                    } else {
                        Button({ model.start(profile, camera) }, Modifier.weight(1f)) { Text(stringResource(R.string.probe_run)) }
                    }
                    OutlinedButton(
                        onClick = {
                            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            clipboard.setPrimaryClip(ClipData.newPlainText("K28Cam", model.report()))
                        },
                        modifier = Modifier.weight(1f),
                        enabled = !state.running && state.rows.isNotEmpty(),
                    ) { Text(stringResource(R.string.probe_copy)) }
                }
            }
        },
    ) { padding ->
        LazyColumn(
            Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item(key = "help") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(if (state.noCamera) R.string.probe_no_camera else R.string.probe_help))
                    if (state.rows.isNotEmpty()) {
                        Text(stringResource(R.string.probe_progress, state.done, state.rows.size))
                        if (state.running) LinearProgressIndicator({ state.done.toFloat() / state.rows.size }, Modifier.fillMaxWidth())
                    }
                }
            }
            state.rows.groupBy { it.probe.group }.forEach { (group, rows) ->
                item(key = group.name) { Heading(group.title) }
                items(rows, key = { it.probe.id }) { ProbeLine(it) }
            }
            item(key = "manual") { Heading(R.string.probe_group_manual) }
            items(ManualCheck.entries, key = { it.name }) { check ->
                Column {
                    Text(stringResource(check.question))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(state.answers[check] == true, { model.answer(check, true) }, { Text(stringResource(R.string.yes)) })
                        FilterChip(state.answers[check] == false, { model.answer(check, false) }, { Text(stringResource(R.string.no)) })
                    }
                }
            }
        }
    }
}

@Composable
private fun Heading(@StringRes title: Int) {
    Text(stringResource(title), Modifier.padding(top = 12.dp), style = MaterialTheme.typography.titleMedium)
}

@Composable
private fun ProbeLine(row: ProbeRow) {
    var expanded by remember { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().clickable { expanded = !expanded }) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(stringResource(row.probe.title), Modifier.weight(1f))
            Text(
                stringResource(nameOf(row.state)),
                color = when (row.state) {
                    ProbeState.YES, ProbeState.INFO -> colors.primary
                    ProbeState.ERROR -> colors.error
                    else -> colors.onSurfaceVariant
                },
            )
        }
        if (row.detail.isNotEmpty()) {
            Text(
                row.detail,
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
                color = colors.onSurfaceVariant,
                maxLines = if (expanded) Int.MAX_VALUE else 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@StringRes
private fun nameOf(state: ProbeState): Int = when (state) {
    ProbeState.WAITING -> R.string.probe_waiting
    ProbeState.RUNNING -> R.string.probe_running
    ProbeState.YES -> R.string.probe_yes
    ProbeState.NO -> R.string.probe_no
    ProbeState.INFO -> R.string.probe_info
    ProbeState.SKIPPED -> R.string.probe_skipped
    ProbeState.ERROR -> R.string.probe_error
}

package io.github.rkottra.k28cam.ui

import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.rkottra.k28cam.MainViewModel
import io.github.rkottra.k28cam.R
import io.github.rkottra.k28cam.UiState
import io.github.rkottra.k28cam.core.CameraMode
import io.github.rkottra.k28cam.core.CardState
import io.github.rkottra.k28cam.core.ControlState
import io.github.rkottra.k28cam.core.Problem

@StringRes
internal fun nameOf(mode: CameraMode): Int = when (mode) {
    CameraMode.VIDEO -> R.string.mode_video
    CameraMode.SLOW_MOTION -> R.string.mode_slow_motion
    CameraMode.LOOP -> R.string.mode_loop
    CameraMode.TIME_LAPSE -> R.string.mode_time_lapse
    CameraMode.PHOTO -> R.string.mode_photo
    CameraMode.AUTO_PHOTO -> R.string.mode_auto_photo
    CameraMode.BURST -> R.string.mode_burst
    CameraMode.TIMER -> R.string.mode_timer
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun RemoteScreen(state: UiState, model: MainViewModel) {
    BackHandler(onBack = model::closeRemote)
    val control = state.control
    LaunchedEffect(control.ready, control.mode) {
        if (control.ready && control.mode == CameraMode.VIDEO) model.readFaceTracking()
    }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.remote)) },
                navigationIcon = {
                    IconButton(model::closeRemote) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back))
                    }
                },
                actions = {
                    TextButton(model::openCameraSettings, enabled = control.ready && !control.running && !control.busy) {
                        Text(stringResource(R.string.settings))
                    }
                },
            )
        },
        bottomBar = { if (control.ready) ShutterBar(control, model::pressShutter) },
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            state.problem?.let { problem ->
                val refused = problem.problem == Problem.CONTROL_REFUSED
                ProblemCard(problem, model::report, onDismiss = if (refused) model::dismissProblem else null)
                if (!refused) Button(model::retryControl, Modifier.fillMaxWidth()) { Text(stringResource(R.string.try_again)) }
            }
            if (control.ready) {
                if (state.hasLive) LivePicture(state.live, model)
                Status(control)
                Text(stringResource(R.string.mode), style = MaterialTheme.typography.titleMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CameraMode.entries.forEach { mode ->
                        FilterChip(
                            selected = control.mode == mode,
                            onClick = { model.changeMode(mode) },
                            label = { Text(stringResource(nameOf(mode))) },
                            enabled = !control.busy && !control.running,
                        )
                    }
                }
                if (control.mode == null) Text(stringResource(R.string.mode_other))
                val tracking = state.faceTracking
                if (control.mode == CameraMode.VIDEO && tracking != null) {
                    FaceTracking(tracking, !control.busy && !control.running, model::setFaceTracking)
                }
            } else if (state.problem == null) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                    Text(stringResource(R.string.remote_connecting))
                }
            }
        }
    }
}

@Composable
private fun FaceTracking(on: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
    val name = stringResource(R.string.face_tracking)
    Row(
        Modifier.fillMaxWidth().toggleable(on, enabled, Role.Switch, onChange).semantics { contentDescription = name },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(name, style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.face_tracking_help), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(on, onCheckedChange = null, enabled = enabled)
    }
}

@Composable
internal fun Status(control: ControlState) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val battery = control.battery
        Line(
            R.string.battery,
            when {
                control.charging -> stringResource(R.string.battery_charging)
                battery != null -> stringResource(R.string.battery_percent, battery)
                else -> stringResource(R.string.unknown)
            },
        )
        Line(R.string.card, cardText(control))
        control.photosLeft?.takeIf { control.mode?.isPhoto == true && it > 0 }?.let { Line(R.string.photos_left, it.toString()) }
    }
}

@Composable
private fun cardText(control: ControlState): String = when {
    control.card == null -> stringResource(R.string.unknown)
    control.card == CardState.MISSING -> stringResource(R.string.card_missing)
    control.totalMb == 0 -> stringResource(R.string.card_problem, control.card)
    !control.hasSpace -> stringResource(R.string.card_full)
    else -> stringResource(R.string.card_free, gigabytes(control.freeMb), gigabytes(control.totalMb))
}

private fun gigabytes(megabytes: Int): String = "%.1f".format(megabytes / 1024f)

@Composable
internal fun Line(@StringRes label: Int, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Text(stringResource(label), color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, Modifier.weight(1f))
    }
}

@Composable
private fun ShutterBar(control: ControlState, onPress: () -> Unit) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(
            Modifier.fillMaxWidth().navigationBarsPadding().padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val seconds = control.seconds
            if (control.running && seconds != null) {
                Text("%02d:%02d".format(seconds / 60, seconds % 60), style = MaterialTheme.typography.headlineMedium)
            } else if (control.finished > 0) {
                Text(stringResource(R.string.finished_count, control.finished))
            }
            Shutter(control, onPress)
            Text(label(control))
        }
    }
}

@Composable
private fun label(control: ControlState): String = stringResource(
    when {
        control.busy -> R.string.working
        control.running && control.mode?.canStop == true -> R.string.stop
        control.mode == CameraMode.AUTO_PHOTO -> R.string.start_photos
        control.mode?.isPhoto == true -> R.string.take_photo
        else -> R.string.start_recording
    },
)

/** Fotónál fehér, felvételnél piros, futó felvételnél piros négyzet. */
@Composable
private fun Shutter(control: ControlState, onPress: () -> Unit) {
    val description = label(control)
    val strength = if (control.canPress) 1f else 0.35f
    Box(
        Modifier
            .size(84.dp)
            .clip(CircleShape)
            .border(4.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = strength), CircleShape)
            .clickable(enabled = control.canPress, role = Role.Button, onClick = onPress)
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        if (control.busy) {
            CircularProgressIndicator(Modifier.size(40.dp))
        } else {
            val stopping = control.running && control.mode?.canStop == true
            val color = if (control.mode?.isPhoto == true && !stopping) MaterialTheme.colorScheme.primary else RECORD_RED
            Box(
                Modifier
                    .size(if (stopping) 34.dp else 62.dp)
                    .clip(if (stopping) RoundedCornerShape(6.dp) else CircleShape)
                    .background(color.copy(alpha = strength)),
            )
        }
    }
}

private val RECORD_RED = Color(0xFFD33A2C)

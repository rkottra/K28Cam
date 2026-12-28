package io.github.rkottra.k28cam.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.github.rkottra.k28cam.MainViewModel
import io.github.rkottra.k28cam.R
import io.github.rkottra.k28cam.UiState
import io.github.rkottra.k28cam.core.CameraControl
import io.github.rkottra.k28cam.core.CameraMode
import io.github.rkottra.k28cam.core.SettingNames

/** A kamera beállításai módonként. Koppintásra módosíthatók, a formázás és a gyári visszaállítás csak a kamerán. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun CameraSettingsScreen(state: UiState, model: MainViewModel) {
    BackHandler(onBack = model::closeCameraSettings)
    val control = state.control
    var opened by rememberSaveable(state.settingsOf) { mutableStateOf<Int?>(null) }
    // Először a kamera aktuális módja látszik.
    LaunchedEffect(control.ready) {
        if (control.ready) model.readSettings(control.mode?.code ?: CameraControl.SYSTEM_MODE)
    }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.camera_settings)) },
                navigationIcon = {
                    IconButton(model::closeCameraSettings) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back))
                    }
                },
            )
        },
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            state.problem?.let { problem ->
                ProblemCard(problem, model::report, onDismiss = if (problem.isRefusal) model::dismissProblem else null)
                if (!problem.isRefusal) Button(model::retryControl, Modifier.fillMaxWidth()) { Text(stringResource(R.string.try_again)) }
            }
            if (!control.ready) {
                if (state.problem == null) Waiting(R.string.remote_connecting)
                return@Column
            }
            Status(control)
            if (state.cameraVersion.isNotEmpty()) Line(R.string.firmware, state.cameraVersion)
            HorizontalDivider()
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    state.settingsOf == CameraControl.SYSTEM_MODE,
                    { model.readSettings(CameraControl.SYSTEM_MODE) },
                    { Text(stringResource(R.string.settings_general)) },
                )
                CameraMode.entries.forEach { mode ->
                    FilterChip(state.settingsOf == mode.code, { model.readSettings(mode.code) }, { Text(stringResource(nameOf(mode))) })
                }
            }
            val values = control.settings[state.settingsOf]
            if (values == null) {
                if (state.problem?.isRefusal != false) Waiting(R.string.settings_reading)
            } else {
                val settings = state.settingNames?.describe(state.settingsOf, values)
                    ?: values.filterValues { it >= 0 }.map { (index, number) -> SettingNames.Setting(null, index, null, null, number) }
                val free = !control.busy && !control.running
                Column { settings.forEach { Entry(it, enabled = free, onOpen = { opened = it.index }) } }
                if (control.busy) Waiting(R.string.settings_saving)
                Text(stringResource(R.string.settings_help), color = MaterialTheme.colorScheme.onSurfaceVariant)
                settings.firstOrNull { it.index == opened && it.editable }?.let { setting ->
                    Choices(setting, onClose = { opened = null }) { value ->
                        opened = null
                        if (value != setting.number) model.changeSetting(setting, value)
                    }
                }
            }
        }
    }
}

@Composable
private fun Waiting(text: Int) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
        Text(stringResource(text))
    }
}

/** Ismeretlen beállításnál a kamera saját felirata látszik, ha az sincs, a sorszáma. */
@Composable
private fun Entry(setting: SettingNames.Setting, enabled: Boolean, onOpen: () -> Unit) {
    val name = nameText(setting)
    val value = setting.value?.let { valueText(it) } ?: stringResource(R.string.value_unknown, setting.number)
    val touch = if (setting.editable) Modifier.clickable(enabled, role = Role.Button, onClick = onOpen) else Modifier
    Row(
        Modifier.fillMaxWidth().then(touch).heightIn(min = 48.dp).padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(name, Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, Modifier.weight(1f), textAlign = TextAlign.End)
    }
}

@Composable
private fun nameText(setting: SettingNames.Setting): String =
    NAMES[setting.key]?.let { stringResource(it) } ?: setting.label ?: stringResource(R.string.setting_unknown, setting.index + 1)

@Composable
private fun Choices(setting: SettingNames.Setting, onClose: () -> Unit, onPick: (Int) -> Unit) {
    AlertDialog(
        onDismissRequest = onClose,
        confirmButton = { TextButton(onClose) { Text(stringResource(R.string.cancel)) } },
        title = { Text(nameText(setting)) },
        text = {
            Column(Modifier.selectableGroup().verticalScroll(rememberScrollState())) {
                setting.options.forEachIndexed { value, text ->
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 48.dp)
                            .selectable(value == setting.number, role = Role.RadioButton) { onPick(value) },
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        RadioButton(value == setting.number, onClick = null)
                        Text(valueText(text))
                    }
                }
            }
        },
    )
}

/** A kamera például így írja az időt: 0.5s, 30S, 3 Mins. */
@Composable
private fun valueText(text: String): String {
    VALUES[text.lowercase()]?.let { return stringResource(it) }
    val (amount, unit) = TIME.matchEntire(text)?.destructured ?: return text
    return stringResource(if (unit.startsWith("m", ignoreCase = true)) R.string.value_minutes else R.string.value_seconds, amount)
}

private val TIME = Regex("""(\d+(?:\.\d+)?)\s*(s|min|mins)""", RegexOption.IGNORE_CASE)

private val NAMES = mapOf(
    "ml_record_resolution" to R.string.setting_record_resolution,
    "ml_record_eis" to R.string.setting_record_eis,
    "ml_camera_distortioncalibration" to R.string.setting_camera_distortioncalibration,
    "ml_device_motor" to R.string.setting_device_motor,
    "ml_camera_whitebalance" to R.string.setting_camera_whitebalance,
    "ml_camera_exposure" to R.string.setting_camera_exposure,
    "ml_camera_metering" to R.string.setting_camera_metering,
    "ml_camera_sharpness" to R.string.setting_camera_sharpness,
    "ml_video_quality" to R.string.setting_video_quality,
    "ml_camera_iso" to R.string.setting_camera_iso,
    "ml_camera_timewatermark" to R.string.setting_camera_timewatermark,
    "ml_record_audio" to R.string.setting_record_audio,
    "ml_record_slowmotion" to R.string.setting_record_slowmotion,
    "ml_record_length" to R.string.setting_record_length,
    "ml_timelapse_resolution" to R.string.setting_timelapse_resolution,
    "ml_record_interval" to R.string.setting_record_interval,
    "ml_video_length" to R.string.setting_video_length,
    "ml_photo_resolution" to R.string.setting_photo_resolution,
    "ml_photo_countdown" to R.string.setting_photo_countdown,
    "ml_photo_interval" to R.string.setting_photo_interval,
    "ml_photo_freq" to R.string.setting_photo_freq,
    "ml_camera_imagerotation" to R.string.setting_camera_imagerotation,
    "ml_camera_lightsourcefrequency" to R.string.setting_camera_lightsourcefrequency,
    "ml_camera_ledindicator" to R.string.setting_camera_ledindicator,
    "ml_camera_autoscreensaver" to R.string.setting_camera_autoscreensaver,
    "ml_device_mic2" to R.string.setting_device_mic2,
    "ml_camera_timedshutdown" to R.string.setting_camera_timedshutdown,
    "ml_device_beep" to R.string.setting_device_beep,
    "ml_device_language" to R.string.setting_device_language,
    "ml_device_datetime_format" to R.string.setting_device_datetime_format,
)

/** A kulcs a kamera angol felirata kisbetűvel. A számok és méretek fordítás nélkül maradnak. */
private val VALUES = mapOf(
    "auto" to R.string.value_auto,
    "sunny" to R.string.value_sunny,
    "cloudy" to R.string.value_cloudy,
    "incandescent" to R.string.value_incandescent,
    "fluorescence" to R.string.value_fluorescence,
    "average" to R.string.value_average,
    "center" to R.string.value_center,
    "spot" to R.string.value_spot,
    "matrix" to R.string.value_matrix,
    "high" to R.string.value_high,
    "middle" to R.string.value_middle,
    "low" to R.string.value_low,
    "off" to R.string.value_off,
    "on" to R.string.value_on,
    "unlimited" to R.string.value_unlimited,
    "built-in" to R.string.value_built_in,
    "external" to R.string.value_external,
)

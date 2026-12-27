package io.github.rkottra.k28cam.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.rkottra.k28cam.MainViewModel
import io.github.rkottra.k28cam.R
import io.github.rkottra.k28cam.Step
import io.github.rkottra.k28cam.StepState
import io.github.rkottra.k28cam.UiState
import io.github.rkottra.k28cam.core.Problem

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConnectScreen(state: UiState, model: MainViewModel) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.app_name)) },
                actions = {
                    IconButton(onClick = model::openSettings, enabled = !state.connecting) {
                        Icon(Icons.Default.Settings, stringResource(R.string.settings))
                    }
                },
            )
        },
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            Column {
                Text(state.profile.name, style = MaterialTheme.typography.headlineSmall)
                Text(
                    "${state.profile.host}:${state.profile.port}",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (state.connecting) {
                OutlinedButton(model::cancelConnect, Modifier.fillMaxWidth().heightIn(min = 56.dp)) {
                    Text(stringResource(R.string.cancel))
                }
            } else {
                Button({ model.connect() }, Modifier.fillMaxWidth().heightIn(min = 56.dp)) {
                    Text(stringResource(R.string.connect), style = MaterialTheme.typography.titleMedium)
                }
            }
            if (state.connecting || state.steps.values.any { it != StepState.WAITING }) Steps(state)
            state.problem?.let { problem ->
                if (problem.problem in WIFI_PROBLEMS && !state.connecting) WifiActions(state, model)
                ProblemCard(problem, model::report)
            }
            if (state.problem == null && !state.connecting) {
                Text(stringResource(R.string.connect_help), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (!state.connecting) TextButton(model::openProbes) { Text(stringResource(R.string.probe_title)) }
        }
    }
}

private val WIFI_PROBLEMS = setOf(
    Problem.NO_CAMERA_WIFI, Problem.WIFI_NOT_JOINED, Problem.WIFI_PASSWORD, Problem.CONNECTION_LOST, Problem.UNREACHABLE,
)

@Composable
private fun WifiActions(state: UiState, model: MainViewModel) {
    val context = LocalContext.current
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (state.profile.wifiPrefix.isNotBlank()) {
            Button({ model.connect(joinWifi = true) }, Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.join_wifi))
            }
        }
        OutlinedButton(
            onClick = {
                try {
                    context.startActivity(Intent(Settings.ACTION_WIFI_SETTINGS))
                } catch (_: ActivityNotFoundException) {
                }
            },
            modifier = Modifier.fillMaxWidth(),
        ) { Text(stringResource(R.string.wifi_settings)) }
    }
}

@Composable
private fun Steps(state: UiState) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        for ((step, value) in state.steps) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
                    when (value) {
                        StepState.WAITING -> Text("·", color = MaterialTheme.colorScheme.outline)
                        StepState.RUNNING -> CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                        StepState.DONE -> Icon(
                            Icons.Default.Check, stringResource(R.string.step_done), tint = MaterialTheme.colorScheme.primary,
                        )
                        StepState.FAILED -> Icon(
                            Icons.Default.Close, stringResource(R.string.step_failed), tint = MaterialTheme.colorScheme.error,
                        )
                    }
                }
                Text(
                    stringResource(
                        when (step) {
                            Step.NETWORK -> R.string.step_network
                            Step.CAMERA -> R.string.step_camera
                            Step.MEDIA -> R.string.step_media
                        },
                    ),
                )
            }
        }
    }
}

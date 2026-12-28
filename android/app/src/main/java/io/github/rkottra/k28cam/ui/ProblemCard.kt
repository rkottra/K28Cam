package io.github.rkottra.k28cam.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import io.github.rkottra.k28cam.R
import io.github.rkottra.k28cam.core.CameraException
import io.github.rkottra.k28cam.core.Problem

@StringRes
private fun messageOf(problem: Problem): Int = when (problem) {
    Problem.NO_CAMERA_WIFI -> R.string.error_no_camera_wifi
    Problem.WIFI_NOT_JOINED -> R.string.error_wifi_not_joined
    Problem.WIFI_PASSWORD -> R.string.error_wifi_password
    Problem.CONNECTION_LOST -> R.string.error_connection_lost
    Problem.TIMEOUT -> R.string.error_timeout
    Problem.REFUSED -> R.string.error_refused
    Problem.UNREACHABLE -> R.string.error_unreachable
    Problem.VPN_BLOCKED -> R.string.error_vpn_blocked
    Problem.BAD_HOST -> R.string.error_bad_host
    Problem.INTERRUPTED -> R.string.error_interrupted
    Problem.INCOMPLETE -> R.string.error_incomplete
    Problem.HTTP_STATUS -> R.string.error_http_status
    Problem.NOT_FOUND -> R.string.error_not_found
    Problem.TOO_LARGE -> R.string.error_too_large
    Problem.NOT_A_CAMERA -> R.string.error_not_a_camera
    Problem.NO_DATABASE -> R.string.error_no_database
    Problem.BAD_DATABASE -> R.string.error_bad_database
    Problem.NO_MEDIA_TABLE -> R.string.error_no_media_table
    Problem.BAD_COLUMN -> R.string.error_bad_column
    Problem.MEDIA_NOT_FOUND -> R.string.error_media_not_found
    Problem.NO_STREAMING -> R.string.error_no_streaming
    Problem.CANNOT_PLAY -> R.string.error_cannot_play
    Problem.CONTROL_PORT -> R.string.error_control_port
    Problem.CONTROL_LOGIN -> R.string.error_control_login
    Problem.CONTROL_PROTOCOL -> R.string.error_control_protocol
    Problem.CONTROL_NO_ANSWER -> R.string.error_control_no_answer
    Problem.CONTROL_REFUSED -> R.string.error_control_refused
    Problem.SETTING_REFUSED -> R.string.error_setting_refused
    Problem.PROFILE_INVALID -> R.string.error_profile_invalid
    Problem.NO_SPACE -> R.string.error_no_space
    Problem.SAVE_FAILED -> R.string.error_save_failed
    Problem.UNEXPECTED -> R.string.error_unexpected
}

@StringRes
private fun hintOf(problem: Problem): Int? = when (problem) {
    Problem.NO_CAMERA_WIFI, Problem.UNREACHABLE -> R.string.hint_no_camera_wifi
    Problem.WIFI_NOT_JOINED -> R.string.hint_wifi_not_joined
    Problem.WIFI_PASSWORD -> R.string.hint_wifi_password
    Problem.CONNECTION_LOST, Problem.INTERRUPTED, Problem.INCOMPLETE -> R.string.hint_connection_lost
    Problem.TIMEOUT -> R.string.hint_timeout
    Problem.REFUSED -> R.string.hint_refused
    Problem.VPN_BLOCKED -> R.string.hint_vpn_blocked
    Problem.BAD_HOST, Problem.PROFILE_INVALID, Problem.BAD_COLUMN, Problem.NO_MEDIA_TABLE,
    Problem.MEDIA_NOT_FOUND -> R.string.hint_profile
    Problem.NOT_A_CAMERA -> R.string.hint_not_a_camera
    Problem.NO_DATABASE -> R.string.hint_no_database
    Problem.BAD_DATABASE -> R.string.hint_bad_database
    Problem.NO_STREAMING, Problem.CANNOT_PLAY -> R.string.hint_download_video
    Problem.CONTROL_PORT, Problem.CONTROL_LOGIN, Problem.CONTROL_NO_ANSWER -> R.string.hint_control
    Problem.CONTROL_REFUSED -> R.string.hint_control_refused
    Problem.SETTING_REFUSED -> R.string.hint_setting_refused
    Problem.NO_SPACE -> R.string.hint_no_space
    else -> null
}

/** A kapcsolat ilyenkor is él, ezért elég bezárni az üzenetet. */
val CameraException.isRefusal: Boolean get() = problem == Problem.CONTROL_REFUSED || problem == Problem.SETTING_REFUSED

@Composable
fun problemText(problem: CameraException): String = stringResource(messageOf(problem.problem), *problem.args.toTypedArray())

/** Mi a baj, mi a teendő, és kérésre a technikai részletek. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ProblemCard(
    problem: CameraException,
    report: () -> String,
    modifier: Modifier = Modifier,
    onDismiss: (() -> Unit)? = null,
) {
    var details by remember(problem) { mutableStateOf<String?>(null) }
    val context = LocalContext.current
    Card(
        modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.errorContainer,
            contentColor = MaterialTheme.colorScheme.onErrorContainer,
        ),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(problemText(problem), style = MaterialTheme.typography.titleMedium)
            hintOf(problem.problem)?.let { Text(stringResource(it)) }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = { details = if (details == null) report() else null }) {
                    Text(stringResource(if (details == null) R.string.details_show else R.string.details_hide))
                }
                TextButton(onClick = {
                    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    clipboard.setPrimaryClip(ClipData.newPlainText("K28Cam", report()))
                }) { Text(stringResource(R.string.details_copy)) }
                if (onDismiss != null) TextButton(onClick = onDismiss) { Text(stringResource(R.string.close)) }
            }
            details?.let {
                SelectionContainer {
                    Text(it, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
                }
            }
        }
    }
}

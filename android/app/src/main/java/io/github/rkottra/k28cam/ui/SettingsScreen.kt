package io.github.rkottra.k28cam.ui

import androidx.activity.compose.BackHandler
import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.core.os.LocaleListCompat
import io.github.rkottra.k28cam.BuildConfig
import io.github.rkottra.k28cam.MainViewModel
import io.github.rkottra.k28cam.R
import io.github.rkottra.k28cam.UiState
import io.github.rkottra.k28cam.core.CameraException
import io.github.rkottra.k28cam.core.Problem
import java.util.Locale
import java.util.UUID

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(state: UiState, model: MainViewModel) {
    BackHandler(onBack = model::closeSettings)
    val profile = state.profile
    // A mezők a kiválasztott profilhoz tartoznak, és a képernyő elforgatását is túlélik.
    var name by rememberSaveable(profile) { mutableStateOf(profile.name) }
    var host by rememberSaveable(profile) { mutableStateOf(profile.host) }
    var port by rememberSaveable(profile) { mutableStateOf(profile.port.toString()) }
    var timeout by rememberSaveable(profile) { mutableStateOf(plain(profile.timeoutSeconds)) }
    var retries by rememberSaveable(profile) { mutableStateOf(profile.retries.toString()) }
    var prefix by rememberSaveable(profile) { mutableStateOf(profile.wifiPrefix) }
    var password by rememberSaveable(profile) { mutableStateOf(state.password) }
    var options by rememberSaveable(profile) { mutableStateOf(profile.options) }
    var advanced by rememberSaveable { mutableStateOf(false) }
    var problem by remember(profile) { mutableStateOf<CameraException?>(null) }

    fun save(copy: Boolean) {
        try {
            fun <T> number(field: String, text: String, value: T?): T =
                value ?: throw CameraException(Problem.PROFILE_INVALID, field, text)
            model.saveProfile(
                profile.copy(
                    id = if (copy) UUID.randomUUID().toString() else profile.id,
                    name = name.trim(),
                    host = host.trim(),
                    port = number("http_port", port, port.trim().toIntOrNull()),
                    timeoutSeconds = number("timeout", timeout, timeout.trim().replace(',', '.').toDoubleOrNull()),
                    retries = number("retries", retries, retries.trim().toIntOrNull()),
                    wifiPrefix = prefix,
                    options = options,
                ),
                password,
            )
            problem = null
            if (!copy) model.closeSettings()
        } catch (e: CameraException) {
            problem = e
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.settings)) },
                navigationIcon = {
                    IconButton(model::closeSettings) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back))
                    }
                },
            )
        },
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).imePadding().verticalScroll(rememberScrollState()).padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(stringResource(R.string.language), style = MaterialTheme.typography.titleMedium)
            LanguageChips()
            HorizontalDivider(Modifier.padding(vertical = 8.dp))

            Text(stringResource(R.string.camera), style = MaterialTheme.typography.titleMedium)
            if (state.profiles.size > 1) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    state.profiles.forEach {
                        FilterChip(it.id == profile.id, { model.selectProfile(it.id) }, { Text(it.name) })
                    }
                }
            }
            Field(R.string.field_name, name) { name = it }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Field(R.string.field_host, host, Modifier.weight(2f), KeyboardType.Uri) { host = it }
                Field(R.string.field_port, port, Modifier.weight(1f), KeyboardType.Number) { port = it }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Field(R.string.field_timeout, timeout, Modifier.weight(1f), KeyboardType.Decimal) { timeout = it }
                Field(R.string.field_retries, retries, Modifier.weight(1f), KeyboardType.Number) { retries = it }
            }
            Field(R.string.field_wifi_prefix, prefix, help = R.string.help_wifi_prefix) { prefix = it }
            Field(R.string.field_wifi_password, password, help = R.string.help_wifi_password) { password = it }
            TextButton({ advanced = !advanced }) {
                Text(stringResource(if (advanced) R.string.advanced_hide else R.string.advanced_show))
            }
            if (advanced) {
                Text(stringResource(R.string.advanced_help), color = MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedTextField(
                    options, { options = it }, Modifier.fillMaxWidth(),
                    textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Ascii),
                )
            }
            problem?.let { ProblemCard(it, model::report) }
            Button({ save(copy = false) }, Modifier.fillMaxWidth()) { Text(stringResource(R.string.save)) }
            OutlinedButton({ save(copy = true) }, Modifier.fillMaxWidth()) { Text(stringResource(R.string.save_copy)) }
            TextButton({ model.removeProfile(profile.id) }, Modifier.fillMaxWidth()) {
                Text(stringResource(if (model.isBuiltin(profile.id)) R.string.profile_reset else R.string.profile_delete))
            }
            Text(
                stringResource(R.string.version, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LanguageChips() {
    val current = AppCompatDelegate.getApplicationLocales().takeUnless { it.isEmpty }?.get(0)?.language
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(
            current == null,
            { AppCompatDelegate.setApplicationLocales(LocaleListCompat.getEmptyLocaleList()) },
            { Text(stringResource(R.string.language_system)) },
        )
        BuildConfig.LANGUAGES.split(",").forEach { code ->
            val locale = Locale.forLanguageTag(code)
            FilterChip(
                current == code,
                { AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags(code)) },
                { Text(locale.getDisplayLanguage(locale).replaceFirstChar { it.titlecase(locale) }) },
            )
        }
    }
}

@Composable
private fun Field(
    label: Int,
    value: String,
    modifier: Modifier = Modifier.fillMaxWidth(),
    keyboard: KeyboardType = KeyboardType.Text,
    help: Int? = null,
    onChange: (String) -> Unit,
) {
    OutlinedTextField(
        value, onChange, modifier,
        label = { Text(stringResource(label)) },
        supportingText = help?.let { { Text(stringResource(it)) } },
        singleLine = true,
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = keyboard),
    )
}

private fun plain(value: Double): String =
    if (value == value.toLong().toDouble()) value.toLong().toString() else value.toString()

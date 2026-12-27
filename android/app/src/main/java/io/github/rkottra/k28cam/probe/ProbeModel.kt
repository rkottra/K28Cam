package io.github.rkottra.k28cam.probe

import android.app.Application
import android.net.Network
import android.os.Build
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.rkottra.k28cam.BuildConfig
import io.github.rkottra.k28cam.core.Profile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

data class ProbeRow(val probe: Probe, val state: ProbeState = ProbeState.WAITING, val detail: String = "", val millis: Long = 0)

data class ProbeScreenState(
    val rows: List<ProbeRow> = emptyList(),
    val running: Boolean = false,
    val noCamera: Boolean = false,
    /** Amit csak a felhasználó láthat: igen, nem vagy nincs válasz. */
    val answers: Map<ManualCheck, Boolean> = emptyMap(),
) {
    val done: Int get() = rows.count { it.state != ProbeState.WAITING && it.state != ProbeState.RUNNING }
}

class ProbeModel(application: Application) : AndroidViewModel(application) {
    private val mutableState = MutableStateFlow(ProbeScreenState())
    val state = mutableState.asStateFlow()
    private var job: Job? = null

    /** A [camera] megadja a kamera hálózatát és címét, vagy nullt, ha a telefon nincs a kamera wifijén. */
    fun start(profile: Profile, camera: suspend () -> Pair<Network, String>?) {
        if (job?.isActive == true) return
        job = viewModelScope.launch {
            mutableState.update { it.copy(rows = emptyList(), running = true, noCamera = false) }
            try {
                val (network, host) = camera() ?: run {
                    mutableState.update { it.copy(noCamera = true) }
                    return@launch
                }
                val probes = CameraProbes(getApplication(), network, host, profile)
                try {
                    mutableState.update { it.copy(rows = probes.all.map(::ProbeRow)) }
                    probes.all.forEachIndexed { index, probe ->
                        set(index) { it.copy(state = ProbeState.RUNNING) }
                        val started = System.nanoTime()
                        val result = run(probe)
                        val millis = (System.nanoTime() - started) / 1_000_000
                        set(index) { it.copy(state = result.state, detail = result.detail, millis = millis) }
                    }
                } finally {
                    // Megszakításkor is el kell köszönni a kamerától, hogy ne maradjon foglalt.
                    withContext(NonCancellable + Dispatchers.IO) { probes.close() }
                }
            } finally {
                mutableState.update { it.copy(running = false) }
            }
        }
    }

    /** Egy teszt hibája vagy elakadása nem állítja meg a többit. */
    private suspend fun run(probe: Probe): ProbeResult = withContext(Dispatchers.IO) {
        try {
            withTimeoutOrNull(LIMIT_MS) { runInterruptible { probe.run() } } ?: ProbeResult(ProbeState.ERROR, "timeout")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ProbeResult(ProbeState.ERROR, "${e.javaClass.simpleName}: ${e.message}")
        }
    }

    private fun set(index: Int, change: (ProbeRow) -> ProbeRow) = mutableState.update { state ->
        state.copy(rows = state.rows.mapIndexed { i, row -> if (i == index) change(row) else row })
    }

    fun stop() {
        job?.cancel()
    }

    fun answer(check: ManualCheck, value: Boolean) = mutableState.update {
        it.copy(answers = if (it.answers[check] == value) it.answers - check else it.answers + (check to value))
    }

    /** Másolható összefoglaló. A wifi neve, a jelszavak és az egyedi azonosítók nincsenek benne. */
    fun report(): String = buildString {
        val current = state.value
        appendLine("K28Cam ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}) camera tests")
        appendLine("Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}), ${Build.MANUFACTURER} ${Build.MODEL}")
        current.rows.forEach { appendLine("[${it.state}] ${it.probe.id} (${it.millis} ms): ${it.detail}") }
        ManualCheck.entries.forEach { check ->
            appendLine("[${when (current.answers[check]) { true -> "YES"; false -> "NO"; null -> "?" }}] manual.${check.name.lowercase()}")
        }
    }

    private companion object {
        const val LIMIT_MS = 60_000L
    }
}

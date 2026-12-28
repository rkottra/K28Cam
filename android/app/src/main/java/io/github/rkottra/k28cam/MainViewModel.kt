package io.github.rkottra.k28cam

import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Network
import android.net.Uri
import android.os.Build
import android.util.LruCache
import android.util.Size
import android.view.Surface
import androidx.exifinterface.media.ExifInterface
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.rkottra.k28cam.core.CameraClient
import io.github.rkottra.k28cam.core.CameraControl
import io.github.rkottra.k28cam.core.CameraException
import io.github.rkottra.k28cam.core.CameraHttp
import io.github.rkottra.k28cam.core.CameraMode
import io.github.rkottra.k28cam.core.ControlLog
import io.github.rkottra.k28cam.core.ControlState
import io.github.rkottra.k28cam.core.MediaItem
import io.github.rkottra.k28cam.core.Options
import io.github.rkottra.k28cam.core.Problem
import io.github.rkottra.k28cam.core.Profile
import io.github.rkottra.k28cam.core.SettingNames
import io.github.rkottra.k28cam.core.TcpControlLink
import io.github.rkottra.k28cam.core.TutkControlLink
import io.github.rkottra.k28cam.core.asCameraException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.File
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import kotlin.concurrent.thread

enum class Step { NETWORK, CAMERA, MEDIA }
enum class StepState { WAITING, RUNNING, DONE, FAILED }
enum class Screen { CONNECT, GALLERY, VIEWER, REMOTE, CAMERA_SETTINGS, PROBES, SETTINGS }

data class LiveState(
    val on: Boolean = false,
    /** Az első kép méretaránya. Addig null, amíg semmi sem látszik. */
    val ratio: Float? = null,
    val failed: Boolean = false,
)

data class DownloadState(
    val current: MediaItem? = null,
    val done: Int = 0,
    val total: Int = 0,
    val bytes: Long = 0,
    val length: Long = -1,
) {
    val running: Boolean get() = current != null
}

data class UiState(
    val profiles: List<Profile>,
    val profile: Profile,
    val password: String,
    val screen: Screen = Screen.CONNECT,
    val steps: Map<Step, StepState> = Step.entries.associateWith { StepState.WAITING },
    val connecting: Boolean = false,
    val problem: CameraException? = null,
    val cameraVersion: String = "",
    /** Ahol a kamera válaszolt, ha nem a profilban megadott címen. */
    val otherHost: String? = null,
    val media: List<MediaItem> = emptyList(),
    val refreshing: Boolean = false,
    val selected: Set<MediaItem> = emptySet(),
    val saved: Map<MediaItem, Uri> = emptyMap(),
    val viewed: MediaItem? = null,
    val download: DownloadState = DownloadState(),
    val hasRemote: Boolean = false,
    val control: ControlState = ControlState(),
    /** Csak TUTK-kapcsolaton érkezhet élőkép. */
    val hasLive: Boolean = false,
    val live: LiveState = LiveState(),
    val settingNames: SettingNames? = null,
    val settingsOf: Int = CameraControl.SYSTEM_MODE,
) {
    val trackingIndex: Int? get() = settingNames?.indexOf(CameraMode.VIDEO.code, CameraControl.FACE_TRACKING)

    /** Null, ha a kamera nem tud arcot követni, vagy még nem ismert. */
    val faceTracking: Boolean? get() = trackingIndex?.let { control.settings[CameraMode.VIDEO.code]?.get(it) }?.let { it == 1 }
}

class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val store = (application as K28CamApp).profiles
    private val gallery = Gallery(application.contentResolver)
    private val networks = CameraNetworks(application) { lost -> viewModelScope.launch { onNetworkLost(lost) } }

    private val mutableState = MutableStateFlow(
        store.all().let { all ->
            val profile = all.first { it.id == store.selectedId }
            UiState(all, profile, store.password(profile.id))
        },
    )
    val state = mutableState.asStateFlow()

    private var client: CameraClient? = null
    private var network: Network? = null
    private var host: String = ""
    private var control: CameraControl? = null
    private var controlJob: Job? = null
    private var controlLog: ControlLog? = null
    private var logs: List<CameraHttp> = emptyList()
    private var connectJob: Job? = null
    private var downloadJob: Job? = null

    // A kamera kiszolgálója gyenge, ezért egyszerre csak két képet kérünk.
    private val imageSlots = Semaphore(2)
    private val thumbnails = LruCache<String, Bitmap>(200)
    private val previews = File(application.cacheDir, "previews")

    // --- Csatlakozás ---

    fun connect(joinWifi: Boolean = false) {
        connectJob?.cancel()
        connectJob = viewModelScope.launch {
            mutableState.update {
                it.copy(
                    connecting = true, problem = null, otherHost = null, cameraVersion = "",
                    steps = Step.entries.associateWith { StepState.WAITING },
                )
            }
            var step = Step.NETWORK
            fun enter(next: Step) {
                mutableState.update { it.copy(steps = it.steps + (step to StepState.DONE) + (next to StepState.RUNNING)) }
                step = next
            }
            try {
                enter(Step.NETWORK)
                val profile = state.value.profile
                if (joinWifi) networks.join(profile.wifiPrefix, state.value.password)
                val candidates = networks.candidates(profile.host)
                if (candidates.isEmpty()) throw CameraException(Problem.NO_CAMERA_WIFI, profile.host)

                enter(Step.CAMERA)
                val found = findCamera(profile, candidates)

                enter(Step.MEDIA)
                val media = withContext(Dispatchers.IO) { found.client.listMedia() }
                clearImages()
                client = found.client
                network = found.network
                host = found.host
                controlLog = null
                mutableState.update {
                    it.copy(
                        connecting = false, screen = Screen.GALLERY, media = media, selected = emptySet(), saved = emptyMap(),
                        steps = Step.entries.associateWith { StepState.DONE }, cameraVersion = found.version,
                        hasRemote = profile.parsedOptions().controlProtocols.isNotEmpty(),
                        otherHost = found.host.takeIf { host -> host != profile.host },
                    )
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                mutableState.update {
                    it.copy(connecting = false, problem = e.asCameraException(), steps = it.steps + (step to StepState.FAILED))
                }
            }
        }
    }

    fun cancelConnect() {
        connectJob?.cancel()
        networks.leave()
        mutableState.update {
            it.copy(connecting = false, steps = Step.entries.associateWith { StepState.WAITING })
        }
    }

    private class Found(val client: CameraClient, val network: Network, val host: String, val version: String)

    /** Előbb a profilban megadott címet próbálja, utána a wifik saját eszközeit. */
    private suspend fun findCamera(profile: Profile, candidates: List<CameraNetworks.Candidate>): Found =
        withContext(Dispatchers.IO) {
            var failure: CameraException? = null
            logs = emptyList()
            for (candidate in candidates) {
                for (host in candidate.hosts) {
                    ensureActive()
                    val expected = candidate.direct && host == profile.host
                    val http = http(profile, candidate.network, host, thorough = expected)
                    logs = logs + http
                    val camera = CameraClient(http, host, profile.parsedOptions()) { data, options ->
                        readMedia(getApplication<Application>().cacheDir, data, options)
                    }
                    try {
                        val version = camera.identify()["version"].orEmpty()
                        // Az első próba rövid időkorláttal ment, a további kérések már a profil értékeit használják.
                        val usable = if (expected) camera else {
                            val full = http(profile, candidate.network, host, thorough = true)
                            logs = logs + full
                            CameraClient(full, host, profile.parsedOptions()) { data, options ->
                                readMedia(getApplication<Application>().cacheDir, data, options)
                            }
                        }
                        return@withContext Found(usable, candidate.network, host, version)
                    } catch (e: CameraException) {
                        if (expected && failure == null) failure = e
                    }
                }
            }
            throw failure ?: CameraException(Problem.NO_CAMERA_WIFI, profile.host)
        }

    private fun http(profile: Profile, network: Network, host: String, thorough: Boolean) = CameraHttp(
        host = host,
        port = profile.port,
        timeoutSeconds = if (thorough) profile.timeoutSeconds else minOf(profile.timeoutSeconds, 2.0),
        retries = if (thorough) profile.retries else 0,
        probe = { network.socketFactory.createSocket().use { it.connect(InetSocketAddress(host, profile.port), 2000) } },
    ) { url -> network.openConnection(url, Proxy.NO_PROXY) as HttpURLConnection }

    private fun onNetworkLost(lost: Network) {
        if (lost != network) return
        network = null
        client = null
        downloadJob?.cancel()
        stopControl()
        mutableState.update {
            if (it.screen == Screen.SETTINGS) it else it.copy(
                screen = Screen.CONNECT, viewed = null, connecting = false,
                problem = CameraException(Problem.CONNECTION_LOST),
                steps = Step.entries.associateWith { StepState.WAITING },
            )
        }
    }

    fun disconnect() {
        connectJob?.cancel()
        downloadJob?.cancel()
        stopControl()
        client = null
        network = null
        networks.leave()
        mutableState.update {
            it.copy(
                screen = Screen.CONNECT, problem = null, connecting = false, media = emptyList(), viewed = null,
                steps = Step.entries.associateWith { StepState.WAITING },
            )
        }
    }

    // --- Galéria ---

    fun refresh() {
        val camera = client ?: return
        if (state.value.refreshing) return
        viewModelScope.launch {
            mutableState.update { it.copy(refreshing = true, problem = null) }
            try {
                val media = withContext(Dispatchers.IO) { camera.listMedia() }
                mutableState.update { it.copy(media = media, selected = it.selected.intersect(media.toSet())) }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                mutableState.update { it.copy(problem = e.asCameraException()) }
            } finally {
                mutableState.update { it.copy(refreshing = false) }
            }
        }
    }

    fun toggle(item: MediaItem) = mutableState.update {
        it.copy(selected = if (item in it.selected) it.selected - item else it.selected + item)
    }

    fun selectAll() = mutableState.update { it.copy(selected = it.media.toSet()) }

    fun clearSelection() = mutableState.update { it.copy(selected = emptySet()) }

    fun view(item: MediaItem) = mutableState.update { it.copy(screen = Screen.VIEWER, viewed = item, problem = null) }

    fun closeViewer() = mutableState.update { it.copy(screen = Screen.GALLERY, viewed = null, problem = null) }

    fun dismissProblem() = mutableState.update { it.copy(problem = null) }

    /** Előbb a kamera saját bélyegképét kéri, ha az nincs, akkor a fotóba ágyazottat. */
    suspend fun thumbnail(item: MediaItem): Bitmap? {
        thumbnails[item.path]?.let { return it }
        val camera = client ?: return null
        return withContext(Dispatchers.IO) {
            imageSlots.withPermit {
                val image = attempt { camera.thumbnail(item)?.let(::decode) }
                    ?: attempt { if (item.isPhoto) camera.photoStart(item)?.let(::embeddedThumbnail) else null }
                image?.also { thumbnails.put(item.path, it) }
            }
        }
    }

    /** A teljes fotó a képernyőhöz kicsinyítve. */
    suspend fun preview(item: MediaItem, onProgress: (Float) -> Unit): Result<Bitmap> = withContext(Dispatchers.IO) {
        try {
            val camera = client ?: throw CameraException(Problem.CONNECTION_LOST)
            previews.mkdirs()
            val file = File(previews, item.path.hashCode().toUInt().toString(16) + "." + item.extension.ifEmpty { "bin" })
            if (!file.exists()) {
                camera.download(item, { bytes, length ->
                    ensureActive()
                    if (length > 0) onProgress(bytes.toFloat() / length)
                }) { fileSink(file) }
            }
            Result.success(
                ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, info, _ ->
                    val scale = PREVIEW_SIZE.toFloat() / maxOf(info.size.width, info.size.height)
                    if (scale < 1) {
                        val size = Size((info.size.width * scale).toInt(), (info.size.height * scale).toInt())
                        decoder.setTargetSize(maxOf(size.width, 1), maxOf(size.height, 1))
                    }
                },
            )
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Result.failure(e.asCameraException())
        }
    }

    class VideoSource(val data: CameraDataSource.Factory, val isPreview: Boolean)

    /** A videó lejátszható változatai, sorrendben. Üres, ha már nincs kapcsolat. */
    fun videoSources(item: MediaItem): List<VideoSource> {
        val camera = client ?: return emptyList()
        return camera.playableVersionsOf(item).map { VideoSource(CameraDataSource.Factory(camera, it.path), it.isPreview) }
    }

    private fun fileSink(file: File) = object : CameraHttp.Sink {
        private val part = File(file.path + ".part")
        private val stream = part.outputStream()
        override fun write(buffer: ByteArray, count: Int) = stream.write(buffer, 0, count)
        override fun commit() {
            stream.close()
            part.renameTo(file)
        }

        override fun close() {
            stream.close()
            part.delete()
        }
    }

    private fun <T> attempt(action: () -> T?): T? = try {
        action()
    } catch (e: CameraException) {
        null
    }

    private fun decode(data: ByteArray): Bitmap? = BitmapFactory.decodeByteArray(data, 0, data.size)

    private fun embeddedThumbnail(data: ByteArray): Bitmap? =
        runCatching { ExifInterface(ByteArrayInputStream(data)).thumbnailBitmap }.getOrNull()

    private fun clearImages() {
        thumbnails.evictAll()
        previews.deleteRecursively()
    }

    // --- Távkioldó ---

    fun openRemote() = openControl(Screen.REMOTE)

    /** A távkioldóból nyitva a kapcsolat megmarad, a galériából nyitva most épül fel. */
    fun openCameraSettings() {
        returnTo = state.value.screen
        if (control != null && state.value.control.ready) {
            mutableState.update { it.copy(screen = Screen.CAMERA_SETTINGS) }
        } else {
            openControl(Screen.CAMERA_SETTINGS)
        }
    }

    fun retryControl() = openControl(state.value.screen)

    fun closeCameraSettings() {
        if (returnTo == Screen.REMOTE && control != null) mutableState.update { it.copy(screen = Screen.REMOTE) } else closeRemote()
    }

    private var returnTo = Screen.GALLERY

    /** A nevek a kamera fájljaiból jönnek, ezért csak egyszer kell őket letölteni. */
    fun readSettings(mode: Int) {
        mutableState.update { it.copy(settingsOf = mode) }
        loadSettingNames()
        command { it.readSettings(mode) }
    }

    /** Videó módban látszik az arckövetés kapcsolója, ehhez kell az aktuális érték. */
    fun readFaceTracking() {
        loadSettingNames()
        val camera = control ?: return
        viewModelScope.launch(Dispatchers.IO) { runCatching { camera.readSettings(CameraMode.VIDEO.code) } }
    }

    fun setFaceTracking(on: Boolean) {
        val index = state.value.trackingIndex ?: return
        command { it.changeSetting(CameraMode.VIDEO.code, index, CameraControl.FACE_TRACKING, if (on) 1 else 0) }
    }

    /** A most látható beállítások egyikét módosítja a kamerán. */
    fun changeSetting(setting: SettingNames.Setting, value: Int) {
        val key = setting.key ?: return
        val mode = state.value.settingsOf
        command { it.changeSetting(mode, setting.index, key, value) }
    }

    private fun loadSettingNames() {
        val camera = client
        viewModelScope.launch {
            if (state.value.settingNames == null && camera != null) {
                try {
                    val names = withContext(Dispatchers.IO) { camera.settingNames() }
                    mutableState.update { it.copy(settingNames = names) }
                } catch (e: CameraException) {
                    // A nevek nélkül is olvashatók az értékek.
                }
            }
        }
    }

    private fun openControl(screen: Screen) {
        val target = network ?: return
        val options = state.value.profile.parsedOptions()
        stopControl()
        mutableState.update { it.copy(screen = screen, problem = null, control = ControlState(), hasLive = Options.TUTK in options.controlProtocols) }
        val address = host
        val timeout = state.value.profile.timeoutSeconds
        val log = ControlLog()
        val links = options.controlProtocols.map { protocol ->
            if (protocol == Options.TUTK) {
                TutkControlLink(
                    address, options.tutkPort, timeout, options.tutkUser, options.tutkPassword, log,
                    newSocket = { DatagramSocket().also(target::bindSocket) },
                    searchHosts = networks.broadcastAddresses(target),
                    onFrame = { frame ->
                        frameAt = System.nanoTime()
                        decoder?.offer(frame)
                    },
                )
            } else {
                TcpControlLink(
                    address, options.controlPort ?: return, timeout, options.controlUser, options.controlPassword, log,
                    newSocket = { target.socketFactory.createSocket() },
                    announce = { message -> options.controlSearchPort?.let { announce(target, address, it, message) } },
                )
            }
        }
        controlLog = log
        val camera = CameraControl(
            links = links,
            onState = { next -> mutableState.update { it.copy(control = next) } },
            onRefused = { reason -> mutableState.update { it.copy(problem = CameraException(reason)) } },
        )
        control = camera
        controlJob = viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { camera.run() }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                // Egy már lecserélt kapcsolat hibája nem érdekes.
                if (control === camera) mutableState.update { it.copy(problem = e.asCameraException(), control = ControlState()) }
            }
        }
    }

    /** Keresőüzenet a TCP-s vezérléshez. Nem minden hálózat enged körüzenetet, ezért közvetlenül is elküldjük. */
    private fun announce(network: Network, host: String, port: Int, message: ByteArray) {
        DatagramSocket().use { socket ->
            network.bindSocket(socket)
            socket.broadcast = true
            for (target in listOf(host, "255.255.255.255")) {
                runCatching { socket.send(DatagramPacket(message, message.size, InetAddress.getByName(target), port)) }
            }
        }
    }

    fun pressShutter() = command { it.press() }

    fun changeMode(mode: CameraMode) = command { it.changeMode(mode) }

    private fun command(action: (CameraControl) -> Unit) {
        val camera = control ?: return
        mutableState.update { it.copy(problem = null) }
        // Ha a kapcsolat megszakadt, a figyelő szál jelzi a hibát.
        viewModelScope.launch(Dispatchers.IO) { runCatching { action(camera) } }
    }

    fun closeRemote() {
        val changed = state.value.control.finished > 0
        stopControl()
        mutableState.update { it.copy(screen = Screen.GALLERY, problem = null) }
        if (changed) refresh()
    }

    // --- Élőkép ---

    @Volatile private var decoder: LiveDecoder? = null
    @Volatile private var frameAt = 0L
    private var liveJob: Job? = null

    fun showLive(on: Boolean) = mutableState.update { it.copy(live = LiveState(on = on)) }

    /** A képernyőn megjelent felülettel indul, és annak eltűnésével áll le az élőkép, így a háttérben sem fut. */
    fun startLive(surface: Surface) {
        val camera = control ?: return
        val log = controlLog
        stopLive()
        decoder = LiveDecoder(
            surface,
            note = { log?.note(it) },
            onSize = { width, height ->
                mutableState.update { it.copy(live = it.live.copy(ratio = width.toFloat() / maxOf(height, 1))) }
            },
            onFailure = { mutableState.update { it.copy(live = LiveState(failed = true)) } },
        )
        liveJob = viewModelScope.launch(Dispatchers.IO) {
            // Módváltás után a kamera abbahagyhatja a küldést, ilyenkor újra kérjük.
            while (isActive) {
                if (System.nanoTime() - frameAt > SILENT_NS) runCatching { camera.showLive(true) }
                delay(4_000)
            }
        }
    }

    fun stopLive() {
        liveJob?.cancel()
        liveJob = null
        frameAt = 0
        val active = decoder ?: return
        decoder = null
        active.close()
        mutableState.update { it.copy(live = it.live.copy(ratio = null)) }
        control?.let { camera -> viewModelScope.launch(Dispatchers.IO) { runCatching { camera.showLive(false) } } }
    }

    private fun stopControl() {
        val camera = control ?: return
        stopLive()
        mutableState.update { it.copy(live = LiveState()) }
        control = null
        controlJob?.cancel()
        viewModelScope.launch(Dispatchers.IO) { camera.close() }
    }

    // --- Kameratesztek (átmeneti oldal, lásd a probe csomagot) ---

    fun openProbes() = mutableState.update { it.copy(screen = Screen.PROBES, problem = null) }

    fun closeProbes() = mutableState.update { it.copy(screen = if (client == null) Screen.CONNECT else Screen.GALLERY) }

    /** Az élő kapcsolat, vagy ha nincs ilyen, a kamera wifije. */
    suspend fun cameraNetwork(): Pair<Network, String>? {
        network?.let { return it to host }
        val address = state.value.profile.host
        return networks.candidates(address).firstOrNull { it.direct }?.let { it.network to address }
    }

    // --- Letöltés ---

    fun download(items: Collection<MediaItem>) {
        val camera = client ?: return
        if (items.isEmpty() || downloadJob?.isActive == true) return
        val queue = items.toList()
        downloadJob = viewModelScope.launch {
            mutableState.update { it.copy(problem = null, download = DownloadState(queue.first(), 0, queue.size)) }
            try {
                queue.forEachIndexed { index, item ->
                    mutableState.update { it.copy(download = DownloadState(item, index, queue.size)) }
                    val uri = withContext(Dispatchers.IO) { save(camera, item) { isActive } }
                    mutableState.update { it.copy(saved = it.saved + (item to uri), selected = it.selected - item) }
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                mutableState.update { it.copy(problem = e.asCameraException()) }
            } finally {
                mutableState.update { it.copy(download = DownloadState()) }
            }
        }
    }

    fun cancelDownload() {
        downloadJob?.cancel()
    }

    private class AlreadySaved(val uri: Uri) : CancellationException("already saved")

    private fun save(camera: CameraClient, item: MediaItem, active: () -> Boolean): Uri {
        var saved: Uri? = null
        var shown = 0L
        try {
            camera.download(item, { bytes, length ->
                if (!active()) throw CancellationException("cancelled")
                val now = System.nanoTime()
                if (now - shown > 100_000_000) {
                    shown = now
                    mutableState.update { it.copy(download = it.download.copy(bytes = bytes, length = length)) }
                }
            }) { length ->
                gallery.find(item, length)?.let { throw AlreadySaved(it) }
                gallery.create(item) { saved = it }
            }
        } catch (e: AlreadySaved) {
            return e.uri
        }
        return checkNotNull(saved)
    }

    // --- Profilok ---

    fun openSettings() = mutableState.update { it.copy(screen = Screen.SETTINGS) }

    fun closeSettings() = mutableState.update { it.copy(screen = Screen.CONNECT) }

    fun selectProfile(id: String) {
        store.selectedId = id
        reloadProfiles()
    }

    fun saveProfile(profile: Profile, password: String) {
        store.save(profile.validated())
        store.savePassword(profile.id, password)
        store.selectedId = profile.id
        reloadProfiles()
    }

    fun removeProfile(id: String) {
        store.remove(id)
        reloadProfiles()
    }

    fun isBuiltin(id: String) = store.isBuiltin(id)

    private fun reloadProfiles() {
        val all = store.all()
        val profile = all.first { it.id == store.selectedId }
        mutableState.update {
            it.copy(
                profiles = all, profile = profile, password = store.password(profile.id), problem = null,
                steps = Step.entries.associateWith { StepState.WAITING },
            )
        }
    }

    // --- Hibajelentés ---

    /** Másolható technikai összefoglaló. A wifi neve és jelszava nincs benne. */
    fun report(): String {
        val s = state.value
        return buildString {
            appendLine("K28Cam ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
            appendLine("Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}), ${Build.MANUFACTURER} ${Build.MODEL}")
            appendLine("Profile: ${s.profile.id}, ${s.profile.host}:${s.profile.port}, ${s.profile.timeoutSeconds} s, retries ${s.profile.retries}")
            if (s.cameraVersion.isNotEmpty()) appendLine("Camera: ${s.cameraVersion}")
            appendLine("Steps: " + s.steps.entries.joinToString { "${it.key}=${it.value}" })
            s.problem?.let { appendLine("Problem: ${it.message}") }
            s.viewed?.let { appendLine("Viewed: ${it.name}, mode=${it.mode}") }
            logs.flatMap { it.log }.takeLast(40).forEach { appendLine(it) }
            val remote = controlLog?.lines.orEmpty()
            if (remote.isNotEmpty()) appendLine("Control:")
            remote.forEach { appendLine(it) }
        }
    }

    override fun onCleared() {
        decoder?.close()
        control?.let { camera -> thread { camera.close() } }
        networks.close()
    }

    private companion object {
        const val PREVIEW_SIZE = 2400
        const val SILENT_NS = 3_000_000_000L
    }
}

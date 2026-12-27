package io.github.rkottra.k28cam.core

/** Egy felismert kamera. A [readMedia] a letöltött adatbázisból olvassa ki a felvételeket. */
class CameraClient(
    val http: CameraHttp,
    private val host: String,
    private val options: Options,
    private val readMedia: (ByteArray, Options) -> List<MediaItem>,
) {
    /** A kamera belső programjának adatai. Hibát jelez, ha a címen nem ilyen eszköz válaszol. */
    fun identify(): Map<String, String> {
        val text = try {
            String(http.get(options.identityPath, 256 * 1024))
        } catch (e: CameraException) {
            if (e.problem == Problem.NOT_FOUND) throw CameraException(Problem.NOT_A_CAMERA, host, cause = e)
            throw e
        }
        val found = IDENTITY.findAll(text).associate { it.groupValues[1] to it.groupValues[2] }
        if (found.isEmpty()) throw CameraException(Problem.NOT_A_CAMERA, host)
        return found
    }

    fun listMedia(): List<MediaItem> {
        for (path in options.databasePaths) {
            val data = try {
                http.get(path)
            } catch (e: CameraException) {
                if (e.problem == Problem.NOT_FOUND) continue
                throw e
            }
            if (String(data.copyOf(minOf(data.size, 15)), Charsets.ISO_8859_1) != "SQLite format 3") continue
            return readMedia(data, options).filter { it.path.isNotBlank() }.distinctBy { it.path }
        }
        throw CameraException(Problem.NO_DATABASE, options.databasePaths.joinToString(", "))
    }

    /** A beállítások nevei, vagy null, ha a kamera vagy a profil nem adja meg. */
    fun settingNames(): SettingNames? {
        if (options.settingKeysPath.isEmpty() || options.settingLabelsPath.isEmpty()) return null
        return try {
            SettingNames(String(http.get(options.settingKeysPath, 1024 * 1024)), String(http.get(options.settingLabelsPath, 1024 * 1024)))
        } catch (e: CameraException) {
            if (e.problem == Problem.NOT_FOUND) null else throw e
        }
    }

    /** A kamera saját bélyegképe, vagy null, ha nincs. */
    fun thumbnail(item: MediaItem): ByteArray? =
        options.thumbnailFor(item)?.let { path -> firstFound(path) { http.get(it, 4 * 1024 * 1024) } }

    /** A fotó eleje, amelyben a beágyazott bélyegkép van. */
    fun photoStart(item: MediaItem): ByteArray? = firstFound(item.path) { http.head(it, 192 * 1024) }

    fun download(item: MediaItem, onProgress: (Long, Long) -> Unit, sink: (Long) -> CameraHttp.Sink) {
        firstFound(item.path) { http.download(it, onProgress, sink) }
            ?: throw CameraException(Problem.MEDIA_NOT_FOUND, item.name)
    }

    fun playableVersionsOf(item: MediaItem): List<PlayableVersion> = options.playableVersionsOf(item)

    fun openAt(devicePath: String, position: Long): CameraHttp.RemoteFile =
        firstFound(devicePath) { http.openAt(it, position) }
            ?: throw CameraException(Problem.MEDIA_NOT_FOUND, devicePath.substringAfterLast('/'))

    private fun <T : Any> firstFound(devicePath: String, action: (String) -> T): T? {
        for (path in options.urlPathsFor(devicePath)) {
            try {
                return action(path)
            } catch (e: CameraException) {
                if (e.problem != Problem.NOT_FOUND) throw e
            }
        }
        return null
    }

    private companion object {
        val IDENTITY = Regex("""(?m)^\s*(version|build_time)\s*=\s*"([^"]*)"""")
    }
}

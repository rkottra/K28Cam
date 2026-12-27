package io.github.rkottra.k28cam.core

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** Eszközprofil. Minden eszközfüggő érték itt van, ugyanabban a formában, mint a parancssoros változatban. */
data class Profile(
    val id: String,
    val name: String,
    val host: String,
    val port: Int,
    val timeoutSeconds: Double,
    val retries: Int,
    val wifiPrefix: String,
    /** Az eszközcsalád saját beállításai JSON-szövegként, hogy a felületen szerkeszthető legyen. */
    val options: String,
    val adapter: String = ADAPTER,
) {
    fun validated(): Profile {
        fun check(ok: Boolean, field: String, value: Any) {
            if (!ok) throw CameraException(Problem.PROFILE_INVALID, field, value)
        }
        check(name.isNotBlank(), "name", name)
        check(host.isNotBlank() && host.none { it.isWhitespace() || it in "/:?#@" }, "host", host)
        check(port in 1..65535, "http_port", port)
        check(timeoutSeconds > 0 && timeoutSeconds <= 120, "timeout", timeoutSeconds)
        check(retries in 0..10, "retries", retries)
        check(adapter == ADAPTER, "adapter", adapter)
        parsedOptions()
        return this
    }

    fun parsedOptions() = Options(options)

    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("name", name)
        .put("adapter", adapter)
        .put("host", host)
        .put("http_port", port)
        .put("timeout", timeoutSeconds)
        .put("retries", retries)
        .put("wifi_name_prefix", wifiPrefix)
        .put("options", JSONObject(options))

    companion object {
        const val ADAPTER = "http_sqlite"

        fun fromJson(json: JSONObject): Profile = try {
            Profile(
                id = json.getString("id"),
                name = json.getString("name"),
                adapter = json.getString("adapter"),
                host = json.getString("host"),
                port = json.optInt("http_port", 80),
                timeoutSeconds = json.optDouble("timeout", 5.0),
                retries = json.optInt("retries", 2),
                wifiPrefix = json.optString("wifi_name_prefix"),
                options = (json.optJSONObject("options") ?: JSONObject()).toString(2).replace("\\/", "/"),
            ).validated()
        } catch (e: JSONException) {
            throw CameraException(Problem.PROFILE_INVALID, "JSON", e.message, cause = e)
        }
    }
}

/** A `http_sqlite` eszközcsalád beállításai, ellenőrizve. */
class Options(text: String) {
    private val json = try {
        JSONObject(text)
    } catch (e: JSONException) {
        throw CameraException(Problem.PROFILE_INVALID, "options", e.message, cause = e)
    }

    val identityPath: String = json.optString("identity_path").ifEmpty { missing("identity_path") }
    val databasePaths: List<String> = strings("database_paths").ifEmpty { missing("database_paths") }
    val mediaTables: List<String> = strings("media_tables").ifEmpty { missing("media_tables") }
    val mediaPrefixes: List<String> = strings("media_prefixes").ifEmpty { listOf("/") }

    /** Oszlopnév vagy nullától számolt sorszám. */
    val pathColumn: Any = json.opt("path_column") ?: 2

    private val thumbnailPath: String = json.optString("thumbnail_path")
    private val photoThumbnailPath: String = json.optString("photo_thumbnail_path")
    private val thumbnailSuffixes: Map<String, String> =
        json.optJSONObject("thumbnail_suffixes")?.let { map ->
            map.keys().asSequence().associateWith { map.optString(it) }
        } ?: emptyMap()

    /** A kamera saját beállításnevei, vagy üres. A nyelvi fájlban a {code} helyére az angol jele kerül. */
    val settingKeysPath: String = json.optString("setting_keys_path")
    val settingLabelsPath: String = json.optString("language_path")
        .replace("{code}", json.optJSONObject("language_codes")?.optString("en")?.ifEmpty { null } ?: "EN")

    /** A TCP-s vezérlés portja, vagy null, ha a profil nem ad meg ilyet. */
    val controlPort: Int? = port("control_port")

    /** A vezérlés lehetséges útjai, sorrendben. Üres, ha a profil nem ad meg ilyet. Ekkor nincs távkioldó. */
    val controlProtocols: List<String> = strings("control_protocols")
        .ifEmpty { if (controlPort != null) listOf(TCP) else emptyList() }
        .onEach { if (it != TCP && it != TUTK) throw CameraException(Problem.PROFILE_INVALID, "options.control_protocols", it) }
    val tutkPort: Int = port("tutk_port") ?: 32761
    val tutkUser: String = json.optString("tutk_user").take(256)
    val tutkPassword: String = json.optString("tutk_password").take(256)
    val controlSearchPort: Int? = port("control_search_port")
    val controlUser: String = json.optString("control_user").take(63)
    val controlPassword: String = json.optString("control_password").take(63)

    private fun port(name: String): Int? {
        if (!json.has(name)) return null
        val value = json.optInt(name, -1)
        if (value !in 1..65535) throw CameraException(Problem.PROFILE_INVALID, "options.$name", json.opt(name))
        return value
    }

    private val previewVideoPath: String = json.optString("preview_video_path")

    /** A felvételi mód oszlopa a fájllistában, vagy üres. */
    val modeColumn: String = json.optString("mode_column")

    // Ezeknél a módoknál az előnézet sebessége eltér a felvételétől.
    private val originalFirstModes: Set<Int> = json.optJSONArray("original_first_modes")
        ?.let { array -> (0 until array.length()).map { array.optInt(it, -1) }.toSet() } ?: emptySet()

    fun columnIndex(columns: List<String>): Int = when (pathColumn) {
        is String -> columns.indexOf(pathColumn)
        is Int -> if (pathColumn in columns.indices) pathColumn else -1
        else -> -1
    }

    /** A bélyegkép helye a kamerán, vagy null, ha a profil nem ad meg ilyet. */
    fun thumbnailFor(item: MediaItem): String? {
        if (item.isPhoto && photoThumbnailPath.isNotEmpty()) {
            return photoThumbnailPath.replace("{name}", item.name.substringBeforeLast('.'))
        }
        if (thumbnailPath.isEmpty()) return null
        val folder = item.path.substringBeforeLast('/', "").substringAfterLast('/')
        val suffix = if (item.isPhoto) thumbnailSuffixes[folder].orEmpty() else ""
        return thumbnailPath
            .replace("{name}", item.name.substringBeforeLast('.'))
            .replace("{suffix}", suffix)
    }

    /**
     * A videó lejátszható változatai, sorrendben. Általában a kis felbontású előnézet az első,
     * lassított és gyorsított felvételnél viszont az eredeti, mert az előnézet más sebességű.
     */
    fun playableVersionsOf(item: MediaItem): List<PlayableVersion> {
        val original = PlayableVersion(item.path, isPreview = false)
        if (previewVideoPath.isEmpty()) return listOf(original)
        val preview = PlayableVersion(previewVideoPath.replace("{name}", item.name.substringBeforeLast('.')), isPreview = true)
        return if (item.mode in originalFirstModes) listOf(original, preview) else listOf(preview, original)
    }

    /** A letöltés lehetséges útjai, sorrendben. */
    fun urlPathsFor(devicePath: String): List<String> =
        mediaPrefixes.flatMap { listOf(it + devicePath, it + devicePath.trimStart('/')) }.distinct()

    private fun strings(name: String): List<String> {
        val array: JSONArray = json.optJSONArray(name) ?: return emptyList()
        return (0 until array.length()).map { array.optString(it) }.filter { it.isNotEmpty() }
    }

    private fun missing(name: String): Nothing =
        throw CameraException(Problem.PROFILE_INVALID, "options.$name", "-")

    companion object {
        const val TCP = "tcp"
        const val TUTK = "tutk"
    }
}

data class PlayableVersion(val path: String, val isPreview: Boolean)

/** A [mode] a felvételi mód száma, ha a fájllista tartalmazza. */
data class MediaItem(val path: String, val mode: Int? = null) {
    val name: String get() = path.substringAfterLast('/')
    val extension: String get() = name.substringAfterLast('.', "").lowercase()
    val isPhoto: Boolean get() = extension in PHOTO_EXTENSIONS

    private companion object {
        val PHOTO_EXTENSIONS = setOf("jpg", "jpeg", "png", "dng", "raw")
    }
}

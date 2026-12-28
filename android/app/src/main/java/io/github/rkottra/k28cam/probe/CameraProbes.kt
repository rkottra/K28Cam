package io.github.rkottra.k28cam.probe

import android.app.ActivityManager
import android.content.Context
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaDataSource
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.util.Xml
import androidx.annotation.StringRes
import io.github.rkottra.k28cam.R
import io.github.rkottra.k28cam.core.CameraClient
import io.github.rkottra.k28cam.core.CameraHttp
import io.github.rkottra.k28cam.core.ControlLog
import io.github.rkottra.k28cam.core.ControlMessage
import io.github.rkottra.k28cam.core.MediaItem
import io.github.rkottra.k28cam.core.Profile
import io.github.rkottra.k28cam.core.TutkControlLink
import io.github.rkottra.k28cam.core.TutkFrame
import io.github.rkottra.k28cam.core.broadcastOf
import io.github.rkottra.k28cam.readMedia
import org.xmlpull.v1.XmlPullParser
import java.io.StringReader
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.SocketTimeoutException
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Callable
import java.util.concurrent.Executors

enum class ProbeGroup(@StringRes val title: Int) {
    NETWORK(R.string.probe_group_network), FILES(R.string.probe_group_files), VIDEO(R.string.probe_group_video),
    PORTS(R.string.probe_group_ports), CONTROL(R.string.probe_group_control), LIVE(R.string.probe_group_live),
    PHONE(R.string.probe_group_phone),
}

enum class ProbeState { WAITING, RUNNING, YES, NO, INFO, SKIPPED, ERROR }

class ProbeResult(val state: ProbeState, val detail: String)

class Probe(val id: String, val group: ProbeGroup, @StringRes val title: Int, val run: () -> ProbeResult)

/**
 * Felderítő tesztek egy élő kamerához. Csak kérdez: a kamera beállításait, a kártyát és a felvételeket nem módosítja.
 * Az élőképteszt néhány másodpercre elindítja, majd leállítja a képküldést, a lencsepróba megpróbálja elforgatni a lencsét.
 * Az eredmény technikai szöveg, ezért nincs lefordítva. A wifi neve, a jelszavak és az egyedi azonosítók nem kerülnek bele.
 */
class CameraProbes(
    private val context: Context,
    private val network: Network,
    private val host: String,
    private val profile: Profile,
) : AutoCloseable {
    private val options = profile.parsedOptions()
    private val manager = context.getSystemService(ConnectivityManager::class.java)
    private val http = CameraHttp(host, profile.port, profile.timeoutSeconds, 1) { open(it) }
    private val client = CameraClient(http, host, options) { data, options -> readMedia(context.cacheDir, data, options) }
    private val media: List<MediaItem> by lazy { client.listMedia() }
    private val keyLists: Map<String, List<String>> by lazy { lists(text(LANGUAGE_FOLDER + "setting_keys.xml")) }
    private val valueLists: Map<String, List<String>> by lazy { lists(text(LANGUAGE_FOLDER + "zh-EN.xml")) }

    private var link: TutkControlLink? = null
    private var controlLog = ControlLog()
    private var mode: Int? = null
    private val frames = ArrayList<Pair<Long, TutkFrame>>()

    val all: List<Probe> = listOf(
        Probe("net.address", ProbeGroup.NETWORK, R.string.probe_net_address, ::address),
        Probe("net.signal", ProbeGroup.NETWORK, R.string.probe_net_signal, ::signal),
        Probe("net.parallel", ProbeGroup.NETWORK, R.string.probe_net_parallel, ::otherNetworks),
        Probe("net.latency", ProbeGroup.NETWORK, R.string.probe_net_latency, ::latency),

        Probe("http.build", ProbeGroup.FILES, R.string.probe_http_build) { luaFile("/usr/share/app/sdv/build_info.lua") },
        Probe("http.config", ProbeGroup.FILES, R.string.probe_http_config) { luaFile("/usr/share/app/sdv/net_config.lua") },
        Probe("http.languages", ProbeGroup.FILES, R.string.probe_http_languages, ::languages),
        Probe("http.setting_keys", ProbeGroup.FILES, R.string.probe_http_setting_keys) {
            info(keyLists.entries.joinToString("; ") { "${it.key}: ${it.value.joinToString(",")}" })
        },
        Probe("http.setting_values", ProbeGroup.FILES, R.string.probe_http_setting_values, ::settingValues),
        Probe("http.database", ProbeGroup.FILES, R.string.probe_http_database, ::database),
        Probe("http.headers", ProbeGroup.FILES, R.string.probe_http_headers, ::headers),
        Probe("http.range", ProbeGroup.FILES, R.string.probe_http_range, ::range),
        Probe("http.parallel", ProbeGroup.FILES, R.string.probe_http_parallel, ::parallelRequests),
        Probe("http.speed", ProbeGroup.FILES, R.string.probe_http_speed, ::speed),
        Probe("http.listing", ProbeGroup.FILES, R.string.probe_http_listing, ::listing),
        Probe("http.system", ProbeGroup.FILES, R.string.probe_http_system, ::system),
        Probe("http.startup", ProbeGroup.FILES, R.string.probe_http_startup, ::startup),
        Probe("http.api", ProbeGroup.FILES, R.string.probe_http_api, ::httpApi),

        Probe("video.previews", ProbeGroup.VIDEO, R.string.probe_video_previews, ::previews),
        Probe("video.photo_thumbnail", ProbeGroup.VIDEO, R.string.probe_video_photo_thumbnail, ::photoThumbnail),
        Probe("video.newest", ProbeGroup.VIDEO, R.string.probe_video_newest) { video(media.firstOrNull { !it.isPhoto }) },
        Probe("video.normal", ProbeGroup.VIDEO, R.string.probe_video_normal) { video(0) },
        Probe("video.slow", ProbeGroup.VIDEO, R.string.probe_video_slow) { video(1) },
        Probe("video.loop", ProbeGroup.VIDEO, R.string.probe_video_loop) { video(2) },
        Probe("video.timelapse", ProbeGroup.VIDEO, R.string.probe_video_timelapse) { video(3) },

        Probe("port.tcp", ProbeGroup.PORTS, R.string.probe_port_tcp, ::tcpPorts),
        Probe("port.rtsp", ProbeGroup.PORTS, R.string.probe_port_rtsp, ::rtsp),
        Probe("port.onvif", ProbeGroup.PORTS, R.string.probe_port_onvif) { udp(3702, ONVIF.toByteArray()) },
        Probe("port.upnp", ProbeGroup.PORTS, R.string.probe_port_upnp) { udp(1900, UPNP.toByteArray()) },
        Probe("port.allwinner", ProbeGroup.PORTS, R.string.probe_port_allwinner, ::allwinnerSearch),

        Probe("tutk.connect", ProbeGroup.CONTROL, R.string.probe_tutk_connect, ::connectControl),
        Probe("tutk.status", ProbeGroup.CONTROL, R.string.probe_tutk_status, ::status),
        Probe("tutk.card", ProbeGroup.CONTROL, R.string.probe_tutk_card, ::card),
        Probe("tutk.mode_settings", ProbeGroup.CONTROL, R.string.probe_tutk_mode_settings, ::modeSettings),
        Probe("tutk.system_settings", ProbeGroup.CONTROL, R.string.probe_tutk_system_settings) {
            settings(1619, 1620, 8, "system_setting_keys")
        },

        Probe("tutk.lens", ProbeGroup.CONTROL, R.string.probe_tutk_lens, ::turnLens),
        Probe("tutk.log", ProbeGroup.CONTROL, R.string.probe_tutk_log) { info(controlLog.lines.takeLast(30).joinToString(" / ")) },

        Probe("live.start", ProbeGroup.LIVE, R.string.probe_live_start, ::liveVideo),
        Probe("live.format", ProbeGroup.LIVE, R.string.probe_live_format, ::liveFormat),

        Probe("phone.system", ProbeGroup.PHONE, R.string.probe_phone_system, ::phone),
        Probe("phone.h264", ProbeGroup.PHONE, R.string.probe_phone_h264) { decoder(MediaFormat.MIMETYPE_VIDEO_AVC) },
        Probe("phone.h265", ProbeGroup.PHONE, R.string.probe_phone_h265) { decoder(MediaFormat.MIMETYPE_VIDEO_HEVC) },
    )

    override fun close() {
        link?.close()
    }

    // --- Hálózat ---

    private fun address(): ProbeResult {
        val link = manager.getLinkProperties(network) ?: return ProbeResult(ProbeState.NO, "-")
        val dhcp = if (Build.VERSION.SDK_INT >= 30) link.dhcpServerAddress?.hostAddress else "?"
        val gateways = link.routes.mapNotNull { it.gateway?.hostAddress }.filter { it != "0.0.0.0" && it != "::" }.distinct()
        return info("ip=${link.linkAddresses.filter { it.address.address.size == 4 }}, dhcp=$dhcp, gateway=$gateways, dns=${link.dnsServers.size}")
    }

    @Suppress("DEPRECATION")
    private fun signal(): ProbeResult {
        val wifi = manager.getNetworkCapabilities(network)?.transportInfo as? WifiInfo
            ?: context.applicationContext.getSystemService(WifiManager::class.java).connectionInfo
            ?: return ProbeResult(ProbeState.NO, "-")
        return info("${wifi.rssi} dBm, ${wifi.linkSpeed} Mbps, ${wifi.frequency} MHz")
    }

    @Suppress("DEPRECATION")
    private fun otherNetworks(): ProbeResult {
        val names = mapOf(
            NetworkCapabilities.TRANSPORT_WIFI to "wifi", NetworkCapabilities.TRANSPORT_CELLULAR to "mobile",
            NetworkCapabilities.TRANSPORT_VPN to "vpn", NetworkCapabilities.TRANSPORT_ETHERNET to "ethernet",
            NetworkCapabilities.TRANSPORT_BLUETOOTH to "bluetooth",
        )
        val others = manager.allNetworks.filter { it != network }.mapNotNull(manager::getNetworkCapabilities).map { found ->
            names.filterKeys(found::hasTransport).values.joinToString("+") +
                if (found.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) " (internet)" else ""
        }
        return ProbeResult(if (others.isEmpty()) ProbeState.NO else ProbeState.YES, others.joinToString().ifEmpty { "-" })
    }

    private fun latency(): ProbeResult {
        val times = (1..10).map {
            val started = System.nanoTime()
            tcp(profile.port, 2000).close()
            (System.nanoTime() - started) / 1_000_000.0
        }
        return info("min %.1f, avg %.1f, max %.1f ms".format(times.min(), times.average(), times.max()))
    }

    // --- Fájlok ---

    /** Csak a biztosan nem egyedi értékek kerülnek ki, a többinek a neve látszik. */
    private fun luaFile(path: String): ProbeResult {
        val content = text(path)
        val pairs = LUA_VALUE.findAll(content).map { it.groupValues[1] to it.groupValues[2].trim('"') }.toList()
        val shown = pairs.filter { (key, value) -> SAFE_KEYS.any { it in key.lowercase() } && SECRET_KEYS.none { it in key.lowercase() } && value.length <= 24 }
        val hidden = pairs.map { it.first }.filter { key -> shown.none { it.first == key } }.distinct()
        return info("${content.length} B; " + shown.joinToString { "${it.first}=${it.second}" } + "; other keys: " + hidden.joinToString(","))
    }

    private fun languages(): ProbeResult {
        val found = LANGUAGES.filter { raw(LANGUAGE_FOLDER + "zh-$it.xml").first == 200 }
        return ProbeResult(if (found.isEmpty()) ProbeState.NO else ProbeState.YES, "ok: ${found.joinToString()}; missing: ${(LANGUAGES - found.toSet()).joinToString()}")
    }

    private fun settingValues(): ProbeResult {
        val used = keyLists.values.flatten().distinct()
        val known = used.filter { it in valueLists }
        return ProbeResult(
            if (known.isEmpty()) ProbeState.NO else ProbeState.YES,
            known.joinToString("; ") { "$it: ${valueLists.getValue(it).joinToString("|")}" } +
                "; without values: ${(used - known.toSet()).joinToString(",")}",
        )
    }

    private fun database(): ProbeResult {
        val modes = media.groupingBy { it.mode }.eachCount()
        val newest = media.take(8).joinToString { "${it.name}:${it.mode}" }
        return ProbeResult(ProbeState.YES, "${media.size} files, by mode $modes; newest $newest")
    }

    private fun headers(): ProbeResult {
        val item = media.firstOrNull() ?: return skipped("no media")
        return info(raw(mediaPath(item)).let { (code, headers) -> "$code; $headers" })
    }

    private fun range(): ProbeResult {
        val item = media.firstOrNull() ?: return skipped("no media")
        val (code, headers) = raw(mediaPath(item), "bytes=100-")
        return ProbeResult(if (code == 206) ProbeState.YES else ProbeState.NO, "$code; $headers")
    }

    private fun parallelRequests(): ProbeResult {
        val item = media.firstOrNull() ?: return skipped("no media")
        val pool = Executors.newFixedThreadPool(4)
        try {
            val started = System.nanoTime()
            val codes = pool.invokeAll(List(8) { Callable { runCatching { raw(mediaPath(item), "bytes=0-65535").first }.getOrElse { -1 } } }).map { it.get() }
            return ProbeResult(
                if (codes.all { it in 200..299 }) ProbeState.YES else ProbeState.NO,
                "$codes, ${(System.nanoTime() - started) / 1_000_000} ms",
            )
        } finally {
            pool.shutdownNow()
        }
    }

    private fun speed(): ProbeResult {
        val item = media.firstOrNull { !it.isPhoto } ?: media.firstOrNull() ?: return skipped("no media")
        val started = System.nanoTime()
        var total = 0L
        client.openAt(item.path, 0).use { file ->
            val buffer = ByteArray(64 * 1024)
            while (total < SPEED_BYTES && System.nanoTime() - started < 8_000_000_000) {
                val count = file.read(buffer, 0, buffer.size)
                if (count < 0) break
                total += count
            }
        }
        val seconds = (System.nanoTime() - started) / 1e9
        return info("%.1f MB/s (%.1f MB in %.1f s)".format(total / 1e6 / seconds, total / 1e6, seconds))
    }

    private fun listing(): ProbeResult {
        val results = listOf("/", "/file/", "/file/media/", "/mnt/extsd/DCIM/", "/mnt/extsd/DCIM/100MEDIA/", "/index.html", "/cgi-bin/")
            .associateWith { path -> runCatching { raw(path).first }.getOrElse { -1 } }
        return ProbeResult(if (results.values.any { it == 200 }) ProbeState.YES else ProbeState.NO, results.entries.joinToString { "${it.key} ${it.value}" })
    }

    /** A kiszolgáló a kamera rendszerfájljait is kiadja. A hálózati táblákból látszik, milyen portokon figyel. */
    private fun system(): ProbeResult {
        val results = listOf("/proc/version", "/proc/net/udp", "/proc/net/tcp", "/proc/meminfo", "/etc/os-release", "/etc/openwrt_release")
            .associateWith { path ->
                runCatching { text(path).lines().filter { "serial" !in it.lowercase() }.joinToString("~").replace(Regex("\\s+"), " ").take(700) }
                    .getOrElse { it.message.orEmpty().take(60) }
            }
        return info(results.entries.joinToString("; ") { "${it.key}: ${it.value}" })
    }

    /** Melyik program vezérli a kamerát. Az indítófájlokból csak a programindító sorok kerülnek a jelentésbe. */
    private fun startup(): ProbeResult {
        val scripts = listOf("/etc/inittab", "/etc/init.d/rcS", "/etc/init.d/rc.final", "/etc/init.d/rc.preboot", "/etc/init.d/S99sdv", "/etc/init.d/S99start_app", "/etc/profile", "/etc/rc.local")
        val lines = scripts.mapNotNull { path ->
            val content = runCatching { text(path) }.getOrNull() ?: return@mapNotNull null
            val useful = content.lines().map { it.trim() }
                .filter { line -> !line.startsWith("#") && PROGRAM.containsMatchIn(line) && SECRET_KEYS.none { it in line.lowercase() } }
            "$path: ${useful.take(12).joinToString("~").take(600)}"
        }
        val programs = listOf("sdv", "sdvcam", "SDVCam", "newsdv", "cdr", "newcdr", "CdrMain", "sdv_app", "app", "main")
            .flatMap { name -> listOf("/usr/bin/$name", "/usr/share/app/sdv/$name", "/usr/share/app/$name") }
            .mapNotNull { path -> raw(path, "bytes=0-3").takeIf { it.first in 200..206 }?.let { "$path (${it.second["Content-Range"] ?: it.second["Content-Length"]})" } }
        return ProbeResult(if (lines.isEmpty() && programs.isEmpty()) ProbeState.NO else ProbeState.YES, "programs: $programs; ${lines.joinToString("; ")}")
    }

    /** A rokon V316_H típus lekérdezései. Csak ez a négy kód mehet ki, mind olvasó. */
    private fun httpApi(): ProbeResult {
        val results = listOf(2003, 2004, 2005, 2024).associateWith { code ->
            runCatching { raw("/api/getdeviceinfo/?custom=1&cmd=$code").let { "${it.first} ${it.third}" } }.getOrElse { it.message.orEmpty() }
        }
        return ProbeResult(if (results.values.any { it.startsWith("200") }) ProbeState.YES else ProbeState.NO, results.entries.joinToString { "${it.key}: ${it.value}" })
    }

    // --- Videók ---

    private fun previews(): ProbeResult {
        val results = media.take(8).map { item ->
            val thumbnail = options.thumbnailFor(item)?.let { exists(it) }
            val preview = if (item.isPhoto) null else options.playableVersionsOf(item).firstOrNull { it.isPreview }?.let { exists(it.path) }
            "${item.name}: thm=$thumbnail" + if (preview == null) "" else ", sec=$preview"
        }
        return if (results.isEmpty()) skipped("no media") else info(results.joinToString("; "))
    }

    /** Milyen néven van meg egy fotó bélyegképe. A kamera a szokásos névre 404-et adott. */
    private fun photoThumbnail(): ProbeResult {
        val item = media.firstOrNull { it.isPhoto } ?: return skipped("no photo")
        val name = item.name.substringBeforeLast('.')
        val folder = item.path.substringBeforeLast('/')
        val root = folder.substringBeforeLast('/')
        val candidates = listOf("$root/.thumb", folder, "$folder/.thumb").flatMap { place ->
            listOf("", "a", "b", "c", "_thm").flatMap { suffix -> listOf("thm", "THM", "jpg").map { "$place/$name$suffix.$it" } }
        } - item.path
        val found = candidates.filter { exists(it) }
        return ProbeResult(if (found.isEmpty()) ProbeState.NO else ProbeState.YES, "found: $found; checked ${candidates.size} names")
    }

    /** Az eredeti és az előnézet összevetése. A képkockaszám és a hossz megmutatja, melyik lassított. */
    private fun video(mode: Int): ProbeResult {
        val item = media.firstOrNull { !it.isPhoto && it.mode == mode } ?: return skipped("no video with mode $mode")
        return video(item)
    }

    private fun video(item: MediaItem?): ProbeResult {
        if (item == null) return skipped("no video")
        val versions = options.playableVersionsOf(item).sortedBy { it.isPreview }.map { version ->
            (if (version.isPreview) "preview" else "original") + ": " +
                runCatching { describe(version.path) }.getOrElse { it.message ?: it.javaClass.simpleName }
        }
        return info("${item.name}, mode=${item.mode}; " + versions.joinToString("; "))
    }

    private fun describe(path: String): String = RemoteMedia(client, path).use { source ->
        val extractor = MediaExtractor()
        val retriever = MediaMetadataRetriever()
        try {
            extractor.setDataSource(source)
            val tracks = (0 until extractor.trackCount).map(extractor::getTrackFormat).joinToString(" + ") { format ->
                val type = format.getString(MediaFormat.KEY_MIME).orEmpty().substringAfter('/')
                if (format.containsKey(MediaFormat.KEY_WIDTH)) {
                    val rate = if (format.containsKey(MediaFormat.KEY_FRAME_RATE)) format.getInteger(MediaFormat.KEY_FRAME_RATE) else -1
                    "$type ${format.getInteger(MediaFormat.KEY_WIDTH)}x${format.getInteger(MediaFormat.KEY_HEIGHT)} rate=$rate"
                } else type
            }
            retriever.setDataSource(source)
            val duration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0
            val count = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT)?.toLongOrNull() ?: 0
            val capture = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_CAPTURE_FRAMERATE)
            val rate = if (duration > 0) count * 1000.0 / duration else 0.0
            "$tracks, %.2f s, %d frames, %.2f fps, capture=%s, %.1f MB".format(duration / 1000.0, count, rate, capture, source.size / 1e6)
        } finally {
            extractor.release()
            retriever.release()
        }
    }

    // --- Portok ---

    private fun tcpPorts(): ProbeResult {
        val pool = Executors.newFixedThreadPool(8)
        try {
            val open = pool.invokeAll(PORTS.map { port -> Callable { port to runCatching { tcp(port, 1200).close() }.isSuccess } })
                .map { it.get() }.filter { it.second }.map { it.first }
            return ProbeResult(if (open.isEmpty()) ProbeState.NO else ProbeState.YES, "open: $open; checked: ${PORTS.joinToString(",")}")
        } finally {
            pool.shutdownNow()
        }
    }

    private fun rtsp(): ProbeResult {
        val results = listOf(8554, 554).map { port ->
            port to runCatching {
                tcp(port, 1500).use { socket ->
                    socket.soTimeout = 2000
                    socket.getOutputStream().write("OPTIONS rtsp://$host:$port/ch01 RTSP/1.0\r\nCSeq: 1\r\n\r\n".toByteArray())
                    socket.getInputStream().bufferedReader().readLine() ?: "closed"
                }
            }.getOrElse { if (it is SocketTimeoutException) "timeout" else "closed port" }
        }
        return ProbeResult(if (results.any { "RTSP/" in it.second }) ProbeState.YES else ProbeState.NO, results.joinToString { "${it.first}: ${it.second}" })
    }

    private fun udp(port: Int, message: ByteArray, targets: List<String> = listOf(host)): ProbeResult {
        DatagramSocket().use { socket ->
            network.bindSocket(socket)
            socket.broadcast = true
            socket.soTimeout = 700
            repeat(3) {
                for (target in targets) runCatching { socket.send(DatagramPacket(message, message.size, InetAddress.getByName(target), port)) }
                val reply = DatagramPacket(ByteArray(2048), 2048)
                try {
                    socket.receive(reply)
                    return ProbeResult(ProbeState.YES, "$port: ${reply.length} B from port ${reply.port}, starts ${reply.data.take(8).joinToString("") { "%02x".format(it) }}")
                } catch (_: SocketTimeoutException) {
                }
            }
        }
        return ProbeResult(ProbeState.NO, "$port: no answer")
    }

    private fun allwinnerSearch(): ProbeResult {
        val message = ByteArray(80)
        ByteBuffer.wrap(message).putShort(0xABCD.toShort()).putShort(72).putInt(0x114)
        val targets = listOf(host) + broadcasts()
        val results = listOf(21600, 22600).map { udp(it, message, targets) }
        return ProbeResult(results.firstOrNull { it.state == ProbeState.YES }?.state ?: ProbeState.NO, results.joinToString("; ") { it.detail })
    }

    // --- Vezérlés ---

    private fun connectControl(): ProbeResult {
        val log = ControlLog()
        controlLog = log
        val created = TutkControlLink(
            host, options.tutkPort, profile.timeoutSeconds, options.tutkUser, options.tutkPassword, log,
            newSocket = { DatagramSocket().also(network::bindSocket) },
            searchHosts = broadcasts(),
            onFrame = { frame -> frames.add(System.nanoTime() to frame) },
        )
        return try {
            created.connect()
            link = created
            ProbeResult(ProbeState.YES, "protocol ${created.version}; " + log.lines.takeLast(3).joinToString(" / "))
        } catch (e: Exception) {
            created.close()
            ProbeResult(ProbeState.NO, "${e.message}; " + log.lines.takeLast(12).joinToString(" / "))
        }
    }

    private fun status(): ProbeResult {
        val reply = ask(1636, 1637, ByteArray(0)) ?: return unanswered()
        mode = reply.int(0)
        return ProbeResult(
            ProbeState.YES,
            "mode=${reply.int(0)}, work=${reply.int(4)}, card=${reply.int(8)}, battery=${reply.int(12)}, video_left=${reply.int(16)}, photos_left=${reply.int(20)}, ${reply.payload.size} B",
        )
    }

    private fun card(): ProbeResult {
        val reply = ask(1607, 1608, ByteArray(12)) ?: return unanswered()
        return ProbeResult(ProbeState.YES, "total=${reply.int(0)} MB, free=${reply.int(4)} MB, state=${reply.int(8)}")
    }

    private fun modeSettings(): ProbeResult {
        val current = mode ?: return skipped("mode unknown")
        val list = MODE_LISTS.getOrNull(current) ?: return skipped("mode $current")
        return settings(1617, 1618, current, list)
    }

    /** A válasz érték és sorszám párokból áll. A sorszám a beállításlistában, az érték a feliratok közt mutat helyet. Az első felirat a cím. */
    private fun settings(request: Int, answer: Int, value: Int, list: String): ProbeResult {
        val payload = ByteBuffer.allocate(36).order(ByteOrder.LITTLE_ENDIAN).putInt(0, value).array()
        val reply = ask(request, answer, payload) ?: return unanswered()
        val count = (reply.int(4) ?: 0).coerceIn(0, 64)
        val keys = runCatching { keyLists[list] }.getOrNull().orEmpty()
        val pairs = (0 until count).mapNotNull { i ->
            val chosen = reply.int(8 + i * 8) ?: return@mapNotNull null
            val index = reply.int(12 + i * 8) ?: return@mapNotNull null
            val key = keys.getOrNull(index)
            val label = key?.let { runCatching { valueLists[it] }.getOrNull()?.getOrNull(chosen + 1) }
            "$index:${key ?: "?"}=$chosen" + if (label == null) "" else " ($label)"
        }
        return ProbeResult(ProbeState.YES, "$list: ${pairs.joinToString()}; ${reply.payload.size} B")
    }

    private fun ask(request: Int, answer: Int, payload: ByteArray): ControlMessage? {
        val active = link ?: return null
        active.send(request, payload)
        val until = System.nanoTime() + 6_000_000_000
        while (System.nanoTime() < until) {
            active.receive()?.let { if (it.type == answer) return it }
        }
        return null
    }

    /**
     * A TUTK szabványos kameramozgató üzenete: balra, állj, jobbra, állj. A gyári app nem használ ilyet, ezért csak
     * szemmel látszik, hogy a kamera érti-e. Más kódot szándékosan nem próbál, mert köztük van a formázás is.
     */
    private fun turnLens(): ProbeResult {
        val active = link ?: return skipped("no control connection")
        val replies = mutableListOf<String>()
        for ((direction, millis) in listOf(PTZ_LEFT to 1500L, PTZ_STOP to 700L, PTZ_RIGHT to 1500L, PTZ_STOP to 700L)) {
            active.send(PTZ, byteArrayOf(direction.toByte(), 5, 0, 0, 0, 0, 0, 0))
            val until = System.nanoTime() + millis * 1_000_000
            while (System.nanoTime() < until) active.receive()?.let { replies += "${it.type}:${hex(it.payload, 16)}" }
        }
        return info("left, stop, right, stop sent; replies: $replies")
    }

    // --- Élőkép ---

    private fun liveVideo(): ProbeResult {
        val active = link ?: return skipped("no control connection")
        frames.clear()
        active.send(0xFF, ByteArray(2))
        active.send(0x1FF, ByteArray(8))
        val until = System.nanoTime() + 7_000_000_000
        while (System.nanoTime() < until) active.receive()
        active.send(0x2FF, ByteArray(8))
        val stopped = System.nanoTime() + 1_500_000_000
        val received = frames.toList()
        while (System.nanoTime() < stopped) active.receive()
        if (received.size < 2) return ProbeResult(ProbeState.NO, "${received.size} frames")
        val seconds = (received.last().first - received.first().first) / 1e9
        val bytes = received.sumOf { it.second.data.size }
        val keys = received.indices.filter { received[it].second.isKey }
        return ProbeResult(
            ProbeState.YES,
            "${received.size} frames, %.1f fps, %.2f Mbit/s, key frames at $keys, after stop: ${frames.size - received.size}, ${active.pictureSummary()}, times ${received.take(4).map { it.second.time }} .. ${received.last().second.time}"
                .format((received.size - 1) / seconds, bytes * 8 / 1e6 / seconds),
        )
    }

    private fun liveFormat(): ProbeResult {
        val sample = (frames.firstOrNull { it.second.isKey } ?: frames.firstOrNull())?.second ?: return skipped("no frames")
        val units = nalUnits(sample.data)
        return info(
            "codec=${sample.codec}, info=${hex(sample.info, 32)}, starts=${hex(sample.data, 16)}, units=" +
                units.take(6).joinToString { (start, end) -> "%02x:%d".format(sample.data[start], end - start) } +
                units.filter { it.second - it.first < 80 }.take(3).joinToString("") { (start, end) -> ", ${hex(sample.data.copyOfRange(start, end), 80)}" },
        )
    }

    private fun nalUnits(data: ByteArray): List<Pair<Int, Int>> {
        val starts = (0 until minOf(data.size - 3, 4096)).filter { data[it].toInt() == 0 && data[it + 1].toInt() == 0 && data[it + 2].toInt() == 1 }
        return starts.mapIndexed { i, at -> at + 3 to (starts.getOrNull(i + 1) ?: data.size) }
    }

    // --- Telefon ---

    private fun phone(): ProbeResult {
        val memory = ActivityManager.MemoryInfo().also { context.getSystemService(ActivityManager::class.java).getMemoryInfo(it) }
        val free = StatFs(Environment.getDataDirectory().path).availableBytes
        return info("API ${Build.VERSION.SDK_INT}, ${Build.SUPPORTED_ABIS.firstOrNull()}, RAM ${memory.totalMem / 1_000_000} MB, free %.1f GB".format(free / 1e9))
    }

    private fun decoder(type: String): ProbeResult {
        val found = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
            .filter { !it.isEncoder && !it.isAlias && type in it.supportedTypes }
        val lines = found.map { codec ->
            val abilities = codec.getCapabilitiesForType(type)
            val video = abilities.videoCapabilities
            val sizes = listOf(Triple(1280, 720, 60), Triple(3840, 2160, 30), Triple(3840, 2160, 60), Triple(4096, 2304, 30), Triple(5120, 2880, 30))
                .filter { (w, h, rate) -> video.areSizeAndRateSupported(w, h, rate.toDouble()) }.joinToString("|") { "${it.first}x${it.second}@${it.third}" }
            val low = Build.VERSION.SDK_INT >= 30 && abilities.isFeatureSupported(MediaCodecInfo.CodecCapabilities.FEATURE_LowLatency)
            "${codec.name} hw=${codec.isHardwareAccelerated} low_latency=$low $sizes"
        }
        return ProbeResult(if (lines.isEmpty()) ProbeState.NO else ProbeState.YES, lines.joinToString("; "))
    }

    // --- Segédek ---

    private fun info(detail: String) = ProbeResult(ProbeState.INFO, detail)

    private fun skipped(reason: String) = ProbeResult(ProbeState.SKIPPED, reason)

    private fun unanswered() = if (link == null) skipped("no control connection") else ProbeResult(ProbeState.NO, "no answer")

    private fun open(url: URL) = network.openConnection(url, Proxy.NO_PROXY) as HttpURLConnection

    private fun tcp(port: Int, timeout: Int) = network.socketFactory.createSocket().apply {
        try {
            connect(InetSocketAddress(host, port), timeout)
        } catch (e: java.io.IOException) {
            close()
            throw e
        }
    }

    private fun broadcasts(): List<String> =
        manager.getLinkProperties(network)?.linkAddresses.orEmpty().mapNotNull { broadcastOf(it.address, it.prefixLength) }

    private fun text(path: String) = String(http.get(path, 2 * 1024 * 1024))

    private fun mediaPath(item: MediaItem) = options.urlPathsFor(item.path).first()

    private fun exists(devicePath: String) = raw(options.urlPathsFor(devicePath).first()).first == 200

    /** Egy kérés állapotkódja, fejlécei és a válasz eleje. A választ nem tölti le végig. */
    private fun raw(path: String, range: String? = null): Triple<Int, Map<String, String>, String> {
        val connection = open(URL("http", host, profile.port, path))
        try {
            connection.connectTimeout = (profile.timeoutSeconds * 1000).toInt()
            connection.readTimeout = 3000
            connection.instanceFollowRedirects = false
            connection.setRequestProperty("Connection", "close")
            connection.setRequestProperty("Accept-Encoding", "identity")
            range?.let { connection.setRequestProperty("Range", it) }
            val code = connection.responseCode
            val headers = connection.headerFields.filterKeys { it != null && !it.startsWith("X-Android") }.mapValues { it.value.joinToString() }
            val start = if (code != 200) "" else ByteArray(120).let { buffer ->
                String(buffer, 0, connection.inputStream.read(buffer).coerceAtLeast(0), Charsets.ISO_8859_1).filter { it in ' '..'~' }
            }
            return Triple(if (start.startsWith("Error 404", ignoreCase = true)) 404 else code, headers, start)
        } finally {
            connection.disconnect()
        }
    }

    /** Az XML nevesített listái. Csak a név és az elemek szövege számít, a címkék neve nem. */
    private fun lists(xml: String): Map<String, List<String>> {
        val parser = Xml.newPullParser().apply { setInput(StringReader(xml.trimStart('\uFEFF', ' ', '\n', '\r'))) }
        val result = LinkedHashMap<String, MutableList<String>>()
        var current: MutableList<String>? = null
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> parser.getAttributeValue(null, "name")?.let { current = result.getOrPut(it) { mutableListOf() } }
                XmlPullParser.TEXT -> parser.text.trim().takeIf { it.isNotEmpty() }?.let { current?.add(it) }
            }
            event = parser.next()
        }
        return result
    }

    private fun hex(data: ByteArray, limit: Int) = data.take(limit).joinToString("") { "%02x".format(it) }

    /** A rendszer videóelemzője ezen át olvas a kameráról. */
    private class RemoteMedia(private val client: CameraClient, private val path: String) : MediaDataSource() {
        private var file: CameraHttp.RemoteFile? = null
        private var position = 0L
        private val total = client.openAt(path, 0).use { it.remaining }

        override fun getSize() = total

        override fun readAt(at: Long, buffer: ByteArray, offset: Int, size: Int): Int {
            if (size == 0) return 0
            if (total in 0..at) return -1
            if (file == null || at != position) {
                file?.close()
                file = client.openAt(path, at)
                position = at
            }
            var done = 0
            while (done < size) {
                val count = file!!.read(buffer, offset + done, size - done)
                if (count < 0) break
                done += count
            }
            position += done
            return if (done == 0) -1 else done
        }

        override fun close() {
            file?.close()
            file = null
        }
    }

    private companion object {
        const val LANGUAGE_FOLDER = "/usr/share/minigui/res/lang/"
        const val PTZ = 0x1001
        const val PTZ_STOP = 0
        const val PTZ_LEFT = 3
        const val PTZ_RIGHT = 6
        const val SPEED_BYTES = 12_000_000L

        val LANGUAGES = listOf("EN", "HG", "HU", "CN", "TW", "DE", "FR", "ES", "IT", "PT", "RU", "JP", "KR", "PL", "TR", "CZ", "NL", "AR", "TH", "VN")
        val PORTS = listOf(21, 22, 23, 80, 81, 443, 554, 1935, 3333, 5000, 5555, 6666, 6669, 7878, 8000, 8080, 8081, 8082, 8083, 8192, 8554, 8888, 9999)
        val LUA_VALUE = Regex("""(?m)^\s*([A-Za-z_]\w*)\s*=\s*("[^"\n]*"|true|false|-?[\d.]+)""")
        val SAFE_KEYS = listOf(
            "version", "build", "time", "type", "rtsp", "onvif", "tutk", "bluetooth", "platform", "chip", "sensor", "gimbal", "lcd", "screen",
            "uvc", "usb", "webcam", "manufacturer", "model", "language", "p2p", "live", "stream", "face", "eis", "remote", "mic", "gps", "nfc",
        )
        val PROGRAM = Regex("""/(usr|bin|sbin|mnt|tmp|etc)/|\b(insmod|modprobe|respawn)\b""")
        val SECRET_KEYS = listOf("ssid", "pwd", "pass", "mac", "uid", "key", "serial", "uuid", "token", "secret", "lic", "auth", "user")

        // A felvételi mód száma szerint. A setting_keys.xml sorrendje ettől eltér.
        val MODE_LISTS = listOf(
            "record_normal", "record_slow", "record_loop", "record_timelapse", "photo_normal", "photo_auto", "photo_burst", "photo_time",
        ).map { "${it}_setting_keys" }

        const val UPNP = "M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\nMAN: \"ssdp:discover\"\r\nMX: 1\r\nST: ssdp:all\r\n\r\n"
        const val ONVIF = """<?xml version="1.0" encoding="utf-8"?><e:Envelope xmlns:e="http://www.w3.org/2003/05/soap-envelope" """ +
            """xmlns:w="http://schemas.xmlsoap.org/ws/2004/08/addressing" xmlns:d="http://schemas.xmlsoap.org/ws/2005/04/discovery">""" +
            """<e:Header><w:MessageID>uuid:6b28ca00-0000-4000-8000-000000000001</w:MessageID>""" +
            """<w:To>urn:schemas-xmlsoap-org:ws:2005:04:discovery</w:To>""" +
            """<w:Action>http://schemas.xmlsoap.org/ws/2005/04/discovery/Probe</w:Action></e:Header>""" +
            """<e:Body><d:Probe/></e:Body></e:Envelope>"""
    }
}

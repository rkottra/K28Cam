package io.github.rkottra.k28cam

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiNetworkSpecifier
import android.os.Build
import android.os.PatternMatcher
import io.github.rkottra.k28cam.core.CameraException
import io.github.rkottra.k28cam.core.Problem
import io.github.rkottra.k28cam.core.broadcastOf
import io.github.rkottra.k28cam.core.sameSubnet
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.net.InetAddress
import java.net.UnknownHostException
import java.util.concurrent.ConcurrentHashMap

/**
 * A telefon wifihálózatait figyeli, és a kamera wifijét adja vissza.
 * Csak ez az app használja a kiválasztott hálózatot, a többi forgalom marad a mobilneten vagy a másik wifin.
 */
class CameraNetworks(context: Context, private val onLost: (Network) -> Unit) {

    /** Egy hálózat és az ott kipróbálandó címek. A [direct] a profilban megadott cím saját hálózata. */
    data class Candidate(val network: Network, val hosts: List<String>, val direct: Boolean)

    private val manager = context.getSystemService(ConnectivityManager::class.java)
    private val networks = ConcurrentHashMap<Network, LinkProperties>()
    private var joined: ConnectivityManager.NetworkCallback? = null

    private open inner class Watcher : ConnectivityManager.NetworkCallback() {
        override fun onLinkPropertiesChanged(network: Network, properties: LinkProperties) {
            networks[network] = properties
        }

        override fun onLost(network: Network) {
            networks.remove(network)
            onLost.invoke(network)
        }
    }

    private val watcher = Watcher()

    init {
        // Az internet nélküli hálózat is kell, ezért nincs ilyen feltétel.
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_TRUSTED)
            .build()
        manager.registerNetworkCallback(request, watcher)
    }

    suspend fun candidates(host: String): List<Candidate> {
        val address = withContext(Dispatchers.IO) {
            try {
                InetAddress.getByName(host)
            } catch (e: UnknownHostException) {
                throw CameraException(Problem.BAD_HOST, host, cause = e)
            }
        }
        // Az app indulása után a rendszer kis késéssel jelzi az élő hálózatokat.
        repeat(15) {
            if (networks.isEmpty()) delay(100)
        }
        return networks.map { (network, properties) ->
            val direct = properties.linkAddresses.any { sameSubnet(it.address, it.prefixLength, address) }
            Candidate(network, (listOf(host).filter { direct } + routers(properties)).distinct(), direct)
        }.sortedByDescending { it.direct }
    }

    /** Csatlakozik a megadott nevű wifihez úgy, hogy a telefon többi kapcsolata megmarad. */
    suspend fun join(prefix: String, password: String) {
        leave()
        val specifier = WifiNetworkSpecifier.Builder()
            .setSsidPattern(PatternMatcher(prefix, PatternMatcher.PATTERN_PREFIX))
            .apply {
                if (password.isNotEmpty()) {
                    try {
                        setWpa2Passphrase(password)
                    } catch (e: IllegalArgumentException) {
                        throw CameraException(Problem.WIFI_PASSWORD, cause = e)
                    }
                    if (password.length !in 8..63) throw CameraException(Problem.WIFI_PASSWORD)
                }
            }
            .build()
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .setNetworkSpecifier(specifier)
            .build()
        val result = CompletableDeferred<Boolean>()
        val callback = object : Watcher() {
            override fun onLinkPropertiesChanged(network: Network, properties: LinkProperties) {
                super.onLinkPropertiesChanged(network, properties)
                // Cím nélkül még nem használható a hálózat.
                if (properties.linkAddresses.any { it.address.address.size == 4 }) result.complete(true)
            }

            override fun onUnavailable() {
                result.complete(false)
            }
        }
        joined = callback
        manager.requestNetwork(request, callback, JOIN_TIMEOUT_MS)
        var ok = false
        try {
            ok = result.await()
        } finally {
            if (!ok) leave()
        }
        if (!ok) throw CameraException(Problem.WIFI_NOT_JOINED, prefix)
    }

    /** A hálózat körcímei, a kamera kereséséhez. */
    fun broadcastAddresses(network: Network): List<String> =
        networks[network]?.linkAddresses.orEmpty().mapNotNull { broadcastOf(it.address, it.prefixLength) }

    fun leave() {
        joined?.let { runCatching { manager.unregisterNetworkCallback(it) } }
        joined = null
    }

    fun close() {
        leave()
        manager.unregisterNetworkCallback(watcher)
    }

    private fun routers(properties: LinkProperties): List<String> = buildList {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) properties.dhcpServerAddress?.let { add(it) }
        properties.routes.mapNotNullTo(this) { route ->
            route.gateway?.takeUnless { it.isAnyLocalAddress || it.address.size != 4 }
        }
    }.mapNotNull { it.hostAddress }

    private companion object {
        const val JOIN_TIMEOUT_MS = 60_000
    }
}

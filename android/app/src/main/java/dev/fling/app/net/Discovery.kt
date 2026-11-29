package dev.fling.app.net

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import java.net.Inet4Address
import java.net.InetAddress

/** A PC running Fling that answered on the network. */
data class FoundPc(
    /** The PC's server_id, from the "id" TXT record. Empty for a typed address. */
    val id: String,
    val name: String,
    /** Addresses to try, best first. */
    val hosts: List<String>,
    val port: Int,
)

/**
 * Looks for Fling PCs on the Wi-Fi network using Android's built-in service
 * discovery (mDNS), as PROTOCOL.md section 1 describes.
 *
 * [onChange] is called on the main thread with the full list whenever a PC
 * appears, changes address or disappears.
 */
class Discovery(context: Context, private val onChange: (List<FoundPc>) -> Unit) {
    private val nsd = context.getSystemService(NsdManager::class.java)
    private val main = Handler(Looper.getMainLooper())

    /** What has been found, by the service's network name. */
    private val found = LinkedHashMap<String, FoundPc>()

    private var browsing: NsdManager.DiscoveryListener? = null

    /** Android 14 and later: one watcher per service, each must be removed. */
    private val watchers = HashMap<String, NsdManager.ServiceInfoCallback>()

    fun start() {
        if (browsing != null) return
        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) {}
            override fun onDiscoveryStopped(serviceType: String) {}
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                Log.w(TAG, "could not start looking for PCs, error $errorCode")
            }
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}

            override fun onServiceFound(service: NsdServiceInfo) = resolve(service)

            override fun onServiceLost(service: NsdServiceInfo) {
                main.post { forget(service.serviceName) }
            }
        }
        browsing = listener
        nsd.discoverServices(Protocol.SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener)
    }

    fun stop() {
        browsing?.let { runCatching { nsd.stopServiceDiscovery(it) } }
        browsing = null
        if (Build.VERSION.SDK_INT >= 34) {
            watchers.values.forEach { runCatching { nsd.unregisterServiceInfoCallback(it) } }
        }
        watchers.clear()
        found.clear()
    }

    /** Finding a service only gives its name. This asks for address and port. */
    private fun resolve(service: NsdServiceInfo) {
        if (Build.VERSION.SDK_INT >= 34) {
            // Keeps reporting if the PC's address changes later.
            val watcher = object : NsdManager.ServiceInfoCallback {
                override fun onServiceInfoCallbackRegistrationFailed(errorCode: Int) {}
                override fun onServiceInfoCallbackUnregistered() {}
                override fun onServiceLost() {
                    main.post { forget(service.serviceName) }
                }
                override fun onServiceUpdated(info: NsdServiceInfo) {
                    main.post { remember(info, info.hostAddresses) }
                }
            }
            main.post {
                if (watchers.containsKey(service.serviceName)) return@post
                watchers[service.serviceName] = watcher
                runCatching { nsd.registerServiceInfoCallback(service, { it.run() }, watcher) }
            }
        } else {
            // Android 13: a one-shot lookup.
            @Suppress("DEPRECATION")
            nsd.resolveService(service, object : NsdManager.ResolveListener {
                override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) {}
                override fun onServiceResolved(info: NsdServiceInfo) {
                    @Suppress("DEPRECATION")
                    val host = info.host
                    main.post { remember(info, listOfNotNull(host)) }
                }
            })
        }
    }

    private fun remember(info: NsdServiceInfo, addresses: List<InetAddress>) {
        // The PC listens on IPv4 only (PROTOCOL.md section 1). A network can
        // still hand back IPv6 addresses for it; those lead nowhere.
        val hosts = addresses.filterIsInstance<Inet4Address>().mapNotNull { it.hostAddress }
        if (hosts.isEmpty() || info.port <= 0) return
        val text = info.attributes
        val id = text["id"]?.toString(Charsets.UTF_8).orEmpty()
        val name = text["name"]?.toString(Charsets.UTF_8) ?: info.serviceName
        found[info.serviceName] = FoundPc(id, name, hosts, info.port)
        onChange(found.values.toList())
    }

    private fun forget(serviceName: String) {
        if (Build.VERSION.SDK_INT >= 34) {
            watchers.remove(serviceName)?.let { runCatching { nsd.unregisterServiceInfoCallback(it) } }
        }
        if (found.remove(serviceName) != null) onChange(found.values.toList())
    }

    private companion object {
        const val TAG = "Fling"
    }
}

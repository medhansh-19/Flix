package com.flix.sender

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.Looper

internal data class DiscoveredMac(val name: String, val fingerprint: String, val endpoint: Endpoint)

@Suppress("DEPRECATION") // The serialized resolver also supports Android versions below API 34.
internal class MacDiscovery(context: Context, private val changed: (List<DiscoveredMac>) -> Unit) {
    private val nsd = context.getSystemService(NsdManager::class.java)
    private val wifi = context.getSystemService(WifiManager::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private var listener: NsdManager.DiscoveryListener? = null
    private var lock: WifiManager.MulticastLock? = null
    private val unresolved = linkedMapOf<String, NsdServiceInfo>()
    private val discovered = linkedMapOf<String, List<DiscoveredMac>>()
    private var resolving = false

    fun start() {
        if (listener != null || nsd == null) return
        lock = runCatching { wifi?.createMulticastLock("flix-discovery")?.apply { setReferenceCounted(false); acquire() } }.getOrNull()
        val current = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(type: String) = Unit
            override fun onDiscoveryStopped(type: String) = dispatch(this) { stop() }
            override fun onStartDiscoveryFailed(type: String, error: Int) = dispatch(this) { stop() }
            override fun onStopDiscoveryFailed(type: String, error: Int) = Unit

            override fun onServiceFound(service: NsdServiceInfo) = dispatch(this) {
                unresolved[service.serviceName] = service
                resolveNext(this)
            }

            override fun onServiceLost(service: NsdServiceInfo) = dispatch(this) {
                unresolved.remove(service.serviceName)
                discovered.remove(service.serviceName)
                changed(discovered.values.flatten())
            }
        }
        listener = current
        runCatching { nsd.discoverServices("_flix._tcp.", NsdManager.PROTOCOL_DNS_SD, current) }.onFailure { stop() }
    }

    fun stop() {
        val current = listener ?: return
        listener = null
        runCatching { nsd?.stopServiceDiscovery(current) }
        lock?.let { if (it.isHeld) it.release() }
        lock = null
        unresolved.clear()
        discovered.clear()
        changed(emptyList())
    }

    private fun resolveNext(owner: NsdManager.DiscoveryListener) {
        if (resolving || nsd == null) return
        val candidate = unresolved.entries.firstOrNull() ?: return
        val name = candidate.key
        val service = candidate.value
        resolving = true
        fun completed(info: NsdServiceInfo?) {
            handler.post {
                resolving = false
                val current = listener ?: return@post
                if (current === owner && unresolved[name] === service) {
                    unresolved.remove(name)
                    if (info != null) {
                        fun attribute(key: String) = info.attributes.entries
                            .firstOrNull { it.key.equals(key, ignoreCase = true) }?.value?.decodeToString()
                        val fingerprint = attribute("certificateSHA256")
                        if (attribute("version") == "1" && fingerprint != null && fingerprintPattern.matches(fingerprint)) {
                            val hosts = if (Build.VERSION.SDK_INT >= 34) info.hostAddresses else listOfNotNull(info.host)
                            val endpoints = hosts.mapNotNull { address ->
                                runCatching { Endpoint(requireNotNull(address.hostAddress), info.port) }.getOrNull()
                            }
                            discovered[name] = endpoints.map { DiscoveredMac(name, fingerprint, it) }
                            changed(discovered.values.flatten())
                        }
                    }
                }
                resolveNext(current)
            }
        }
        runCatching {
            nsd.resolveService(service, object : NsdManager.ResolveListener {
                override fun onResolveFailed(service: NsdServiceInfo, error: Int) = completed(null)
                override fun onServiceResolved(service: NsdServiceInfo) = completed(service)
            })
        }.onFailure { completed(null) }
    }

    private fun dispatch(owner: NsdManager.DiscoveryListener, block: () -> Unit) {
        handler.post { if (listener === owner) block() }
    }
}

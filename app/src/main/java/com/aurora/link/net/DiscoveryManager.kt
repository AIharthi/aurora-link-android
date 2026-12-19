package com.aurora.link.net

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.net.Inet4Address

data class DiscoveredHost(
    val serviceName: String,
    val displayName: String,
    val ip: String,
    val ctrlPort: Int,
    val udpPort: Int,
    val requiresPin: Boolean
)

class DiscoveryManager(context: Context) {
    private val appContext = context.applicationContext
    private val nsdManager = appContext.getSystemService(Context.NSD_SERVICE) as NsdManager
    private val wifiManager = appContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
    private var multicastLock: WifiManager.MulticastLock? = null
    private var discoveryListener: NsdManager.DiscoveryListener? = null

    private val _hosts = MutableStateFlow<List<DiscoveredHost>>(emptyList())
    val hosts: StateFlow<List<DiscoveredHost>> = _hosts

    private val hostMap = LinkedHashMap<String, DiscoveredHost>()

    fun start() {
        stop()
        try {
            multicastLock = wifiManager.createMulticastLock("aurora-link-mdns").apply {
                setReferenceCounted(false)
                acquire()
            }
        } catch (_: Throwable) {}

        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) {}
            override fun onDiscoveryStopped(serviceType: String) {}
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {}
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}

            override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                if (!serviceInfo.serviceType.contains("_aurora-audio")) return
                resolveService(serviceInfo)
            }

            override fun onServiceLost(serviceInfo: NsdServiceInfo) {
                synchronized(hostMap) {
                    if (hostMap.remove(serviceInfo.serviceName) != null) {
                        _hosts.value = hostMap.values.toList()
                    }
                }
            }
        }
        discoveryListener = listener
        try {
            nsdManager.discoverServices("_aurora-audio._tcp.", NsdManager.PROTOCOL_DNS_SD, listener)
        } catch (_: Throwable) {}
    }

    @Suppress("DEPRECATION")
    private fun resolveService(info: NsdServiceInfo) {
        try {
            nsdManager.resolveService(info, object : NsdManager.ResolveListener {
                override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {}

                override fun onServiceResolved(resolved: NsdServiceInfo) {
                    val hostAddr = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                        resolved.hostAddresses.firstOrNull { it is Inet4Address } ?: resolved.hostAddresses.firstOrNull()
                    } else {
                        resolved.host
                    }
                    val ip = hostAddr?.hostAddress ?: return
                    val attrs = resolved.attributes
                    val nameBytes = attrs["name"]
                    val displayName = if (nameBytes != null) String(nameBytes, Charsets.UTF_8) else resolved.serviceName
                    val udpPort = attrs["udp"]?.let { String(it, Charsets.UTF_8).toIntOrNull() } ?: 48723
                    val pinReq = attrs["pin"]?.let { String(it, Charsets.UTF_8) == "1" } ?: true

                    val entry = DiscoveredHost(
                        serviceName = resolved.serviceName,
                        displayName = displayName,
                        ip = ip,
                        ctrlPort = resolved.port,
                        udpPort = udpPort,
                        requiresPin = pinReq
                    )
                    synchronized(hostMap) {
                        hostMap[resolved.serviceName] = entry
                        _hosts.value = hostMap.values.toList()
                    }
                }
            })
        } catch (_: Throwable) {}
    }

    fun stop() {
        discoveryListener?.let {
            try {
                nsdManager.stopServiceDiscovery(it)
            } catch (_: Throwable) {}
        }
        discoveryListener = null
        try {
            if (multicastLock?.isHeld == true) {
                multicastLock?.release()
            }
        } catch (_: Throwable) {}
        multicastLock = null
    }
}

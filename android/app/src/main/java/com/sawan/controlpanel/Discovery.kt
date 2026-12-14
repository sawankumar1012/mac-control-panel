package com.sawan.controlpanel

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Handler
import android.os.Looper
import java.net.Inet4Address

/** Finds the Mac agent via mDNS (_ctrlpanel._tcp). Callbacks arrive on the main thread. */
class Discovery(ctx: Context, private val onFound: (name: String, host: String) -> Unit) {
    private val nsd = ctx.getSystemService(NsdManager::class.java)
    private val lock = ctx.applicationContext.getSystemService(WifiManager::class.java)
        .createMulticastLock("controlpanel-mdns").apply { setReferenceCounted(false) }
    private val main = Handler(Looper.getMainLooper())
    private var listener: NsdManager.DiscoveryListener? = null

    fun start() {
        if (listener != null) return
        lock.acquire()
        val l = object : NsdManager.DiscoveryListener {
            override fun onServiceFound(s: NsdServiceInfo) = resolve(s)
            override fun onServiceLost(s: NsdServiceInfo) {}
            override fun onDiscoveryStarted(type: String) {}
            override fun onDiscoveryStopped(type: String) {}
            override fun onStartDiscoveryFailed(type: String, code: Int) { main.post { listener = null } }
            override fun onStopDiscoveryFailed(type: String, code: Int) {}
        }
        listener = l
        runCatching { nsd.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, l) }
            .onFailure { listener = null }
    }

    fun stop() {
        listener?.let { runCatching { nsd.stopServiceDiscovery(it) } }
        listener = null
        if (lock.isHeld) lock.release()
    }

    // A fresh ResolveListener per call: NsdManager rejects a listener that is already in use.
    @Suppress("DEPRECATION")
    private fun resolve(s: NsdServiceInfo) {
        runCatching {
            nsd.resolveService(s, object : NsdManager.ResolveListener {
                override fun onResolveFailed(info: NsdServiceInfo, code: Int) {
                    // FAILURE_ALREADY_ACTIVE: another resolve is running; retry shortly.
                    if (code == NsdManager.FAILURE_ALREADY_ACTIVE) main.postDelayed({ resolve(s) }, 300)
                }

                override fun onServiceResolved(info: NsdServiceInfo) {
                    val addr = info.host ?: return
                    if (addr !is Inet4Address) return
                    main.post { onFound(info.serviceName, addr.hostAddress ?: return@post) }
                }
            })
        }
    }

    companion object {
        const val SERVICE_TYPE = "_ctrlpanel._tcp"
    }
}

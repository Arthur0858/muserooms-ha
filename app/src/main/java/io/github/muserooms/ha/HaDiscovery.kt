package io.github.muserooms.ha

import android.annotation.TargetApi
import android.content.Context
import android.net.ConnectivityManager
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import java.net.Inet4Address
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** One discovered Home Assistant instance on the local network. */
data class HaDiscovered(
    val name: String,
    val url: String,
    val version: String,
    val source: String,
)

/**
 * Pure parser and helper logic for Home Assistant LAN discovery (`_home-assistant._tcp`).
 * Has no Android framework dependencies.
 */
object HaDiscoveryParser {
    const val DEFAULT_MDNS_URL = "http://homeassistant.local:8123"
    const val SOURCE_MDNS = "mdns"

    /**
     * Converts a `_home-assistant._tcp` mDNS service record into a [HaDiscovered], or `null` when
     * no usable `http://` or `https://` URL can be formed.
     *
     * URL priority:
     * 1. TXT `internal_url`
     * 2. TXT `base_url`
     * 3. `"http://" + host + ":" + port` (IPv6 hosts are bracketed)
     */
    fun fromTxt(
        serviceName: String,
        host: String?,
        port: Int,
        txt: Map<String, ByteArray?>,
    ): HaDiscovered? {
        val internalUrl = txtString(txt, "internal_url")
        val baseUrl = txtString(txt, "base_url")
        val locationName = txtString(txt, "location_name")
        val version = txtString(txt, "version").orEmpty()

        val rawUrl = internalUrl ?: baseUrl ?: buildHostUrl(host, port) ?: return null
        val url = sanitizeHttpUrl(rawUrl) ?: return null

        val name = locationName ?: serviceName.trim().ifEmpty { url }
        return HaDiscovered(
            name = name,
            url = url,
            version = version,
            source = SOURCE_MDNS,
        )
    }

    /** Deduplicates discovered instances by URL (keeping the first entry) and sorts by name. */
    fun dedupe(items: List<HaDiscovered>): List<HaDiscovered> {
        val seen = HashSet<String>()
        val unique = mutableListOf<HaDiscovered>()
        for (item in items) {
            val key = item.url.trim().trimEnd('/').lowercase()
            if (key.isNotEmpty() && seen.add(key)) {
                unique += item
            }
        }
        return unique.sortedWith(
            compareBy<HaDiscovered>({ it.name.lowercase() }, { it.name }, { it.url }),
        )
    }

    /**
     * Returns common LAN fallback URLs when mDNS discovery finds nothing.
     * Includes `"http://<gateway>:8123"` only when [gatewayIpv4] is a valid non-zero IPv4 address.
     */
    fun manualCandidates(gatewayIpv4: String?): List<String> {
        val gw = gatewayIpv4?.trim().orEmpty()
        return if (isValidIpv4(gw)) {
            listOf(DEFAULT_MDNS_URL, "http://$gw:8123")
        } else {
            listOf(DEFAULT_MDNS_URL)
        }
    }

    internal fun isValidIpv4(raw: String): Boolean {
        if (raw.isEmpty() || raw == "0.0.0.0") return false
        val parts = raw.split('.')
        if (parts.size != 4) return false
        for (p in parts) {
            if (p.isEmpty() || p.length > 3 || !p.all { it in '0'..'9' }) return false
            val v = p.toIntOrNull() ?: return false
            if (v !in 0..255) return false
        }
        return true
    }

    private fun txtString(txt: Map<String, ByteArray?>, key: String): String? {
        val bytes = txt.entries.firstOrNull { it.key.equals(key, ignoreCase = true) }?.value ?: return null
        return String(bytes, Charsets.UTF_8).trim().takeIf { it.isNotEmpty() }
    }

    private fun buildHostUrl(host: String?, port: Int): String? {
        val rawHost = host?.trim().orEmpty()
        if (rawHost.isEmpty() || port !in 1..65535) return null
        // Strip IPv6 zone identifier if present (e.g. "fe80::1%wlan0").
        val cleanedHost = rawHost.substringBefore('%').trim()
        if (cleanedHost.isEmpty()) return null
        val formattedHost = if (cleanedHost.contains(':') &&
            !(cleanedHost.startsWith("[") && cleanedHost.endsWith("]"))
        ) {
            "[$cleanedHost]"
        } else {
            cleanedHost
        }
        return "http://$formattedHost:$port"
    }

    private fun sanitizeHttpUrl(raw: String): String? {
        val trimmed = raw.trim()
        val lower = trimmed.lowercase()
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) return null
        val scheme = trimmed.substringBefore("://").lowercase()
        val rest = trimmed.substringAfter("://").trimEnd('/')
        if (rest.isEmpty() || rest.startsWith('/') || rest.any { it.isWhitespace() }) return null
        return "$scheme://$rest"
    }
}

/**
 * Discovers Home Assistant instances on the local network via Android's [NsdManager]
 * (`_home-assistant._tcp`). Safe to call [stop] multiple times; automatically stops on timeout.
 */
class HaNsdDiscovery(context: Context) {
    private val appContext = context.applicationContext
    private val nsdManager = appContext.getSystemService(Context.NSD_SERVICE) as? NsdManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private val lock = Any()

    private var discoveryListener: NsdManager.DiscoveryListener? = null
    private var timeoutRunnable: Runnable? = null
    private var onFoundCallback: ((List<HaDiscovered>) -> Unit)? = null
    private var onDoneCallback: ((String?) -> Unit)? = null
    private val found = mutableListOf<HaDiscovered>()
    private val resolveQueue = ArrayDeque<NsdServiceInfo>()
    private var resolving = false
    private val activeInfoCallbacks = mutableListOf<Any>()
    private var callbackExecutor: Executor? = null
    private var stopped = false
    private val doneNotified = AtomicBoolean(false)

    fun start(
        timeoutMs: Long = DEFAULT_TIMEOUT_MS,
        onFound: (List<HaDiscovered>) -> Unit,
        onDone: (error: String?) -> Unit,
    ) {
        stop()
        val manager = nsdManager
        if (manager == null) {
            mainHandler.post { onDone("NSD service unavailable") }
            return
        }
        synchronized(lock) {
            stopped = false
            doneNotified.set(false)
            found.clear()
            resolveQueue.clear()
            resolving = false
            onFoundCallback = onFound
            onDoneCallback = onDone
        }

        val listener = object : NsdManager.DiscoveryListener {
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                finish(errorCodeToString(errorCode))
            }

            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {
                Log.w(TAG, "stopServiceDiscovery failed: ${errorCodeToString(errorCode)}")
            }

            override fun onDiscoveryStarted(serviceType: String) = Unit

            override fun onDiscoveryStopped(serviceType: String) = Unit

            override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    resolveApi34(manager, serviceInfo)
                } else {
                    enqueueResolveLegacy(manager, serviceInfo)
                }
            }

            override fun onServiceLost(serviceInfo: NsdServiceInfo) = Unit
        }

        val timeout = Runnable { finish(null) }
        synchronized(lock) {
            discoveryListener = listener
            timeoutRunnable = timeout
        }

        try {
            manager.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener)
            mainHandler.postDelayed(timeout, timeoutMs.coerceAtLeast(100L))
        } catch (e: Exception) {
            finish(e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName)
        }
    }

    /** Stops discovery and releases callbacks. Safe to call repeatedly. */
    fun stop() {
        val manager = nsdManager
        val listenerToStop: NsdManager.DiscoveryListener?
        val timeoutToCancel: Runnable?
        val callbacksToUnregister: List<Any>
        synchronized(lock) {
            stopped = true
            listenerToStop = discoveryListener
            discoveryListener = null
            timeoutToCancel = timeoutRunnable
            timeoutRunnable = null
            resolveQueue.clear()
            resolving = false
            callbacksToUnregister = activeInfoCallbacks.toList()
            activeInfoCallbacks.clear()
        }
        if (timeoutToCancel != null) {
            mainHandler.removeCallbacks(timeoutToCancel)
        }
        if (manager != null && listenerToStop != null) {
            try {
                manager.stopServiceDiscovery(listenerToStop)
            } catch (e: IllegalArgumentException) {
                Log.d(TAG, "stopServiceDiscovery skipped: ${e.message}")
            } catch (e: Exception) {
                Log.w(TAG, "stopServiceDiscovery error: ${e.message}")
            }
        }
        if (manager != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            unregisterAllApi34(manager, callbacksToUnregister)
        }
    }

    private fun finish(error: String?) {
        val cb = synchronized(lock) { onDoneCallback }
        stop()
        if (doneNotified.compareAndSet(false, true) && cb != null) {
            mainHandler.post { cb(error) }
        }
    }

    private fun recordDiscovered(item: HaDiscovered) {
        val snapshot: List<HaDiscovered>
        val cb: ((List<HaDiscovered>) -> Unit)?
        synchronized(lock) {
            if (stopped) return
            found += item
            snapshot = HaDiscoveryParser.dedupe(found)
            cb = onFoundCallback
        }
        if (cb != null) {
            mainHandler.post { cb(snapshot) }
        }
    }

    @TargetApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private fun resolveApi34(manager: NsdManager, serviceInfo: NsdServiceInfo) {
        val exec = synchronized(lock) {
            if (stopped) return
            callbackExecutor ?: Executors.newSingleThreadExecutor().also { callbackExecutor = it }
        }
        lateinit var callback: NsdManager.ServiceInfoCallback
        callback = object : NsdManager.ServiceInfoCallback {
            override fun onServiceInfoCallbackRegistrationFailed(errorCode: Int) {
                Log.w(TAG, "ServiceInfoCallback registration failed: ${errorCodeToString(errorCode)}")
                synchronized(lock) { activeInfoCallbacks.remove(callback) }
            }

            override fun onServiceUpdated(info: NsdServiceInfo) {
                val addresses = info.hostAddresses
                val preferredHost = (addresses.firstOrNull { it is Inet4Address } ?: addresses.firstOrNull())
                    ?.hostAddress
                val parsed = HaDiscoveryParser.fromTxt(
                    serviceName = info.serviceName,
                    host = preferredHost,
                    port = info.port,
                    txt = info.attributes,
                )
                if (parsed != null) {
                    recordDiscovered(parsed)
                    synchronized(lock) { activeInfoCallbacks.remove(callback) }
                    try {
                        manager.unregisterServiceInfoCallback(callback)
                    } catch (e: Exception) {
                        Log.d(TAG, "unregisterServiceInfoCallback skipped: ${e.message}")
                    }
                }
            }

            override fun onServiceLost() = Unit

            override fun onServiceInfoCallbackUnregistered() {
                synchronized(lock) { activeInfoCallbacks.remove(callback) }
            }
        }
        synchronized(lock) {
            if (stopped) return
            activeInfoCallbacks += callback
        }
        try {
            manager.registerServiceInfoCallback(serviceInfo, exec, callback)
        } catch (e: Exception) {
            Log.w(TAG, "registerServiceInfoCallback error: ${e.message}")
            synchronized(lock) { activeInfoCallbacks.remove(callback) }
        }
    }

    @TargetApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private fun unregisterAllApi34(manager: NsdManager, callbacks: List<Any>) {
        for (cb in callbacks) {
            val sic = cb as? NsdManager.ServiceInfoCallback ?: continue
            try {
                manager.unregisterServiceInfoCallback(sic)
            } catch (e: Exception) {
                Log.d(TAG, "unregisterServiceInfoCallback skipped: ${e.message}")
            }
        }
    }

    private fun enqueueResolveLegacy(manager: NsdManager, serviceInfo: NsdServiceInfo) {
        val startNow = synchronized(lock) {
            if (stopped) return
            resolveQueue.addLast(serviceInfo)
            if (!resolving) {
                resolving = true
                true
            } else {
                false
            }
        }
        if (startNow) {
            resolveNextLegacy(manager)
        }
    }

    @Suppress("DEPRECATION")
    private fun resolveNextLegacy(manager: NsdManager) {
        val next = synchronized(lock) {
            if (stopped || resolveQueue.isEmpty()) {
                resolving = false
                return
            }
            resolveQueue.removeFirst()
        }
        try {
            manager.resolveService(
                next,
                object : NsdManager.ResolveListener {
                    override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                        Log.w(TAG, "resolveService failed (${serviceInfo.serviceName}): ${errorCodeToString(errorCode)}")
                        resolveNextLegacy(manager)
                    }

                    override fun onServiceResolved(resolved: NsdServiceInfo) {
                        val parsed = HaDiscoveryParser.fromTxt(
                            serviceName = resolved.serviceName,
                            host = resolved.host?.hostAddress,
                            port = resolved.port,
                            txt = resolved.attributes,
                        )
                        if (parsed != null) {
                            recordDiscovered(parsed)
                        }
                        resolveNextLegacy(manager)
                    }
                },
            )
        } catch (e: Exception) {
            Log.w(TAG, "resolveService error: ${e.message}")
            resolveNextLegacy(manager)
        }
    }

    companion object {
        private const val TAG = "HaNsdDiscovery"
        const val SERVICE_TYPE = "_home-assistant._tcp"
        const val DEFAULT_TIMEOUT_MS = 6_000L

        fun errorCodeToString(errorCode: Int): String = when (errorCode) {
            NsdManager.FAILURE_ALREADY_ACTIVE -> "NSD already active ($errorCode)"
            NsdManager.FAILURE_INTERNAL_ERROR -> "NSD internal error ($errorCode)"
            NsdManager.FAILURE_MAX_LIMIT -> "NSD max limit reached ($errorCode)"
            else -> "NSD error ($errorCode)"
        }

        /** Best-effort lookup of the active network's default IPv4 gateway for fallback candidates. */
        fun gatewayIpv4(context: Context): String? {
            val appCtx = context.applicationContext
            val cm = appCtx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            if (cm != null) {
                try {
                    val props = cm.getLinkProperties(cm.activeNetwork)
                    val gw = props?.routes
                        ?.firstOrNull { it.isDefaultRoute && it.gateway is Inet4Address }
                        ?.gateway
                        ?.hostAddress
                    if (!gw.isNullOrBlank() && HaDiscoveryParser.isValidIpv4(gw)) {
                        return gw
                    }
                } catch (e: Exception) {
                    Log.d(TAG, "LinkProperties gateway lookup failed: ${e.message}")
                }
            }
            @Suppress("DEPRECATION")
            val wm = appCtx.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            if (wm != null) {
                try {
                    @Suppress("DEPRECATION")
                    val gwInt = wm.dhcpInfo?.gateway ?: 0
                    if (gwInt != 0) {
                        val ip = "${gwInt and 0xFF}.${(gwInt ushr 8) and 0xFF}.${(gwInt ushr 16) and 0xFF}.${(gwInt ushr 24) and 0xFF}"
                        if (HaDiscoveryParser.isValidIpv4(ip)) return ip
                    }
                } catch (e: Exception) {
                    Log.d(TAG, "WifiManager gateway lookup failed: ${e.message}")
                }
            }
            return null
        }
    }
}

package com.markedoe.ondo.diagnostics

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Debug
import android.os.PowerManager
import androidx.annotation.RequiresApi
import com.markedoe.ondo.BuildConfig
import com.markedoe.ondo.ui.tv.isTelevision
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** What Live diagnostics says of the device: never its name, its owner, its addresses or anything of the viewer's. */
object DeviceFacts {
    fun about(context: Context): Array<Pair<String, Any?>> = arrayOf(
        "app" to BuildConfig.VERSION_NAME,
        "versionCode" to BuildConfig.VERSION_CODE,
        "model" to "${Build.MANUFACTURER} ${Build.MODEL}",
        "android" to Build.VERSION.RELEASE,
        "sdk" to Build.VERSION.SDK_INT,
        "tv" to context.resources.configuration.isTelevision,
        "network" to Word(networkType(context)),
        "maxHeapMb" to Runtime.getRuntime().maxMemory() / MB,
    )

    fun memory(): Array<Pair<String, Any?>> {
        val runtime = Runtime.getRuntime()
        return arrayOf(
            "javaUsedMb" to (runtime.totalMemory() - runtime.freeMemory()) / MB,
            "javaMaxMb" to runtime.maxMemory() / MB,
            "nativeUsedMb" to Debug.getNativeHeapAllocatedSize() / MB,
            "nativeHeapMb" to Debug.getNativeHeapSize() / MB,
            // Since the app started: the difference between two lines is what happened between them.
            "gcCount" to collections("gc-count"),
            "gcMs" to collections("gc-time"),
            "gcBlockingCount" to collections("blocking-gc-count"),
            "gcBlockingMs" to collections("blocking-gc-time"),
        )
    }

    /** Android's own count of the garbage collections; null where it has none. */
    private fun collections(name: String): Long? = runCatching { Debug.getRuntimeStat("art.gc.$name")?.toLongOrNull() }.getOrNull()

    /** Android asks the app for memory (`ComponentCallbacks2`'s level; 80: low, the app may be stopped). */
    fun trimMemory(level: Int) = Diag.kept(DiagEvent.MEMORY_TRIM, "level" to level)

    /** The device's heat (`PowerManager`'s status: 0 none to 6 shutdown), now and at each change; Android 10 and later. */
    fun watchHeat(context: Context, sink: DiagnosticsSink): () -> Unit {
        val power = context.getSystemService(PowerManager::class.java)
        return if (power != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) watchHeat(power, sink) else ({})
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun watchHeat(power: PowerManager, sink: DiagnosticsSink): () -> Unit {
        val listener = PowerManager.OnThermalStatusChangedListener { status -> heat(sink, status) }
        return runCatching {
            power.addThermalStatusListener({ it.run() }, listener)
            val stop: () -> Unit = { runCatching { power.removeThermalStatusListener(listener) } }
            stop
        }.getOrDefault({})
    }

    internal fun heat(sink: DiagnosticsSink, status: Int) = sink.event(DiagEvent.THERMAL, "status" to status)

    /** "wifi", "ethernet", "cellular", "vpn", "other" or "none". */
    fun networkType(context: Context): String = runCatching {
        val connectivity = context.getSystemService(ConnectivityManager::class.java) ?: return "unknown"
        type(connectivity.getNetworkCapabilities(connectivity.activeNetwork ?: return "none"))
    }.getOrDefault("unknown")

    private fun type(capabilities: NetworkCapabilities?): String = when {
        capabilities == null -> "none"
        capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "ethernet"
        capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"
        capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "cellular"
        capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> "vpn"
        else -> "other"
    }

    /** The default network's changes, told to [sink] while a session runs; what it returns stops listening. */
    fun watchNetwork(context: Context, sink: DiagnosticsSink): () -> Unit {
        val connectivity = context.getSystemService(ConnectivityManager::class.java) ?: return {}
        val callback = networkCallback(sink)
        return runCatching {
            connectivity.registerDefaultNetworkCallback(callback)
            val stop: () -> Unit = { runCatching { connectivity.unregisterNetworkCallback(callback) } }
            stop
        }.getOrDefault({})
    }

    /** While the player is open ([scope]) and no session runs: the network and the memory, which a session says itself, are kept too. */
    fun keepWhilePlaying(context: Context, scope: CoroutineScope, record: PlaybackRecord) {
        val between = object : DiagnosticsSink {
            override val isOn: Boolean get() = !Diag.isOn

            override fun event(type: DiagEvent, vararg fields: Pair<String, Any?>) {
                if (isOn) record.event(type, *fields)
            }
        }
        scope.launch {
            val stop = watchNetwork(context, between)
            try {
                awaitCancellation()
            } finally {
                stop()
            }
        }
        scope.launch(Dispatchers.Default) {
            while (true) {
                if (between.isOn) between.event(DiagEvent.MEMORY, *memory())
                delay(DiagnosticsSession.MEMORY_PERIOD_MS)
            }
        }
    }

    /** What the default network's changes tell [sink]: its kind, whether it reaches the internet, its speed. */
    fun networkCallback(sink: DiagnosticsSink): ConnectivityManager.NetworkCallback =
        object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = sink.event(DiagEvent.NETWORK_AVAILABLE)

            override fun onLost(network: Network) = sink.event(DiagEvent.NETWORK_LOST)

            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                sink.event(
                    DiagEvent.NETWORK_CAPABILITIES,
                    // Not "type": that is the event's own name.
                    "network" to Word(type(capabilities)),
                    "validated" to capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED),
                    "downKbps" to capabilities.linkDownstreamBandwidthKbps,
                )
            }
        }

    private const val MB = 1024L * 1024L
}

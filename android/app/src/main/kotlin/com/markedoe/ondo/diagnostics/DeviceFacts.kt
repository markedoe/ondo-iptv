package com.markedoe.ondo.diagnostics

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Debug
import com.markedoe.ondo.BuildConfig
import com.markedoe.ondo.ui.tv.isTelevision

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
        )
    }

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

package com.example.myapplication.transcription

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities

enum class NetworkQuality {
    GOOD,
    WEAK,
    OFFLINE,
}

class NetworkQualityMonitor(
    context: Context,
) {
    private val connectivityManager =
        context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager

    fun currentQuality(): NetworkQuality {
        val network = connectivityManager.activeNetwork ?: return NetworkQuality.OFFLINE
        val capabilities = connectivityManager.getNetworkCapabilities(network)
            ?: return NetworkQuality.OFFLINE

        val hasInternet = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        if (!hasInternet) return NetworkQuality.OFFLINE

        val validated = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        if (!validated) return NetworkQuality.GOOD

        val downstream = capabilities.linkDownstreamBandwidthKbps
        val upstream = capabilities.linkUpstreamBandwidthKbps
        val cellular = capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)

        return when {
            downstream in 1 until 512 -> NetworkQuality.WEAK
            upstream in 1 until 128 -> NetworkQuality.WEAK
            cellular && downstream in 1 until 1_000 -> NetworkQuality.WEAK
            else -> NetworkQuality.GOOD
        }
    }
}

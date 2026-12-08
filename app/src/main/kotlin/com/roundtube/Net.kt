package com.roundtube

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import java.io.IOException

/** Whether the device has a network connection right now. */
object Net {
    /**
     * True with a network connected. That network may still have no internet
     * behind it, as with a phone hotspot that has run out of signal or data.
     */
    var online by mutableStateOf(true)
        private set

    private val changes = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /**
     * Fires when the connection may have become usable: a network came up, or
     * the system found internet behind one that was connected all along.
     */
    val connected: SharedFlow<Unit> = changes

    fun init(context: Context) {
        val manager = context.getSystemService(ConnectivityManager::class.java)
        online = manager.activeNetwork != null
        manager.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            private var validated = false

            override fun onAvailable(network: Network) {
                online = true
                validated = false
                changes.tryEmit(Unit)
            }

            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                val now = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                if (now && !validated) changes.tryEmit(Unit)
                validated = now
            }

            override fun onLost(network: Network) {
                online = false
            }
        })
    }
}

/**
 * True when this failure comes from the connection rather than from YouTube or
 * the app. Every failed request counts, whatever its kind: with a network that
 * has no internet behind it, requests fail in many different ways.
 */
fun Throwable.isOffline(): Boolean = !Net.online || generateSequence(this) { it.cause }.any { it is IOException }

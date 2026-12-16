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
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.ResponseBody
import okio.Buffer
import okio.ForwardingSource
import okio.buffer
import java.io.IOException

/** Whether the app may use the internet right now, and the client that every request goes through. */
object Net {
    private var hasNetwork by mutableStateOf(true)

    /**
     * True with a network connected and offline mode off. That network may
     * still have no internet behind it, as with a phone hotspot that has run
     * out of signal or data.
     */
    val online get() = hasNetwork && !Store.offlineMode

    /**
     * The client for every request, as it is or as the base of another one. In
     * offline mode it fails them all, the ones under way as well, so that no
     * part of the app uses data by mistake.
     */
    val client: OkHttpClient = OkHttpClient.Builder()
        .addInterceptor(Interceptor { chain ->
            refuseInOfflineMode()
            val response = chain.proceed(chain.request())
            response.newBuilder().body(Guarded(response.body)).build()
        })
        .build()

    private val changes = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /**
     * Fires when the connection may have become usable: a network came up, or
     * the system found internet behind one that was connected all along.
     */
    val connected: SharedFlow<Unit> = changes

    fun init(context: Context) {
        val manager = context.getSystemService(ConnectivityManager::class.java)
        hasNetwork = manager.activeNetwork != null
        manager.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            private var validated = false

            override fun onAvailable(network: Network) {
                hasNetwork = true
                validated = false
                changes.tryEmit(Unit)
            }

            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                val now = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                if (now && !validated) changes.tryEmit(Unit)
                validated = now
            }

            override fun onLost(network: Network) {
                hasNetwork = false
            }
        })
    }

    /** Offline mode went off: what waited for the connection may go on. */
    fun offlineModeEnded() {
        changes.tryEmit(Unit)
    }

    /** Throws in offline mode. For whatever reads from the internet without [client]. */
    fun refuseInOfflineMode() {
        if (Store.offlineMode) throw IOException("Offline mode is on")
    }

    /** A response that breaks off when offline mode comes on while it is read. */
    private class Guarded(private val body: ResponseBody) : ResponseBody() {
        private val source = object : ForwardingSource(body.source()) {
            override fun read(sink: Buffer, byteCount: Long): Long {
                refuseInOfflineMode()
                return super.read(sink, byteCount)
            }
        }.buffer()

        override fun contentType() = body.contentType()
        override fun contentLength() = body.contentLength()
        override fun source() = source
    }
}

/**
 * True when this failure comes from the connection rather than from YouTube or
 * the app. Every failed request counts, whatever its kind: with a network that
 * has no internet behind it, requests fail in many different ways.
 */
fun Throwable.isOffline(): Boolean = !Net.online || generateSequence(this) { it.cause }.any { it is IOException }

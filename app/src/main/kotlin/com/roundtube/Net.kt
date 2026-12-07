package com.roundtube

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

/** Whether the device has a network connection right now. */
object Net {
    var online by mutableStateOf(true)
        private set

    fun init(context: Context) {
        val manager = context.getSystemService(ConnectivityManager::class.java)
        online = manager.activeNetwork != null
        manager.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                online = true
            }

            override fun onLost(network: Network) {
                online = false
            }
        })
    }
}

/** True when this failure comes from having no connection rather than from YouTube or the app. */
fun Throwable.isOffline(): Boolean = !Net.online || generateSequence(this) { it.cause }.any {
    it is UnknownHostException || it is ConnectException ||
        it is NoRouteToHostException || it is SocketTimeoutException
}

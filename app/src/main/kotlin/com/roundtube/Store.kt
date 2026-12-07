package com.roundtube

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import org.json.JSONArray
import org.json.JSONObject

/**
 * Everything kept on the device: watch history, saved videos, subscriptions
 * and settings. There is no Google account, so none of it syncs with YouTube.
 */
object Store {
    private const val HISTORY_LIMIT = 200
    private lateinit var prefs: SharedPreferences

    val history = mutableStateListOf<Video>()
    val saved = mutableStateListOf<Video>()
    val subscriptions = mutableStateListOf<Channel>()

    var maxHeight by mutableIntStateOf(720)
        private set
    var autoplay by mutableStateOf(true)
        private set

    fun init(context: Context) {
        prefs = context.getSharedPreferences("store", Context.MODE_PRIVATE)
        history += read("history", ::video)
        saved += read("saved", ::video)
        subscriptions += read("subscriptions", ::channel)
        maxHeight = prefs.getInt("maxHeight", 720)
        autoplay = prefs.getBoolean("autoplay", true)
    }

    fun changeMaxHeight(height: Int) {
        maxHeight = height
        prefs.edit().putInt("maxHeight", height).apply()
    }

    fun changeAutoplay(on: Boolean) {
        autoplay = on
        prefs.edit().putBoolean("autoplay", on).apply()
    }

    fun addHistory(video: Video) {
        history.removeAll { it.url == video.url }
        history.add(0, video)
        while (history.size > HISTORY_LIMIT) history.removeAt(history.lastIndex)
        write("history", history, ::json)
    }

    fun clearHistory() {
        history.clear()
        write("history", history, ::json)
    }

    fun isSaved(url: String) = saved.any { it.url == url }

    fun toggleSaved(video: Video) {
        if (!saved.removeAll { it.url == video.url }) saved.add(0, video)
        write("saved", saved, ::json)
    }

    fun isSubscribed(url: String) = subscriptions.any { it.url == url }

    fun toggleSubscribed(channel: Channel) {
        if (!subscriptions.removeAll { it.url == channel.url }) subscriptions.add(0, channel)
        write("subscriptions", subscriptions, ::json)
    }

    private fun <T> read(key: String, parse: (JSONObject) -> T): List<T> = runCatching {
        val array = JSONArray(prefs.getString(key, "[]"))
        List(array.length()) { parse(array.getJSONObject(it)) }
    }.getOrDefault(emptyList())

    private fun <T> write(key: String, list: SnapshotStateList<T>, toJson: (T) -> JSONObject) {
        val array = JSONArray()
        list.forEach { array.put(toJson(it)) }
        prefs.edit().putString(key, array.toString()).apply()
    }

    private fun json(v: Video) = JSONObject()
        .put("url", v.url).put("title", v.title).put("uploader", v.uploader)
        .putOpt("uploaderUrl", v.uploaderUrl).put("duration", v.durationSec).putOpt("thumbnail", v.thumbnail)

    private fun video(o: JSONObject) = Video(
        o.getString("url"), o.optString("title"), o.optString("uploader"),
        o.optString("uploaderUrl").ifEmpty { null }, o.optLong("duration"),
        o.optString("thumbnail").ifEmpty { null },
    )

    private fun json(c: Channel) = JSONObject()
        .put("url", c.url).put("title", c.title).putOpt("thumbnail", c.thumbnail)

    private fun channel(o: JSONObject) =
        Channel(o.getString("url"), o.optString("title"), o.optString("thumbnail").ifEmpty { null })
}

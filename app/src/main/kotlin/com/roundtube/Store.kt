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
 * Everything kept on the device: watch history, saved videos, subscriptions,
 * earlier searches and settings. There is no Google account, so none of it syncs with YouTube.
 */
object Store {
    private const val HISTORY_LIMIT = 200
    private const val POSITION_LIMIT = 300
    private const val SEARCH_LIMIT = 30

    /** A video stopped this close to its start or its end starts from the beginning next time. */
    private const val START_MARGIN_MS = 5_000L
    private const val END_MARGIN_MS = 10_000L
    private lateinit var prefs: SharedPreferences

    val history = mutableStateListOf<Video>()
    val saved = mutableStateListOf<Video>()
    val subscriptions = mutableStateListOf<Channel>()

    /** What was searched for, the latest first. */
    val searches = mutableStateListOf<String>()

    var maxHeight by mutableIntStateOf(720)
        private set
    var autoplay by mutableStateOf(true)
        private set

    /** Pause while a phone call or the voice assistant has the sound. */
    var pauseForCalls by mutableStateOf(true)
        private set

    /** Use no internet at all: only downloads play, and nothing is loaded. */
    var offlineMode by mutableStateOf(false)
        private set

    /** Where each unfinished video stopped, in milliseconds, by video URL; the latest last. */
    private var positions by mutableStateOf<Map<String, Long>>(emptyMap())

    fun init(context: Context) {
        prefs = context.getSharedPreferences("store", Context.MODE_PRIVATE)
        history += read("history", ::video)
        saved += read("saved", ::video)
        subscriptions += read("subscriptions", ::channel)
        searches += runCatching {
            val array = JSONArray(prefs.getString("searches", "[]"))
            List(array.length()) { array.getString(it) }
        }.getOrDefault(emptyList())
        maxHeight = prefs.getInt("maxHeight", 720)
        autoplay = prefs.getBoolean("autoplay", true)
        pauseForCalls = prefs.getBoolean("pauseForCalls", true)
        offlineMode = prefs.getBoolean("offlineMode", false)
        positions = runCatching {
            val saved = JSONObject(prefs.getString("positions", null) ?: "{}")
            LinkedHashMap<String, Long>().apply { saved.keys().forEach { put(it, saved.getLong(it)) } }
        }.getOrDefault(emptyMap())
    }

    fun changeMaxHeight(height: Int) {
        maxHeight = height
        prefs.edit().putInt("maxHeight", height).apply()
    }

    fun changeAutoplay(on: Boolean) {
        autoplay = on
        prefs.edit().putBoolean("autoplay", on).apply()
    }

    fun changePauseForCalls(on: Boolean) {
        pauseForCalls = on
        prefs.edit().putBoolean("pauseForCalls", on).apply()
    }

    fun changeOfflineMode(on: Boolean) {
        offlineMode = on
        prefs.edit().putBoolean("offlineMode", on).apply()
        if (!on) Net.offlineModeEnded()
    }

    /** Where to start [url]: the point it was last left at, or 0. */
    fun position(url: String): Long = positions[url] ?: 0

    /** How much of [video] has been watched, from 0 to 1. */
    fun watched(video: Video): Float {
        if (video.durationSec <= 0) return 0f
        return (position(video.url) / (video.durationSec * 1000f)).coerceIn(0f, 1f)
    }

    /** Remembers that [url] was left at [positionMs], or forgets it when the video is as good as over. */
    fun savePosition(url: String, positionMs: Long, durationMs: Long) {
        val keep = positionMs.takeIf { it >= START_MARGIN_MS && it < durationMs - END_MARGIN_MS }
        if (positions[url] == keep) return
        val changed = LinkedHashMap(positions)
        changed.remove(url)
        if (keep != null) changed[url] = keep
        while (changed.size > POSITION_LIMIT) changed.remove(changed.keys.first())
        positions = changed
        prefs.edit().putString("positions", JSONObject(changed as Map<*, *>).toString()).apply()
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

    fun addSearch(query: String) {
        searches.removeAll { it.equals(query, ignoreCase = true) }
        searches.add(0, query)
        while (searches.size > SEARCH_LIMIT) searches.removeAt(searches.lastIndex)
        writeSearches()
    }

    fun removeSearch(query: String) {
        searches.remove(query)
        writeSearches()
    }

    fun clearSearches() {
        searches.clear()
        writeSearches()
    }

    private fun writeSearches() = prefs.edit().putString("searches", JSONArray(searches.toList()).toString()).apply()

    /** Subscribes to those of [channels] that are not subscribed to yet, and returns how many they were. */
    fun addSubscriptions(channels: List<Channel>): Int {
        val added = channels.filter { !isSubscribed(it.url) }
        if (added.isEmpty()) return 0
        subscriptions.addAll(added)
        write("subscriptions", subscriptions, ::json)
        return added.size
    }

    /** Takes over the name and the picture that YouTube has for the subscribed channel at [url]. */
    fun updateSubscription(url: String, current: Channel) {
        val at = subscriptions.indexOfFirst { it.url == url }
        if (at < 0) return
        subscriptions[at] = subscriptions[at].copy(title = current.title, thumbnail = current.thumbnail)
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

    fun json(v: Video): JSONObject = JSONObject()
        .put("url", v.url).put("title", v.title).put("uploader", v.uploader)
        .putOpt("uploaderUrl", v.uploaderUrl).put("duration", v.durationSec).putOpt("thumbnail", v.thumbnail)

    fun video(o: JSONObject) = Video(
        o.getString("url"), o.optString("title"), o.optString("uploader"),
        o.optString("uploaderUrl").ifEmpty { null }, o.optLong("duration"),
        o.optString("thumbnail").ifEmpty { null },
    )

    private fun json(c: Channel) = JSONObject()
        .put("url", c.url).put("title", c.title).putOpt("thumbnail", c.thumbnail)

    private fun channel(o: JSONObject) =
        Channel(o.getString("url"), o.optString("title"), o.optString("thumbnail").ifEmpty { null })
}

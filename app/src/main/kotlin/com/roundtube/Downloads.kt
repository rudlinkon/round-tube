package com.roundtube

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

enum class DownloadStatus { QUEUED, RUNNING, DONE, FAILED }

/** A video kept on the device as a picture file and, usually, a separate sound file. */
class Download(
    val video: Video,
    val dir: File,
    status: DownloadStatus,
    /** Which streams the files hold; a retry may only continue files of the same streams. */
    var streamKey: String?,
    var hasAudio: Boolean,
    /** The subtitles kept with the video; each [Subtitle.url] points at a file in [dir]. */
    var subtitles: List<Subtitle> = emptyList(),
) {
    var status by mutableStateOf(status)
    var progress by mutableFloatStateOf(if (status == DownloadStatus.DONE) 1f else 0f)
    var error by mutableStateOf<String?>(null)

    /** True while a missing connection holds the download up; it carries on by itself. */
    var waiting by mutableStateOf(false)

    /** Bytes the files take up on the device. */
    var bytes by mutableLongStateOf(0L)
        private set

    @Volatile
    var removed = false

    val videoFile get() = File(dir, "video")
    val audioFile get() = File(dir, "audio")

    /** Looks at the files again to bring [bytes] up to date. */
    fun measure() {
        bytes = dir.listFiles()?.sumOf { it.length() } ?: 0L
    }
}

/** Videos saved for watching without internet. Main thread only, except where noted. */
object Downloads {
    /** YouTube slows a download down unless it is asked for in pieces of about this size. */
    private const val CHUNK = 8L * 1024 * 1024
    private const val CHUNK_ATTEMPTS = 4
    private const val RETRY_PAUSE_MS = 3000L

    private lateinit var prefs: SharedPreferences
    private lateinit var storage: File
    private val client = Net.client

    val items = mutableStateListOf<Download>()

    /** Bytes still free where the downloads are kept. */
    val freeBytes get() = storage.usableSpace

    private val root get() = File(storage, "downloads")

    fun init(context: Context) {
        prefs = context.getSharedPreferences("downloads", Context.MODE_PRIVATE)
        storage = context.getExternalFilesDir(null) ?: context.filesDir
        runCatching {
            val array = JSONArray(prefs.getString("items", "[]"))
            for (i in 0 until array.length()) {
                val o = array.getJSONObject(i)
                val done = o.optBoolean("done")
                val subtitles = o.optJSONArray("subtitles") ?: JSONArray()
                items += Download(
                    Store.video(o.getJSONObject("video")), File(o.getString("dir")),
                    // Anything unfinished was cut off when the app last stopped.
                    if (done) DownloadStatus.DONE else DownloadStatus.FAILED,
                    o.optString("streamKey").ifEmpty { null }, o.optBoolean("hasAudio"),
                    List(subtitles.length()) { subtitles.getJSONObject(it) }.map {
                        Subtitle(it.getString("url"), it.getString("mimeType"), it.getString("label"), it.getString("language"))
                    },
                ).also {
                    if (!done) it.error = "Interrupted"
                    it.measure()
                }
            }
        }
    }

    fun find(url: String): Download? = items.firstOrNull { it.video.url == url }

    /** The download of [url], if it is complete and can be played offline. */
    fun ready(url: String): Download? = find(url)?.takeIf { it.status == DownloadStatus.DONE }

    /** Queues [video], or queues it again after a failure, and starts the download service. */
    fun start(context: Context, video: Video) {
        val existing = find(video.url)
        when {
            existing == null -> items.add(
                0,
                Download(video, File(root, video.url.hashCode().toUInt().toString(16)), DownloadStatus.QUEUED, null, false),
            )
            existing.status == DownloadStatus.FAILED -> {
                existing.status = DownloadStatus.QUEUED
                existing.error = null
            }
            else -> return
        }
        save()
        ContextCompat.startForegroundService(context, Intent(context, DownloadService::class.java))
    }

    fun remove(download: Download) {
        download.removed = true
        items.remove(download)
        download.dir.deleteRecursively()
        save()
    }

    /** Downloads everything queued, one video at a time. */
    suspend fun runQueue() {
        while (true) {
            val next = items.firstOrNull { it.status == DownloadStatus.QUEUED } ?: return
            next.status = DownloadStatus.RUNNING
            try {
                val streams = streamsOf(next)
                if (streams.isHls) error("Live streams cannot be downloaded")
                if (next.streamKey != streams.key) next.dir.deleteRecursively()
                next.streamKey = streams.key
                next.hasAudio = streams.audioUrl != null
                save()
                withContext(Dispatchers.IO) {
                    next.dir.mkdirs()
                    next.subtitles = fetchSubtitles(streams.subtitles, next.dir)
                    // Sound first: it is small, so the bar can follow the picture alone.
                    streams.audioUrl?.let { fetch(it, next.audioFile, next) { _, _ -> } }
                    var measured = 0L
                    fetch(streams.videoUrl, next.videoFile, next) { done, total ->
                        next.progress = done.toFloat() / total
                        val now = SystemClock.elapsedRealtime()
                        if (now - measured > 1000) {
                            measured = now
                            next.measure()
                        }
                    }
                    next.measure()
                }
                next.progress = 1f
                next.status = DownloadStatus.DONE
            } catch (e: CancellationException) {
                next.status = DownloadStatus.FAILED
                next.error = "Interrupted"
                throw e
            } catch (e: Exception) {
                next.status = DownloadStatus.FAILED
                next.error = e.message ?: e.toString()
            }
            next.waiting = false
            if (next.removed) next.dir.deleteRecursively() else save()
        }
    }

    /** Looks up the streams of [download], waiting for as long as there is no connection. */
    private suspend fun streamsOf(download: Download): Streams {
        while (true) {
            try {
                val streams = withContext(Dispatchers.IO) { YouTube.resolve(download.video.url, Store.maxHeight).streams }
                download.waiting = false
                return streams
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (download.removed || !e.isOffline()) throw e
                download.waiting = true
                delay(RETRY_PAUSE_MS)
            }
        }
    }

    /**
     * Saves [subtitles] as files in [dir] and returns them pointing at those
     * files. One that fails is left out: the video is worth having without it.
     * Runs on a background thread.
     */
    private fun fetchSubtitles(subtitles: List<Subtitle>, dir: File): List<Subtitle> =
        subtitles.mapIndexedNotNull { i, subtitle ->
            runCatching {
                val file = File(dir, "subtitle$i")
                client.newCall(Request.Builder().url(subtitle.url).build()).execute().use { response ->
                    if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
                    file.writeBytes(response.body.bytes())
                }
                if (file.length() == 0L) error("Empty subtitle")
                subtitle.copy(url = Uri.fromFile(file).toString())
            }.getOrNull()
        }

    /** The server answered, but not with the file. */
    private class Refused(message: String) : IOException(message)

    /**
     * Writes [url] to [file], continuing after whatever [file] already holds.
     * Runs on a background thread.
     */
    private suspend fun fetch(url: String, file: File, download: Download, onBytes: (Long, Long) -> Unit) {
        RandomAccessFile(file, "rw").use { out ->
            var position = out.length()
            var total = -1L
            var refusals = 0
            val buffer = ByteArray(64 * 1024)
            while (total < 0 || position < total) {
                if (download.removed) throw IOException("Removed")
                currentCoroutineContext().ensureActive()
                val request = Request.Builder().url(url)
                    .header("Range", "bytes=$position-${position + CHUNK - 1}").build()
                try {
                    client.newCall(request).execute().use { response ->
                        if (response.code == 416) return // nothing left: the file was already complete
                        if (!response.isSuccessful) throw Refused("HTTP ${response.code}")
                        if (response.code == 200) {
                            // The server ignored the range and is sending the whole file.
                            position = 0
                            total = response.body.contentLength()
                        } else {
                            total = response.header("Content-Range")?.substringAfter('/')?.toLongOrNull()
                                ?: throw Refused("No file size from server")
                        }
                        out.seek(position)
                        out.setLength(position)
                        val input = response.body.byteStream()
                        while (true) {
                            if (download.removed) throw IOException("Removed")
                            val read = input.read(buffer)
                            if (read < 0) break
                            out.write(buffer, 0, read)
                            position += read
                            refusals = 0
                            if (download.waiting) download.waiting = false
                            if (total > 0) onBytes(position, total)
                        }
                        if (response.code == 200) return
                    }
                } catch (e: IOException) {
                    // A car loses signal often: wait for as long as it takes, then carry on
                    // from where it stopped. A server that keeps refusing is given up on.
                    if (download.removed || (e is Refused && ++refusals >= CHUNK_ATTEMPTS)) throw e
                    if (e !is Refused) download.waiting = true
                    delay(RETRY_PAUSE_MS)
                }
            }
        }
    }

    private fun save() {
        val array = JSONArray()
        items.forEach { download ->
            val subtitles = JSONArray()
            download.subtitles.forEach {
                subtitles.put(
                    JSONObject().put("url", it.url).put("mimeType", it.mimeType)
                        .put("label", it.label).put("language", it.language),
                )
            }
            array.put(
                JSONObject().put("video", Store.json(download.video)).put("dir", download.dir.path)
                    .put("done", download.status == DownloadStatus.DONE)
                    .putOpt("streamKey", download.streamKey).put("hasAudio", download.hasAudio)
                    .put("subtitles", subtitles),
            )
        }
        prefs.edit().putString("items", array.toString()).apply()
    }
}

/** Keeps downloads running, with a progress notification, while another app is in front. */
class DownloadService : Service() {
    private val scope = MainScope()
    private var job: Job? = null

    /** What the notification says about the download that is running. */
    private data class Shown(val title: String, val percent: Int, val waiting: Boolean)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val notifications = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26) {
            notifications.createNotificationChannel(
                NotificationChannel(CHANNEL, "Downloads", NotificationManager.IMPORTANCE_LOW),
            )
        }
        ServiceCompat.startForeground(
            this, NOTIFICATION_ID, notification(null),
            if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0,
        )
        if (job == null) {
            job = scope.launch {
                // The notification follows the running download, at most twice a second.
                val showing = launch {
                    snapshotFlow {
                        Downloads.items.firstOrNull { it.status == DownloadStatus.RUNNING }
                            ?.let { Shown(it.video.title, (it.progress * 100).toInt(), it.waiting) }
                    }.conflate().collect {
                        notifications.notify(NOTIFICATION_ID, notification(it))
                        delay(500)
                    }
                }
                Downloads.runQueue()
                showing.cancel()
                job = null
                ServiceCompat.stopForeground(this@DownloadService, ServiceCompat.STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun notification(shown: Shown?): Notification = NotificationCompat.Builder(this, CHANNEL)
        .setSmallIcon(R.drawable.ic_launcher)
        .setContentTitle(shown?.title ?: "Downloading")
        .setContentText(
            when {
                Store.offlineMode -> "Paused in offline mode"
                shown?.waiting == true -> "Waiting for a connection"
                else -> null
            },
        )
        .setProgress(100, shown?.percent ?: 0, shown == null)
        .setOngoing(true)
        .setOnlyAlertOnce(true)
        .build()

    private companion object {
        const val CHANNEL = "downloads"
        const val NOTIFICATION_ID = 2001
    }
}

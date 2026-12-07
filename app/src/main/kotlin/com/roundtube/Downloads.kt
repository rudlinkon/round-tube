package com.roundtube

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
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
) {
    var status by mutableStateOf(status)
    var progress by mutableFloatStateOf(if (status == DownloadStatus.DONE) 1f else 0f)
    var error by mutableStateOf<String?>(null)

    @Volatile
    var removed = false

    val videoFile get() = File(dir, "video")
    val audioFile get() = File(dir, "audio")
}

/** Videos saved for watching without internet. Main thread only, except where noted. */
object Downloads {
    /** YouTube slows a download down unless it is asked for in pieces of about this size. */
    private const val CHUNK = 8L * 1024 * 1024
    private const val CHUNK_ATTEMPTS = 4

    private lateinit var prefs: SharedPreferences
    private lateinit var root: File
    private val client = OkHttpClient()

    val items = mutableStateListOf<Download>()

    fun init(context: Context) {
        prefs = context.getSharedPreferences("downloads", Context.MODE_PRIVATE)
        root = File(context.getExternalFilesDir(null) ?: context.filesDir, "downloads")
        runCatching {
            val array = JSONArray(prefs.getString("items", "[]"))
            for (i in 0 until array.length()) {
                val o = array.getJSONObject(i)
                val done = o.optBoolean("done")
                items += Download(
                    Store.video(o.getJSONObject("video")), File(o.getString("dir")),
                    // Anything unfinished was cut off when the app last stopped.
                    if (done) DownloadStatus.DONE else DownloadStatus.FAILED,
                    o.optString("streamKey").ifEmpty { null }, o.optBoolean("hasAudio"),
                ).also { if (!done) it.error = "Interrupted" }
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

    /** Downloads everything queued, one video at a time. [onProgress] runs on the main thread. */
    suspend fun runQueue(onProgress: (Download) -> Unit) {
        while (true) {
            val next = items.firstOrNull { it.status == DownloadStatus.QUEUED } ?: return
            next.status = DownloadStatus.RUNNING
            onProgress(next)
            try {
                val streams = withContext(Dispatchers.IO) { YouTube.resolve(next.video.url, Store.maxHeight).streams }
                if (streams.isHls) error("Live streams cannot be downloaded")
                if (next.streamKey != streams.key) next.dir.deleteRecursively()
                next.streamKey = streams.key
                next.hasAudio = streams.audioUrl != null
                save()
                var lastShown = 0L
                withContext(Dispatchers.IO) {
                    next.dir.mkdirs()
                    // Sound first: it is small, so the bar below can follow the picture alone.
                    streams.audioUrl?.let { fetch(it, next.audioFile, next) { _, _ -> } }
                    fetch(streams.videoUrl, next.videoFile, next) { done, total ->
                        next.progress = done.toFloat() / total
                        val now = System.currentTimeMillis()
                        if (now - lastShown > 1000) {
                            lastShown = now
                            launch(Dispatchers.Main) { onProgress(next) }
                        }
                    }
                }
                next.progress = 1f
                next.status = DownloadStatus.DONE
            } catch (e: Exception) {
                next.status = DownloadStatus.FAILED
                next.error = e.message ?: e.toString()
            }
            if (next.removed) next.dir.deleteRecursively() else save()
        }
    }

    /**
     * Writes [url] to [file], continuing after whatever [file] already holds.
     * Runs on a background thread.
     */
    private fun fetch(url: String, file: File, download: Download, onBytes: (Long, Long) -> Unit) {
        RandomAccessFile(file, "rw").use { out ->
            var position = out.length()
            var total = -1L
            var failures = 0
            val buffer = ByteArray(64 * 1024)
            while (total < 0 || position < total) {
                if (download.removed) throw IOException("Removed")
                val request = Request.Builder().url(url)
                    .header("Range", "bytes=$position-${position + CHUNK - 1}").build()
                try {
                    client.newCall(request).execute().use { response ->
                        if (response.code == 416) return // nothing left: the file was already complete
                        if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
                        if (response.code == 200) {
                            // The server ignored the range and is sending the whole file.
                            position = 0
                            total = response.body.contentLength()
                        } else {
                            total = response.header("Content-Range")?.substringAfter('/')?.toLongOrNull()
                                ?: throw IOException("No file size from server")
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
                            failures = 0
                            if (total > 0) onBytes(position, total)
                        }
                        if (response.code == 200) return
                    }
                } catch (e: IOException) {
                    // A car loses signal often; wait and carry on from where it stopped.
                    if (download.removed || ++failures >= CHUNK_ATTEMPTS) throw e
                    Thread.sleep(3000)
                }
            }
        }
    }

    private fun save() {
        val array = JSONArray()
        items.forEach {
            array.put(
                JSONObject().put("video", Store.json(it.video)).put("dir", it.dir.path)
                    .put("done", it.status == DownloadStatus.DONE)
                    .putOpt("streamKey", it.streamKey).put("hasAudio", it.hasAudio),
            )
        }
        prefs.edit().putString("items", array.toString()).apply()
    }
}

/** Keeps downloads running, with a progress notification, while another app is in front. */
class DownloadService : Service() {
    private val scope = MainScope()
    private var job: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (Build.VERSION.SDK_INT >= 26) {
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(CHANNEL, "Downloads", NotificationManager.IMPORTANCE_LOW),
            )
        }
        ServiceCompat.startForeground(
            this, NOTIFICATION_ID, notification(null),
            if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0,
        )
        if (job == null) {
            job = scope.launch {
                Downloads.runQueue { download ->
                    getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification(download))
                }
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

    private fun notification(download: Download?): Notification = NotificationCompat.Builder(this, CHANNEL)
        .setSmallIcon(R.drawable.ic_launcher)
        .setContentTitle(download?.video?.title ?: "Downloading")
        .setProgress(100, ((download?.progress ?: 0f) * 100).toInt(), download == null)
        .setOngoing(true)
        .setOnlyAlertOnce(true)
        .build()

    private companion object {
        const val CHANNEL = "downloads"
        const val NOTIFICATION_ID = 2001
    }
}

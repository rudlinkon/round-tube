package com.roundtube

import android.app.PendingIntent
import android.content.Intent
import android.net.Uri
import androidx.annotation.OptIn
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Proxy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * What is playing and what comes next, shared by the UI and [PlaybackService]
 * (both live in one process). Main thread only.
 */
object Playback {
    var queue by mutableStateOf(emptyList<Video>())
        internal set
    var index by mutableIntStateOf(-1)
        internal set
    var details by mutableStateOf<Details?>(null)
        internal set
    var loading by mutableStateOf(false)
        internal set
    var error by mutableStateOf<String?>(null)
        internal set

    internal var service: PlaybackService? = null

    /** Replaces the queue with [videos] and starts the one at [at]. */
    fun play(videos: List<Video>, at: Int = 0) {
        val service = service ?: run { error = "Player is not ready yet"; return }
        queue = videos
        service.playAt(at)
    }

    fun play(video: Video) = play(listOf(video))

    fun jumpTo(position: Int) {
        service?.playAt(position)
    }

    /** Stops playback and removes the video, so the app looks as it did on launch. */
    fun close() {
        service?.close()
    }

    /** Loads the current video again, for example after a quality change, keeping the position. */
    fun reload() {
        service?.reload()
    }
}

/**
 * Owns the player. Because it is a foreground service, playback keeps going
 * when another app (reverse camera, 360 view, maps) takes the screen. It also
 * picks the next video itself, so the queue advances without the activity.
 */
@OptIn(UnstableApi::class)
class PlaybackService : MediaSessionService() {
    private val scope = MainScope()
    private lateinit var player: ExoPlayer
    private var session: MediaSession? = null
    private var loadJob: Job? = null

    /**
     * Failed attempts on the current video. Stream URLs expire after a few
     * hours and decoders occasionally trip; a fresh lookup fixes both.
     */
    private var failures = 0

    override fun onCreate() {
        super.onCreate()
        player = ExoPlayer.Builder(this)
            .setMediaSourceFactory(SeparateAudioFactory(DefaultMediaSourceFactory(this)))
            // handleAudioFocus = false: do not pause when another app (such as
            // the camera app) asks for audio focus.
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                    .build(),
                false,
            )
            .setWakeMode(C.WAKE_MODE_NETWORK)
            // One step of the rewind and forward buttons, and of a double tap on the picture.
            .setSeekBackIncrementMs(SEEK_STEP_MS)
            .setSeekForwardIncrementMs(SEEK_STEP_MS)
            .build()
        player.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_READY) failures = 0
                if (state == Player.STATE_ENDED) next()
            }

            override fun onPlayerError(e: PlaybackException) {
                if (failures < MAX_RETRIES && Playback.index >= 0) {
                    failures++
                    playAt(Playback.index, player.currentPosition, isRetry = true)
                } else {
                    Playback.error = if (Net.online) "Playback stopped (${e.errorCodeName})." else "Connection lost."
                }
            }
        })

        val openApp = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        session = MediaSession.Builder(this, QueuePlayer(player))
            .setSessionActivity(openApp)
            .build()
        Playback.service = this
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    override fun onDestroy() {
        Playback.service = null
        scope.cancel()
        session?.release()
        session = null
        player.release()
        super.onDestroy()
    }

    fun playAt(position: Int, startMs: Long = 0, isRetry: Boolean = false) {
        val video = Playback.queue.getOrNull(position) ?: return
        if (!isRetry) failures = 0
        Playback.index = position
        Playback.loading = true
        Playback.error = null
        loadJob?.cancel()
        loadJob = scope.launch {
            Downloads.ready(video.url)?.let { return@launch playDownload(it, position, startMs) }
            try {
                val resolved = withContext(Dispatchers.IO) { YouTube.resolve(video.url, Store.maxHeight) }
                Playback.details = resolved.details
                Playback.queue = Playback.queue.toMutableList().also {
                    if (position < it.size) it[position] = resolved.details.video
                }
                Store.addHistory(resolved.details.video)
                player.setMediaItem(mediaItem(resolved), startMs)
                player.prepare()
                player.play()
                Playback.loading = false
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Playback.error = if (e.isOffline()) {
                    "You're offline, and this video isn't downloaded."
                } else {
                    "This video can't be played. ${e.message.orEmpty()}"
                }
                Playback.loading = false
            }
        }
    }

    /** Plays the files on the device; nothing here needs internet. */
    private suspend fun playDownload(download: Download, position: Int, startMs: Long) {
        val video = download.video
        val details = Details(video, description = "", likes = -1, channel = null, related = emptyList(), heights = emptyList())
        val streams = Streams(
            Uri.fromFile(download.videoFile).toString(),
            if (download.hasAudio) Uri.fromFile(download.audioFile).toString() else null,
            isHls = false, subtitles = emptyList(),
        )
        Playback.details = details
        Store.addHistory(video)
        player.setMediaItem(mediaItem(Resolved(details, streams)), startMs)
        player.prepare()
        player.play()
        Playback.loading = false

        // With a connection, also show the description and related videos.
        val online = try {
            withContext(Dispatchers.IO) { YouTube.resolve(video.url, Store.maxHeight) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return
        }
        if (Playback.index == position) Playback.details = online.details.copy(heights = emptyList())
    }

    fun reload() = playAt(Playback.index, player.currentPosition)

    fun close() {
        loadJob?.cancel()
        player.stop()
        player.clearMediaItems()
        Playback.queue = emptyList()
        Playback.index = -1
        Playback.details = null
        Playback.loading = false
        Playback.error = null
    }

    /** Next in the queue, or, with autoplay on, the first related video not played yet. */
    private fun next() {
        if (Playback.index < Playback.queue.lastIndex) return playAt(Playback.index + 1)
        if (!Store.autoplay) return
        val seen = Playback.queue.mapTo(HashSet()) { it.url }
        val related = Playback.details?.related
            ?.firstOrNull { it is Video && it.url !in seen } as? Video ?: return
        Playback.queue = Playback.queue + related
        playAt(Playback.queue.lastIndex)
    }

    private fun previous() {
        if (Playback.index <= 0 || player.currentPosition > 5_000) player.seekTo(0) else playAt(Playback.index - 1)
    }

    /**
     * The real player only ever holds one video, since each needs a fresh URL
     * lookup. This makes the next and previous buttons (on screen, in the
     * notification, on the steering wheel) move through [Playback.queue].
     */
    private inner class QueuePlayer(player: Player) : ForwardingPlayer(player) {
        /** Each listener with the wrapper it is registered under. */
        private val wrappers = HashMap<Player.Listener, Player.Listener>()

        override fun getAvailableCommands(): Player.Commands = withQueueCommands(super.getAvailableCommands())

        override fun isCommandAvailable(command: Int) = availableCommands.contains(command)

        // The real player reports its commands to listeners as well, and there the next button
        // is missing again, since it holds a single video. So listeners get the commands corrected.
        override fun addListener(listener: Player.Listener) =
            super.addListener(wrappers.getOrPut(listener) { withQueueCommands(listener) })

        override fun removeListener(listener: Player.Listener) {
            wrappers.remove(listener)?.let { super.removeListener(it) }
        }
        override fun hasNextMediaItem() = true
        override fun hasPreviousMediaItem() = true
        override fun seekToNext() = next()
        override fun seekToNextMediaItem() = next()
        override fun seekToPrevious() = previous()
        override fun seekToPreviousMediaItem() = previous()
    }

    /** Plays the item's tag, when it holds an audio URL, in sync with the item's video. */
    private class SeparateAudioFactory(
        private val base: DefaultMediaSourceFactory,
    ) : MediaSource.Factory by base {
        override fun createMediaSource(mediaItem: MediaItem): MediaSource {
            val audioUrl = mediaItem.localConfiguration?.tag as? String
                ?: return base.createMediaSource(mediaItem)
            return MergingMediaSource(
                base.createMediaSource(mediaItem),
                base.createMediaSource(MediaItem.fromUri(audioUrl)),
            )
        }
    }

    private companion object {
        /** [commands] with next and previous, which this app always offers: they move through its queue. */
        fun withQueueCommands(commands: Player.Commands): Player.Commands = commands.buildUpon()
            .addAll(
                Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
                Player.COMMAND_SEEK_TO_PREVIOUS, Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
            )
            .build()

        /**
         * [listener], told of the player's commands with next and previous added
         * and of every other event as it is. A proxy, because the listener has
         * dozens of events, more with each library version, and none may get lost.
         */
        fun withQueueCommands(listener: Player.Listener): Player.Listener = Proxy.newProxyInstance(
            Player.Listener::class.java.classLoader, arrayOf(Player.Listener::class.java),
        ) { proxy, method, args ->
            // Only the event about the commands has them as its one argument.
            val commands = args?.singleOrNull() as? Player.Commands
            when {
                method.declaringClass == Any::class.java -> when (method.name) {
                    "equals" -> proxy === args?.firstOrNull()
                    "hashCode" -> System.identityHashCode(proxy)
                    else -> "withQueueCommands($listener)"
                }
                commands != null -> {
                    listener.onAvailableCommandsChanged(withQueueCommands(commands))
                    null
                }
                else -> try {
                    method.invoke(listener, *(args ?: emptyArray()))
                } catch (e: InvocationTargetException) {
                    throw e.cause ?: e
                }
            }
        } as Player.Listener

        const val MAX_RETRIES = 2
        const val SEEK_STEP_MS = 10_000L
    }

    private fun mediaItem(resolved: Resolved): MediaItem {
        val video = resolved.details.video
        val streams = resolved.streams
        return MediaItem.Builder()
            .setMediaId(video.url)
            .setUri(streams.videoUrl)
            .setTag(streams.audioUrl)
            .setMimeType(if (streams.isHls) MimeTypes.APPLICATION_M3U8 else null)
            .setSubtitleConfigurations(
                streams.subtitles.map {
                    MediaItem.SubtitleConfiguration.Builder(Uri.parse(it.url))
                        .setMimeType(it.mimeType)
                        .setLanguage(it.language)
                        .setLabel(it.label)
                        .build()
                },
            )
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(video.title)
                    .setArtist(video.uploader)
                    .setArtworkUri(video.thumbnail?.let(Uri::parse))
                    .build(),
            )
            .build()
    }
}

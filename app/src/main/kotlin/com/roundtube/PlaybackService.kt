package com.roundtube

import android.app.PendingIntent
import android.content.Intent
import android.media.AudioManager
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.audio.AudioFocusRequestCompat
import androidx.media3.common.audio.AudioManagerCompat
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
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
import kotlinx.coroutines.delay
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

    /** True while a missing connection holds playback up; it carries on by itself. */
    var waiting by mutableStateOf(false)
        internal set

    /**
     * True from the moment another video is asked for until it is ready. The
     * player holds on to the previous video for that time, see [PlaybackService.playAt],
     * so its picture is not the one to show.
     */
    var pending by mutableStateOf(false)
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

    /**
     * Adds [video] to the queue: right after the playing video with [next],
     * otherwise at the end. With nothing playing it starts.
     */
    fun enqueue(video: Video, next: Boolean) {
        if (index < 0) return play(video)
        // A video that is already waiting moves to its new place.
        val kept = queue.filterIndexed { i, queued -> i <= index || queued.url != video.url }
        queue = kept.toMutableList().apply { add(if (next) index + 1 else size, video) }
    }

    /** Takes [video] out of what is still to come. */
    fun dequeue(video: Video) {
        queue = queue.filterIndexed { i, queued -> i <= index || queued.url != video.url }
    }

    /** True when [video] is in the queue and still to come. */
    fun isQueued(video: Video): Boolean = index >= 0 && queue.drop(index + 1).any { it.url == video.url }

    /** Stops playback and removes the video, so the app looks as it did on launch. */
    fun close() {
        service?.close()
    }

    /** Loads the current video again, for example after a quality change, keeping the position. */
    fun reload() {
        service?.reload()
    }

    /** Tries the video that is not playing again, now. */
    fun retry() {
        service?.retry()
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

    /** Related videos of the last video that loaded: what autoplay chooses from. */
    private var related = emptyList<Item>()

    /**
     * True when the video being loaded was reached by itself, at the end of the
     * one before, or with the next button. Such a video is passed over when it
     * cannot be played, as in a playlist; [skipped] counts those in a row.
     */
    private var advancing = false
    private var skipped = 0

    /** While waiting for the connection: the timer of the next attempt, and the attempt itself. */
    private var waitJob: Job? = null
    private var attempt: (() -> Unit)? = null
    private var waitMs = FIRST_WAIT_MS

    private val audioAttributes = AudioAttributes.Builder()
        .setUsage(C.USAGE_MEDIA)
        .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
        .build()
    private lateinit var audioManager: AudioManager

    /** Set while this app is in the system's queue for the sound. */
    private var focusRequest: AudioFocusRequestCompat? = null
    private var pausedForCall = false

    /**
     * Audio focus is handled here and not by the player, to react to one case
     * only: a short loss, which is a phone call or a voice assistant. Another
     * app taking the sound for good is ignored on purpose, since this app is
     * meant to keep playing whatever else is opened.
     */
    private val focusListener = AudioManager.OnAudioFocusChangeListener { change ->
        when (change) {
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> if (player.playWhenReady) {
                pausedForCall = true
                player.pause()
            }
            AudioManager.AUDIOFOCUS_GAIN -> if (pausedForCall) {
                pausedForCall = false
                player.play()
            }
            // Out of the queue now: nothing more is reported until the next request.
            AudioManager.AUDIOFOCUS_LOSS -> focusRequest = null
        }
    }

    override fun onCreate() {
        super.onCreate()
        audioManager = getSystemService(AudioManager::class.java)
        player = ExoPlayer.Builder(this)
            .setMediaSourceFactory(SeparateAudioFactory(DefaultMediaSourceFactory(dataSources())))
            // handleAudioFocus = false: see focusListener.
            .setAudioAttributes(audioAttributes, false)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            // One step of the rewind and forward buttons, and of a double tap on the picture.
            .setSeekBackIncrementMs(SEEK_STEP_MS)
            .setSeekForwardIncrementMs(SEEK_STEP_MS)
            .build()
        player.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_READY) {
                    failures = 0
                    waitMs = FIRST_WAIT_MS
                }
                if (state == Player.STATE_ENDED) {
                    rememberPosition()
                    next()
                }
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (isPlaying) {
                    pausedForCall = false
                    requestFocus()
                } else {
                    rememberPosition()
                }
            }

            override fun onPlayerError(e: PlaybackException) {
                // A failure of the previous video no longer matters: the next one is on its way.
                if (Playback.index < 0 || Playback.pending) return
                val position = player.currentPosition
                val play = player.playWhenReady
                when {
                    // The connection went: keep trying for as long as it takes.
                    e.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
                        e.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT ->
                        waitForConnection(position, play)
                    failures < MAX_RETRIES -> {
                        failures++
                        playAt(Playback.index, position, isRetry = true, play = play)
                    }
                    else -> Playback.error = if (Net.online) "Playback stopped (${e.errorCodeName})." else "Connection lost."
                }
            }
        })
        // An hour, not ten minutes, of staying in the foreground while nothing plays. Out of the
        // foreground the system may stop this service, and that would end the wait for a connection.
        setForegroundServiceTimeoutMs(IDLE_FOREGROUND_MS)
        scope.launch { Net.connected.collect { if (Playback.waiting) attempt?.invoke() } }
        scope.launch { snapshotFlow { Store.pauseForCalls }.collect { updateFocus() } }
        scope.launch { snapshotFlow { Store.offlineMode }.collect { if (it) stopStreaming() } }
        scope.launch {
            while (true) {
                delay(POSITION_SAVE_MS)
                if (player.isPlaying) rememberPosition()
            }
        }

        val openApp = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        session = MediaSession.Builder(this, QueuePlayer(player))
            .setSessionActivity(openApp)
            .build()
        Playback.service = this
        // A video is open, yet this service is new: the system stopped the last one, as it does
        // after a long pause with another app in front. Load the video again, where it was left.
        if (Playback.index >= 0) playAt(Playback.index, isRetry = Playback.waiting, play = Playback.waiting)
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    override fun onDestroy() {
        Playback.service = null
        rememberPosition()
        abandonFocus()
        scope.cancel()
        session?.release()
        session = null
        player.release()
        super.onDestroy()
    }

    /**
     * Starts the queue's video at [position]. It starts where it was last left,
     * unless [startMs] says where. [isRetry] marks another attempt at a video
     * that failed, which then keeps [play]: whether it was playing or paused.
     */
    fun playAt(
        position: Int,
        startMs: Long? = null,
        isRetry: Boolean = false,
        play: Boolean = true,
        advancing: Boolean = false,
    ) {
        val video = Playback.queue.getOrNull(position) ?: return
        // An attempt made while waiting for the connection leaves the notice up until it succeeds.
        val wasWaiting = isRetry && Playback.waiting
        waitJob?.cancel()
        waitJob = null
        if (!isRetry) {
            rememberPosition()
            failures = 0
            waitMs = FIRST_WAIT_MS
            this.advancing = advancing
            if (!advancing) skipped = 0
        }
        if (player.currentMediaItem?.mediaId != video.url) {
            // Another video. The old one stays in the player until the new one is ready: an empty
            // player makes this service leave the foreground, and with another app in front the
            // system may not let it back in. The screen hides the old picture meanwhile.
            player.pause()
            Playback.pending = true
            // Show what the list knew of the new video.
            if (Playback.details?.video?.url != video.url) Playback.details = bareDetails(video)
        }
        Playback.index = position
        Playback.loading = true
        if (!wasWaiting) {
            Playback.error = null
            Playback.waiting = false
        }
        loadJob?.cancel()
        loadJob = scope.launch {
            try {
                val download = Downloads.ready(video.url)
                if (download != null) {
                    playDownload(download, position, startMs, play)
                } else {
                    val resolved = withContext(Dispatchers.IO) { YouTube.resolve(video.url, Store.maxHeight) }
                    Playback.details = resolved.details
                    Playback.queue = Playback.queue.toMutableList().also {
                        if (position < it.size) it[position] = resolved.details.video
                    }
                    Store.addHistory(resolved.details.video)
                    start(resolved, startMs, play)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Playback.loading = false
                if (e.isOffline()) {
                    waitForConnection(startMs, play)
                } else {
                    Playback.waiting = false
                    Playback.error = "This video can't be played. ${e.message.orEmpty()}"
                    if (this@PlaybackService.advancing && skipped < MAX_SKIPS) {
                        skipped++
                        next()
                    }
                }
            }
        }
    }

    /** Hands a looked-up video to the player. */
    private fun start(resolved: Resolved, startMs: Long?, play: Boolean) {
        val video = resolved.details.video
        // A live stream starts at "now"; anything else where it was left, unless told where.
        val at = if (video.live) C.TIME_UNSET else startMs ?: Store.position(video.url)
        player.setMediaItem(mediaItem(resolved), at)
        player.prepare()
        // A phone call that is still going on keeps it paused; the end of the call starts it.
        player.playWhenReady = play && !pausedForCall
        related = resolved.details.related
        skipped = 0
        Playback.loading = false
        Playback.error = null
        Playback.waiting = false
        Playback.pending = false
    }

    /** Plays the files on the device; nothing here needs internet. */
    private suspend fun playDownload(download: Download, position: Int, startMs: Long?, play: Boolean) {
        val video = download.video
        val details = bareDetails(video)
        val streams = Streams(
            Uri.fromFile(download.videoFile).toString(),
            if (download.hasAudio) Uri.fromFile(download.audioFile).toString() else null,
            isHls = false, subtitles = download.subtitles,
        )
        Playback.details = details
        Store.addHistory(video)
        start(Resolved(details, streams), startMs, play)

        // With a connection, also show the description and related videos.
        val online = try {
            withContext(Dispatchers.IO) { YouTube.resolve(video.url, Store.maxHeight) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return
        }
        if (Playback.index == position) {
            Playback.details = online.details.copy(heights = emptyList())
            related = online.details.related
        }
    }

    /** What can be shown of [video] before, or without, looking it up. */
    private fun bareDetails(video: Video) =
        Details(video, description = "", likes = -1, channel = null, related = emptyList(), heights = emptyList())

    /**
     * The connection is missing. That may be only the internet behind a Wi-Fi
     * that stays connected, which the system does not always report, so this
     * does not wait to be told: it tries the video again at growing intervals
     * until it plays.
     */
    private fun waitForConnection(startMs: Long?, play: Boolean) {
        val index = Playback.index
        Playback.loading = false
        Playback.waiting = true
        Playback.error =
            if (Store.offlineMode) "Offline mode is on, and this video is not downloaded."
            else "No connection. Playback continues when it is back."
        val next = { playAt(index, startMs, isRetry = true, play = play) }
        attempt = next
        waitJob?.cancel()
        // In offline mode there is nothing to try for: the attempt is made when the mode goes off.
        waitJob = if (Store.offlineMode) null else scope.launch {
            delay(waitMs)
            waitMs = (waitMs * 2).coerceAtMost(MAX_WAIT_MS)
            next()
        }
    }

    /**
     * Offline mode came on. A video that plays from the internet stops. It goes
     * on from its download if it has one, and else waits as it does without a
     * connection. One that plays from its files already is left alone.
     */
    private fun stopStreaming() {
        val scheme = player.currentMediaItem?.localConfiguration?.uri?.scheme ?: return
        if (scheme == "file") return
        val position = player.currentPosition
        val play = player.playWhenReady
        player.stop()
        // A video on its way in, or one that is waiting already, gets there by itself.
        if (Playback.index >= 0 && !Playback.loading && !Playback.waiting && Playback.error == null) {
            playAt(Playback.index, position, isRetry = true, play = play)
        }
    }

    /** The user asks for another try: at once while waiting for the connection, a fresh start after a failure. */
    fun retry() {
        val waitingAttempt = attempt.takeIf { Playback.waiting }
        if (waitingAttempt != null) waitingAttempt() else reload()
    }

    /** Notes how far the loaded video has played, so it can start there next time. */
    private fun rememberPosition() {
        val url = player.currentMediaItem?.mediaId ?: return
        val duration = player.duration
        if (duration == C.TIME_UNSET || player.isCurrentMediaItemLive) return
        Store.savePosition(url, player.currentPosition, duration)
    }

    /** Joins the system's queue for the sound, which is what gets a phone call reported here. */
    private fun requestFocus() {
        if (!Store.pauseForCalls || focusRequest != null) return
        val request = AudioFocusRequestCompat.Builder(AudioManagerCompat.AUDIOFOCUS_GAIN)
            .setAudioAttributes(audioAttributes)
            .setOnAudioFocusChangeListener(focusListener, Handler(Looper.getMainLooper()))
            .build()
        if (AudioManagerCompat.requestAudioFocus(audioManager, request) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            focusRequest = request
        }
    }

    private fun abandonFocus() {
        focusRequest?.let { AudioManagerCompat.abandonAudioFocusRequest(audioManager, it) }
        focusRequest = null
        pausedForCall = false
    }

    /** Follows the "pause for phone calls" setting. */
    private fun updateFocus() {
        if (!Store.pauseForCalls) abandonFocus() else if (player.isPlaying) requestFocus()
    }

    /** Loads the current video again, from where it is now. */
    fun reload() = playAt(Playback.index, player.currentPosition.takeIf { !Playback.pending && player.currentMediaItem != null })

    fun close() {
        rememberPosition()
        loadJob?.cancel()
        waitJob?.cancel()
        waitJob = null
        abandonFocus()
        player.stop()
        player.clearMediaItems()
        Playback.queue = emptyList()
        Playback.index = -1
        Playback.details = null
        Playback.loading = false
        Playback.error = null
        Playback.waiting = false
        Playback.pending = false
    }

    /** Next in the queue, or, with autoplay on, the first related video not played yet. */
    private fun next() {
        if (Store.offlineMode) {
            // Only downloads can play: the rest of the queue is passed over.
            val at = (Playback.index + 1..Playback.queue.lastIndex)
                .firstOrNull { Downloads.ready(Playback.queue[it].url) != null } ?: return
            return playAt(at, advancing = true)
        }
        if (Playback.index < Playback.queue.lastIndex) return playAt(Playback.index + 1, advancing = true)
        if (!Store.autoplay) return
        val seen = Playback.queue.mapTo(HashSet()) { it.url }
        val video = related.firstOrNull { it is Video && it.url !in seen } as? Video ?: return
        Playback.queue = Playback.queue + video
        playAt(Playback.queue.lastIndex, advancing = true)
    }

    private fun previous() {
        val started = !Playback.pending && player.currentPosition > 5_000
        if (Playback.index <= 0 || started) player.seekTo(0) else playAt(Playback.index - 1)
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

        /**
         * True while what the player holds must not simply be started: it is the
         * previous video, or one that broke off and is waiting for the connection.
         * A press on play then means another try, unless one is under way.
         */
        private val held get() = Playback.pending || Playback.waiting

        private fun playHeld() {
            if (!Playback.loading) retry()
        }

        override fun play() = if (held) playHeld() else super.play()
        override fun prepare() = if (held) Unit else super.prepare()
        override fun setPlayWhenReady(playWhenReady: Boolean) =
            if (playWhenReady && held) playHeld() else super.setPlayWhenReady(playWhenReady)
        override fun hasNextMediaItem() = true
        override fun hasPreviousMediaItem() = true
        override fun seekToNext() = next()
        override fun seekToNextMediaItem() = next()
        override fun seekToPrevious() = previous()
        override fun seekToPreviousMediaItem() = previous()
    }

    /** Where the player reads from: files as they are, the internet only with offline mode off. */
    private fun dataSources(): DataSource.Factory {
        val http = DefaultHttpDataSource.Factory()
        return DefaultDataSource.Factory(this, DataSource.Factory { OnlineOnly(http.createDataSource()) })
    }

    /** [source], failing in offline mode: on opening, and in the middle of a stream as well. */
    private class OnlineOnly(private val source: DataSource) : DataSource by source {
        override fun open(dataSpec: DataSpec): Long {
            Net.refuseInOfflineMode()
            return source.open(dataSpec)
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            Net.refuseInOfflineMode()
            return source.read(buffer, offset, length)
        }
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
        const val MAX_SKIPS = 3
        const val SEEK_STEP_MS = 10_000L
        const val POSITION_SAVE_MS = 5_000L

        /** Pauses between attempts while the connection is missing: short at first, then longer. */
        const val FIRST_WAIT_MS = 2_000L
        const val MAX_WAIT_MS = 15_000L
        const val IDLE_FOREGROUND_MS = 60 * 60_000L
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
                    // The media session loads this picture by itself, past the app's own client.
                    .setArtworkUri(video.thumbnail?.takeIf { !Store.offlineMode }?.let(Uri::parse))
                    .build(),
            )
            .build()
    }
}

package com.roundtube

import android.os.SystemClock
import android.view.GestureDetector
import android.view.MotionEvent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.BoxWithConstraintsScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.coerceIn
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.Player
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.delay
import kotlin.math.abs

/**
 * Touch gestures on the picture, as in the YouTube app: double tap a side to
 * skip, keep tapping to skip further, hold to play at double speed, drag down
 * or up. A single tap still shows or hides the controls.
 */
private class PlayerGestures(
    private val view: PlayerView,
    private val onSkip: (forward: Boolean, totalSeconds: Int) -> Unit,
    private val onFast: (Boolean) -> Unit,
    private val onDrag: (down: Boolean) -> Unit,
) : GestureDetector.SimpleOnGestureListener() {
    private var lastSkipAt = 0L
    private var lastForward = false
    private var totalSeconds = 0
    private var normalSpeed: Float? = null
    private var dragged = false
    private val dragDistance = 72 * view.resources.displayMetrics.density

    private fun isForward(e: MotionEvent) = e.x > view.width / 2
    private fun skippedJustNow() = SystemClock.uptimeMillis() - lastSkipAt < FOLLOW_UP_MS

    private fun skip(e: MotionEvent) {
        val player = view.player ?: return
        val forward = isForward(e)
        totalSeconds = if (skippedJustNow() && forward == lastForward) totalSeconds + STEP_SECONDS else STEP_SECONDS
        lastSkipAt = SystemClock.uptimeMillis()
        lastForward = forward
        if (forward) player.seekForward() else player.seekBack()
        onSkip(forward, totalSeconds)
    }

    override fun onDown(e: MotionEvent): Boolean {
        dragged = false
        return true
    }

    override fun onDoubleTap(e: MotionEvent): Boolean {
        skip(e)
        return true
    }

    // Taps that follow a double tap on the same side each skip again.
    override fun onSingleTapUp(e: MotionEvent): Boolean {
        if (skippedJustNow() && isForward(e) == lastForward) skip(e)
        return true
    }

    override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
        // Shows or hides the controls; not under a notice about a failure, which has its own buttons.
        if (!skippedJustNow() && Playback.error == null) view.performClick()
        return true
    }

    override fun onLongPress(e: MotionEvent) {
        val player = view.player ?: return
        if (!player.isPlaying) return
        normalSpeed = player.playbackParameters.speed
        player.setPlaybackSpeed(2f)
        onFast(true)
    }

    override fun onScroll(e1: MotionEvent?, e2: MotionEvent, distanceX: Float, distanceY: Float): Boolean {
        if (e1 == null || dragged) return true
        val down = e2.y - e1.y
        if (abs(down) > dragDistance && abs(down) > 2 * abs(e2.x - e1.x)) {
            dragged = true
            onDrag(down > 0)
        }
        return true
    }

    /** The finger left the screen: back to the speed from before the hold. */
    fun release() {
        val speed = normalSpeed ?: return
        normalSpeed = null
        view.player?.setPlaybackSpeed(speed)
        onFast(false)
    }

    private companion object {
        const val STEP_SECONDS = 10
        const val FOLLOW_UP_MS = 700L
    }
}

@Composable
private fun PlayerSurface(
    player: Player?,
    modifier: Modifier,
    controls: Boolean,
    fullscreen: Boolean = false,
    onFullscreen: (Boolean) -> Unit = {},
    onSkip: (forward: Boolean, totalSeconds: Int) -> Unit = { _, _ -> },
    onFast: (Boolean) -> Unit = {},
    onDrag: (down: Boolean) -> Unit = {},
) {
    // The view is built once; these keep its callbacks pointing at the latest lambdas.
    val skip by rememberUpdatedState(onSkip)
    val fast by rememberUpdatedState(onFast)
    val drag by rememberUpdatedState(onDrag)
    Box(modifier) {
        AndroidView(
            modifier = Modifier.matchParentSize(),
            factory = { context ->
                PlayerView(context).apply {
                    keepScreenOn = true
                    useController = controls
                    if (controls) {
                        setShowBuffering(PlayerView.SHOW_BUFFERING_WHEN_PLAYING)
                        setShowSubtitleButton(true)
                        setFullscreenButtonClickListener(onFullscreen)
                        val gestures = PlayerGestures(this, { f, s -> skip(f, s) }, { fast(it) }, { drag(it) })
                        val detector = GestureDetector(context, gestures)
                        // Touches on the control buttons and the seek bar never get here; the rest do.
                        setOnTouchListener { _, event ->
                            detector.onTouchEvent(event)
                            if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
                                gestures.release()
                            }
                            true
                        }
                    }
                }
            },
            update = {
                it.player = player
                // Fullscreen also ends without its button, by the back key or a drag.
                if (controls) it.setFullscreenButtonState(fullscreen)
                // A notice about a failure takes the place of the player's own buttons.
                if (controls && Playback.error != null) it.hideController()
            },
            onRelease = { it.player = null },
        )
        // Until the next video is ready the player holds the previous one: not to be seen or touched.
        if (Playback.pending) Box(Modifier.matchParentSize().background(Color.Black).pointerInput(Unit) { detectTapGestures { } })
    }
}

/** The player with everything about the video: details, up next and comments. */
@Composable
fun WatchPage(
    player: Player?,
    fullscreen: Boolean,
    onFullscreen: (Boolean) -> Unit,
    onMinimize: () -> Unit,
    actions: Actions,
) {
    // What a gesture just did, shown over the picture for a moment.
    var skipHint by remember { mutableStateOf<Pair<Boolean, Int>?>(null) }
    var fast by remember { mutableStateOf(false) }
    LaunchedEffect(skipHint) {
        if (skipHint != null) {
            delay(800)
            skipHint = null
        }
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val layout = watchLayout(maxWidth, maxHeight, fullscreen)
        // The picture is one and the same piece of the screen in every arrangement,
        // only resized, so turning the screen or going fullscreen does not interrupt it.
        Box(Modifier.size(layout.picture).background(Color.Black)) {
            PlayerSurface(
                player, Modifier.fillMaxSize(), controls = true, fullscreen = fullscreen, onFullscreen = onFullscreen,
                onSkip = { forward, seconds -> skipHint = forward to seconds },
                onFast = { fast = it },
                // As in the YouTube app: up for fullscreen, down to leave it or to minimize.
                onDrag = { down ->
                    when {
                        !down -> onFullscreen(true)
                        fullscreen -> onFullscreen(false)
                        else -> onMinimize()
                    }
                },
            )
            skipHint?.let { (forward, seconds) ->
                GestureHint(
                    if (forward) "+$seconds seconds" else "-$seconds seconds",
                    Modifier.align(if (forward) Alignment.CenterEnd else Alignment.CenterStart).padding(horizontal = 32.dp),
                )
            }
            if (fast) GestureHint("2x speed", Modifier.align(Alignment.TopCenter).padding(top = 12.dp))
            // The player shows nothing of its own while a video is looked up or has failed.
            if (Playback.error != null) {
                PlaybackNotice(Modifier.align(Alignment.Center), actions)
            } else if (Playback.loading) {
                CircularProgressIndicator(Modifier.align(Alignment.Center), color = Color.White)
            }
            if (!fullscreen) {
                IconButton(onClick = onMinimize, modifier = Modifier.align(Alignment.TopStart)) {
                    Icon(Icons.Filled.KeyboardArrowDown, contentDescription = "Minimize", tint = Color.White)
                }
            }
        }
        if (!fullscreen) WatchDetails(layout, actions)
    }
}

/** Where things go on the watch page: the picture at the top left, the rest beside or below it. */
private class WatchLayout(
    val picture: DpSize,
    /** The lists are to the right of the picture, not under it. */
    val beside: Boolean,
    /** The video's details are under the picture, not at the top of the lists. */
    val infoBelow: Boolean,
)

private fun watchLayout(width: Dp, height: Dp, fullscreen: Boolean): WatchLayout {
    if (fullscreen) return WatchLayout(DpSize(width, height), beside = false, infoBelow = false)
    if (width <= height) return WatchLayout(DpSize(width, width * 9 / 16), beside = false, infoBelow = false)
    val lists = (width * 0.36f).coerceIn(300.dp, 420.dp)
    val pictureHeight = (width - lists) * 9 / 16
    // A wide but short screen has no room under the picture: the picture takes the
    // full height, and the details go to the top of the lists.
    return if (height - pictureHeight >= 120.dp) {
        WatchLayout(DpSize(width - lists, pictureHeight), beside = true, infoBelow = true)
    } else {
        WatchLayout(DpSize(min(height * 16 / 9, width - 300.dp), height), beside = true, infoBelow = false)
    }
}

/** Everything on the watch page but the picture. */
@Composable
private fun BoxWithConstraintsScope.WatchDetails(layout: WatchLayout, actions: Actions) {
    val picture = layout.picture
    if (layout.infoBelow) {
        val room = maxHeight - picture.height
        VideoInfo(
            Modifier.offset(y = picture.height).size(picture.width, room).verticalScroll(rememberScrollState()),
            actions, wide = true, dense = room < 180.dp,
        )
    }
    SidePanel(
        if (layout.beside) {
            Modifier.offset(x = picture.width).size(maxWidth - picture.width, maxHeight)
        } else {
            Modifier.offset(y = picture.height).size(maxWidth, maxHeight - picture.height)
        },
        header = if (layout.infoBelow) null else { { VideoInfo(Modifier, actions) } },
        actions,
    )
}

/** Over the picture: why nothing is playing, and what can be done about it. */
@Composable
private fun PlaybackNotice(modifier: Modifier, actions: Actions) {
    val message = Playback.error ?: return
    Column(
        modifier.padding(12.dp).background(Color.Black.copy(alpha = 0.7f), RoundedCornerShape(12.dp)).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            message, color = Color.White, style = MaterialTheme.typography.bodyLarge,
            textAlign = TextAlign.Center, maxLines = 3, overflow = TextOverflow.Ellipsis,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Pill(if (Playback.waiting) "Try now" else "Try again", onClick = Playback::retry)
            if (Playback.waiting || !Net.online) Pill("Go to downloads", selected = true, onClick = actions.goToDownloads)
        }
    }
}

@Composable
private fun GestureHint(text: String, modifier: Modifier) {
    Text(
        text,
        modifier.background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(20.dp)).padding(horizontal = 14.dp, vertical = 8.dp),
        color = Color.White,
        style = MaterialTheme.typography.labelLarge,
    )
}

/** Up next and comments, below an optional [header]. */
@Composable
private fun SidePanel(modifier: Modifier, header: (@Composable () -> Unit)?, actions: Actions) {
    var showComments by remember { mutableStateOf(false) }
    val url = Playback.details?.video?.url
    val comments = remember(url) { PagedState { YouTube.comments(url.orEmpty()) } }
    val queue = Playback.queue
    val index = Playback.index
    val related = Playback.details?.related.orEmpty()

    LazyColumn(modifier) {
        header?.let { item { it() } }
        item {
            PillRow {
                Pill("Up next", !showComments) { showComments = false }
                Pill("Comments", showComments) { showComments = true }
            }
        }
        if (showComments) {
            if (url != null) {
                items(comments.items) { CommentRow(it) }
                pagedFooter(comments)
            }
        } else {
            itemsIndexed(queue.drop(index + 1)) { i, video -> ItemRow(video) { Playback.jumpTo(index + 1 + i) } }
            items(related) { item -> ItemRow(item) { actions.open(item) } }
            if (index >= queue.lastIndex && related.isEmpty() && !Playback.loading) {
                item {
                    if (Net.online && !Playback.waiting) Message("Nothing up next", null)
                    else if (Store.offlineMode) Message("Offline mode is on", "Related videos show up when it is off.")
                    else Message("You're offline", "Related videos show up when you're connected.")
                }
            }
        }
    }
}

@Composable
private fun CommentRow(comment: Comment) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Avatar(comment.avatar, 32)
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                joinDots(if (comment.pinned) "Pinned" else null, comment.author, comment.date),
                style = MaterialTheme.typography.labelMedium, color = Muted,
            )
            Text(comment.text, style = MaterialTheme.typography.bodyMedium)
            if (comment.likes.isNotEmpty()) {
                Text("${comment.likes} likes", style = MaterialTheme.typography.labelMedium, color = Muted)
            }
        }
    }
}

/**
 * Title, channel, actions and description of the playing video. With [wide]
 * the channel and the actions share a line; [dense] is for very little height,
 * where a smaller title on one line keeps the actions in view.
 */
@Composable
private fun VideoInfo(modifier: Modifier, actions: Actions, wide: Boolean = false, dense: Boolean = false) {
    val details = Playback.details
    Column(modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (Playback.loading) LinearProgressIndicator(Modifier.fillMaxWidth(), color = Accent)
        if (details == null) return@Column
        val video = details.video

        Text(
            video.title,
            style = if (dense) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold, maxLines = if (dense) 1 else 2, overflow = TextOverflow.Ellipsis,
        )
        Text(
            joinDots(
                formatCount(video.views).takeIf { it.isNotEmpty() }?.let { "$it views" },
                video.uploaded,
                formatCount(details.likes).takeIf { it.isNotEmpty() }?.let { "$it likes" },
            ),
            style = MaterialTheme.typography.bodySmall, color = Muted,
        )

        val channel = details.channel
        if (channel != null || wide) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                if (channel != null) {
                    ChannelName(channel, if (wide) Modifier.widthIn(max = 220.dp) else Modifier.weight(1f), actions)
                    SubscribeButton(channel)
                }
                // The actions scroll sideways when the line is too short for them.
                if (wide) Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) { ActionRow(video, details) }
            }
        }
        if (!wide) ActionRow(video, details)

        var expanded by remember(video.url) { mutableStateOf(false) }
        if (details.description.isNotBlank()) {
            Text(
                details.description,
                Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Raised)
                    .clickable { expanded = !expanded }.padding(12.dp),
                style = MaterialTheme.typography.bodyMedium,
                maxLines = if (expanded) Int.MAX_VALUE else 3,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** Picture, name and subscriber count of a channel; a tap opens it. */
@Composable
private fun ChannelName(channel: Channel, modifier: Modifier, actions: Actions) {
    Row(
        modifier.clickable { actions.open(channel) },
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Avatar(channel.thumbnail, 40)
        Column {
            Text(channel.title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (channel.subscribers >= 0) {
                Text(
                    "${formatCount(channel.subscribers)} subscribers",
                    style = MaterialTheme.typography.bodySmall, color = Muted, maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun ActionRow(video: Video, details: Details) {
    val context = LocalContext.current
    Row(
        Modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        val saved = Store.isSaved(video.url)
        Pill(if (saved) "Saved" else "Save", saved) { Store.toggleSaved(video) }
        if (!video.live) {
            val download = Downloads.find(video.url)
            Pill(
                when (download?.status) {
                    null -> "Download"
                    DownloadStatus.QUEUED -> "Waiting"
                    DownloadStatus.RUNNING -> "Downloading ${(download.progress * 100).toInt()}%"
                    DownloadStatus.DONE -> "Downloaded"
                    DownloadStatus.FAILED -> "Retry download"
                },
                selected = download?.status == DownloadStatus.DONE,
                icon = AppIcons.Download,
                // Starts a download, or tries a failed one again; deleting is done under Downloads.
            ) { Downloads.start(context, video) }
        }
        Pill("Autoplay", Store.autoplay) { Store.changeAutoplay(!Store.autoplay) }
        if (details.heights.isNotEmpty()) {
            var open by remember { mutableStateOf(false) }
            Box {
                Pill("${Store.maxHeight}p") { open = true }
                DropdownMenu(open, onDismissRequest = { open = false }) {
                    details.heights.forEach { height ->
                        DropdownMenuItem(
                            text = { Text("${height}p") },
                            onClick = {
                                open = false
                                Store.changeMaxHeight(height)
                                Playback.reload()
                            },
                        )
                    }
                }
            }
        }
    }
}

/**
 * The playing video while browsing: picture, title, pause and close. A bar along
 * the bottom, or with [floating] a card with a larger picture for a corner of the
 * screen. A tap opens the watch page.
 */
@Composable
fun MiniPlayer(player: Player?, modifier: Modifier = Modifier, floating: Boolean = false, onExpand: () -> Unit) {
    var playing by remember { mutableStateOf(false) }
    DisposableEffect(player) {
        playing = player?.isPlaying == true
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                playing = isPlaying
            }
        }
        player?.addListener(listener)
        onDispose { player?.removeListener(listener) }
    }
    val video = Playback.details?.video ?: Playback.queue.getOrNull(Playback.index)

    val loading: @Composable () -> Unit = {
        if (Playback.loading) LinearProgressIndicator(Modifier.fillMaxWidth(), color = Accent)
    }
    val texts: @Composable (Modifier) -> Unit = { textModifier ->
        Column(textModifier) {
            Text(
                video?.title.orEmpty(),
                style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            Text(
                Playback.error ?: video?.uploader.orEmpty(),
                style = MaterialTheme.typography.bodySmall, color = Muted, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
    }
    val buttons: @Composable () -> Unit = {
        IconButton(onClick = { if (playing) player?.pause() else player?.play() }) {
            Icon(if (playing) AppIcons.Pause else Icons.Filled.PlayArrow, contentDescription = if (playing) "Pause" else "Play")
        }
        IconButton(onClick = Playback::close) { Icon(Icons.Filled.Close, contentDescription = "Close video") }
    }

    if (floating) {
        Surface(
            modifier,
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.surfaceContainer,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
            shadowElevation = 8.dp,
        ) {
            Column(Modifier.clickable(onClick = onExpand)) {
                PlayerSurface(player, Modifier.fillMaxWidth().aspectRatio(16 / 9f), controls = false)
                loading()
                Row(Modifier.height(56.dp), verticalAlignment = Alignment.CenterVertically) {
                    texts(Modifier.weight(1f).padding(start = 12.dp))
                    buttons()
                }
            }
        }
    } else {
        Column(modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainer).clickable(onClick = onExpand)) {
            loading()
            Row(Modifier.height(64.dp), verticalAlignment = Alignment.CenterVertically) {
                PlayerSurface(player, Modifier.fillMaxHeight().aspectRatio(16 / 9f), controls = false)
                texts(Modifier.weight(1f).padding(horizontal = 12.dp))
                buttons()
            }
        }
    }
}

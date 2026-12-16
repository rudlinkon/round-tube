package com.roundtube

import android.text.format.Formatter
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items as rowItems
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Search results, a channel or a playlist: a page opened on top of the main tabs. */
class ListPage(
    val title: String,
    /** The search text, for a results page. */
    val query: String? = null,
    /** Playlist behaviour: tapping a video queues the whole list from there. */
    val queueAll: Boolean = false,
    load: (ListPage) -> Feed,
) {
    var channel by mutableStateOf<Channel?>(null)
    val feed = PagedState { load(this) }
}

fun searchPage(query: String) = ListPage(query, query = query) { YouTube.search(query) }

fun channelPage(url: String, name: String) = ListPage(name) { page ->
    YouTube.channel(url).also { page.channel = it.channel }.feed
}

fun playlistPage(url: String, name: String) = ListPage(name, queueAll = true) { YouTube.playlist(url) }

/** The public feeds on the home tab. Kept outside the page so they survive tab changes. */
class HomeState {
    val kiosks = runCatching { YouTube.kiosks() }.getOrDefault(emptyList())
    val feeds = kiosks.associate { (id, _) -> id to PagedState { YouTube.kiosk(id) } }
    var selected by mutableStateOf(kiosks.firstOrNull()?.first)
}

/** What the pages need from the screen around them. */
class Actions(
    val open: (Item) -> Unit,
    val play: (List<Video>, Int) -> Unit,
    val goToDownloads: () -> Unit,
)

/** Room to leave at the end of a list for what floats over its bottom edge: the mini player in landscape. */
val LocalBottomSpace = compositionLocalOf { 0.dp }

/** Columns for lists of compact rows: one on a phone held upright, more on a wide screen. */
private val RowColumns = GridCells.Adaptive(360.dp)

/** Large cards in as many columns as fit, loading more at the end. */
@Composable
fun FeedGrid(
    state: PagedState<Item>,
    actions: Actions,
    header: (@Composable () -> Unit)? = null,
    onItem: (Item) -> Unit = actions.open,
    card: @Composable (Item, () -> Unit) -> Unit = { item, onClick -> ItemCard(item, onClick) },
) {
    LazyVerticalGrid(
        GridCells.Adaptive(230.dp),
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 12.dp, top = 12.dp, end = 12.dp, bottom = 12.dp + LocalBottomSpace.current),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        header?.let { item(span = { GridItemSpan(maxLineSpan) }) { it() } }
        items(state.items) { item -> card(item) { onItem(item) } }
        pagedFooter(state, actions.goToDownloads)
    }
}

@Composable
fun HomePage(home: HomeState, actions: Actions) {
    Column {
        PillRow {
            home.kiosks.forEach { (id, name) -> Pill(name, home.selected == id) { home.selected = id } }
        }
        home.feeds[home.selected]?.let { FeedGrid(it, actions) }
    }
}

@Composable
fun ListPageContent(page: ListPage, actions: Actions) {
    val channel = page.channel
    val showHeader = channel != null || page.queueAll
    FeedGrid(
        page.feed, actions,
        header = if (!showHeader) null else {
            {
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    channel?.let { Avatar(it.thumbnail, 72) }
                    Column(Modifier.weight(1f)) {
                        Text(
                            channel?.title ?: page.title,
                            style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, maxLines = 2,
                        )
                        channel?.takeIf { it.subscribers >= 0 }?.let {
                            Text("${formatCount(it.subscribers)} subscribers", color = Muted)
                        }
                    }
                    channel?.let { SubscribeButton(it) }
                    if (page.queueAll && page.feed.items.any { it is Video }) {
                        Pill("Play all", selected = true) { actions.play(page.feed.items.filterIsInstance<Video>(), 0) }
                    }
                }
            }
        },
        onItem = { item ->
            if (page.queueAll && item is Video) {
                val videos = page.feed.items.filterIsInstance<Video>()
                actions.play(videos, videos.indexOf(item))
            } else {
                actions.open(item)
            }
        },
    )
}

@Composable
fun SubscriptionsPage(feed: PagedState<Item>, actions: Actions) {
    if (Store.subscriptions.isEmpty()) {
        return Message(
            "No subscriptions yet", "Subscribe to a channel and its newest videos show up here.",
            "Import from YouTube", rememberSubscriptionImport(),
        )
    }
    // Imported channels come without their pictures.
    LaunchedEffect(Net.online) { Takeout.fetchPictures() }
    // The feed's videos get the picture their channel has now; it may have arrived after the feed.
    val pictures = Store.subscriptions.associate { it.url to it.thumbnail }
    FeedGrid(
        feed, actions,
        card = { item, onClick ->
            ItemCard(if (item is Video) item.copy(uploaderAvatar = pictures[item.uploaderUrl]) else item, onClick)
        },
        header = {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                rowItems(Store.subscriptions, key = { it.url }) { channel ->
                    Column(
                        Modifier.width(76.dp).clickable { actions.open(channel) },
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Avatar(channel.thumbnail, 56)
                        Text(
                            channel.title, style = MaterialTheme.typography.labelSmall, color = Muted,
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        },
    )
}

private enum class LibrarySection(val label: String) { HISTORY("History"), SAVED("Saved"), SETTINGS("Settings") }

@Composable
fun LibraryPage(actions: Actions) {
    var section by remember { mutableStateOf(LibrarySection.HISTORY) }
    Column {
        PillRow {
            LibrarySection.entries.forEach { Pill(it.label, section == it) { section = it } }
        }
        if (section == LibrarySection.SETTINGS) return@Column Settings()
        val showSaved = section == LibrarySection.SAVED
        val items: List<Video> = if (showSaved) Store.saved else Store.history
        LazyVerticalGrid(RowColumns, Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = LocalBottomSpace.current)) {
            if (!showSaved && items.isNotEmpty()) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    Box { TextButton(onClick = Store::clearHistory) { Text("Clear history") } }
                }
            }
            if (items.isEmpty()) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    Message(
                        if (showSaved) "No saved videos" else "No history yet",
                        if (showSaved) "Videos you save show up here." else "Videos you watch show up here.",
                    )
                }
            }
            itemsIndexed(items) { i, video ->
                // Saved videos play on as a queue, like a playlist.
                ItemRow(video) { if (showSaved) actions.play(Store.saved.toList(), i) else actions.open(video) }
            }
        }
    }
}

@Composable
private fun Settings() {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = LocalBottomSpace.current)) {
        Setting("Autoplay", "When a video ends, play the next one.", Store.autoplay, Store::changeAutoplay)
        Setting(
            "Offline mode",
            "Use no internet at all, even with a connection. Only downloads play, and nothing else is loaded.",
            Store.offlineMode, Store::changeOfflineMode,
        )
        Setting(
            "Pause for phone calls",
            "Pause while a call or the voice assistant has the sound, and play on afterwards. " +
                "Switch this off if videos pause when they should not.",
            Store.pauseForCalls, Store::changePauseForCalls,
        )
        Setting(
            "Import subscriptions from YouTube",
            "On takeout.google.com, export \"YouTube and YouTube Music\" with only the subscriptions selected. " +
                "Then choose the zip file it gives you, or the subscriptions.csv inside it.",
            rememberSubscriptionImport(),
        )
        UpdateSetting()
        // Which build this is: the version of a release, or "dev" for one made by hand.
        val context = LocalContext.current
        val version = remember { runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull() }
        Text(
            "RoundTube ${version.orEmpty()}", Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            style = MaterialTheme.typography.bodySmall, color = Muted,
        )
    }
}

/** The setting that looks for a newer release on GitHub, and installs it. */
@Composable
private fun UpdateSetting() {
    val context = LocalContext.current
    val latest = Update.latest
    // A build made by hand has no place among the releases. It can be replaced by the latest one.
    val offered = Update.newer ?: latest.takeIf { !Update.isRelease }
    val detail = when (Update.status) {
        Update.Status.CHECKING -> "Looking for a newer version…"
        Update.Status.DOWNLOADING -> "Downloading ${(Update.progress * 100).toInt()}%"
        Update.Status.IDLE -> Update.problem ?: when {
            offered != null && !Update.isRelease -> "This is a development build. Replace it with the latest release."
            offered != null -> "Download the new version and install it."
            latest != null -> "RoundTube ${Update.installed} is the latest version."
            else -> "Look for a newer version on GitHub."
        }
    }
    Setting(
        if (offered != null) "Update to RoundTube ${offered.version}" else "Check for updates", detail,
        onClick = { if (offered != null) Update.install(context) else Update.check() },
    )
}

/** A setting that is on or off. */
@Composable
private fun Setting(title: String, detail: String, on: Boolean, onChange: (Boolean) -> Unit) {
    Setting(title, detail, onClick = { onChange(!on) }) {
        Switch(
            checked = on, onCheckedChange = onChange,
            colors = SwitchDefaults.colors(checkedThumbColor = Color.White, checkedTrackColor = Accent),
        )
    }
}

@Composable
private fun Setting(title: String, detail: String, onClick: () -> Unit, control: (@Composable () -> Unit)? = null) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(detail, style = MaterialTheme.typography.bodySmall, color = Muted)
        }
        control?.invoke()
    }
}

/**
 * Returns what starts an import of subscriptions: the user chooses the file that
 * Google Takeout exported, and the channels in it are subscribed to.
 */
@Composable
private fun rememberSubscriptionImport(): () -> Unit {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val chooser = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { file ->
        if (file == null) return@rememberLauncherForActivityResult
        scope.launch {
            val channels = withContext(Dispatchers.IO) { runCatching { Takeout.subscriptions(context, file) }.getOrDefault(emptyList()) }
            val added = Store.addSubscriptions(channels)
            Takeout.fetchPictures()
            val result = when {
                channels.isEmpty() -> "No channels found in this file"
                added == 0 -> "You are subscribed to all ${channels.size} channels already"
                else -> "Subscribed to $added channels"
            }
            Toast.makeText(context, result, Toast.LENGTH_LONG).show()
        }
    }
    return {
        // The export has no fixed file type, so every file can be chosen.
        runCatching { chooser.launch("*/*") }
            .onFailure { Toast.makeText(context, "This device has no app to choose a file with", Toast.LENGTH_LONG).show() }
    }
}

@Composable
fun DownloadsPage(actions: Actions) {
    val context = LocalContext.current
    LazyVerticalGrid(RowColumns, Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = LocalBottomSpace.current)) {
        if (Downloads.items.isEmpty()) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Message("No downloads yet", "Tap Download under a video to watch it without internet.")
            }
        } else {
            item(span = { GridItemSpan(maxLineSpan) }) {
                val used = Downloads.items.sumOf { it.bytes }
                // The free space changes with what the downloads take up.
                val free = remember(used) { Downloads.freeBytes }
                Text(
                    "${Formatter.formatShortFileSize(context, used)} used · ${Formatter.formatShortFileSize(context, free)} free",
                    Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    style = MaterialTheme.typography.bodyMedium, color = Muted,
                )
            }
        }
        items(Downloads.items) { download ->
            Column {
                ItemRow(download.video) {
                    // Finished downloads play on as a queue; the rest cannot play yet.
                    val ready = Downloads.items.filter { it.status == DownloadStatus.DONE }.map { it.video }
                    val at = ready.indexOf(download.video)
                    if (at >= 0) actions.play(ready, at)
                }
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val failed = download.status == DownloadStatus.FAILED
                    Text(
                        joinDots(
                            when (download.status) {
                                DownloadStatus.QUEUED -> "Waiting"
                                DownloadStatus.RUNNING ->
                                    if (Store.offlineMode) "Paused in offline mode"
                                    else if (download.waiting) "Waiting for a connection" else "Downloading ${(download.progress * 100).toInt()}%"
                                DownloadStatus.DONE -> "Downloaded"
                                DownloadStatus.FAILED -> "Download failed"
                            },
                            download.bytes.takeIf { it > 0 }?.let { Formatter.formatShortFileSize(context, it) },
                        ),
                        Modifier.weight(1f),
                        style = MaterialTheme.typography.bodyMedium,
                        color = Muted,
                        maxLines = 1,
                    )
                    if (failed) TextButton(onClick = { Downloads.start(context, download.video) }) { Text("Retry") }
                    TextButton(onClick = { Downloads.remove(download) }) { Text("Delete") }
                }
                if (download.status == DownloadStatus.RUNNING) {
                    LinearProgressIndicator(
                        progress = { download.progress },
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                        color = Accent,
                    )
                }
            }
        }
    }
}

@Composable
fun PillRow(content: @Composable () -> Unit) {
    Row(
        Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) { content() }
}

@Composable
fun Avatar(url: String?, sizeDp: Int) {
    AsyncImage(
        url, contentDescription = null,
        modifier = Modifier.size(sizeDp.dp).clip(CircleShape).background(Raised),
        contentScale = ContentScale.Crop,
    )
}

@Composable
fun SubscribeButton(channel: Channel) {
    val subscribed = Store.isSubscribed(channel.url)
    Pill(if (subscribed) "Subscribed" else "Subscribe", selected = !subscribed) { Store.toggleSubscribed(channel) }
}

@Composable
private fun Thumbnail(item: Item, modifier: Modifier) {
    Box(modifier.aspectRatio(16 / 9f).clip(RoundedCornerShape(12.dp)).background(Raised)) {
        AsyncImage(item.thumbnail, contentDescription = null, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        val badge = when (item) {
            is Video -> if (item.live) "LIVE" else formatDuration(item.durationSec)
            is Playlist -> if (item.count > 0) "${item.count} videos" else "Playlist"
            else -> ""
        }
        if (badge.isNotEmpty()) {
            Text(
                badge,
                Modifier.align(Alignment.BottomEnd).padding(6.dp)
                    .background(if (badge == "LIVE") Accent else Color.Black.copy(alpha = 0.8f), RoundedCornerShape(4.dp))
                    .padding(horizontal = 4.dp),
                color = Color.White,
                style = MaterialTheme.typography.labelSmall,
            )
        }
        // As on YouTube: a red line shows how much of the video has been watched.
        val watched = if (item is Video) Store.watched(item) else 0f
        if (watched > 0f) {
            Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(4.dp).background(Color.White.copy(alpha = 0.3f)))
            Box(Modifier.align(Alignment.BottomStart).fillMaxWidth(watched).height(4.dp).background(Accent))
        }
    }
}

/** The three dots on a video in a list: what can be done with it without opening it. */
@Composable
private fun VideoMenu(video: Video) {
    val context = LocalContext.current
    var open by remember { mutableStateOf(false) }
    Box {
        // Narrow, to leave the title its room; a touch a little beside it still counts.
        Box(
            Modifier.size(width = 24.dp, height = 40.dp).clip(CircleShape).clickable { open = true },
            contentAlignment = Alignment.Center,
        ) { Icon(Icons.Filled.MoreVert, contentDescription = "More", tint = Muted) }
        DropdownMenu(open, onDismissRequest = { open = false }) {
            val choice: @Composable (String, String, () -> Unit) -> Unit = { label, done, action ->
                DropdownMenuItem(
                    text = { Text(label) },
                    onClick = {
                        open = false
                        action()
                        Toast.makeText(context, done, Toast.LENGTH_SHORT).show()
                    },
                )
            }
            choice("Play next", "Plays next") { Playback.enqueue(video, next = true) }
            choice("Add to queue", "Added to the queue") { Playback.enqueue(video, next = false) }
            if (Playback.isQueued(video)) choice("Remove from queue", "Removed from the queue") { Playback.dequeue(video) }
        }
    }
}

private fun subtitle(item: Item): String = when (item) {
    is Video -> joinDots(
        item.uploader,
        formatCount(item.views).takeIf { it.isNotEmpty() }?.let { if (item.live) "$it watching" else "$it views" },
        item.uploaded,
    )
    is Channel -> formatCount(item.subscribers).takeIf { it.isNotEmpty() }?.let { "$it subscribers" } ?: "Channel"
    is Playlist -> joinDots("Playlist", item.uploader)
}

/** Big card for feeds: picture on top, channel picture, title and details below. */
@Composable
fun ItemCard(item: Item, onClick: () -> Unit) {
    if (item is Channel) {
        return Column(
            Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Avatar(item.thumbnail, 96)
            Text(item.title, style = MaterialTheme.typography.titleMedium, maxLines = 1, textAlign = TextAlign.Center)
            Text(subtitle(item), color = Muted, style = MaterialTheme.typography.bodySmall)
        }
    }
    Column(Modifier.fillMaxWidth().clickable(onClick = onClick), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Thumbnail(item, Modifier.fillMaxWidth())
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            // Lists of one channel's videos come without its picture.
            if (item is Video && !item.uploaderAvatar.isNullOrEmpty()) Avatar(item.uploaderAvatar, 36)
            TitleAndMenu(item, Modifier.weight(1f))
        }
    }
}

/** Compact row for side lists: small picture left, title and details right. */
@Composable
fun ItemRow(item: Item, onClick: () -> Unit) {
    Row(
        // The menu button brings its own space on the right.
        Modifier.fillMaxWidth().clickable(onClick = onClick)
            .padding(start = 12.dp, top = 6.dp, end = if (item is Video) 4.dp else 12.dp, bottom = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // The picture takes up to 160dp, less in a narrow side panel so the title keeps its room.
        val picture = Modifier.weight(0.8f, fill = false).widthIn(max = 160.dp)
        if (item is Channel) {
            Box(picture, contentAlignment = Alignment.Center) { Avatar(item.thumbnail, 72) }
        } else {
            Thumbnail(item, picture)
        }
        TitleAndMenu(item, Modifier.weight(1f))
    }
}

/** Title and details of [item], and for a video its menu button right beside them. */
@Composable
private fun TitleAndMenu(item: Item, modifier: Modifier) {
    Row(modifier) {
        Column(Modifier.weight(1f)) {
            Text(
                item.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Medium,
                maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
            Text(subtitle(item), color = Muted, style = MaterialTheme.typography.bodySmall, maxLines = 2)
        }
        if (item is Video) VideoMenu(item)
    }
}

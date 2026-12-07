package com.roundtube

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** A list that loads page by page and keeps what it loaded while the user is elsewhere. */
class PagedState<T>(private val first: () -> Paged<T>) {
    private val scope = MainScope()
    private var more: (() -> Paged<T>)? = null
    private var started = false

    val items = mutableStateListOf<T>()
    var loading by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    val hasMore get() = !started || more != null

    fun loadNext() {
        if (loading) return
        val fetch = (if (started) more else first) ?: return
        loading = true
        error = null
        scope.launch {
            try {
                val page = withContext(Dispatchers.IO) { fetch() }
                items += page.items
                more = page.more
                started = true
            } catch (e: Exception) {
                error = e.message ?: e.toString()
            }
            loading = false
        }
    }
}

sealed interface Page
data object Home : Page
data object Library : Page
data object UpNext : Page
data object Comments : Page

/** Search results, a channel or a playlist. */
class ListPage(
    val title: String,
    /** Playlist behaviour: tapping a video queues the whole list from there. */
    val queueAll: Boolean = false,
    load: (ListPage) -> Feed,
) : Page {
    var channel by mutableStateOf<Channel?>(null)
    val feed = PagedState { load(this) }
}

fun searchPage(query: String) = ListPage("Results for \"$query\"") { YouTube.search(query) }

fun channelPage(url: String, name: String) = ListPage(name) { page ->
    YouTube.channel(url).also { page.channel = it.channel }.feed
}

fun playlistPage(url: String, name: String) = ListPage(name, queueAll = true) { YouTube.playlist(url) }

/** Rows of [state], then a footer that fetches the next page once it scrolls into view. */
fun <T> LazyListScope.paged(state: PagedState<T>, row: @Composable (Int, T) -> Unit) {
    itemsIndexed(state.items) { index, item -> row(index, item) }
    item {
        when {
            state.loading -> LinearProgressIndicator(Modifier.fillMaxWidth().padding(16.dp))
            state.error != null -> Column(Modifier.padding(12.dp)) {
                Text(state.error.orEmpty(), color = MaterialTheme.colorScheme.error)
                TextButton(onClick = state::loadNext) { Text("Retry") }
            }
            state.hasMore -> LaunchedEffect(state.items.size) { state.loadNext() }
            state.items.isEmpty() -> Text("Nothing here", Modifier.padding(16.dp))
        }
    }
}

@Composable
fun HomePage(open: (Item) -> Unit) {
    val kiosks = remember { runCatching { YouTube.kiosks() }.getOrDefault(emptyList()) }
    val feeds = remember { kiosks.associate { (id, _) -> id to PagedState { YouTube.kiosk(id) } } }
    var selected by remember { mutableStateOf(kiosks.firstOrNull()?.first) }

    Column {
        Row(
            Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            kiosks.forEach { (id, name) ->
                FilterChip(selected == id, onClick = { selected = id }, label = { Text(name) })
            }
        }
        feeds[selected]?.let { feed ->
            LazyColumn(Modifier.fillMaxSize()) {
                paged(feed) { _, item -> ItemRow(item) { open(item) } }
            }
        }
    }
}

@Composable
fun ListPageContent(page: ListPage, open: (Item) -> Unit) {
    LazyColumn(Modifier.fillMaxSize()) {
        item {
            Row(
                Modifier.fillMaxWidth().padding(12.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                page.channel?.let { Avatar(it.thumbnail, 48) }
                Column(Modifier.weight(1f)) {
                    Text(page.channel?.title ?: page.title, style = MaterialTheme.typography.titleLarge, maxLines = 2)
                    page.channel?.takeIf { it.subscribers >= 0 }?.let {
                        Text("${formatCount(it.subscribers)} subscribers", style = MaterialTheme.typography.bodyMedium)
                    }
                }
                page.channel?.let { SubscribeButton(it) }
                if (page.queueAll && page.feed.items.any { it is Video }) {
                    Button(onClick = { Playback.play(page.feed.items.filterIsInstance<Video>()) }) { Text("Play all") }
                }
            }
        }
        paged(page.feed) { _, item ->
            ItemRow(item) {
                if (page.queueAll && item is Video) {
                    val videos = page.feed.items.filterIsInstance<Video>()
                    Playback.play(videos, videos.indexOf(item))
                } else {
                    open(item)
                }
            }
        }
    }
}

@Composable
fun LibraryPage(open: (Item) -> Unit) {
    var tab by remember { mutableStateOf(0) }
    val tabs = listOf("History", "Downloads", "Saved", "Subscriptions")
    Column {
        Row(
            Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            tabs.forEachIndexed { i, name ->
                FilterChip(tab == i, onClick = { tab = i }, label = { Text(name) })
            }
        }
        if (tab == 1) return@Column DownloadList()
        val items: List<Item> = when (tab) {
            0 -> Store.history
            2 -> Store.saved
            else -> Store.subscriptions
        }
        LazyColumn(Modifier.fillMaxSize()) {
            if (tab == 0 && items.isNotEmpty()) {
                item { TextButton(onClick = Store::clearHistory) { Text("Clear history") } }
            }
            if (items.isEmpty()) item { Text("Nothing here yet", Modifier.padding(16.dp)) }
            itemsIndexed(items) { i, item ->
                ItemRow(item) {
                    // Saved videos play on as a queue, like a playlist.
                    if (tab == 2) Playback.play(Store.saved.toList(), i) else open(item)
                }
            }
        }
    }
}

@Composable
private fun DownloadList() {
    val context = LocalContext.current
    LazyColumn(Modifier.fillMaxSize()) {
        if (Downloads.items.isEmpty()) item { Text("No downloads yet", Modifier.padding(16.dp)) }
        itemsIndexed(Downloads.items) { _, download ->
            Column {
                ItemRow(download.video) {
                    // Finished downloads play on as a queue; the rest cannot play yet.
                    val ready = Downloads.items.filter { it.status == DownloadStatus.DONE }.map { it.video }
                    val at = ready.indexOf(download.video)
                    if (at >= 0) Playback.play(ready, at)
                }
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        when (download.status) {
                            DownloadStatus.QUEUED -> "Waiting"
                            DownloadStatus.RUNNING -> "Downloading ${(download.progress * 100).toInt()}%"
                            DownloadStatus.DONE -> "Downloaded"
                            DownloadStatus.FAILED -> "Failed: ${download.error.orEmpty()}"
                        },
                        Modifier.weight(1f),
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (download.status == DownloadStatus.FAILED) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        maxLines = 2,
                    )
                    if (download.status == DownloadStatus.FAILED) {
                        TextButton(onClick = { Downloads.start(context, download.video) }) { Text("Retry") }
                    }
                    TextButton(onClick = { Downloads.remove(download) }) { Text("Delete") }
                }
                if (download.status == DownloadStatus.RUNNING) {
                    LinearProgressIndicator(
                        progress = { download.progress },
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                    )
                }
            }
        }
    }
}

@Composable
fun UpNextPage(open: (Item) -> Unit) {
    val queue = Playback.queue
    val index = Playback.index
    LazyColumn(Modifier.fillMaxSize()) {
        if (index < queue.lastIndex) {
            item { SectionTitle("Queue") }
            itemsIndexed(queue.drop(index + 1)) { i, video ->
                ItemRow(video) { Playback.jumpTo(index + 1 + i) }
            }
        }
        item { SectionTitle("Related") }
        itemsIndexed(Playback.details?.related.orEmpty()) { _, item -> ItemRow(item) { open(item) } }
    }
}

@Composable
fun CommentsPage() {
    val url = Playback.details?.video?.url ?: return
    val state = remember(url) { PagedState { YouTube.comments(url) } }
    LazyColumn(Modifier.fillMaxSize()) {
        paged(state) { _, comment ->
            Row(Modifier.fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Avatar(comment.avatar, 36)
                Column {
                    Text(
                        joinDots(if (comment.pinned) "Pinned" else null, comment.author, comment.date),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(comment.text, style = MaterialTheme.typography.bodyMedium)
                    if (comment.likes.isNotEmpty()) {
                        Text("${comment.likes} likes", style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
        }
    }
}

@Composable
fun SectionTitle(text: String) {
    Text(text, Modifier.padding(12.dp), style = MaterialTheme.typography.titleMedium)
}

@Composable
fun Avatar(url: String?, sizeDp: Int) {
    AsyncImage(
        url, contentDescription = null,
        modifier = Modifier.size(sizeDp.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceVariant),
        contentScale = ContentScale.Crop,
    )
}

@Composable
fun SubscribeButton(channel: Channel) {
    if (Store.isSubscribed(channel.url)) {
        OutlinedButton(onClick = { Store.toggleSubscribed(channel) }) { Text("Subscribed") }
    } else {
        Button(onClick = { Store.toggleSubscribed(channel) }) { Text("Subscribe") }
    }
}

@Composable
fun ItemRow(item: Item, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (item is Channel) {
            Box(Modifier.width(160.dp), contentAlignment = Alignment.Center) { Avatar(item.thumbnail, 72) }
        } else {
            Box(Modifier.width(160.dp).aspectRatio(16 / 9f).clip(RoundedCornerShape(8.dp))) {
                AsyncImage(
                    item.thumbnail, contentDescription = null,
                    modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceVariant),
                    contentScale = ContentScale.Crop,
                )
                val badge = when (item) {
                    is Video -> if (item.live) "LIVE" else formatDuration(item.durationSec)
                    is Playlist -> if (item.count > 0) "${item.count} videos" else "Playlist"
                    else -> ""
                }
                if (badge.isNotEmpty()) {
                    Text(
                        badge,
                        Modifier.align(Alignment.BottomEnd).padding(4.dp)
                            .background(Color.Black.copy(alpha = 0.75f), RoundedCornerShape(4.dp))
                            .padding(horizontal = 4.dp),
                        color = Color.White,
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
            }
        }
        Column {
            Text(item.title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(
                when (item) {
                    is Video -> joinDots(
                        item.uploader,
                        formatCount(item.views).takeIf { it.isNotEmpty() }?.let { "$it views" },
                        item.uploaded,
                    )
                    is Channel -> formatCount(item.subscribers).takeIf { it.isNotEmpty() }
                        ?.let { "$it subscribers" } ?: "Channel"
                    is Playlist -> joinDots("Playlist", item.uploader)
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
            )
        }
    }
}

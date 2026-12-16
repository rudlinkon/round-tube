package com.roundtube

import android.Manifest
import android.content.ComponentName
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.speech.RecognizerIntent
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.coerceIn
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.schabi.newpipe.extractor.StreamingService.LinkType

class MainActivity : ComponentActivity() {
    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var controller by mutableStateOf<MediaController?>(null)

    /** A YouTube link another app asked us to open. */
    private var incomingLink by mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 33) {
            registerForActivityResult(ActivityResultContracts.RequestPermission()) {}
                .launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (savedInstanceState == null) incomingLink = linkFrom(intent)
        setContent {
            AppTheme {
                Surface(Modifier.fillMaxSize()) {
                    Screen(controller, incomingLink) { incomingLink = null }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        linkFrom(intent)?.let { incomingLink = it }
    }

    private fun linkFrom(intent: Intent): String? = when (intent.action) {
        Intent.ACTION_VIEW -> intent.dataString
        // Shared text is often "Title https://youtu.be/...".
        Intent.ACTION_SEND -> intent.getStringExtra(Intent.EXTRA_TEXT)
            ?.split(Regex("\\s+"))?.lastOrNull { it.startsWith("http") }
        else -> null
    }

    // The activity only holds a remote control for the player in PlaybackService.
    override fun onStart() {
        super.onStart()
        Update.checkIfDue()
        val token = SessionToken(this, ComponentName(this, PlaybackService::class.java))
        val future = MediaController.Builder(this, token).buildAsync()
        controllerFuture = future
        future.addListener(
            { controller = runCatching { future.get() }.getOrNull() },
            ContextCompat.getMainExecutor(this),
        )
    }

    override fun onStop() {
        controller = null
        controllerFuture?.let(MediaController::releaseFuture)
        controllerFuture = null
        super.onStop()
    }
}

private enum class Tab(val label: String, val icon: ImageVector) {
    HOME("Home", Icons.Filled.Home),
    SUBSCRIPTIONS("Subscriptions", AppIcons.Subscriptions),
    DOWNLOADS("Downloads", AppIcons.Download),
    LIBRARY("You", Icons.Filled.AccountCircle),
}

@Composable
private fun Screen(controller: MediaController?, incomingLink: String?, onLinkHandled: () -> Unit) {
    val scope = rememberCoroutineScope()
    val home = remember { HomeState() }
    var tab by remember { mutableStateOf(Tab.HOME) }
    // Search results, channels and playlists opened on top of the current tab.
    val stack = remember { mutableStateListOf<ListPage>() }
    // True while the playing video fills the screen; false while it sits in the mini player.
    var watching by remember { mutableStateOf(false) }
    var fullscreen by remember { mutableStateOf(false) }
    var searching by remember { mutableStateOf(false) }
    var searchText by remember { mutableStateOf("") }
    var suggestions by remember { mutableStateOf(emptyList<String>()) }
    val keyboard = LocalSoftwareKeyboardController.current
    val hasMedia = Playback.index >= 0

    val subscribed = Store.subscriptions.toList()
    val subscriptionFeed = remember(subscribed.map { it.url }) { PagedState { YouTube.subscriptionFeed(subscribed) } }

    fun select(target: Tab) {
        stack.clear()
        searching = false
        watching = false
        fullscreen = false
        tab = target
    }

    val actions = remember {
        Actions(
            open = { item ->
                when (item) {
                    is Video -> { Playback.play(item); watching = true }
                    is Channel -> { stack.add(channelPage(item.url, item.title)); watching = false }
                    is Playlist -> { stack.add(playlistPage(item.url, item.title)); watching = false }
                }
            },
            play = { videos, at -> Playback.play(videos, at); watching = true },
            goToDownloads = { select(Tab.DOWNLOADS) },
        )
    }

    /** Runs what was typed: a search, or a pasted link to a video, channel or playlist. */
    fun submit(text: String) {
        val query = text.trim()
        if (query.isEmpty()) return
        keyboard?.hide()
        searching = false
        if (!query.startsWith("http")) {
            searchText = query
            Store.addSearch(query)
            stack.add(searchPage(query))
            return
        }
        scope.launch {
            val type = withContext(Dispatchers.IO) { runCatching { YouTube.linkType(query) }.getOrNull() }
            when (type) {
                LinkType.CHANNEL -> stack.add(channelPage(query, "Channel"))
                LinkType.PLAYLIST -> stack.add(playlistPage(query, "Playlist"))
                else -> actions.open(Video(query))
            }
        }
    }

    // A search by voice goes through the device's own speech app, where it has one.
    val context = LocalContext.current
    val speech = remember {
        Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_WEB_SEARCH)
    }
    val canListen = remember { speech.resolveActivity(context.packageManager) != null }
    val listener = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        // The first of the texts it heard is the most likely one.
        result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.let(::submit)
    }
    val listen: (() -> Unit)? = if (!canListen) null else {
        {
            keyboard?.hide()
            runCatching { listener.launch(speech) }
        }
    }

    // Wait for the player service before opening a link from another app.
    LaunchedEffect(incomingLink, controller) {
        if (incomingLink != null && controller != null) {
            submit(incomingLink)
            onLinkHandled()
        }
    }

    // A closed video leaves the watch page and fullscreen.
    LaunchedEffect(hasMedia) {
        if (!hasMedia) {
            watching = false
            fullscreen = false
        }
    }

    LaunchedEffect(searchText, searching) {
        if (!searching || searchText.isBlank() || searchText.startsWith("http")) {
            suggestions = emptyList()
            return@LaunchedEffect
        }
        delay(300) // wait for a pause in typing
        suggestions = withContext(Dispatchers.IO) { runCatching { YouTube.suggestions(searchText) }.getOrDefault(emptyList()) }
    }

    val expanded = hasMedia && watching
    SystemBars(hidden = expanded && fullscreen)
    BackHandler(enabled = expanded || searching || stack.isNotEmpty() || tab != Tab.HOME) {
        when {
            expanded && fullscreen -> fullscreen = false
            expanded -> watching = false
            searching -> searching = false
            stack.isNotEmpty() -> stack.removeAt(stack.lastIndex)
            else -> tab = Tab.HOME
        }
    }

    if (expanded) {
        WatchPage(controller, fullscreen, { fullscreen = it }, onMinimize = { watching = false }, actions)
        return
    }

    // [wide] is landscape. With [floatingWidth] the mini player is a card that wide in a corner; without, a bar.
    val content: @Composable (Modifier, Boolean, Dp?) -> Unit = { modifier, wide, floatingWidth ->
        Column(modifier) {
            TopBar(
                wide = wide,
                searching = searching,
                text = searchText,
                page = stack.lastOrNull(),
                onText = { searchText = it },
                onSearch = {
                    // Start empty unless a search is being changed.
                    if (stack.lastOrNull()?.query == null) searchText = ""
                    searching = true
                },
                onBack = { if (searching) searching = false else stack.removeAt(stack.lastIndex) },
                onSubmit = ::submit,
                onVoice = listen,
            )
            if (Store.offlineMode) {
                OfflineModeBar()
            } else if (!Net.online) {
                Text(
                    "No connection", Modifier.fillMaxWidth().background(Raised).padding(4.dp),
                    style = MaterialTheme.typography.labelMedium, textAlign = TextAlign.Center,
                )
            }
            // The keyboard leaves no room for it.
            if (!searching) UpdateBar()
            // The keyboard leaves no room for a floating player.
            val cardWidth = floatingWidth?.takeIf { hasMedia && !searching }
            Box(Modifier.weight(1f)) {
                val page = stack.lastOrNull()
                // Lists end with room to scroll their last rows clear of the card.
                CompositionLocalProvider(LocalBottomSpace provides (cardWidth?.let { it * 9 / 16 + 84.dp } ?: 0.dp)) {
                    when {
                        searching -> SearchList(searchText, suggestions, ::submit)
                        page != null -> ListPageContent(page, actions)
                        tab == Tab.HOME -> HomePage(home, actions)
                        tab == Tab.SUBSCRIPTIONS -> SubscriptionsPage(subscriptionFeed, actions)
                        tab == Tab.DOWNLOADS -> DownloadsPage(actions)
                        else -> LibraryPage(actions)
                    }
                }
                cardWidth?.let { width ->
                    MiniPlayer(
                        controller, Modifier.align(Alignment.BottomEnd).padding(12.dp).width(width),
                        floating = true, onExpand = { watching = true },
                    )
                }
            }
            if (hasMedia && floatingWidth == null) MiniPlayer(controller, onExpand = { watching = true })
        }
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        if (maxWidth > maxHeight) {
            // Height is scarce in landscape: the tabs go to the side, and the mini player floats in a
            // corner as a card of at most half the page's height, if that still leaves it a fair picture.
            val floatingWidth = min((maxWidth * 0.28f).coerceIn(220.dp, 340.dp), ((maxHeight - 56.dp) / 2 - 56.dp) * 16 / 9)
                .takeIf { it >= 220.dp }
            Row {
                Column(Modifier.width(88.dp).fillMaxHeight().padding(top = 8.dp)) {
                    Tab.entries.forEach {
                        val item = Modifier.fillMaxWidth().height(72.dp).padding(horizontal = 4.dp, vertical = 2.dp)
                            .clip(RoundedCornerShape(12.dp)).background(if (tab == it) Raised else Color.Transparent)
                        NavItem(it, tab == it, item) { select(it) }
                    }
                }
                content(Modifier.weight(1f).fillMaxHeight(), true, floatingWidth)
            }
        } else {
            Column {
                content(Modifier.weight(1f).fillMaxWidth(), false, null)
                Row(Modifier.fillMaxWidth().height(56.dp)) {
                    Tab.entries.forEach { NavItem(it, tab == it, Modifier.weight(1f).fillMaxHeight()) { select(it) } }
                }
            }
        }
    }
}

/** Under the search field: the earlier searches that fit what is typed, then YouTube's suggestions. */
@Composable
private fun SearchList(text: String, suggestions: List<String>, onPick: (String) -> Unit) {
    val typed = text.trim()
    // All of them before anything is typed; after that the few that fit, to leave the suggestions their room.
    val earlier = Store.searches.filter { it.contains(typed, ignoreCase = true) }.let { if (typed.isEmpty()) it else it.take(3) }
    LazyColumn(Modifier.fillMaxSize()) {
        items(earlier, key = { it }) { search ->
            SearchRow(AppIcons.History, search, onClick = { onPick(search) }) {
                IconButton(onClick = { Store.removeSearch(search) }) {
                    Icon(Icons.Filled.Close, contentDescription = "Remove", tint = Muted)
                }
            }
        }
        items(suggestions.filter { suggestion -> earlier.none { it.equals(suggestion, ignoreCase = true) } }) { suggestion ->
            SearchRow(Icons.Filled.Search, suggestion, onClick = { onPick(suggestion) })
        }
        if (typed.isEmpty() && earlier.isNotEmpty()) {
            item { TextButton(onClick = Store::clearSearches, Modifier.padding(horizontal = 4.dp)) { Text("Clear search history") } }
        }
    }
}

@Composable
private fun SearchRow(icon: ImageVector, text: String, onClick: () -> Unit, trailing: (@Composable () -> Unit)? = null) {
    Row(
        // A button at the end brings its own space.
        Modifier.fillMaxWidth().clickable(onClick = onClick).heightIn(min = 56.dp)
            .padding(start = 16.dp, end = if (trailing == null) 16.dp else 4.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = Muted)
        Text(text, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
        trailing?.invoke()
    }
}

@Composable
private fun NavItem(tab: Tab, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val color = if (selected) Color.White else Muted
    Column(
        modifier.clickable(onClick = onClick),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(tab.icon, contentDescription = null, tint = color)
        Text(tab.label, color = color, style = MaterialTheme.typography.labelSmall, maxLines = 1)
    }
}

/** Hides the status and navigation bars while [hidden], for a video that fills the screen. */
@Composable
private fun SystemBars(hidden: Boolean) {
    val window = LocalActivity.current?.window ?: return
    val view = LocalView.current
    LaunchedEffect(window, hidden) {
        val bars = WindowCompat.getInsetsController(window, view)
        if (hidden) {
            // A swipe from the edge of the screen brings them back for a moment.
            bars.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            bars.hide(WindowInsetsCompat.Type.systemBars())
        } else {
            bars.show(WindowInsetsCompat.Type.systemBars())
        }
    }
}

@Composable
private fun TopBar(
    /** There is room for a search field that is always in view. */
    wide: Boolean,
    searching: Boolean,
    text: String,
    /** The page open on top of the tabs, if any. */
    page: ListPage?,
    onText: (String) -> Unit,
    onSearch: () -> Unit,
    onBack: () -> Unit,
    onSubmit: (String) -> Unit,
    /** Starts a search by voice; null on a device that cannot listen. */
    onVoice: (() -> Unit)?,
) {
    Row(Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        if (searching || page != null) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") }
        }
        when {
            searching -> {
                val focus = remember { FocusRequester() }
                LaunchedEffect(Unit) { focus.requestFocus() }
                TextField(
                    value = text,
                    onValueChange = onText,
                    modifier = Modifier.weight(1f).focusRequester(focus),
                    placeholder = { Text("Search") },
                    singleLine = true,
                    shape = CircleShape,
                    colors = TextFieldDefaults.colors(
                        focusedContainerColor = Raised,
                        unfocusedContainerColor = Raised,
                        focusedIndicatorColor = Color.Transparent,
                        unfocusedIndicatorColor = Color.Transparent,
                        cursorColor = Color.White,
                    ),
                    trailingIcon = {
                        if (text.isNotEmpty()) {
                            IconButton(onClick = { onText("") }) { Icon(Icons.Filled.Close, contentDescription = "Clear") }
                        } else if (onVoice != null) {
                            VoiceButton(onVoice)
                        }
                    },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { onSubmit(text) }),
                )
            }
            // As on the YouTube site: name on the left, search field in the middle, holding the search if there is one.
            wide -> {
                Box(Modifier.weight(1f)) {
                    when {
                        page == null -> Logo(Modifier)
                        page.query == null -> PageTitle(page.title, Modifier)
                    }
                }
                Row(
                    Modifier.weight(2f).height(40.dp).clip(CircleShape).background(Raised)
                        .clickable(onClick = onSearch).padding(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Filled.Search, contentDescription = null, tint = Muted, modifier = Modifier.size(20.dp))
                    Text(
                        page?.query ?: "Search",
                        color = if (page?.query == null) Muted else MaterialTheme.colorScheme.onSurface,
                        style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
                // As on the YouTube site, the microphone has its own round button beside the field.
                Box(Modifier.weight(1f).padding(start = 8.dp)) {
                    onVoice?.let { Box(Modifier.clip(CircleShape).background(Raised)) { VoiceButton(it) } }
                }
            }
            page != null -> PageTitle(
                page.title,
                // Tapping the text of a search opens it for editing, as on YouTube.
                Modifier.weight(1f).clickable(enabled = page.query != null, onClick = onSearch),
            )
            else -> Logo(Modifier.weight(1f))
        }
        if (!searching && !wide) {
            onVoice?.let { VoiceButton(it) }
            IconButton(onClick = onSearch) { Icon(Icons.Filled.Search, contentDescription = "Search") }
        }
    }
}

/** Says that offline mode is on, which explains the empty pages, and offers the way out. */
@Composable
private fun OfflineModeBar() {
    Row(
        Modifier.fillMaxWidth().background(Raised).padding(horizontal = 16.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            "Offline mode: only downloads play", Modifier.weight(1f),
            style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis,
        )
        Pill("Switch off") { Store.changeOfflineMode(false) }
    }
}

/** Says that a newer release exists, and offers to install it. */
@Composable
private fun UpdateBar() {
    val release = Update.announced ?: return
    val context = LocalContext.current
    Row(
        Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainer).padding(horizontal = 16.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            Update.problem ?: "RoundTube ${release.version} is available", Modifier.weight(1f),
            style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis,
        )
        if (Update.status == Update.Status.DOWNLOADING) {
            Text(
                "Downloading ${(Update.progress * 100).toInt()}%", Modifier.heightIn(min = 40.dp).padding(top = 10.dp),
                style = MaterialTheme.typography.labelLarge, color = Muted,
            )
        } else {
            Pill("Update", selected = true) { Update.install(context) }
            Pill("Later", onClick = Update::postpone)
        }
    }
}

@Composable
private fun VoiceButton(onClick: () -> Unit) {
    IconButton(onClick = onClick) { Icon(AppIcons.Mic, contentDescription = "Search by voice") }
}

@Composable
private fun Logo(modifier: Modifier) {
    Row(
        modifier.padding(start = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(28.dp).background(Accent, CircleShape), contentAlignment = Alignment.Center) {
            Icon(Icons.Filled.PlayArrow, contentDescription = null, tint = Color.White, modifier = Modifier.size(20.dp))
        }
        Text("RoundTube", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, maxLines = 1)
    }
}

@Composable
private fun PageTitle(title: String, modifier: Modifier) {
    Text(
        title, modifier.padding(8.dp),
        style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
    )
}

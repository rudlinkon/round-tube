package com.roundtube

import android.Manifest
import android.content.ComponentName
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.media3.ui.PlayerView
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
            MaterialTheme(colorScheme = darkColorScheme()) {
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

@Composable
private fun Screen(controller: MediaController?, incomingLink: String?, onLinkHandled: () -> Unit) {
    val scope = rememberCoroutineScope()
    val stack = remember { mutableStateListOf<Page>(Home) }
    var fullscreen by remember { mutableStateOf(false) }
    val hasMedia = Playback.index >= 0

    /** Brings [page] to the top; a page already in the stack moves instead of repeating. */
    fun show(page: Page) {
        stack.removeAll { it === page }
        stack.add(page)
    }

    fun open(item: Item) = when (item) {
        is Video -> Playback.play(item)
        is Channel -> show(channelPage(item.url, item.title))
        is Playlist -> show(playlistPage(item.url, item.title))
    }

    /** Runs what was typed: a search, or a pasted link to a video, channel or playlist. */
    fun submit(text: String) {
        val query = text.trim()
        if (query.isEmpty()) return
        if (!query.startsWith("http")) return show(searchPage(query))
        scope.launch {
            val type = withContext(Dispatchers.IO) { runCatching { YouTube.linkType(query) }.getOrNull() }
            when (type) {
                LinkType.CHANNEL -> show(channelPage(query, "Channel"))
                LinkType.PLAYLIST -> show(playlistPage(query, "Playlist"))
                else -> Playback.play(Video(query))
            }
        }
    }

    // Wait for the player service before opening a link from another app.
    LaunchedEffect(incomingLink, controller) {
        if (incomingLink != null && controller != null) {
            submit(incomingLink)
            onLinkHandled()
        }
    }

    // A closed video leaves fullscreen too, or the lists would stay hidden next time.
    LaunchedEffect(hasMedia) {
        if (!hasMedia) fullscreen = false
    }

    BackHandler(enabled = stack.size > 1 && !fullscreen) { stack.removeAt(stack.lastIndex) }

    val player: @Composable (Modifier) -> Unit = { modifier ->
        AndroidView(
            modifier = modifier,
            factory = { context ->
                PlayerView(context).apply {
                    keepScreenOn = true
                    setShowBuffering(PlayerView.SHOW_BUFFERING_WHEN_PLAYING)
                    setShowSubtitleButton(true)
                    setFullscreenButtonClickListener { fullscreen = it }
                }
            },
            update = { it.player = controller },
        )
    }
    val browser: @Composable (Modifier) -> Unit = { modifier ->
        Column(modifier) {
            var searching by remember { mutableStateOf(false) }
            var suggestions by remember { mutableStateOf(emptyList<String>()) }
            var picked by remember { mutableStateOf<String?>(null) }
            TopBar(
                canGoBack = stack.size > 1,
                hasMedia = hasMedia,
                current = stack.last(),
                onBack = { stack.removeAt(stack.lastIndex) },
                onShow = ::show,
                onSubmit = ::submit,
                onSuggestions = { active, list -> searching = active; suggestions = list },
                picked = picked,
            )
            if (searching && suggestions.isNotEmpty()) {
                LazyColumn(Modifier.fillMaxSize()) {
                    items(suggestions) { suggestion ->
                        Text(
                            suggestion,
                            Modifier.fillMaxWidth().clickable {
                                picked = suggestion
                                submit(suggestion)
                            }.padding(16.dp),
                            style = MaterialTheme.typography.bodyLarge,
                        )
                    }
                }
            } else {
                when (val page = stack.last()) {
                    Home -> HomePage(::open)
                    Library -> LibraryPage(::open)
                    UpNext -> UpNextPage(::open)
                    Comments -> CommentsPage()
                    is ListPage -> ListPageContent(page, ::open)
                }
            }
        }
    }
    val showBrowser = !(fullscreen && hasMedia)
    val openChannel: (Channel) -> Unit = { show(channelPage(it.url, it.title)) }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        if (maxWidth > maxHeight) {
            Row {
                if (hasMedia) {
                    Column(Modifier.weight(1.4f).fillMaxHeight()) {
                        player(if (showBrowser) Modifier.fillMaxWidth().aspectRatio(16 / 9f) else Modifier.fillMaxSize())
                        if (showBrowser) VideoInfo(Modifier.weight(1f), openChannel)
                    }
                }
                if (showBrowser) browser(Modifier.weight(1f).fillMaxHeight())
            }
        } else {
            Column {
                if (hasMedia) {
                    player(if (showBrowser) Modifier.fillMaxWidth().aspectRatio(16 / 9f) else Modifier.fillMaxSize())
                    if (showBrowser) VideoInfo(Modifier.heightIn(max = 210.dp), openChannel)
                }
                if (showBrowser) browser(Modifier.weight(1f).fillMaxWidth())
            }
        }
    }
}

@Composable
private fun TopBar(
    canGoBack: Boolean,
    hasMedia: Boolean,
    current: Page,
    onBack: () -> Unit,
    onShow: (Page) -> Unit,
    onSubmit: (String) -> Unit,
    /** Whether the user is typing a search, and what to suggest for its text. */
    onSuggestions: (Boolean, List<String>) -> Unit,
    /** Set to put a tapped suggestion in the box and close the keyboard. */
    picked: String?,
) {
    var text by remember { mutableStateOf("") }
    // True from the first keystroke until the search is sent or the user goes elsewhere.
    var typing by remember { mutableStateOf(false) }
    val keyboard = LocalSoftwareKeyboardController.current
    // Clearing focus alone hands it straight back to the only text field, so
    // focus is parked on an invisible element instead.
    val focusSink = remember { FocusRequester() }
    val done = {
        typing = false
        focusSink.requestFocus()
        keyboard?.hide()
    }

    LaunchedEffect(picked) {
        if (picked != null) {
            text = picked
            done()
        }
    }
    LaunchedEffect(text, typing) {
        if (!typing || text.isBlank() || text.startsWith("http")) return@LaunchedEffect onSuggestions(typing, emptyList())
        delay(300) // wait for a pause in typing
        val list = withContext(Dispatchers.IO) { runCatching { YouTube.suggestions(text) }.getOrDefault(emptyList()) }
        onSuggestions(true, list)
    }

    Column(Modifier.padding(horizontal = 8.dp, vertical = 4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.focusRequester(focusSink).focusable())
            if (canGoBack) TextButton(onClick = { done(); onBack() }) { Text("Back") }
            OutlinedTextField(
                value = text,
                onValueChange = { text = it; typing = true },
                modifier = Modifier.weight(1f),
                placeholder = { Text("Search YouTube or paste a link") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { done(); onSubmit(text) }),
            )
        }
        Row(
            Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val tabs = buildList {
                add(Home to "Home")
                if (hasMedia) {
                    add(UpNext to "Up next")
                    add(Comments to "Comments")
                }
                add(Library to "Library")
            }
            tabs.forEach { (page, name) ->
                FilterChip(current === page, onClick = { done(); onShow(page) }, label = { Text(name) })
            }
        }
    }
}

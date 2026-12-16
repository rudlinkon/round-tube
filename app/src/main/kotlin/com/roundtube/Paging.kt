package com.roundtube

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class Failure(val offline: Boolean, val detail: String)

/** A list that loads page by page and keeps what it loaded while the user is elsewhere. */
class PagedState<T>(private val first: () -> Paged<T>) {
    private val scope = MainScope()
    private var more: (() -> Paged<T>)? = null
    private var started = false

    val items = mutableStateListOf<T>()
    var loading by mutableStateOf(false)
        private set
    var failure by mutableStateOf<Failure?>(null)
        private set
    val hasMore get() = !started || more != null

    fun loadNext() {
        if (loading) return
        val fetch = (if (started) more else first) ?: return
        loading = true
        failure = null
        scope.launch {
            try {
                val page = withContext(Dispatchers.IO) { fetch() }
                items += page.items
                more = page.more
                started = true
            } catch (e: Exception) {
                failure = Failure(e.isOffline(), e.message ?: e.toString())
            }
            loading = false
        }
    }
}

fun <T> LazyListScope.pagedFooter(state: PagedState<T>, onDownloads: (() -> Unit)? = null) =
    item { PagedFooter(state, onDownloads) }

fun <T> LazyGridScope.pagedFooter(state: PagedState<T>, onDownloads: (() -> Unit)? = null) =
    item(span = { GridItemSpan(maxLineSpan) }) { PagedFooter(state, onDownloads) }

/**
 * What follows the loaded rows: a spinner, a message, or nothing. Scrolling it
 * into view fetches the next page.
 */
@Composable
private fun <T> PagedFooter(state: PagedState<T>, onDownloads: (() -> Unit)?) {
    val failure = state.failure
    // Pick up by itself once the connection is back.
    LaunchedEffect(Net.online) {
        if (Net.online && state.failure?.offline == true) state.loadNext()
    }
    LaunchedEffect(state) {
        Net.connected.collect { if (state.failure?.offline == true) state.loadNext() }
    }
    when {
        state.loading -> Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(color = Color.White)
        }
        failure != null -> if (failure.offline) {
            OfflineMessage(onDownloads, state::loadNext)
        } else {
            Message("Something went wrong", failure.detail, "Try again", state::loadNext)
        }
        state.hasMore -> LaunchedEffect(state.items.size) { state.loadNext() }
        state.items.isEmpty() -> Message("Nothing here", null)
    }
}

@Composable
fun OfflineMessage(onDownloads: (() -> Unit)?, onRetry: () -> Unit) {
    if (Store.offlineMode) {
        return Message(
            "Offline mode is on",
            if (onDownloads != null) "Switch it off to see this, or watch your downloads." else "Switch it off to see this.",
            "Switch off", { Store.changeOfflineMode(false) },
            if (onDownloads != null) "Go to downloads" else null, onDownloads,
        )
    }
    Message(
        "You're offline",
        if (onDownloads != null) "Connect to the internet, or watch your downloads." else "Connect to the internet to see this.",
        "Retry", onRetry,
        if (onDownloads != null) "Go to downloads" else null, onDownloads,
    )
}

/** A centred title with optional detail and up to two buttons. */
@Composable
fun Message(
    title: String,
    detail: String?,
    action: String? = null,
    onAction: (() -> Unit)? = null,
    mainAction: String? = null,
    onMainAction: (() -> Unit)? = null,
) {
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 40.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(title, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
        detail?.let {
            Text(it, color = Muted, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center, maxLines = 4)
        }
        Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (mainAction != null && onMainAction != null) Pill(mainAction, selected = true, onClick = onMainAction)
            if (action != null && onAction != null) Pill(action, onClick = onAction)
        }
    }
}

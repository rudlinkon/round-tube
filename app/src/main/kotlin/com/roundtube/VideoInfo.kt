package com.roundtube

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/** Title, channel, actions and description of the playing video. */
@Composable
fun VideoInfo(modifier: Modifier, openChannel: (Channel) -> Unit) {
    val details = Playback.details
    Column(modifier.verticalScroll(rememberScrollState()).padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (Playback.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
        Playback.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        if (details == null) {
            TextButton(onClick = Playback::close) { Text("Close video") }
            return@Column
        }
        val video = details.video

        Text(video.title, style = MaterialTheme.typography.titleLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Text(
            joinDots(
                formatCount(video.views).takeIf { it.isNotEmpty() }?.let { "$it views" },
                video.uploaded,
                formatCount(details.likes).takeIf { it.isNotEmpty() }?.let { "$it likes" },
            ),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        details.channel?.let { channel ->
            Row(
                Modifier.fillMaxWidth().clickable { openChannel(channel) },
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Avatar(channel.thumbnail, 40)
                Column(Modifier.weight(1f)) {
                    Text(channel.title, style = MaterialTheme.typography.titleMedium, maxLines = 1)
                    if (channel.subscribers >= 0) {
                        Text("${formatCount(channel.subscribers)} subscribers", style = MaterialTheme.typography.bodySmall)
                    }
                }
                SubscribeButton(channel)
            }
        }

        Row(
            Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            FilterChip(false, onClick = Playback::close, label = { Text("Close video") })
            FilterChip(
                Store.isSaved(video.url),
                onClick = { Store.toggleSaved(video) },
                label = { Text(if (Store.isSaved(video.url)) "Saved" else "Save") },
            )
            if (!video.live) DownloadChip(video)
            FilterChip(
                Store.autoplay,
                onClick = { Store.changeAutoplay(!Store.autoplay) },
                label = { Text("Autoplay") },
            )
            if (details.heights.isNotEmpty()) QualityChip(details.heights)
        }

        var expanded by remember(video.url) { mutableStateOf(false) }
        if (details.description.isNotBlank()) {
            Text(
                details.description,
                Modifier.clickable { expanded = !expanded },
                style = MaterialTheme.typography.bodyMedium,
                maxLines = if (expanded) Int.MAX_VALUE else 3,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun DownloadChip(video: Video) {
    val context = LocalContext.current
    val download = Downloads.find(video.url)
    FilterChip(
        download?.status == DownloadStatus.DONE,
        // Starts a download, or tries a failed one again; deleting is done in the Library.
        onClick = { Downloads.start(context, video) },
        label = {
            Text(
                when (download?.status) {
                    null -> "Download"
                    DownloadStatus.QUEUED -> "Waiting"
                    DownloadStatus.RUNNING -> "Downloading ${(download.progress * 100).toInt()}%"
                    DownloadStatus.DONE -> "Downloaded"
                    DownloadStatus.FAILED -> "Retry download"
                },
            )
        },
    )
}

@Composable
private fun QualityChip(heights: List<Int>) {
    var open by remember { mutableStateOf(false) }
    Box {
        FilterChip(false, onClick = { open = true }, label = { Text("Quality: up to ${Store.maxHeight}p") })
        DropdownMenu(open, onDismissRequest = { open = false }) {
            heights.forEach { height ->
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

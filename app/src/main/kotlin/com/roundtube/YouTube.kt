package com.roundtube

import android.util.Xml
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.schabi.newpipe.extractor.InfoItem
import org.schabi.newpipe.extractor.ListExtractor
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.Page
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.StreamingService.LinkType
import org.schabi.newpipe.extractor.channel.ChannelInfo
import org.schabi.newpipe.extractor.channel.ChannelInfoItem
import org.schabi.newpipe.extractor.channel.tabs.ChannelTabInfo
import org.schabi.newpipe.extractor.channel.tabs.ChannelTabs
import org.schabi.newpipe.extractor.comments.CommentsInfo
import org.schabi.newpipe.extractor.comments.CommentsInfoItem
import org.schabi.newpipe.extractor.kiosk.KioskInfo
import org.schabi.newpipe.extractor.playlist.PlaylistInfo
import org.schabi.newpipe.extractor.playlist.PlaylistInfoItem
import org.schabi.newpipe.extractor.search.SearchInfo
import org.schabi.newpipe.extractor.stream.AudioTrackType
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import org.schabi.newpipe.extractor.stream.StreamType
import org.xmlpull.v1.XmlPullParser
import java.io.StringReader
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter

sealed interface Item {
    val url: String
    val title: String
    val thumbnail: String?
}

data class Video(
    override val url: String,
    override val title: String = "",
    val uploader: String = "",
    val uploaderUrl: String? = null,
    val durationSec: Long = 0,
    override val thumbnail: String? = null,
    val views: Long = -1,
    val uploaded: String? = null,
    val live: Boolean = false,
    val uploaderAvatar: String? = null,
    /** Upload time in seconds since 1970, or 0 when unknown. Used to order the subscription feed. */
    val uploadedAt: Long = 0,
) : Item

data class Channel(
    override val url: String,
    override val title: String,
    override val thumbnail: String?,
    val subscribers: Long = -1,
) : Item

data class Playlist(
    override val url: String,
    override val title: String,
    override val thumbnail: String?,
    val uploader: String,
    val count: Long,
) : Item

/** One page of results. [more] is a blocking call that fetches the next page. */
class Paged<T>(val items: List<T>, val more: (() -> Paged<T>)?)
typealias Feed = Paged<Item>

class ChannelPage(val channel: Channel, val feed: Feed)

data class Comment(
    val author: String,
    val avatar: String?,
    val text: String,
    val likes: String,
    val date: String,
    val pinned: Boolean,
)

data class Subtitle(val url: String, val mimeType: String, val label: String, val language: String)

/** Everything shown around the player for the current video. */
data class Details(
    val video: Video,
    val description: String,
    val likes: Long,
    val channel: Channel?,
    val related: List<Item>,
    /** Picture heights on offer, highest first. Empty for live streams. */
    val heights: List<Int>,
)

/** Direct stream URLs. [audioUrl] is null when [videoUrl] already carries sound. */
data class Streams(
    val videoUrl: String,
    val audioUrl: String?,
    val isHls: Boolean,
    val subtitles: List<Subtitle>,
    /** Identifies the chosen streams, so a download can tell whether it may continue its files. */
    val key: String = "",
)

class Resolved(val details: Details, val streams: Streams)

/** Blocking calls: run them off the main thread. */
object YouTube {
    private val service get() = ServiceList.YouTube
    private val DATE = DateTimeFormatter.ofPattern("d MMM yyyy")
    private val CHANNEL_ID = Regex("UC[0-9A-Za-z_-]{22}")

    /** How many videos of each channel go into the subscription feed. */
    private const val FEED_VIDEOS = 10

    /** How many channels the subscription feed asks for at the same time. */
    private const val FEED_REQUESTS = 12

    /** Feeds YouTube offers without an account, as id to display name. */
    fun kiosks(): List<Pair<String, String>> {
        val list = service.kioskList
        val ids = list.availableKiosks.sortedByDescending { it == list.defaultKioskId }
        return ids.map { id ->
            id to id.removePrefix("trending_").replace('_', ' ').replaceFirstChar(Char::uppercase)
        }
    }

    fun kiosk(id: String): Feed {
        val extractor = service.kioskList.getExtractorById(id, null)
        extractor.fetchPage()
        val info = KioskInfo.getInfo(extractor)
        return feed(info.relatedItems, info.nextPage) { KioskInfo.getMoreItems(service, info.url, it) }
    }

    fun search(query: String): Feed {
        val handler = service.searchQHFactory.fromQuery(query, emptyList(), "")
        val info = SearchInfo.getInfo(service, handler)
        return feed(info.relatedItems, info.nextPage) { SearchInfo.getMoreItems(service, handler, it) }
    }

    fun suggestions(query: String): List<String> = service.suggestionExtractor.suggestionList(query)

    fun linkType(url: String): LinkType = service.getLinkTypeByUrl(url)

    /** The channel at [url] as YouTube has it now: its name, picture and number of subscribers. */
    fun channelInfo(url: String): Channel = ChannelInfo.getInfo(service, url).toChannel()

    private fun ChannelInfo.toChannel() = Channel(url, name, avatars.thumb(), subscriberCount)

    fun channel(url: String): ChannelPage {
        val info = ChannelInfo.getInfo(service, url)
        val channel = info.toChannel()
        val tab = info.tabs.firstOrNull { ChannelTabs.VIDEOS in it.contentFilters } ?: info.tabs.firstOrNull()
            ?: return ChannelPage(channel, Feed(emptyList(), null))
        val first = ChannelTabInfo.getInfo(service, tab)
        val feed = feed(first.relatedItems, first.nextPage) { ChannelTabInfo.getMoreItems(service, tab, it) }
        // A channel's own video list does not repeat the channel name on each item.
        return ChannelPage(channel, feed.mapItems {
            if (it is Video && it.uploader.isEmpty()) it.copy(uploader = channel.title, uploaderUrl = channel.url) else it
        })
    }

    /** The newest videos of [channels], newest first. Channels that fail to load are left out. */
    fun subscriptionFeed(channels: List<Channel>): Feed {
        val results = runBlocking(Dispatchers.IO) {
            val limit = Semaphore(FEED_REQUESTS)
            channels.map { channel -> async { limit.withPermit { runCatching { newest(channel) } } } }.awaitAll()
        }
        // With every channel failing, report the cause (usually: no connection).
        if (results.isNotEmpty() && results.all { it.isFailure }) throw results.first().exceptionOrNull()!!
        return Feed(results.flatMap { it.getOrDefault(emptyList()) }.sortedByDescending { it.uploadedAt }, null)
    }

    /**
     * The newest videos of [channel], from the feed YouTube publishes for feed readers. That is one
     * small request for a channel, where the channel's page takes two large ones, so the subscription
     * feed stays quick and light with hundreds of channels. The feed does not say how long a video is.
     */
    private fun newest(channel: Channel): List<Video> {
        val id = CHANNEL_ID.find(channel.url)?.value
            ?: return channel(channel.url).feed.items.filterIsInstance<Video>().take(FEED_VIDEOS)
        // The list "UULF…" is the channel's videos without its Shorts and live streams. A channel
        // with nothing but those has no such list; then the feed of all its uploads is taken.
        val feed = rss("playlist_id=UULF${id.drop(2)}") ?: rss("channel_id=$id") ?: return emptyList()
        return feedVideos(feed, channel).take(FEED_VIDEOS)
    }

    /** The feed YouTube has for [query], or null if it has none. */
    private fun rss(query: String): String? {
        val response = NewPipe.getDownloader().get("https://www.youtube.com/feeds/videos.xml?$query")
        return when (response.responseCode()) {
            200 -> response.responseBody()
            404 -> null
            else -> error("YouTube answered ${response.responseCode()} for the feed of a channel")
        }
    }

    /** The videos in the Atom feed [xml] of [channel]. */
    private fun feedVideos(xml: String, channel: Channel): List<Video> {
        val parser = Xml.newPullParser().apply { setInput(StringReader(xml)) }
        val videos = ArrayList<Video>()
        // What is known of the entry being read. Outside an entry the same tags describe the feed.
        // The parser gives tag names without their prefix: "yt:videoId" is "videoId".
        var inEntry = false
        var id = ""
        var title = ""
        var author = ""
        var published = 0L
        var thumbnail: String? = null
        var views = -1L
        while (true) {
            when (parser.next()) {
                XmlPullParser.END_DOCUMENT -> return videos
                XmlPullParser.START_TAG -> when (parser.name) {
                    "entry" -> {
                        inEntry = true
                        id = ""; title = ""; author = channel.title; published = 0; thumbnail = null; views = -1
                    }
                    "videoId" -> if (inEntry) id = parser.nextText()
                    "title" -> if (inEntry) title = parser.nextText()
                    "name" -> if (inEntry) author = parser.nextText()
                    "published" -> if (inEntry) {
                        published = runCatching { OffsetDateTime.parse(parser.nextText()).toEpochSecond() }.getOrDefault(0)
                    }
                    "thumbnail" -> if (inEntry) thumbnail = parser.getAttributeValue(null, "url")
                    "statistics" -> if (inEntry) views = parser.getAttributeValue(null, "views")?.toLongOrNull() ?: -1
                }
                XmlPullParser.END_TAG -> if (parser.name == "entry") {
                    inEntry = false
                    if (id.isNotEmpty()) {
                        videos += Video(
                            "https://www.youtube.com/watch?v=$id", title, author, channel.url, thumbnail = thumbnail, views = views,
                            uploaded = published.takeIf { it > 0 }?.let(::formatAgo), uploadedAt = published,
                        )
                    }
                }
            }
        }
    }

    fun playlist(url: String): Feed {
        val info = PlaylistInfo.getInfo(service, url)
        return feed(info.relatedItems, info.nextPage) { PlaylistInfo.getMoreItems(service, url, it) }
    }

    fun comments(url: String): Paged<Comment> {
        val info = CommentsInfo.getInfo(service, url)
        fun page(items: List<CommentsInfoItem>, next: Page?): Paged<Comment> = Paged(
            items.map {
                Comment(
                    it.uploaderName.orEmpty(), it.uploaderAvatars.thumb(), it.commentText.content().stripHtml(),
                    it.textualLikeCount.orEmpty(), it.textualUploadDate.orEmpty(), it.isPinned,
                )
            },
            next?.takeIf(Page::isValid)?.let { p ->
                { CommentsInfo.getMoreItems(service, info, p).let { page(it.items, it.nextPage) } }
            },
        )
        return page(info.relatedItems, info.nextPage)
    }

    /** Picks the best picture not taller than [maxHeight]. */
    fun resolve(url: String, maxHeight: Int): Resolved {
        val info = StreamInfo.getInfo(service, url)
        val live = info.streamType == StreamType.LIVE_STREAM
        val videoOnly = info.videoOnlyStreams
            .filter { it.isUrl && it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP }
        val details = Details(
            video = Video(
                info.url, info.name, info.uploaderName.orEmpty(), info.uploaderUrl, info.duration,
                info.thumbnails.thumb(), info.viewCount,
                info.uploadDate?.offsetDateTime()?.format(DATE) ?: info.textualUploadDate, live,
            ),
            description = info.description?.content().orEmpty().stripHtml(),
            likes = info.likeCount,
            channel = info.uploaderUrl?.takeIf { it.isNotEmpty() }?.let {
                Channel(it, info.uploaderName.orEmpty(), info.uploaderAvatars.thumb(), info.uploaderSubscriberCount)
            },
            related = info.relatedItems.mapNotNull { it.toItem() },
            heights = if (live) emptyList() else videoOnly.map { it.height }.filter { it > 0 }.distinct().sortedDescending(),
        )
        val subtitles = info.subtitles.filter { it.isUrl }.map {
            Subtitle(
                it.content, it.format?.mimeType ?: "application/ttml+xml",
                it.displayLanguageName + if (it.isAutoGenerated) " (auto)" else "", it.languageTag,
            )
        }

        // Live streams only come as HLS.
        if (!info.hlsUrl.isNullOrEmpty() && (live || videoOnly.isEmpty())) {
            return Resolved(details, Streams(info.hlsUrl, null, isHls = true, subtitles = emptyList()))
        }

        // Above 360p YouTube serves picture and sound as separate streams.
        val audio = info.audioStreams
            .filter { it.isUrl && it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP }
            .let { all ->
                // Skip dubbed tracks when the original is there.
                all.filter { it.audioTrackType == null || it.audioTrackType == AudioTrackType.ORIGINAL }
                    .ifEmpty { all }
            }
            .maxByOrNull { it.averageBitrate }
        val height = videoOnly.map { it.height }.filter { it <= maxHeight }.maxOrNull()
            ?: videoOnly.minOfOrNull { it.height }
        // H.264 decodes in hardware on every head unit; other codecs may not.
        val picture = videoOnly.filter { it.height == height }
            .let { same -> same.firstOrNull { it.codec?.startsWith("avc") == true } ?: same.firstOrNull() }
        if (audio != null && picture != null) {
            return Resolved(
                details,
                Streams(picture.content, audio.content, isHls = false, subtitles = subtitles, key = "${picture.itag}+${audio.itag}"),
            )
        }

        val muxed = info.videoStreams
            .filter { it.isUrl && it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP }
            .maxByOrNull { it.height }
            ?: error("No playable stream found")
        return Resolved(details, Streams(muxed.content, null, isHls = false, subtitles = subtitles, key = "${muxed.itag}"))
    }

    private fun feed(
        items: List<InfoItem>,
        next: Page?,
        fetch: (Page) -> ListExtractor.InfoItemsPage<out InfoItem>,
    ): Feed = Feed(
        items.mapNotNull { it.toItem() },
        next?.takeIf(Page::isValid)?.let { p -> { fetch(p).let { feed(it.items, it.nextPage, fetch) } } },
    )

    private fun Feed.mapItems(transform: (Item) -> Item): Feed =
        Feed(items.map(transform), more?.let { m -> { m().mapItems(transform) } })

    private fun InfoItem.toItem(): Item? = when (this) {
        is StreamInfoItem -> Video(
            url, name, uploaderName.orEmpty(), uploaderUrl, duration, thumbnails.thumb(),
            viewCount, textualUploadDate, streamType == StreamType.LIVE_STREAM,
            uploaderAvatars.lastOrNull()?.url, uploadDate?.offsetDateTime()?.toEpochSecond() ?: 0,
        )
        is ChannelInfoItem -> Channel(url, name, thumbnails.thumb(), subscriberCount)
        is PlaylistInfoItem -> Playlist(url, name, thumbnails.thumb(), uploaderName.orEmpty(), streamCount)
        else -> null
    }

    /** Smallest image that still looks sharp in a list row. */
    private fun List<org.schabi.newpipe.extractor.Image>.thumb(): String? =
        (filter { it.width >= 300 }.minByOrNull { it.width } ?: lastOrNull())?.url
}

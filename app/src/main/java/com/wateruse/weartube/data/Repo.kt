package com.wateruse.weartube.data

import com.wateruse.weartube.data.Auth
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

/**
 * Feed assembly on top of InnerTube + Store.
 *
 * WristTube facts honored here:
 *  - Channel videos MUST come from `browse` (params EgZ2aWRlb3M%3D = Videos tab),
 *    never the RSS feed — Google rate-limits RSS per IP until it 404s.
 *  - Logged-out FEwhat_to_watch / FEtrending return nothing, so Home is built from
 *    the subscription feed plus `next` (related) on recently watched videos.
 *  - Playlists browse with browseId "VL" + playlistId; items are ordinary lockups.
 *  - Feed fetches are concurrency-limited — parallel storms trip request timeouts.
 */
object Repo {

    private const val CHANNEL_VIDEOS_PARAMS = "EgZ2aWRlb3M%3D"

    // ---- search ----

    suspend fun search(query: String): Page<SearchItem> = withContext(Dispatchers.IO) {
        val resp = InnerTube.search(query)
        Page(Parsers.searchItems(resp), Parsers.continuationToken(resp))
    }

    suspend fun searchMore(token: String): Page<SearchItem> = withContext(Dispatchers.IO) {
        val resp = InnerTube.searchContinuation(token)
        Page(Parsers.searchItems(resp), Parsers.continuationToken(resp))
    }

    suspend fun suggestions(q: String): List<String> = withContext(Dispatchers.IO) {
        try { InnerTube.suggestions(q) } catch (_: Exception) { emptyList() }
    }

    // ---- YouTube Music ----

    suspend fun musicSearch(query: String): List<Video> = withContext(Dispatchers.IO) {
        MusicParsers.songs(InnerTube.musicSearch(query))
    }

    suspend fun musicRadio(videoId: String): List<Video> = withContext(Dispatchers.IO) {
        MusicParsers.radio(InnerTube.musicRadio(videoId))
    }

    @Volatile
    private var musicHomeCache: List<MusicShelf>? = null

    suspend fun musicHome(forceRefresh: Boolean = false): List<MusicShelf> = withContext(Dispatchers.IO) {
        musicHomeCache?.takeIf { !forceRefresh }
            ?: MusicParsers.shelves(InnerTube.musicBrowse("FEmusic_home"))
                .also { if (it.isNotEmpty()) musicHomeCache = it }
    }

    /**
     * Songs of a music album or playlist. Albums and public mixes come from the
     * music catalogue; the account's own (private) playlists only exist for the TV
     * client, so those go through [playlist].
     */
    suspend fun musicList(id: String): List<Video> = withContext(Dispatchers.IO) {
        val album = id.startsWith("MPRE")
        // Liked music and the "mixed for you" lists differ per account. Anonymous
        // requests would show somebody else's, so only the signed-in client is asked.
        if (id == LIKED_MUSIC || id.startsWith(PERSONAL_MIX)) return@withContext personalList(id)
        val ownFirst = !album && TvAuth.isSignedIn && playlistTitles.containsKey(id)
        if (!ownFirst) {
            try {
                val songs = MusicParsers.songs(InnerTube.musicBrowse(if (album) id else "VL$id"))
                if (songs.isNotEmpty()) return@withContext songs
            } catch (e: Exception) {
                if (album) throw e
                android.util.Log.w("WTMusic", "music playlist $id failed: ${e.message}")
            }
        }
        if (album) return@withContext emptyList<Video>()
        asSongs(allPages(playlist(id).second))
    }

    const val LIKED_MUSIC = "LM"
    private const val PERSONAL_MIX = "RDTMAK"

    private suspend fun allPages(first: Page<Video>): List<Video> {
        var page = first
        val videos = ArrayList(page.items)
        var requests = 0
        while (requests++ < 4) {
            val token = page.continuation ?: break
            page = try { playlistMore(token) } catch (_: Exception) { break }
            videos += page.items
        }
        return videos
    }

    private fun asSongs(videos: List<Video>): List<Video> =
        videos.distinctBy { it.id }
            .map { it.copy(music = true, channel = it.channel.removeSuffix(" - Topic")) }

    private suspend fun personalList(id: String): List<Video> {
        if (!TvAuth.isSignedIn || TvAuth.refreshIfNeeded() == null) {
            throw PlaybackBlockedException("Sign in (Library) to see this list.")
        }
        val browsed = try {
            val resp = InnerTube.tvBrowse("VL$id")
            allPages(Page(Parsers.videos(resp), tvToken(resp)))
        } catch (e: Exception) {
            android.util.Log.w("WTMusic", "TV browse $id failed: ${e.message}")
            emptyList()
        }
        if (browsed.isNotEmpty()) return asSongs(browsed)
        // a mix may only exist as a watch queue: the first shelf under the player
        val pivot = Parsers.firstObject(InnerTube.tvNext(id), "pivot")
        val queue = Parsers.firstObject(pivot, "shelfRenderer") ?: return emptyList()
        return asSongs(Parsers.videos(queue))
    }

    /**
     * The playlists of the YouTube Music library, which differ from the YouTube ones.
     * Falls back to the YouTube playlists when the account has none there.
     */
    suspend fun musicPlaylists(): List<Playlist> = withContext(Dispatchers.IO) {
        if (!TvAuth.isSignedIn || TvAuth.refreshIfNeeded() == null) return@withContext emptyList<Playlist>()
        val music = try {
            MusicParsers.libraryPlaylists(InnerTube.tvBrowse("FEmusic_liked_playlists"))
        } catch (e: Exception) {
            android.util.Log.w("WTMusic", "music library failed: ${e.message}")
            emptyList()
        }
        android.util.Log.i("WTMusic", "music playlists: ${music.size}")
        music.forEach { playlistTitles[it.id] = it.title }
        music.ifEmpty { accountPlaylists() }
    }

    // ---- channel ----

    suspend fun channel(channelId: String): Pair<Channel, Page<Video>> = withContext(Dispatchers.IO) {
        val resp = InnerTube.browse(channelId, CHANNEL_VIDEOS_PARAMS)
        val header = Parsers.channelHeader(resp, channelId)
        Pair(header, Page(Parsers.videos(resp), Parsers.continuationToken(resp)))
    }

    suspend fun channelMore(token: String): Page<Video> = withContext(Dispatchers.IO) {
        val resp = InnerTube.browseContinuation(token)
        Page(Parsers.videos(resp), Parsers.continuationToken(resp))
    }

    // ---- playlist ----

    /**
     * Private playlists (and Liked / Watch Later) only exist for the signed-in
     * account, so ask the TV client first; anonymous WEB is the fallback.
     */
    suspend fun playlist(playlistId: String): Pair<String, Page<Video>> = withContext(Dispatchers.IO) {
        if (TvAuth.isSignedIn && TvAuth.refreshIfNeeded() != null) {
            try {
                val resp = InnerTube.tvBrowse("VL$playlistId")
                val items = Parsers.videos(resp)
                android.util.Log.i("WTAuth", "TV playlist $playlistId: ${items.size} videos")
                if (items.isNotEmpty()) {
                    val title = playlistTitles[playlistId] ?: Parsers.playlistTitle(resp)
                    return@withContext title to Page(items, tvToken(resp))
                }
            } catch (e: Exception) {
                android.util.Log.w("WTAuth", "TV playlist $playlistId failed: ${e.message}")
            }
        }
        val resp = InnerTube.browse("VL$playlistId")
        val title = Parsers.playlistTitle(resp).ifEmpty { playlistTitles[playlistId].orEmpty() }
        Pair(title, Page(Parsers.videos(resp), Parsers.continuationToken(resp)))
    }

    suspend fun playlistMore(token: String): Page<Video> = withContext(Dispatchers.IO) {
        if (!token.startsWith(TV_TOKEN)) return@withContext channelMore(token)
        TvAuth.refreshIfNeeded()
        val resp = InnerTube.tvBrowse("", continuation = token.removePrefix(TV_TOKEN))
        Page(Parsers.videos(resp), tvToken(resp))
    }

    private const val TV_TOKEN = "tv:"
    private val playlistTitles = java.util.concurrent.ConcurrentHashMap<String, String>()

    private fun tvToken(resp: org.json.JSONObject): String? {
        val next = Parsers.firstObject(resp, "nextContinuationData")?.optString("continuation").orEmpty()
        val token = next.ifEmpty { Parsers.continuationToken(resp).orEmpty() }
        return if (token.isEmpty()) null else TV_TOKEN + token
    }

    // ---- related / comments ----

    suspend fun related(videoId: String): List<Video> = withContext(Dispatchers.IO) {
        val resp = InnerTube.next(videoId)
        Parsers.videos(resp).filterNot { it.id == videoId }
    }

    suspend fun commentsFirstPage(videoId: String): Page<Comment>? = withContext(Dispatchers.IO) {
        val nextResp = InnerTube.next(videoId)
        val token = Parsers.commentsToken(nextResp) ?: return@withContext null
        Parsers.comments(InnerTube.nextContinuation(token))
    }

    suspend fun commentsMore(token: String): Page<Comment> = withContext(Dispatchers.IO) {
        Parsers.comments(InnerTube.nextContinuation(token))
    }

    /** Title + channel for [videoId] when no cached metadata is available. */
    suspend fun videoMeta(videoId: String): Pair<String, String> = withContext(Dispatchers.IO) {
        try { Parsers.videoMetaFromNext(InnerTube.next(videoId)) } catch (_: Exception) { "" to "" }
    }

    // ---- home ----

    data class HomeFeed(
        val subscriptionVideos: List<Video>,
        val forYou: List<Video>,
        /** Continuation tokens for more For You videos (signed in only). */
        val forYouMore: List<String> = emptyList(),
    )

    /**
     * Subscriptions: the account's channels (Data API) when signed in, else local ones —
     * uploads fetched per channel via anonymous browse, interleaved round-robin so one
     * prolific channel can't flood the feed.
     * For You: related videos of up to 3 recently watched videos, deduped.
     */
    @Volatile
    var lastFeed: HomeFeed? = null
        private set
    private var lastFeedAt = 0L
    private var lastFeedSignedIn = false
    private const val FEED_FRESH_MS = 5 * 60_000L

    /** The last feed if it is recent and for the same sign-in state, so going back is instant. */
    fun cachedFeed(): HomeFeed? = lastFeed?.takeIf {
        System.currentTimeMillis() - lastFeedAt < FEED_FRESH_MS && lastFeedSignedIn == TvAuth.isSignedIn
    }

    suspend fun homeFeed(): HomeFeed = loadHomeFeed().also {
        lastFeed = it
        lastFeedAt = System.currentTimeMillis()
        lastFeedSignedIn = TvAuth.isSignedIn
    }

    /** All "there is more" tokens of a TV response: the page's own and each shelf's. */
    private fun moreTokens(resp: org.json.JSONObject): List<String> {
        val pairs = Parsers.collect(resp, setOf("nextContinuationData", "continuationCommand"))
        return pairs.map { (_, o) -> o.optString("continuation").ifEmpty { o.optString("token") } }
            .filter { it.isNotEmpty() }
            .distinct()
    }

    /** Append more videos to the For You list; spends at most 4 requests. */
    suspend fun moreForYou(): HomeFeed? = withContext(Dispatchers.IO) {
        val feed = lastFeed ?: return@withContext null
        if (TvAuth.refreshIfNeeded() == null) return@withContext feed
        val queue = ArrayDeque(feed.forYouMore)
        val seen = feed.forYou.mapTo(HashSet()) { it.id }
        val added = ArrayList<Video>()
        var requests = 0
        while (queue.isNotEmpty() && requests < 4 && added.size < 12) {
            val token = queue.removeFirst()
            requests++
            try {
                val resp = InnerTube.tvBrowse("", continuation = token)
                added += Parsers.videos(resp).filter { seen.add(it.id) }
                queue.addAll(moreTokens(resp).filter { it != token && it !in queue })
            } catch (e: Exception) {
                android.util.Log.w("WTAuth", "For you continuation failed: ${e.message}")
            }
        }
        android.util.Log.i("WTAuth", "For you: +${added.size} videos, ${queue.size} tokens left")
        feed.copy(forYou = feed.forYou + added, forYouMore = queue.toList()).also { lastFeed = it }
    }

    private suspend fun loadHomeFeed(): HomeFeed = withContext(Dispatchers.IO) {
        // Signed in to the TV client: serve the account's REAL feeds.
        if (TvAuth.isSignedIn && TvAuth.refreshIfNeeded() != null) {
            var tokens = emptyList<String>()
            val (recs, subsFeed) = coroutineScope {
                val r = async {
                    try {
                        val resp = InnerTube.tvBrowse("FEwhat_to_watch")
                        tokens = moreTokens(resp)
                        Parsers.videos(resp)
                    } catch (e: Exception) {
                        android.util.Log.w("WTAuth", "FEwhat_to_watch failed: ${e.message}"); emptyList()
                    }
                }
                val s = async {
                    try { Parsers.videos(InnerTube.tvBrowse("FEsubscriptions")) } catch (e: Exception) {
                        android.util.Log.w("WTAuth", "FEsubscriptions failed: ${e.message}"); emptyList()
                    }
                }
                r.await() to s.await()
            }
            android.util.Log.i("WTAuth", "TV feeds: recs=${recs.size} subs=${subsFeed.size}")
            if (recs.isNotEmpty() || subsFeed.isNotEmpty()) {
                return@withContext HomeFeed(newestFirst(subsFeed), recs.distinctBy { it.id }, tokens)
            }
            // both empty -> fall through to the local strategy below
        }
        coroutineScope {
            val accountChannels = if (Auth.token != null) GoogleApi.mySubscriptions() else emptyList()
            val subs = accountChannels.ifEmpty { Store.subscriptions() }.take(20)
            val gate = Semaphore(4)
            val perChannel = subs.map { ch ->
                async {
                    gate.withPermit {
                        try {
                            Parsers.videos(InnerTube.browse(ch.id, CHANNEL_VIDEOS_PARAMS)).take(5)
                        } catch (_: Exception) { emptyList() }
                    }
                }
            }.map { it.await() }

            val subVideos = newestFirst(interleave(perChannel))

            val recents = Store.history().take(3)
            val relatedLists = recents.map { v ->
                async {
                    gate.withPermit {
                        try { related(v.id).take(10) } catch (_: Exception) { emptyList() }
                    }
                }
            }.map { it.await() }
            val seen = HashSet<String>()
            subVideos.forEach { seen.add(it.id) }
            Store.history().take(50).forEach { seen.add(it.id) }
            val forYou = interleave(relatedLists).filter { seen.add(it.id) }

            HomeFeed(subVideos, forYou)
        }
    }

    /**
     * Channel ids the signed-in account follows. Uses FEchannels (the subscription
     * LIST) — NOT FEsubscriptions, which is the recent-uploads VIDEO feed and omits
     * subscribed channels that haven't posted lately.
     */
    private var accountSubIds: Set<String> = emptySet()
    private var accountSubIdsAt: Long = 0

    suspend fun accountSubscribed(channelId: String): Boolean = withContext(Dispatchers.IO) {
        if (!TvAuth.isSignedIn) return@withContext false
        val fresh = System.currentTimeMillis() - accountSubIdsAt < 5 * 60_000
        if (!fresh) {
            accountSubIds = try {
                val raw = InnerTube.tvBrowse("FEchannels").toString()
                Regex("\"browseId\":\"(UC[A-Za-z0-9_-]{22})\"").findAll(raw).map { it.groupValues[1] }.toSet()
            } catch (_: Exception) { accountSubIds }
            accountSubIdsAt = System.currentTimeMillis()
        }
        channelId in accountSubIds
    }

    /** The signed-in account's subscribed channels (TV client, FEchannels). */
    suspend fun accountChannels(): List<Channel> = withContext(Dispatchers.IO) {
        if (!TvAuth.isSignedIn || TvAuth.refreshIfNeeded() == null) return@withContext emptyList()
        try {
            val list = Parsers.channelTiles(InnerTube.tvBrowse("FEchannels"))
            android.util.Log.i("WTAuth", "account channels: ${list.size}")
            list
        } catch (e: Exception) {
            android.util.Log.w("WTAuth", "FEchannels failed: ${e.message}")
            emptyList()
        }
    }

    /** The signed-in account's playlists (TV client). Includes Liked videos / Watch Later. */
    suspend fun accountPlaylists(): List<Playlist> = withContext(Dispatchers.IO) {
        if (!TvAuth.isSignedIn || TvAuth.refreshIfNeeded() == null) return@withContext emptyList()
        try {
            val list = Parsers.playlistTiles(InnerTube.tvBrowse("FEplaylist_aggregation"))
            android.util.Log.i("WTAuth", "account playlists: ${list.size}")
            list.forEach { playlistTitles[it.id] = it.title }
            list
        } catch (e: Exception) {
            android.util.Log.w("WTAuth", "FEplaylist_aggregation failed: ${e.message}")
            emptyList()
        }
    }

    private val agoParse = Regex(
        """(\d+)\s+(sec\w*|min\w*|uur|hour\w*|dag\w*|day\w*|we+k\w*|maand\w*|month\w*|jaar|year\w*)\s+(?:ago|geleden)""",
        RegexOption.IGNORE_CASE,
    )

    /** "3 days ago" / "3 dagen geleden" / "Streamed 2 hours ago" -> minutes. Unreadable text sorts last. */
    private fun ageMinutes(published: String): Long {
        val m = agoParse.find(published) ?: return Long.MAX_VALUE
        val n = m.groupValues[1].toLongOrNull() ?: return Long.MAX_VALUE
        val unit = m.groupValues[2].lowercase()
        val perUnit = when {
            unit.startsWith("sec") -> 0L
            unit.startsWith("min") -> 1L
            unit.startsWith("uur") || unit.startsWith("hour") -> 60L
            unit.startsWith("dag") || unit.startsWith("day") -> 1_440L
            unit.startsWith("wee") || unit.startsWith("wek") -> 10_080L
            unit.startsWith("maa") || unit.startsWith("mon") -> 43_200L
            else -> 525_600L // jaar / year
        }
        return n * perUnit
    }

    /**
     * YouTube's subscriptions feed (and our merge of per-channel lists) is not in upload
     * order. Sort by the age shown on each card, live streams first. sortedBy is stable, so
     * videos of the same age keep the order they arrived in.
     */
    private fun newestFirst(list: List<Video>): List<Video> =
        list.sortedBy { if (it.isLive) 0L else ageMinutes(it.published) }

    private fun interleave(lists: List<List<Video>>): List<Video> {
        val out = ArrayList<Video>()
        val seen = HashSet<String>()
        var i = 0
        while (true) {
            var any = false
            for (l in lists) {
                if (i < l.size) {
                    any = true
                    if (seen.add(l[i].id)) out.add(l[i])
                }
            }
            if (!any) break
            i++
        }
        return out
    }
}

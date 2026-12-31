package com.wateruse.weartube.data

import org.json.JSONArray
import org.json.JSONObject

/** One entry of a music home shelf: either a song, or an album/playlist to open. */
data class MusicItem(
    val title: String,
    val subtitle: String = "",
    val thumb: String = "",
    val song: Video? = null,
    /** Playlist id (without "VL") or album browse id ("MPRE…"). */
    val listId: String = "",
)

data class MusicShelf(val title: String, val items: List<MusicItem>)

/**
 * Parsing of music.youtube.com (WEB_REMIX) responses.
 *
 * Kept apart from [Parsers] so nothing on the video side can change with it.
 */
object MusicParsers {

    private val durationRe = Regex("""^(\d+:)?\d{1,2}:\d{2}$""")
    private val sizeRe = Regex("""=w\d+-h\d+""")

    /** Largest thumbnail; the catalogue hands out tiny ones whose size sits in the URL. */
    private fun thumb(node: JSONObject?): String {
        val list = node?.let { findArray(it, "thumbnails") } ?: return ""
        val url = list.optJSONObject(list.length() - 1)?.optString("url").orEmpty()
        return sizeRe.replace(url, "=w480-h480")
    }

    private fun findArray(root: Any?, key: String): JSONArray? {
        when (root) {
            is JSONObject -> {
                root.optJSONArray(key)?.let { return it }
                for (k in root.keys()) findArray(root.opt(k), key)?.let { return it }
            }
            is JSONArray -> for (i in 0 until root.length()) findArray(root.opt(i), key)?.let { return it }
        }
        return null
    }

    private fun column(row: JSONObject, array: String, index: Int): String {
        val column = row.optJSONArray(array)?.optJSONObject(index) ?: return ""
        return Parsers.text(Parsers.firstObject(column, "text"))
    }

    /** A song row (search, album, playlist). Null for artist/album rows. */
    fun songFromRow(row: JSONObject): Video? {
        val id = row.optJSONObject("playlistItemData")?.optString("videoId").orEmpty()
            .ifEmpty { Parsers.firstObject(row, "watchEndpoint")?.optString("videoId").orEmpty() }
        if (id.length != 11) return null
        val title = column(row, "flexColumns", 0)
        if (title.isBlank()) return null
        // second column reads like "Artist • Album • 3:45"
        val details = column(row, "flexColumns", 1).split(" • ").filter { it.isNotBlank() }
        val duration = column(row, "fixedColumns", 0).ifEmpty { details.lastOrNull { durationRe.matches(it) }.orEmpty() }
        return Video(
            id = id,
            title = title,
            channel = details.firstOrNull { !durationRe.matches(it) }.orEmpty(),
            duration = duration,
            thumb = thumb(row.optJSONObject("thumbnail")),
            music = true,
        )
    }

    /** All songs of a search / album / playlist response, in order. */
    fun songs(response: JSONObject): List<Video> {
        val rows = Parsers.collect(response, setOf("musicResponsiveListItemRenderer"))
        val songs = rows.mapNotNull { songFromRow(it.second) }.distinctBy { it.id }
        // album rows have no artwork or artist of their own: take them from the header
        val header = Parsers.firstObject(response, "musicResponsiveHeaderRenderer")
            ?: Parsers.firstObject(response, "musicDetailHeaderRenderer")
            ?: return songs
        val cover = thumb(header.optJSONObject("thumbnail"))
        val artist = Parsers.text(header.optJSONObject("straplineTextOne"))
        return songs.map {
            it.copy(thumb = it.thumb.ifEmpty { cover }, channel = it.channel.ifEmpty { artist })
        }
    }

    private fun itemFromCard(card: JSONObject): MusicItem? {
        val title = Parsers.text(card.optJSONObject("title"))
        if (title.isEmpty()) return null
        val subtitle = Parsers.text(card.optJSONObject("subtitle"))
        val art = thumb(card.optJSONObject("thumbnailRenderer"))
        val target = card.optJSONObject("navigationEndpoint") ?: return null

        val videoId = target.optJSONObject("watchEndpoint")?.optString("videoId").orEmpty()
        if (videoId.length == 11) {
            val artist = subtitle.split(" • ")
                .firstOrNull { it.isNotBlank() && it !in listOf("Song", "Nummer", "Video") }.orEmpty()
            val song = Video(id = videoId, title = title, channel = artist, thumb = art, music = true)
            return MusicItem(title, subtitle, art, song = song)
        }
        var listId = target.optJSONObject("watchPlaylistEndpoint")?.optString("playlistId").orEmpty()
        if (listId.isEmpty()) {
            val browseId = target.optJSONObject("browseEndpoint")?.optString("browseId").orEmpty()
            listId = when {
                browseId.startsWith("VL") -> browseId.removePrefix("VL")
                browseId.startsWith("MPRE") -> browseId
                else -> ""   // artist and category pages are not supported
            }
        }
        return if (listId.isEmpty()) null else MusicItem(title, subtitle, art, listId = listId)
    }

    /** The titled rows of the music home page. */
    fun shelves(response: JSONObject): List<MusicShelf> =
        Parsers.collect(response, setOf("musicCarouselShelfRenderer")).mapNotNull { (_, shelf) ->
            val header = Parsers.firstObject(shelf.optJSONObject("header"), "musicCarouselShelfBasicHeaderRenderer")
            val contents = shelf.optJSONArray("contents") ?: return@mapNotNull null
            val items = (0 until contents.length()).mapNotNull { i ->
                val entry = contents.optJSONObject(i) ?: return@mapNotNull null
                entry.optJSONObject("musicTwoRowItemRenderer")?.let { return@mapNotNull itemFromCard(it) }
                val row = entry.optJSONObject("musicResponsiveListItemRenderer") ?: return@mapNotNull null
                songFromRow(row)?.let { MusicItem(it.title, it.channel, it.thumb, song = it) }
            }
            if (items.isEmpty()) null
            else MusicShelf(Parsers.text(header?.optJSONObject("title")), items)
        }

    /**
     * Playlist tiles of the music library as the TV client shows it. These carry a
     * "VL…" browse target, and not always the content type of YouTube's own tiles.
     */
    fun libraryPlaylists(response: JSONObject): List<Playlist> =
        Parsers.collect(response, setOf("tileRenderer")).mapNotNull { (_, tile) ->
            val target = Parsers.firstObject(tile.optJSONObject("onSelectCommand"), "browseEndpoint")
                ?.optString("browseId").orEmpty()
            if (!target.startsWith("VL")) return@mapNotNull null
            val meta = Parsers.firstObject(tile, "tileMetadataRenderer")
            val title = Parsers.text(meta?.optJSONObject("title"))
            if (title.isEmpty()) return@mapNotNull null
            Playlist(id = target.removePrefix("VL"), title = title, thumb = thumb(tile.optJSONObject("header")))
        }.distinctBy { it.id }

    /** The radio queue of a `next` response. */
    fun radio(response: JSONObject): List<Video> {
        val out = ArrayList<Video>()
        fun walk(node: Any?) {
            when (node) {
                is JSONObject -> {
                    val entry = node.optJSONObject("playlistPanelVideoRenderer")
                    if (entry != null) {
                        songFromPanel(entry)?.let(out::add)
                        return
                    }
                    // "counterpart" is the video version of the same song: skip it
                    for (k in node.keys()) if (k != "counterpart") walk(node.opt(k))
                }
                is JSONArray -> for (i in 0 until node.length()) walk(node.opt(i))
            }
        }
        walk(response)
        return out.distinctBy { it.id }
    }

    private fun songFromPanel(entry: JSONObject): Video? {
        val id = entry.optString("videoId")
        val title = Parsers.text(entry.optJSONObject("title"))
        if (id.length != 11 || title.isEmpty()) return null
        return Video(
            id = id,
            title = title,
            channel = Parsers.text(entry.optJSONObject("longBylineText")).substringBefore(" • "),
            duration = Parsers.text(entry.optJSONObject("lengthText")),
            thumb = thumb(entry.optJSONObject("thumbnail")),
            music = true,
        )
    }
}

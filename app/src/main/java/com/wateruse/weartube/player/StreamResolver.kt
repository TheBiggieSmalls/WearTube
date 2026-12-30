package com.wateruse.weartube.player

import com.wateruse.weartube.data.AudioTrack
import com.wateruse.weartube.data.InnerTube
import com.wateruse.weartube.data.PlaybackBlockedException
import com.wateruse.weartube.data.PlayerClient
import com.wateruse.weartube.data.StreamBundle
import com.wateruse.weartube.data.StreamChoice
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * Turns a videoId into playable stream URLs.
 *
 * Rules:
 *  - Clients are tried in [com.wateruse.weartube.data.ClientConfig] order.
 *  - H.264 (avc1) video + AAC (mp4a) audio only.
 *  - Muxed itag 18 (360p) is the cheapest reliable rendition; prefer it for Auto.
 *  - Audio language: the viewer's pick for this video -> the ORIGINAL track ->
 *    audioIsDefault. Never the device language: that selected AI dubs.
 *  - The player request stays anonymous. Never attach cookies or auth.
 */
object StreamResolver {

    private val cache = HashMap<String, StreamBundle>()
    /**
     * In-flight player requests, coalesced per video. NO time-based cache here:
     * a caller asking for a fresh resolve does so precisely because its URL is
     * spent, and handing back a cached response returns the same dead URLs.
     * Only genuinely concurrent callers share — which is what the video and audio
     * tracks rotating together actually need.
     */
    private val inFlight = HashMap<String, kotlinx.coroutines.Deferred<StreamBundle>>()
    private val inFlightLock = Any()
    /** Picked audio track per video; survives URL rotation, not an app restart. */
    private val pickedTrack = java.util.concurrent.ConcurrentHashMap<String, String>()

    private val N_PARAM = Regex("[?&]n=")

    private const val FRESH_MS = 4 * 60 * 60 * 1000L // stream URLs last ~6h; refresh well before

    /**
     * [startClient] rotates the client order on stall recovery: attempt 0 resolves with
     * the preferred client, later recoveries move down InnerTube.playerClients so an
     * enforcement 403 on one client's URLs gets a different client's URLs next.
     */
    suspend fun resolve(videoId: String, forceFresh: Boolean = false, startClient: Int = 0): StreamBundle = withContext(Dispatchers.IO) {
        synchronized(cache) {
            val hit = cache[videoId]
            if (!forceFresh && hit != null && System.currentTimeMillis() - hit.resolvedAtMs < FRESH_MS) return@withContext hit
        }
        // coalesce concurrent resolves of the same video
        val existing = synchronized(inFlightLock) { inFlight[videoId] }
        if (existing != null) return@withContext existing.await()
        val job = kotlinx.coroutines.CompletableDeferred<StreamBundle>()
        val mine = synchronized(inFlightLock) {
            if (inFlight[videoId] == null) {
                @Suppress("UNCHECKED_CAST")
                inFlight[videoId] = job as kotlinx.coroutines.Deferred<StreamBundle>
                true
            } else false
        }
        if (!mine) return@withContext (synchronized(inFlightLock) { inFlight[videoId] }!!).await()
        try {
            var result = tryClients(videoId, startClient)
            // Everything refused: maybe the client list is out of date.
            if (result.first == null && com.wateruse.weartube.data.ClientConfig.refresh()) {
                result = tryClients(videoId, 0)
            }
            val bundle = result.first ?: throw PlaybackBlockedException(result.second)
            synchronized(cache) { cache[videoId] = bundle }
            job.complete(bundle)
            return@withContext bundle
        } catch (e: Exception) {
            job.completeExceptionally(e)
            throw e
        } finally {
            synchronized(inFlightLock) { inFlight.remove(videoId) }
        }
    }

    private fun tryClients(videoId: String, startClient: Int): Pair<StreamBundle?, String> {
        var lastReason = "No playable stream"
        var soundOnly: StreamBundle? = null
        val clients = InnerTube.playerClients
        for (offset in clients.indices) {
            val index = (startClient + offset) % clients.size
            val client = clients[index]
            try {
                val cpn = if (client.gapis) InnerTube.newCpn() else null
                var resp = InnerTube.player(videoId, client, cpn)
                var status = resp.optJSONObject("playabilityStatus")
                if (client.needsVisitorData && status?.optString("status") == "LOGIN_REQUIRED") {
                    // stale or missing visitor id: get a new one, retry once
                    InnerTube.resetVisitor()
                    resp = InnerTube.player(videoId, client, cpn)
                    status = resp.optJSONObject("playabilityStatus")
                }
                if (status?.optString("status") != "OK") {
                    android.util.Log.w(
                        "WTStream",
                        "client ${client.name}/${client.version} refused $videoId: " +
                            "${status?.optString("status")} ${status?.optString("reason")}"
                    )
                    lastReason = status?.optString("reason")?.ifEmpty { null }
                        ?: status?.optString("status") ?: "Not playable"
                    continue
                }
                if (cpn != null) appendCpn(resp, cpn)
                val bundle = buildBundle(videoId, resp, index, client) ?: continue
                if (bundle.choices.none { it.height > 0 }) {
                    android.util.Log.w("WTStream", "${client.name} has no usable video for $videoId")
                    if (soundOnly == null) soundOnly = bundle
                    continue
                }
                android.util.Log.i("WTStream", "resolved $videoId via ${client.name}/${client.version} (idx $index)")
                return bundle to ""
            } catch (e: PlaybackBlockedException) {
                throw e
            } catch (e: Exception) {
                lastReason = e.message ?: "Request failed"
            }
        }
        return soundOnly to lastReason
    }

    /** NewPipe appends the request's cpn to every stream URL it received. */
    private fun appendCpn(resp: JSONObject, cpn: String) {
        val streaming = resp.optJSONObject("streamingData") ?: return
        for (key in listOf("formats", "adaptiveFormats")) {
            val list = streaming.optJSONArray(key) ?: continue
            for (i in 0 until list.length()) {
                val f = list.optJSONObject(i) ?: continue
                val url = f.optString("url")
                if (url.isNotEmpty()) f.put("url", "$url&cpn=$cpn")
            }
        }
    }

    /** Switch the audio language; the returned bundle's choices use that track. */
    fun selectAudioTrack(bundle: StreamBundle, trackId: String): StreamBundle {
        val track = bundle.audioTracks.firstOrNull { it.id == trackId } ?: return bundle
        pickedTrack[bundle.videoId] = trackId
        // start from the newest URLs we hold for this video
        val latest = synchronized(cache) { cache[bundle.videoId] } ?: bundle
        val url = latest.audioTracks.firstOrNull { it.id == trackId }?.url ?: track.url
        val updated = latest.copy(
            audioTrackId = trackId,
            choices = latest.choices
                // the muxed stream has one fixed language
                .filter { it.muxedUrl == null }
                .map { it.copy(audioUrl = url) },
        )
        synchronized(cache) { cache[bundle.videoId] = updated }
        return updated
    }

    fun invalidate(videoId: String) {
        synchronized(cache) { cache.remove(videoId) }
    }

    private fun buildBundle(videoId: String, resp: JSONObject, clientIndex: Int, client: PlayerClient): StreamBundle? {
        val streaming = resp.optJSONObject("streamingData") ?: return null
        val details = resp.optJSONObject("videoDetails")
        val title = details?.optString("title").orEmpty()
        val channel = details?.optString("author").orEmpty()
        val durationSec = details?.optLong("lengthSeconds", 0L) ?: 0L

        val choices = ArrayList<StreamChoice>()

        // muxed itag 18: 360p H.264+AAC in one progressive stream
        var muxedUrl: String? = null
        streaming.optJSONArray("formats")?.let { formats ->
            for (i in 0 until formats.length()) {
                val f = formats.optJSONObject(i) ?: continue
                val url = f.optString("url")
                if (url.isEmpty()) continue
                val mime = f.optString("mimeType")
                if (f.optInt("itag") == 18 || (mime.contains("avc1") && mime.contains("mp4a"))) {
                    muxedUrl = url
                    break
                }
            }
        }

        val adaptive = streaming.optJSONArray("adaptiveFormats")
        val tracks = audioTracks(adaptive)
        val track = tracks.firstOrNull { it.id == pickedTrack[videoId] }
            ?: tracks.firstOrNull { it.isOriginal }
            ?: tracks.firstOrNull { it.isDefault }
            ?: tracks.firstOrNull()
        val audioUrl = track?.url ?: pickUntaggedAudio(adaptive)
        val videoByHeight = pickVideos(adaptive)
        // With several languages the muxed stream may be the wrong one: don't offer it.
        if (tracks.size > 1 && videoByHeight.isNotEmpty()) muxedUrl = null

        if (muxedUrl != null) {
            choices.add(StreamChoice(label = "360p", height = 360, muxedUrl = muxedUrl, videoUrl = null, audioUrl = null))
        }
        if (audioUrl != null) {
            for ((height, url) in videoByHeight) {
                if (height == 360 && muxedUrl != null) continue // muxed already covers 360p, cheaper
                choices.add(
                    StreamChoice(label = "${height}p", height = height, muxedUrl = null, videoUrl = url, audioUrl = audioUrl)
                )
            }
            choices.add(StreamChoice(label = "Audio only", height = 0, muxedUrl = null, videoUrl = null, audioUrl = audioUrl))
        }
        if (choices.isEmpty()) return null
        choices.sortByDescending { it.height }
        return StreamBundle(
            videoId, title, channel, durationSec, choices, clientIndex, InnerTube.userAgent(client),
            audioTracks = tracks, audioTrackId = track?.id, // an `n` parameter we cannot decipher means the URL is throttled after all
            budgeted = client.budgeted || choices.any { c ->
                listOfNotNull(c.videoUrl, c.audioUrl).any { N_PARAM.containsMatchIn(it) }
            },
        )
    }

    /**
     * The "p" class of a format (144, 240, ...). Not the pixel height: a wide 360p
     * video is 640x268 and a vertical one 360x640. YouTube's qualityLabel
     * ("360p", "360p60") already accounts for that.
     */
    private fun qualityOf(f: JSONObject): Int =
        f.optString("qualityLabel").substringBefore('p').toIntOrNull()
            ?: listOf(f.optInt("width"), f.optInt("height")).filter { it > 0 }.minOrNull()
            ?: 0

    /** quality -> url for H.264 video-only streams, best bitrate per quality, up to 480p. */
    private fun pickVideos(adaptive: JSONArray?): Map<Int, String> {
        adaptive ?: return emptyMap()
        val avc = (0 until adaptive.length()).mapNotNull { adaptive.optJSONObject(it) }.filter { f ->
            val mime = f.optString("mimeType")
            mime.startsWith("video/mp4") && mime.contains("avc1") &&
                f.optString("url").isNotEmpty() && qualityOf(f) > 0
        }
        // Unusual video without any of the normal sizes: the smallest one still beats no picture.
        val usable = avc.filter { qualityOf(it) in listOf(144, 240, 360, 480) }.ifEmpty {
            listOfNotNull(avc.filter { qualityOf(it) <= 1080 }.minByOrNull { qualityOf(it) })
        }
        return usable.groupBy { qualityOf(it) }
            .mapValues { (_, list) -> list.maxByOrNull { it.optLong("bitrate") }!!.getString("url") }
    }

    /** AAC formats only, without the "ultralow" 599 that 403s on every chunk. */
    private fun aacFormats(adaptive: JSONArray?): List<JSONObject> {
        adaptive ?: return emptyList()
        return (0 until adaptive.length()).mapNotNull { adaptive.optJSONObject(it) }.filter { f ->
            val itag = f.optInt("itag")
            f.optString("mimeType").startsWith("audio/mp4") && f.optString("mimeType").contains("mp4a") &&
                f.optString("url").isNotEmpty() && itag != 599 && itag != 600
        }
    }

    /**
     * One entry per language. Per language: the normal mix rather than the
     * volume-compressed (DRC) copy, then the lowest bitrate.
     */
    private fun audioTracks(adaptive: JSONArray?): List<AudioTrack> =
        aacFormats(adaptive)
            .filter { it.optJSONObject("audioTrack")?.optString("id").orEmpty().isNotEmpty() }
            .groupBy { it.getJSONObject("audioTrack").getString("id") }
            .map { (id, formats) ->
                val f = formats.minWith(compareBy<JSONObject> { it.optBoolean("isDrc") }.thenBy { it.optLong("bitrate") })
                val info = f.getJSONObject("audioTrack")
                AudioTrack(
                    id = id,
                    name = info.optString("displayName").ifEmpty { id },
                    isOriginal = isOriginal(f),
                    isDefault = info.optBoolean("audioIsDefault"),
                    url = f.getString("url"),
                )
            }
            .sortedWith(compareByDescending<AudioTrack> { it.isOriginal }.thenBy { it.name })

    /** The stream URL carries xtags=acont%3Doriginal%3Alang%3Den for the original. */
    private fun isOriginal(f: JSONObject): Boolean {
        val url = f.optString("url")
        if (url.contains("acont%3Doriginal", ignoreCase = true) || url.contains("acont=original")) return true
        return f.optJSONObject("audioTrack")?.optString("displayName").orEmpty()
            .contains("original", ignoreCase = true)
    }

    private fun pickUntaggedAudio(adaptive: JSONArray?): String? =
        aacFormats(adaptive)
            .minWithOrNull(compareBy<JSONObject> { it.optBoolean("isDrc") }.thenBy { it.optLong("bitrate") })
            ?.optString("url")

    /** Choose the rendition for the current settings. */
    fun choose(bundle: StreamBundle, preferredHeight: Int, audioOnly: Boolean): StreamChoice {
        if (audioOnly) bundle.choices.firstOrNull { it.height == 0 }?.let { return it }
        val playable = bundle.choices.filter { it.height > 0 }
        if (playable.isEmpty()) return bundle.choices.first()
        if (preferredHeight == 0) {
            return playable.firstOrNull { it.muxedUrl != null }
                ?: playable.minByOrNull { kotlin.math.abs(it.height - 360) }!!
        }
        return playable.minByOrNull { kotlin.math.abs(it.height - preferredHeight) }!!
    }
}

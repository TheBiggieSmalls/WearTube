package com.wateruse.weartube.data

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.URLEncoder
import java.util.Locale

/**
 * Raw InnerTube (youtubei/v1) transport.
 *
 * Client selection rules:
 *  - player: the list comes from [ClientConfig] (VISIONOS first: plain URLs, no
 *    PO token), with a visitor id.
 *  - The stream request User-Agent must match the client that issued the URLs.
 *  - search/browse/next: WEB client. The player request stays anonymous, always.
 */
object InnerTube {

    private val JSON = "application/json".toMediaType()
    private const val BASE = "https://www.youtube.com/youtubei/v1"
    private const val GAPIS_BASE = "https://youtubei.googleapis.com/youtubei/v1"
    private const val ID_CHARS = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"
    private val rng = java.security.SecureRandom()

    private fun randomId(n: Int): String =
        buildString(n) { repeat(n) { append(ID_CHARS[rng.nextInt(ID_CHARS.length)]) } }

    /** Content playback nonce: one per player request. */
    fun newCpn(): String = randomId(16)

    /** `{gl}` in a configured User-Agent stands for the device country. */
    fun userAgent(client: PlayerClient): String = client.ua.replace("{gl}", gl())

    val playerClients: List<PlayerClient> get() = ClientConfig.clients

    /**
     * Anonymous visitor id. Without it VISIONOS answers LOGIN_REQUIRED, typically
     * from the second video onwards. Fetched once and reused.
     */
    @Volatile
    private var visitorData: String? = null

    fun resetVisitor() {
        visitorData = null
    }

    private const val WEB_VERSION = "2.20250612.01.00"
    private const val WEB_UA =
        "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"

    private fun hl(): String = Locale.getDefault().language.ifBlank { "en" }
    private fun gl(): String = Locale.getDefault().country.ifBlank { "US" }

    private fun webContext(): JSONObject = JSONObject().put(
        "client", JSONObject()
            .put("clientName", "WEB")
            .put("clientVersion", WEB_VERSION)
            .put("hl", hl())
            .put("gl", gl())
            .put("userAgent", WEB_UA)
            .put("platform", "DESKTOP")
    )

    private fun playerContext(client: PlayerClient, visitor: String?): JSONObject {
        val c = JSONObject()
            .put("clientName", client.name)
            .put("clientVersion", client.version)
            .put("hl", hl())
            .put("gl", gl())
            .put("userAgent", userAgent(client))
        client.context.forEach { (key, value) -> c.put(key, value) }
        if (visitor != null) c.put("visitorData", visitor)
        val context = JSONObject().put("client", c)
        if (client.gapis) {
            // NewPipe sends no userAgent inside this client's context
            c.remove("userAgent")
            context
                .put("request", JSONObject().put("internalExperimentFlags", JSONArray()).put("useSsl", true))
                .put("user", JSONObject().put("lockedSafetyMode", false))
        }
        return context
    }

    private fun visitorFor(client: PlayerClient): String? {
        visitorData?.let { return it }
        return try {
            post("visitor_id", JSONObject().put("context", playerContext(client, null)), web = false, client = client)
                .optJSONObject("responseContext")?.optString("visitorData")?.ifEmpty { null }
                ?.also { visitorData = it }
        } catch (e: Exception) {
            android.util.Log.w("WTStream", "visitor id failed: ${e.message}")
            null
        }
    }

    private fun post(
        endpoint: String,
        body: JSONObject,
        web: Boolean,
        client: PlayerClient? = null,
        visitor: String? = null,
        query: String = "",
    ): JSONObject {
        val builder = Request.Builder()
            .url("${if (client?.gapis == true) GAPIS_BASE else BASE}/$endpoint?prettyPrint=false$query")
            .post(body.toString().toRequestBody(JSON))
            .header("Content-Type", "application/json")
        if (web) {
            builder.header("User-Agent", WEB_UA)
                .header("X-YouTube-Client-Name", "1")
                .header("X-YouTube-Client-Version", WEB_VERSION)
                .header("Origin", "https://www.youtube.com")
                .header("Referer", "https://www.youtube.com/")
            // NOTE: no Authorization here on purpose. Personal OAuth tokens are not
            // valid for youtubei endpoints; the account is used via GoogleApi (Data API)
            // and every InnerTube request stays anonymous.
        } else {
            builder.header("User-Agent", userAgent(client!!))
            if (client.gapis) {
                builder.header("X-Goog-Api-Format-Version", "2")
            } else {
                builder.header("X-YouTube-Client-Name", client.headerId)
                    .header("X-YouTube-Client-Version", client.version)
                if (client.needsVisitorData) builder.header("Origin", "https://www.youtube.com")
                if (visitor != null) builder.header("X-Goog-Visitor-Id", visitor)
            }
        }
        Net.client.newCall(builder.build()).execute().use { resp ->
            // asking again with another client would only make a rate limit worse
            if (resp.code == 429) {
                throw PlaybackBlockedException("YouTube is rate-limiting this network. Try again later.")
            }
            if (!resp.isSuccessful) throw IOException("$endpoint HTTP ${resp.code}")
            return JSONObject(resp.body!!.string())
        }
    }

    // ---- endpoints ----

    fun player(videoId: String, client: PlayerClient, cpn: String? = null): JSONObject {
        val visitor = if (client.needsVisitorData) visitorFor(client) else null
        val body = JSONObject()
            .put("context", playerContext(client, visitor))
            .put("videoId", videoId)
            .put("contentCheckOk", true)
            .put("racyCheckOk", true)
        if (cpn != null) body.put("cpn", cpn)
        val query = if (client.gapis) "&t=${randomId(12)}&id=$videoId" else ""
        return post("player", body, web = false, client = client, visitor = visitor, query = query)
    }

    fun search(query: String, params: String? = null): JSONObject {
        val body = JSONObject().put("context", webContext()).put("query", query)
        if (params != null) body.put("params", params)
        return post("search", body, web = true)
    }

    fun searchContinuation(token: String): JSONObject =
        post("search", JSONObject().put("context", webContext()).put("continuation", token), web = true)

    fun browse(browseId: String, params: String? = null): JSONObject {
        val body = JSONObject().put("context", webContext()).put("browseId", browseId)
        if (params != null) body.put("params", params)
        return post("browse", body, web = true)
    }

    fun browseContinuation(token: String): JSONObject =
        post("browse", JSONObject().put("context", webContext()).put("continuation", token), web = true)

    /**
     * Authenticated write against the TV client (subscribe/unsubscribe/playlist edits).
     * Verified working: returns responseContext with logged_in=1.
     * The `params` value is the standard subscribe token InnerTube expects alongside
     * channelIds — channelIds alone yields HTTP 400.
     */
    fun tvAction(endpoint: String, body: JSONObject): Boolean {
        val token = TvAuth.accessToken ?: return false
        body.put(
            "context",
            JSONObject().put(
                "client", JSONObject()
                    .put("clientName", "TVHTML5")
                    .put("clientVersion", TV_VERSION)
                    .put("hl", hl())
                    .put("gl", gl())
            )
        )
        val req = Request.Builder()
            .url("$BASE/$endpoint?prettyPrint=false")
            .post(body.toString().toRequestBody(JSON))
            .header("Content-Type", "application/json")
            .header("User-Agent", TV_UA)
            .header("X-YouTube-Client-Name", "7")
            .header("X-YouTube-Client-Version", TV_VERSION)
            .header("Authorization", "Bearer $token")
            .build()
        return try {
            Net.client.newCall(req).execute().use { resp ->
                val ok = resp.isSuccessful
                android.util.Log.i("WTAuth", "tvAction $endpoint -> HTTP ${resp.code}")
                ok
            }
        } catch (e: Exception) {
            android.util.Log.w("WTAuth", "tvAction $endpoint failed: ${e.message}")
            false
        }
    }

    /** Subscribe the signed-in account to [channelId]. No-op when not signed in. */
    fun subscribeAccount(channelId: String): Boolean =
        tvAction(
            "subscription/subscribe",
            JSONObject()
                .put("channelIds", org.json.JSONArray().put(channelId))
                .put("params", "EgIIAhgA")
        )

    /** Unsubscribe the signed-in account from [channelId]. */
    fun unsubscribeAccount(channelId: String): Boolean =
        tvAction(
            "subscription/unsubscribe",
            JSONObject()
                .put("channelIds", org.json.JSONArray().put(channelId))
                .put("params", "CgIIAhgA")
        )

    private const val TV_VERSION = "7.20250101.00.00"
    private const val TV_UA =
        "Mozilla/5.0 (ChromiumStylePlatform) Cobalt/Version,gzip(gfe) (unlike Gecko) v8/8.8.278.8-jit gles Starboard/13"

    /**
     * Authenticated browse against the TVHTML5 client — the only route to the
     * account's personalized feeds (FEwhat_to_watch, FEsubscriptions). The context
     * client must match the client the TV token was minted for.
     */
    fun tvBrowse(browseId: String, params: String? = null, continuation: String? = null): JSONObject =
        tvPost("browse") { body ->
            if (continuation != null) body.put("continuation", continuation) else body.put("browseId", browseId)
            if (params != null) body.put("params", params)
        }

    /** The watch page of a playlist or mix: its queue is what "up next" holds. */
    fun tvNext(playlistId: String): JSONObject =
        tvPost("next") { it.put("playlistId", playlistId) }

    /** Signed-in request as the TV client, the only client that accepts the TV sign-in. */
    private fun tvPost(endpoint: String, fill: (JSONObject) -> Unit): JSONObject {
        val token = TvAuth.accessToken ?: throw IOException("not signed in to TV client")
        val context = JSONObject().put(
            "client", JSONObject()
                .put("clientName", "TVHTML5")
                .put("clientVersion", TV_VERSION)
                .put("hl", hl())
                .put("gl", gl())
                .put("userAgent", TV_UA)
                .put("platform", "TV")
        )
        val body = JSONObject().put("context", context)
        fill(body)

        val req = Request.Builder()
            .url("$BASE/$endpoint?prettyPrint=false")
            .post(body.toString().toRequestBody(JSON))
            .header("Content-Type", "application/json")
            .header("User-Agent", TV_UA)
            .header("X-YouTube-Client-Name", "7")
            .header("X-YouTube-Client-Version", TV_VERSION)
            .header("Authorization", "Bearer $token")
            .header("Origin", "https://www.youtube.com")
            .build()
        Net.client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("tv $endpoint HTTP ${resp.code}")
            return JSONObject(resp.body!!.string())
        }
    }

    fun next(videoId: String): JSONObject =
        post("next", JSONObject().put("context", webContext()).put("videoId", videoId), web = true)

    fun nextContinuation(token: String): JSONObject =
        post("next", JSONObject().put("context", webContext()).put("continuation", token), web = true)

    // ---- YouTube Music (catalogue only; streams still come from [player]) ----

    private const val MUSIC_BASE = "https://music.youtube.com/youtubei/v1"
    private const val MUSIC_VERSION = "1.20260302.03.01"
    private const val SONGS_ONLY = "EgWKAQIIAWoKEAkQBRAKEAMQBA%3D%3D"

    private fun musicPost(endpoint: String, fill: (JSONObject) -> Unit): JSONObject {
        val context = JSONObject().put(
            "client", JSONObject()
                .put("clientName", "WEB_REMIX")
                .put("clientVersion", MUSIC_VERSION)
                .put("hl", hl())
                .put("gl", gl())
                .put("userAgent", WEB_UA)
                .put("platform", "DESKTOP")
        )
        val body = JSONObject().put("context", context)
        fill(body)
        val req = Request.Builder()
            .url("$MUSIC_BASE/$endpoint?prettyPrint=false")
            .post(body.toString().toRequestBody(JSON))
            .header("Content-Type", "application/json")
            .header("User-Agent", WEB_UA)
            .header("X-YouTube-Client-Name", "67")
            .header("X-YouTube-Client-Version", MUSIC_VERSION)
            .header("Origin", "https://music.youtube.com")
            .header("Referer", "https://music.youtube.com/")
            .build()
        Net.client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("music $endpoint HTTP ${resp.code}")
            return JSONObject(resp.body!!.string())
        }
    }

    fun musicSearch(query: String): JSONObject =
        musicPost("search") { it.put("query", query).put("params", SONGS_ONLY) }

    fun musicBrowse(browseId: String): JSONObject =
        musicPost("browse") { it.put("browseId", browseId) }

    /** "Up next" of a song: its radio mix, as music.youtube.com builds it. */
    fun musicRadio(videoId: String): JSONObject =
        musicPost("next") {
            it.put("videoId", videoId).put("playlistId", "RDAMVM$videoId").put("isAudioOnly", true)
        }

    /** Search suggestions; client=firefox returns plain JSON: ["q", ["s1","s2",...]] */
    fun suggestions(q: String): List<String> {
        val url = "https://suggestqueries-clients6.youtube.com/complete/search" +
                "?client=firefox&ds=yt&hl=${hl()}&q=${URLEncoder.encode(q, "UTF-8")}"
        val req = Request.Builder().url(url).header("User-Agent", WEB_UA).build()
        Net.client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return emptyList()
            val arr = JSONArray(resp.body!!.string())
            val out = ArrayList<String>()
            val list = arr.optJSONArray(1) ?: return emptyList()
            for (i in 0 until list.length()) out.add(list.optString(i))
            return out
        }
    }
}

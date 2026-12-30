package com.wateruse.weartube.data

import android.content.Context
import android.content.SharedPreferences
import okhttp3.Request
import org.json.JSONObject

/**
 * One InnerTube player client. These values are what YouTube breaks most often,
 * so they are data (see config/clients.json) instead of constants.
 */
data class PlayerClient(
    val name: String,
    val version: String,
    val headerId: String,
    val ua: String,
    /** Extra context.client fields: deviceMake, osName, osVersion, ... */
    val context: Map<String, Any> = emptyMap(),
    val needsVisitorData: Boolean = false,
    /** true = each URL only serves a limited number of bytes (see StreamUrls). */
    val budgeted: Boolean = true,
    /**
     * NewPipe's request shape: youtubei.googleapis.com, `t`/`id` query parameters
     * and a `cpn` that is also appended to every stream URL.
     */
    val gapis: Boolean = false,
)

/**
 * The player client list: built-in defaults, replaced by a newer list fetched
 * from [url] without reinstalling the app. Only data is accepted, never code.
 */
object ClientConfig {

    private const val MIN_REFRESH_MS = 10 * 60 * 1000L
    private const val MAX_BYTES = 32 * 1024
    private val ALLOWED_CONTEXT = setOf(
        "deviceMake", "deviceModel", "osName", "osVersion", "androidSdkVersion",
        "clientScreen", "platform", "utcOffsetMinutes",
    )

    val defaults = listOf(
        // NewPipeExtractor's request (ClientsConstants), proven on the watch.
        PlayerClient(
            "VISIONOS", "1.04", "101",
            "com.google.visionos.youtube/1.04(RealityDevice17,1; U; CPU visionOS 26_6_0 like Mac OS X; {gl})",
            mapOf(
                "clientScreen" to "WATCH", "platform" to "MOBILE", "deviceMake" to "Apple",
                "deviceModel" to "RealityDevice17,1", "osName" to "visionOS",
                "osVersion" to "26.6.0.23O770", "utcOffsetMinutes" to 0,
            ),
            needsVisitorData = true,
            budgeted = false,
            gapis = true,
        ),
        // Fallbacks, e.g. for "made for kids" videos, which VISIONOS refuses.
        // IOS_PRODUCER first: upstream WearTube measured (2026-12-22) that its URLs
        // serve whole files, where ANDROID and IOS are cut off after about 1MB.
        PlayerClient(
            "IOS_PRODUCER", "0.147.945", "92",
            "com.google.ios.youtubeproducer/0.147.945 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)",
            mapOf("deviceMake" to "Apple", "deviceModel" to "iPhone16,2", "osName" to "iPhone", "osVersion" to "18.3.2.22D82"),
            budgeted = false,
        ),
        PlayerClient(
            "ANDROID", "20.10.38", "3",
            "com.google.android.youtube/20.10.38 (Linux; U; Android 14) gzip",
            mapOf("osName" to "Android", "osVersion" to "14", "androidSdkVersion" to 34),
        ),
        PlayerClient(
            "IOS", "21.32.4", "5",
            "com.google.ios.youtube/21.32.4 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)",
            mapOf("deviceMake" to "Apple", "deviceModel" to "iPhone16,2", "osName" to "iPhone", "osVersion" to "18.3.2.22D82"),
        ),
    )

    @Volatile
    var clients: List<PlayerClient> = defaults
        private set

    private var url = ""
    private var prefs: SharedPreferences? = null
    private var lastFetchAt = 0L

    fun init(context: Context, configUrl: String) {
        url = configUrl
        val p = context.getSharedPreferences("weartube-clients", Context.MODE_PRIVATE)
        prefs = p
        // A newer APK may carry newer defaults than an old cached list.
        if (p.getString("url", "") == url) {
            p.getString("json", null)?.let { json -> parse(json)?.let { clients = it } }
        }
        Thread { refresh() }.apply { isDaemon = true }.start()
    }

    /** Blocking. Returns true when the client list changed. */
    @Synchronized
    fun refresh(): Boolean {
        if (!url.startsWith("https://")) return false
        val now = System.currentTimeMillis()
        if (now - lastFetchAt < MIN_REFRESH_MS) return false
        lastFetchAt = now
        return try {
            Net.client.newCall(Request.Builder().url(url).build()).execute().use { resp ->
                if (!resp.isSuccessful) return false
                val json = resp.peekBody(MAX_BYTES + 1L).string()
                if (json.length > MAX_BYTES) return false
                val next = parse(json) ?: return false
                prefs?.edit()?.putString("url", url)?.putString("json", json)?.apply()
                val changed = next != clients
                clients = next
                if (changed) android.util.Log.i("WTConfig", "client list updated: " + next.joinToString { it.name + " " + it.version })
                changed
            }
        } catch (e: Exception) {
            android.util.Log.w("WTConfig", "config fetch failed: " + e.message)
            false
        }
    }

    /** null for anything malformed: a bad file must never break a working app. */
    fun parse(json: String): List<PlayerClient>? = try {
        val root = JSONObject(json)
        val arr = root.getJSONArray("clients")
        require(root.getInt("schema") == 1 && arr.length() in 1..6)
        (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            fun text(key: String): String = o.getString(key).also { s ->
                require(s.length in 1..300 && s.all { it.code in 32..126 })
            }
            val ctx = o.optJSONObject("context") ?: JSONObject()
            PlayerClient(
                name = text("name"),
                version = text("version"),
                headerId = text("id").also { id -> require(id.all { it.isDigit() }) },
                ua = text("userAgent"),
                context = ctx.keys().asSequence().filter { it in ALLOWED_CONTEXT }.associateWith { ctx.get(it) },
                needsVisitorData = o.optBoolean("needsVisitorData", false),
                budgeted = o.optBoolean("budgeted", true),
                gapis = o.optBoolean("gapis", false),
            )
        }
    } catch (_: Exception) {
        null
    }
}

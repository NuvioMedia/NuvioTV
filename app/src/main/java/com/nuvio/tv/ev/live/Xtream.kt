package com.nuvio.tv.ev.live

import android.content.Context
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import java.io.File
import java.text.Normalizer
import java.util.Locale
import java.util.concurrent.TimeUnit

data class XtreamAccount(val server: String, val username: String, val password: String) {
    val base: String get() = server.trimEnd('/')
    fun liveUrl(streamId: Long, ext: String = "ts") = "$base/live/$username/$password/$streamId.$ext"
}

data class LiveCategory(val id: String, val name: String)

data class LiveStream(
    val streamId: Long,
    val name: String,
    val categoryId: String,
    val icon: String?,
    val epgChannelId: String?
)

/** One logical channel (e.g. "BEIN SPORTS 1") with every provider variant of it (FHD, HD, 4K, backup...). */
data class ChannelGroup(
    val key: String,
    val displayName: String,
    val categoryId: String,
    val icon: String?,
    val variants: List<LiveStream>
)

object XtreamStore {
    private const val PREFS = "ev_xtream"

    fun load(context: Context): XtreamAccount? {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val server = p.getString("server", null) ?: return null
        val user = p.getString("username", null) ?: return null
        val pass = p.getString("password", null) ?: return null
        return XtreamAccount(server, user, pass)
    }

    fun save(context: Context, account: XtreamAccount) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("server", normalizeServer(account.server))
            .putString("username", account.username.trim())
            .putString("password", account.password.trim())
            .apply()
    }

    fun clear(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().clear().apply()
    }

    fun normalizeServer(raw: String): String {
        var s = raw.trim()
        if (!s.startsWith("http://") && !s.startsWith("https://")) s = "http://$s"
        return s.trimEnd('/')
    }
}

class XtreamClient(private val account: XtreamAccount, private val cacheDir: File) {
    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    private fun api(action: String?): String {
        val url = "${account.base}/player_api.php".toHttpUrlOrNull()!!.newBuilder()
            .addQueryParameter("username", account.username)
            .addQueryParameter("password", account.password)
            .apply { if (action != null) addQueryParameter("action", action) }
            .build()
        http.newCall(Request.Builder().url(url).header("User-Agent", USER_AGENT).build()).execute().use { r ->
            if (!r.isSuccessful) error("Sunucu hatası: HTTP ${r.code}")
            return r.body?.string().orEmpty()
        }
    }

    /** Throws with a readable message when the login is wrong. */
    fun verifyLogin() {
        val body = api(null)
        val obj = runCatching { org.json.JSONObject(body) }.getOrNull() ?: error("Sunucudan geçersiz cevap geldi")
        val auth = obj.optJSONObject("user_info")?.optInt("auth", 0) ?: 0
        if (auth != 1) error("Kullanıcı adı veya şifre hatalı")
    }

    fun categories(): List<LiveCategory> {
        val arr = JSONArray(cached("cats") { api("get_live_categories") })
        return (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            LiveCategory(o.optString("category_id"), o.optString("category_name").trim())
        }
    }

    fun streams(): List<LiveStream> {
        val arr = JSONArray(cached("streams") { api("get_live_streams") })
        val out = ArrayList<LiveStream>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            out += LiveStream(
                streamId = o.optLong("stream_id"),
                name = o.optString("name").trim(),
                categoryId = o.optString("category_id"),
                icon = o.optString("stream_icon").takeIf { it.startsWith("http") },
                epgChannelId = o.optString("epg_channel_id").takeIf { it.isNotBlank() && it != "null" }
            )
        }
        return out
    }

    /** The channel lists rarely change; keep them for 24 hours so opening Live TV is instant. */
    private fun cached(name: String, fetch: () -> String): String {
        val f = File(cacheDir, "ev_xtream_${account.username.hashCode()}_$name.json")
        if (f.exists() && System.currentTimeMillis() - f.lastModified() < 24 * 3600_000L) {
            return f.readText()
        }
        return try {
            fetch().also { runCatching { f.writeText(it) } }
        } catch (e: Exception) {
            if (f.exists()) f.readText() else throw e
        }
    }

    fun clearCache() {
        cacheDir.listFiles()?.filter { it.name.startsWith("ev_xtream_") }?.forEach { it.delete() }
    }

    companion object {
        const val USER_AGENT = "Mozilla/5.0 (Linux; Android 14) NuvioEv/1.0"
    }
}

object ChannelGrouper {
    // Quality / codec / misc tags providers add to the same channel's different feeds.
    private val noiseTokens = setOf(
        "FHD", "UHD", "HD", "SD", "HQ", "LQ", "4K", "8K", "2K", "HEVC", "H265", "H264", "X265", "X264", "AVC",
        "1080P", "1080I", "720P", "576P", "2160P", "1080", "720", "2160", "50FPS", "60FPS", "25FPS", "FPS", "RAW",
        "BACKUP", "YEDEK", "ALT", "VIP", "PLUS", "HDR", "SDR", "MULTI", "TEST", "NEW", "YENI", "LIVE", "CANLI",
        "ORJ", "ORIGINAL", "ORIJINAL", "4KUHD", "UHD4K", "FULLHD", "FULL", "LOW", "HIGH", "MOBILE"
    )
    // Compiled once: key() runs for every one of the ~14k streams.
    private val punctuation = Regex("[\\[\\](){}|:_*•·.\\-+/#!]")
    private val fpsTag = Regex("\\b(\\d{2,3})\\s*FPS\\b")
    private val whitespace = Regex("\\s+")
    private val countryPrefix = Regex("^\\s*[\\[(|]?\\s*([A-Z]{2,3})\\s*[\\])|:]\\s*")
    private val superscriptMap = mapOf(
        "ᴴᴰ" to " HD", "ᶠᴴᴰ" to " FHD", "ᵁᴴᴰ" to " UHD", "⁴ᴷ" to " 4K", "ᴿᴬᵂ" to " RAW", "ˢᴰ" to " SD", "⁶⁰ᶠᵖˢ" to " 60FPS", "⁵⁰ᶠᵖˢ" to " 50FPS"
    )

    fun key(name: String): String {
        var s = name
        superscriptMap.forEach { (k, v) -> s = s.replace(k, v) }
        s = Normalizer.normalize(s, Normalizer.Form.NFKC)
        s = turkishFold(s).uppercase(Locale.ROOT)
        // Keep the country prefix in the key ("TR:CNN" and "DE:CNN" are different channels).
        val cc = countryPrefix.find(s)?.takeIf { it.range.first == 0 }
        val country = cc?.groupValues?.get(1).orEmpty()
        if (cc != null) s = s.substring(cc.range.last + 1)
        s = s.replace(punctuation, " ")
        s = s.replace(fpsTag, " ")
        val tokens = s.split(whitespace).filter { it.isNotBlank() && it !in noiseTokens }
        // "BEIN SPORTS 1" and "BEINSPORTS1" should meet.
        val body = tokens.joinToString(" ").replace(whitespace, " ").trim()
            .ifBlank { name.uppercase(Locale.ROOT).trim() }
        return if (country.isNotEmpty()) "$country: $body" else body
    }

    fun displayName(key: String): String = key.substringAfter(": ").split(' ').joinToString(" ") { w ->
        if (w.length <= 3 || w.any(Char::isDigit)) w else w.lowercase(Locale.ROOT).replaceFirstChar { it.titlecase(Locale.ROOT) }
    }

    fun group(streams: List<LiveStream>): List<ChannelGroup> {
        // Group within a category so "Spor > beIN Sports 1" and "4K > beIN Sports 1 4K" merge only by name;
        // we merge across categories too, because providers often keep 4K feeds in a separate category.
        val byKey = LinkedHashMap<String, MutableList<LiveStream>>()
        val firstKey = HashMap<String, String>()
        for (s in streams) {
            val full = key(s.name)
            val compact = compactKey(full)
            byKey.getOrPut(compact) { firstKey[compact] = full; mutableListOf() } += s
        }
        return byKey.map { (k, list) ->
            val first = list.first()
            ChannelGroup(
                key = k,
                displayName = displayName(firstKey[k] ?: key(first.name)),
                categoryId = first.categoryId,
                icon = list.firstNotNullOfOrNull { it.icon },
                variants = list
            )
        }
    }

    private fun compactKey(k: String) = k.replace(" ", "")

    internal fun turkishFold(s: String): String = s
        .replace('İ', 'I').replace('ı', 'i').replace('Ş', 'S').replace('ş', 's')
        .replace('Ğ', 'G').replace('ğ', 'g').replace('Ü', 'U').replace('ü', 'u')
        .replace('Ö', 'O').replace('ö', 'o').replace('Ç', 'C').replace('ç', 'c')
}


/** A provider category after merging its quality copies ("TURKIYE UHD" + "TURKIYE H265" -> "TURKIYE"). */
data class ChannelSection(val id: String, val name: String, val groups: List<ChannelGroup>)

/**
 * Turns the provider's categories into a real TV channel list: every channel appears exactly once,
 * in the first category it belongs to, with all of its links from every category merged in.
 */
object ChannelDirectory {
    private val qualityWords = setOf(
        "UHD", "FHD", "HD", "SD", "4K", "8K", "HEVC", "H265", "H264", "X265", "RAW", "FPS", "50FPS", "60FPS",
        "HDR", "YEDEK", "BACKUP", "VIP", "LOW", "HQ", "1080P", "720P", "2160P", "4KUHD", "UHD4K", "FULLHD"
    )

    fun normalizeCategory(name: String): String {
        val up = ChannelGrouper.turkishFold(name).uppercase(Locale.ROOT)
        val words = up.split(Regex("[\\s|:/\\-_()\\[\\]]+")).filter { it.isNotBlank() && it !in qualityWords }
        return words.joinToString(" ").ifBlank { up.trim() }
    }

    /** "TURKIYE UHD" -> "TURKIYE", keeping the provider's own spelling and separators otherwise. */
    private fun cleanTitle(name: String): String {
        var s = name
        for (w in qualityWords) s = s.replace(Regex("(?i)(?<![\\p{L}\\d])" + Regex.escape(w) + "(?![\\p{L}\\d])"), " ")
        return s.replace(Regex("\\s+"), " ").trim().trim('|', '-', '/', ':').trim().ifBlank { name.trim() }
    }

    /** Returns the whole numbered list (in category order) and the merged sections. */
    fun build(categories: List<LiveCategory>, groups: List<ChannelGroup>): Pair<List<ChannelGroup>, List<ChannelSection>> {
        val catOrder = HashMap<String, Int>()
        val catSection = HashMap<String, String>()
        val sectionOrder = LinkedHashMap<String, Int>()
        val sectionTitle = HashMap<String, String>()
        categories.forEachIndexed { i, c ->
            catOrder[c.id] = i
            val norm = normalizeCategory(c.name)
            catSection[c.id] = norm
            sectionOrder.getOrPut(norm) { sectionOrder.size }
            sectionTitle.getOrPut(norm) { cleanTitle(c.name) }
        }
        val buckets = LinkedHashMap<String, MutableList<ChannelGroup>>()
        for (g in groups) {
            val primaryCat = g.variants.minByOrNull { catOrder[it.categoryId] ?: Int.MAX_VALUE }?.categoryId
            val section = primaryCat?.let { catSection[it] } ?: "DIGER"
            buckets.getOrPut(section) { mutableListOf() } += g
        }
        val sections = buckets.entries
            .sortedBy { sectionOrder[it.key] ?: Int.MAX_VALUE }
            .map { (name, list) -> ChannelSection(id = "sec:$name", name = sectionTitle[name] ?: "Diğer", groups = list) }
        return sections.flatMap { it.groups } to sections
    }
}

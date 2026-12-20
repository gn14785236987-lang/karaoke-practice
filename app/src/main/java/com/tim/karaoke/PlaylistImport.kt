package com.tim.karaoke

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * 歌單連結 → 「歌名 - 歌手」清單，給排隊錄歌用。只讀各平台公開、不用登入的網頁／資料。
 *
 * 實測（2026-12-09，電腦上抓）：
 * - KKBOX 風雲榜日榜：kma.kkbox.com 的排行榜資料，華語 297、西洋 390、日語 308、韓語 314、台語 304、粵語 320，各 50 首
 * - Spotify：open.spotify.com/embed/playlist/ID 網頁裡的 __NEXT_DATA__（大歌單可能只給前 50～100 首）
 * - YouTube Music：music.youtube.com/playlist?list=ID 網頁裡的資料（只有第一頁，約 100 首）
 * - Apple Music：music.apple.com/…/playlist/… 網頁裡的 serialized-server-data（約 100 首）
 * - 酷狗：電腦版分享短網址可讀整張；手機分享連結只讀到前 10 首；舊 specialid 歌單用 mobilecdn（詳見 kugou()）
 * - KKBOX 一般歌單：網站有防機器人驗證，讀不到 → 明講，不硬闖
 * 都不是官方公開 API，平台改版可能失效，失效時會回傳原因。
 */
object PlaylistImport {

    class Result(val name: String, val songs: List<Pair<String, String>>, val error: String? = null, val note: String? = null)

    /** KKBOX 風雲榜日榜分類 */
    val KKBOX_CHARTS = linkedMapOf("華語" to 297, "西洋" to 390, "日語" to 308, "韓語" to 314, "台語" to 304, "粵語" to 320)

    private const val UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Safari/537.36"
    private const val MOBILE_UA = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Mobile Safari/537.36"
    const val MAX = 1000

    /** 在背景執行緒呼叫 */
    fun fetch(input: String): Result = try {
        val u = Regex("""https?://\S+""").find(input.trim())?.value ?: input.trim()
        when {
            u.startsWith("kkbox-chart:") -> kkboxChart(u.substringAfter(':').toInt())
            "kma.kkbox.com" in u -> kkboxChart(Regex("""cate=(\d+)""").find(u)?.groupValues?.get(1)?.toInt() ?: 297)
            "kkbox.com" in u -> Result("", emptyList(), "KKBOX 一般歌單的網頁有防機器人驗證，App 讀不到。可以改用上面的 KKBOX 風雲榜，或把同樣的歌單放到 Spotify／YouTube Music。")
            "spotify.com" in u || "spotify.link" in u -> spotify(u)
            "youtube.com" in u || "youtu.be" in u -> youtubeMusic(u)
            "music.apple.com" in u -> apple(u)
            "kugou.com" in u -> kugou(u)
            else -> Result("", emptyList(), "看不懂這個連結。支援：KKBOX 風雲榜、Spotify、YouTube Music、Apple Music、酷狗歌單")
        }
    } catch (e: Exception) {
        Result("", emptyList(), "讀取失敗：${e.javaClass.simpleName} ${e.message ?: ""}".trim())
    }

    // ── KKBOX 風雲榜
    private fun kkboxChart(cate: Int): Result {
        val j = JSONObject(get("https://kma.kkbox.com/charts/api/v1/daily?category=$cate&lang=tc&limit=50&terr=tw&type=song").second)
        val d = j.getJSONObject("data")
        val arr = d.getJSONObject("charts").getJSONArray("song")
        val out = (0 until arr.length()).map { arr.getJSONObject(it) }
            .map { it.optString("song_name") to firstArtist(it.optString("artist_name")) }
        val catName = KKBOX_CHARTS.entries.firstOrNull { it.value == cate }?.key ?: "$cate"
        return Result("KKBOX 風雲榜 $catName 日榜（${d.optString("date")}）", out)
    }

    // ── Spotify
    private fun spotify(u0: String): Result {
        var u = u0
        if ("spotify.link" in u) u = get(u).first      // 短網址先轉成正式網址
        val m = Regex("""/(playlist|album)/([A-Za-z0-9]+)""").find(u)
            ?: return Result("", emptyList(), "這不是 Spotify 歌單或專輯連結")
        val html = get("https://open.spotify.com/embed/${m.groupValues[1]}/${m.groupValues[2]}").second
        val json = Regex("""<script id="__NEXT_DATA__" type="application/json">(.*?)</script>""", RegexOption.DOT_MATCHES_ALL)
            .find(html)?.groupValues?.get(1) ?: return Result("", emptyList(), "Spotify 頁面格式變了，讀不到歌單")
        val e = JSONObject(json).getJSONObject("props").getJSONObject("pageProps").getJSONObject("state")
            .getJSONObject("data").getJSONObject("entity")
        val tl = e.getJSONArray("trackList")
        val out = (0 until tl.length()).map { tl.getJSONObject(it) }
            .map { it.optString("title") to firstArtist(it.optString("subtitle")) }
        return Result("Spotify：" + e.optString("name", e.optString("title")), out)
    }

    // ── YouTube Music（youtube.com 的 list= 也轉成 music.youtube.com）
    private fun youtubeMusic(u: String): Result {
        val id = Regex("""[?&]list=([A-Za-z0-9_-]+)""").find(u)?.groupValues?.get(1)
            ?: return Result("", emptyList(), "連結裡沒有歌單編號（list=…）")
        val html = get("https://music.youtube.com/playlist?list=$id").second
        val out = ArrayList<Pair<String, String>>()
        var name = ""
        for (m in Regex("""data: '(.*?)'\}\);""", RegexOption.DOT_MATCHES_ALL).findAll(html)) {
            val j = try { JSONObject(jsUnescape(m.groupValues[1])) } catch (_: Exception) { continue }
            walk(j) { o ->
                o.optJSONObject("musicResponsiveListItemRenderer")?.let { r ->
                    val cols = r.optJSONArray("flexColumns") ?: return@let
                    fun col(i: Int): String {
                        val runs = cols.optJSONObject(i)?.optJSONObject("musicResponsiveListItemFlexColumnRenderer")
                            ?.optJSONObject("text")?.optJSONArray("runs") ?: return ""
                        return (0 until runs.length()).joinToString("") { runs.optJSONObject(it)?.optString("text") ?: "" }
                    }
                    val t = col(0); val a = col(1)
                    if (t.isNotBlank()) out += t to firstArtist(a)
                }
                if (name.isEmpty()) o.optJSONObject("musicResponsiveHeaderRenderer")?.optJSONObject("title")
                    ?.optJSONArray("runs")?.optJSONObject(0)?.optString("text")?.let { name = it }
            }
        }
        if (out.isEmpty()) return Result("", emptyList(), "YouTube Music 讀不到這個歌單（可能是私人歌單，或頁面格式變了）")
        return Result("YouTube Music：$name", out.distinct())
    }

    // ── Apple Music
    private fun apple(u: String): Result {
        val html = get(u).second
        val json = Regex("""<script[^>]*id="?serialized-server-data"?[^>]*>(.*?)</script>""", RegexOption.DOT_MATCHES_ALL)
            .find(html)?.groupValues?.get(1) ?: return Result("", emptyList(), "Apple Music 頁面格式變了，讀不到歌單")
        val out = ArrayList<Pair<String, String>>()
        walk(org.json.JSONTokener(json).nextValue()) { o ->
            if (o.optJSONObject("contentDescriptor")?.optString("kind") == "song" && o.has("title") && o.has("artistName"))
                out += o.optString("title") to firstArtist(o.optString("artistName"))
        }
        val name = Regex("""<meta property="og:title" content="([^"]*)"""").find(html)?.groupValues?.get(1) ?: ""
        if (out.isEmpty()) return Result("", emptyList(), "Apple Music 這個連結沒有歌（要貼歌單或專輯的連結）")
        return Result("Apple Music：" + htmlUnescape(name), out.distinct())
    }

    // ── 酷狗
    // 實測（2026-12-20）：
    // - 電腦版分享 t1.kugou.com/XXXX → 轉到 m.kugou.com/share/zlist.html?…global_collection_id=collection_3_…
    //   用酷狗手機 App 的歌單介面（不用登入）一次 300 首分頁讀完，318 首的歌單讀到 318 首。
    // - 手機分享 m.kugou.com/songlist/gcid_xxx/：網頁只內嵌前 10 首，也沒露出 collection 編號 → 只能先給這 10 首。
    // - 舊的 specialid 歌單：mobilecdn special/song。
    private fun kugou(u: String): Result {
        val gidIn = Regex("""global_collection_id=(collection_[0-9_]+)""")
        gidIn.find(u)?.let { return kugouCollection(it.groupValues[1]) }
        // 用手機 UA：桌機 UA 時電腦版短網址會轉到 http://wwwapi.kugou.com（Android 擋明文），
        // 手機分享頁會轉到 www.kugou.com（歌在 JS 載入，讀不到）。轉址網址一出現歌單編號就停，不去讀那頁
        val (finalUrl, body) = get(u, MOBILE_UA) { gidIn.containsMatchIn(it) }
        gidIn.find(finalUrl)?.let { return kugouCollection(it.groupValues[1]) }
        if ("/songlist/gcid_" in finalUrl) return kugouGcidPage(body)
        val id = Regex("""specialid[=":]+([1-9]\d*)""").find(finalUrl + "\n" + body)?.groupValues?.get(1)
            ?: Regex("""/special/single/(\d+)""").find(finalUrl)?.groupValues?.get(1)
            ?: return Result("", emptyList(), "這個酷狗連結找不到歌單編號。請改用酷狗電腦版的「分享→複製連結」（t1.kugou.com 開頭），或把連結傳給開發者看格式")
        val out = ArrayList<Pair<String, String>>()
        for (page in 1..20) {
            val d = JSONObject(get("http://mobilecdn.kugou.com/api/v3/special/song?specialid=$id&page=$page&pagesize=50&format=json").second)
                .optJSONObject("data") ?: break
            val info = d.optJSONArray("info") ?: break
            for (i in 0 until info.length()) kugouName(info.getJSONObject(i).optString("filename"))?.let { out += it }
            if (info.length() < 50) break
        }
        if (out.isEmpty()) return Result("", emptyList(), "酷狗歌單是空的或讀不到")
        return Result("酷狗歌單 $id", out)
    }

    /** collection_3_<使用者>_<歌單>_0 → 整張歌單（每頁 300 首） */
    private fun kugouCollection(gid: String): Result {
        val out = ArrayList<Pair<String, String>>()
        var name = ""
        var total = -1
        val ps = 300
        for (page in 0 until 10) {
            val p = linkedMapOf<String, Any>(
                "dfid" to "-", "mid" to "0", "uuid" to "-", "appid" to 1005, "clientver" to 20489,
                "clienttime" to System.currentTimeMillis() / 1000,
                "area_code" to 1, "begin_idx" to page * ps, "plat" to 1, "type" to 1, "mode" to 1,
                "personal_switch" to 1, "pagesize" to ps, "global_collection_id" to gid)
            val j = JSONObject(get("https://gateway.kugou.com/pubsongs/v2/get_other_list_file_nofilt?" + kugouSignedQuery(p)).second)
            val d = j.optJSONObject("data")
                ?: return if (out.isEmpty()) Result("", emptyList(), "酷狗沒有回傳歌單（${j.optString("errmsg").ifEmpty { "錯誤碼 " + j.optInt("error_code") }}），可能是私人歌單")
                else Result("酷狗：$name", out)
            if (total < 0) total = d.optInt("count", -1)
            if (name.isEmpty()) name = d.optJSONObject("list_info")?.optString("name").orEmpty()
            val songs = d.optJSONArray("songs") ?: break
            for (i in 0 until songs.length()) kugouName(songs.getJSONObject(i).optString("name"))?.let { out += it }
            if (songs.length() < ps || (total in 0..out.size)) break
        }
        if (out.isEmpty()) return Result("", emptyList(), "酷狗歌單是空的或讀不到（可能是私人歌單）")
        return Result("酷狗：${name.ifEmpty { gid }}", out)
    }

    /** 手機版分享頁 m.kugou.com/songlist/gcid_xxx/：網頁只帶前 10 首 */
    internal fun kugouGcidPage(html: String): Result {
        val k = html.indexOf("window.\$output = ")
        if (k < 0) return Result("", emptyList(), "酷狗分享頁格式變了，讀不到歌單")
        val o = org.json.JSONTokener(html.substring(k + 17)).nextValue() as? JSONObject
            ?: return Result("", emptyList(), "酷狗分享頁格式變了，讀不到歌單")
        val info = o.optJSONObject("info")
        val li = info?.optJSONObject("listinfo")
        val name = li?.optString("name").orEmpty()
        val count = li?.optInt("count", 0) ?: 0
        val arr = info?.optJSONArray("songs") ?: JSONArray()
        val out = (0 until arr.length()).mapNotNull { kugouName(arr.getJSONObject(it).optString("name")) }
        if (out.isEmpty()) return Result("", emptyList(), "酷狗分享頁裡沒有歌（可能是私人歌單）")
        val note = if (count > out.size) "手機分享的連結只讀得到前 ${out.size} 首（歌單共 $count 首）。要整張請用酷狗電腦版「分享→複製連結」（t1.kugou.com 開頭）。" else null
        return Result("酷狗：$name", out, note = note)
    }

    /** 酷狗歌名格式「歌手 - 歌名」→（歌名, 第一位歌手） */
    private fun kugouName(fn: String): Pair<String, String>? {
        val k = fn.indexOf(" - ")
        return if (k > 0) fn.substring(k + 3).trim() to firstArtist(fn.substring(0, k))
        else fn.trim().takeIf { it.isNotEmpty() }?.let { it to "" }
    }

    /** 酷狗手機 App 介面的簽章：MD5(鹽 + 依鍵排序的 k=v 串 + 鹽) */
    internal fun kugouSignedQuery(p: Map<String, Any>): String {
        val salt = "OIlwieks28dk2k092lksi2UIkp"
        val raw = p.entries.sortedBy { it.key }.joinToString("") { "${it.key}=${it.value}" }
        val sig = java.security.MessageDigest.getInstance("MD5").digest((salt + raw + salt).toByteArray())
            .joinToString("") { "%02x".format(it) }
        return p.entries.joinToString("&") { "${it.key}=${java.net.URLEncoder.encode(it.value.toString(), "UTF-8")}" } + "&signature=$sig"
    }

    // ── 共用
    /** 回傳（最後的網址, 內容）；自己跟轉址（http↔https 也跟）。stopAt 對轉址網址回 true 就停（內容回空字串） */
    private fun get(url0: String, ua: String = UA, stopAt: ((String) -> Boolean)? = null): Pair<String, String> {
        var url = url0
        repeat(6) {
            val c = URL(url).openConnection() as HttpURLConnection
            c.instanceFollowRedirects = false
            c.connectTimeout = 10000; c.readTimeout = 15000
            c.setRequestProperty("User-Agent", ua)
            c.setRequestProperty("Accept-Language", "zh-TW,zh;q=0.9,en;q=0.8")
            try {
                val code = c.responseCode
                if (code in 300..399) {
                    url = URL(URL(url), c.getHeaderField("Location")).toString()
                    if (stopAt?.invoke(url) == true) return url to ""
                    return@repeat
                }
                if (code !in 200..299) throw java.io.IOException("網站回應 $code")
                return url to c.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            } finally { c.disconnect() }
        }
        throw java.io.IOException("轉址太多次")
    }

    private fun walk(o: Any?, f: (JSONObject) -> Unit) {
        when (o) {
            is JSONObject -> { f(o); val ks = o.keys(); while (ks.hasNext()) walk(o.opt(ks.next()), f) }
            is JSONArray -> for (i in 0 until o.length()) walk(o.opt(i), f)
        }
    }

    /** 「A、B」「A, B」「A & B」「A 和 B」「A feat. B」→ 第一位 */
    private fun firstArtist(a0: String): String {
        // 先去掉括號內的別名（「GX (鼓鼓 呂思緯、…)」「李佳薇 (Jess Lee)」），再取第一位
        val a = a0.replace(Regex("""\s*[(（][^)）]*[)）]"""), "").trim().ifEmpty { a0.trim() }
        return a.split(Regex("""\s*(、|,|，|&| 和 | x | X |feat\.|ft\.)\s*""")).firstOrNull { it.isNotBlank() }?.trim() ?: a
    }

    /** YouTube 網頁裡 JS 字串的跳脫（\xNN、\\、\/ 等） */
    private fun jsUnescape(s: String): String {
        val sb = StringBuilder(s.length)
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '\\' && i + 1 < s.length) {
                val n = s[i + 1]
                if (n == 'x' && i + 3 < s.length) { sb.append(s.substring(i + 2, i + 4).toInt(16).toChar()); i += 4; continue }
                sb.append(n); i += 2; continue
            }
            sb.append(c); i++
        }
        return sb.toString()
    }

    private fun htmlUnescape(s: String) = s.replace("&amp;", "&").replace("&quot;", "\"").replace("&#39;", "'")
        .replace("&lt;", "<").replace("&gt;", ">")

    /** 轉成排隊錄歌清單的文字（一行一首：歌名 - 歌手），最多 MAX 首 */
    fun toLines(songs: List<Pair<String, String>>) =
        songs.take(MAX).joinToString("\n") { (t, a) -> if (a.isBlank()) t else "$t - $a" }

}

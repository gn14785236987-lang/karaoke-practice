package com.tim.karaoke

import android.content.Context
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.zip.Inflater
import kotlin.math.abs

/** 一個可下載的歌詞候選。fetch() 在背景執行緒呼叫，回傳 LRC 文字或 null。 */
class Candidate(val label: String, val durationMs: Long, val id: String = "", val fetch: () -> String?)

object LyricsFetcher {
    private const val UA = "Mozilla/5.0 (Linux; Android) KaraokePractice/0.1"

    fun httpGetPublic(url: String): String? = httpGet(url)

    private fun httpGet(url: String): String? = try {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 8000
        c.readTimeout = 8000
        c.setRequestProperty("User-Agent", UA)
        try {
            if (c.responseCode in 200..299)
                c.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            else null
        } finally {
            c.disconnect()
        }
    } catch (_: Exception) {
        null
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    private val CJK = Regex("""[\u3400-\u9FFF\uF900-\uFAFF]""")
    private val LATIN_RUN = Regex("""[A-Za-z][A-Za-z0-9 .'’&!?-]*""")

    /** 去掉 (Live)、【伴奏】、(Official MV)、- DJ版 這類後綴，提高命中率 */
    fun cleanTitle(t: String): String {
        val r = t.replace(Regex("""[(（\[【「][^)）\]】」]*[)）\]】」]"""), " ")
            .replace(Regex("""(?i)\b(official\s*)?(music\s*)?(video|mv|audio|lyrics?\s*video|lyrics?)\b"""), " ")
            .replace(Regex("""(?i)官方(完整)?(版)?\s*(MV|音[樂乐]影片|歌詞版|歌词版)?|動態歌詞|动态歌词|歌詞版|歌词版"""), " ")
            .replace(Regex("""\s+-\s+.*(live|伴奏|dj|remix|版).*$""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""[\s|｜/-]+$"""), "")
            .replace(Regex("""\s+"""), " ")
            .trim()
        return r.ifEmpty { t.trim() }
    }

    /**
     * 跨播放器的歌曲識別碼：酷狗「黑夜问白天｜林俊杰」和 YouTube Music「黑夜問白天｜林俊傑」要對到同一首。
     * 歌名去掉括號/MV/伴奏等字樣、中英混雜只留中文、轉簡體、去空白標點、轉小寫；歌手只取第一位。
     */
    fun canonicalKey(title: String, artist: String): String {
        val t0 = cleanTitle(title).replace(Regex("""\s*[-–]\s*(伴奏|伴唱|原唱|原曲|人聲|人声).*$"""), "")
        val t = norm(cjkPart(t0))
        if (t.isEmpty()) return ""
        // 酷狗常寫「藝名 (本名)」，例如「en (王翊恩)」，YouTube Music 只寫「en」→ 括號內的本名不算
        val a0 = cleanArtist(artist)
        val noParen = a0.replace(Regex("""[(（\[【][^)）\]】]*[)）\]】]"""), " ").trim()
        val a = norm(cjkPart(firstArtist(noParen.ifEmpty { a0 })))
        return "$t|$a"
    }

    private fun norm(s: String) = ChineseConverter.toSimplified(s)
        .replace(Regex("""[\s\p{P}\p{S}]+"""), "").lowercase()

    /** YouTube Music 歌手常是「周杰倫 Jay Chou」或「xxx - Topic」 */
    private fun cleanArtist(a: String) = a.replace(Regex("""(?i)\s*-\s*topic$"""), "")
        .replace(Regex("""(?i)\s*(official|官方)(\s*channel|頻道|频道)?$"""), "").trim()

    /** 中英混雜時只留中文部分（「周杰倫 Jay Chou」→「周杰倫」）；沒有中文則原樣 */
    private fun cjkPart(s: String): String {
        if (!CJK.containsMatchIn(s)) return s
        return s.replace(LATIN_RUN, " ").replace(Regex("""\s+"""), " ").trim()
    }

    private fun latinPart(s: String): String =
        LATIN_RUN.findAll(s).joinToString(" ") { it.value.trim() }.trim()

    private val ARTIST_SEP = Regex("""\s*(?:[、,，/／&＆;；]|\s(?:feat\.?|ft\.?|x|×)\s)\s*""", RegexOption.IGNORE_CASE)

    private fun artistList(a: String) = a.split(ARTIST_SEP).map { it.trim() }.filter { it.isNotEmpty() }

    private fun firstArtist(a: String) = artistList(a).firstOrNull() ?: a.trim()


    private fun diffBucket(c: Candidate, durationMs: Long): Int {
        if (durationMs <= 0 || c.durationMs <= 0) return 1
        val d = abs(c.durationMs - durationMs)
        return when {
            d <= 3000 -> 0
            d <= 10000 -> 1
            d <= 30000 || d <= durationMs / 5 -> 2
            else -> 3   // 長度差太多（多半是片段或別的版本），最後才用
        }
    }

    /**
     * 依序嘗試多種關鍵字組合（應付 YouTube Music 中英混雜的歌手名、MV 標題），
     * 合併去重後依長度排序：長度差 ≤3s 優先，同級時酷狗優先。
     */
    fun search(title: String, artist: String, durationMs: Long): List<Candidate> {
        val t0 = cleanTitle(title)
        val aFull = cleanArtist(artist)
        val a0 = firstArtist(aFull)
        val tC = cjkPart(t0)
        val aC = cjkPart(a0)
        val aL = latinPart(a0)
        // 合唱：全部歌手以「、」串接（各自只留中文），這是酷狗的格式；只用第一位歌手常查不到
        val aAll = artistList(aFull).map { cjkPart(it) }.filter { it.isNotBlank() }.joinToString("、")
        // 「周杰倫【晴天】Official MV」這類影片標題：括號內才是歌名
        val inner = Regex("""[【「『]([^】」』]+)[】」』]""").find(title)?.groupValues?.get(1)
            ?.let { cjkPart(cleanTitle(it)) }?.takeIf { CJK.containsMatchIn(it) }
        val queries = LinkedHashSet<Pair<String, String>>().apply {
            if (inner != null) add(aAll to inner)
            add(aAll to tC)
            add(aC to tC)
            add(aFull to t0)
            add(a0 to t0)
            add(aC to t0)
            if (aL.isNotBlank()) add(aL to tC)
            add("" to tC)
        }.filter { it.second.isNotBlank() }

        // 酷狗曲庫以簡體為主，繁體歌名（YouTube Music 等）常只查到少數片段 → 先用簡體查，再用原文
        val kgQueries = LinkedHashSet<Pair<String, String>>()
        for ((a, t) in queries) kgQueries += ChineseConverter.toSimplified(a) to ChineseConverter.toSimplified(t)
        kgQueries += queries

        val all = ArrayList<Candidate>()
        val seen = HashSet<String>()
        for ((a, t) in kgQueries) {
            for (c in kugou(t, a, durationMs)) if (seen.add(c.id)) all += c
            if (all.any { diffBucket(it, durationMs) == 0 }) break
        }
        // 關鍵字查不到 → 先查酷狗曲庫拿 hash，再用 hash 查歌詞（新歌常需要這條路）
        if (all.none { diffBucket(it, durationMs) <= 1 }) {
            for (c in kugouByHash(ChineseConverter.toSimplified(tC), ChineseConverter.toSimplified(aC), durationMs))
                if (seen.add(c.id)) all += c
        }
        // LRCLIB：只用歌名全文搜尋（歌手名常是英文拼音，例如「Ronghao Li」，帶歌手反而查不到），再靠長度挑
        all += lrclib(tC)
        val tS = ChineseConverter.toSimplified(tC)
        if (tS != tC) all += lrclib(tS)
        return all.distinctBy { it.id.ifEmpty { it.label } }.sortedBy { diffBucket(it, durationMs) }
    }

    private fun kugou(title: String, artist: String, dur: Long): List<Candidate> {
        val kw = if (artist.isNotBlank()) "$artist - $title" else title
        val url = "https://krcs.kugou.com/search?ver=1&man=yes&client=mobi&keyword=${enc(kw)}" +
                (if (dur > 0) "&duration=$dur" else "") + "&hash="
        val json = httpGet(url) ?: return emptyList()
        return try {
            val arr = JSONObject(json).optJSONArray("candidates") ?: return emptyList()
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                val id = o.optString("id")
                val key = o.optString("accesskey")
                Candidate(
                    "酷狗：${o.optString("singer")} - ${o.optString("song")}",
                    o.optLong("duration", 0L),
                    "kg$id"
                ) { kugouDownload(id, key) }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    /** 先抓 KRC（逐字），失敗再抓 LRC */
    /** 酷狗曲庫搜尋取得 hash → 以 hash 查歌詞候選（未在海外驗證，台灣網路應可用） */
    private fun kugouByHash(title: String, artist: String, dur: Long): List<Candidate> {
        val kw = if (artist.isNotBlank()) "$title $artist" else title
        val json = httpGet("http://mobilecdn.kugou.com/api/v3/search/song?format=json&keyword=${enc(kw)}&page=1&pagesize=8")
            ?: return emptyList()
        return try {
            val info = JSONObject(json).optJSONObject("data")?.optJSONArray("info") ?: return emptyList()
            val songs = (0 until info.length()).map { info.getJSONObject(it) }
                .sortedBy { o -> if (dur > 0) abs(o.optLong("duration") * 1000 - dur) else 0L }
                .take(3)
            val out = ArrayList<Candidate>()
            for (o in songs) {
                val hash = o.optString("hash")
                if (hash.isEmpty()) continue
                val d = o.optLong("duration") * 1000
                val k = "${o.optString("singername")} - ${o.optString("songname")}"
                val url = "https://krcs.kugou.com/search?ver=1&man=yes&client=mobi&keyword=${enc(k)}" +
                        (if (d > 0) "&duration=$d" else "") + "&hash=${enc(hash)}"
                val j = httpGet(url) ?: continue
                val arr = JSONObject(j).optJSONArray("candidates") ?: continue
                for (i in 0 until arr.length()) {
                    val c = arr.getJSONObject(i)
                    val id = c.optString("id")
                    val key = c.optString("accesskey")
                    out += Candidate(
                        "酷狗：${c.optString("singer")} - ${c.optString("song")}",
                        c.optLong("duration", d), "kg$id"
                    ) { kugouDownload(id, key) }
                }
            }
            out
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun kugouDownload(id: String, key: String): String? {
        kugouContent(id, key, "krc")?.let { b64 -> decodeKrc(b64)?.let { return it } }
        val lrc = kugouContent(id, key, "lrc") ?: return null
        return try {
            String(Base64.decode(lrc, Base64.DEFAULT), Charsets.UTF_8)
        } catch (_: Exception) {
            null
        }
    }

    private fun kugouContent(id: String, key: String, fmt: String): String? {
        val j = httpGet(
            "https://lyrics.kugou.com/download?ver=1&client=pc&id=${enc(id)}" +
                    "&accesskey=${enc(key)}&fmt=$fmt&charset=utf8"
        ) ?: return null
        return try {
            JSONObject(j).optString("content").ifEmpty { null }
        } catch (_: Exception) {
            null
        }
    }

    private val KRC_KEY = intArrayOf(64, 71, 97, 119, 94, 50, 116, 71, 81, 54, 49, 45, 206, 210, 110, 105)

    /** KRC：base64 → 去掉 "krc1" 標頭 → XOR 金鑰 → zlib 解壓 */
    fun decodeKrc(b64: String): String? {
        return try {
            val b = Base64.decode(b64, Base64.DEFAULT)
            if (b.size < 5 || String(b, 0, 4, Charsets.US_ASCII) != "krc1") return null
            val d = ByteArray(b.size - 4) { i -> ((b[i + 4].toInt() and 0xFF) xor KRC_KEY[i % 16]).toByte() }
            val inf = Inflater()
            inf.setInput(d)
            val out = ByteArrayOutputStream()
            val buf = ByteArray(8192)
            while (!inf.finished()) {
                val n = inf.inflate(buf)
                if (n == 0 && (inf.needsInput() || inf.needsDictionary())) break
                out.write(buf, 0, n)
            }
            inf.end()
            String(out.toByteArray(), Charsets.UTF_8).removePrefix("\uFEFF")
        } catch (_: Exception) {
            null
        }
    }

    private fun lrclib(title: String): List<Candidate> {
        if (title.isBlank()) return emptyList()
        val url = "https://lrclib.net/api/search?q=${enc(title)}"
        val json = httpGet(url) ?: return emptyList()
        return try {
            val arr = JSONArray(json)
            val out = ArrayList<Candidate>()
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                if (o.isNull("syncedLyrics")) continue
                val lrc = o.optString("syncedLyrics")
                if (lrc.isBlank()) continue
                out += Candidate(
                    "LRCLIB：${o.optString("artistName")} - ${o.optString("trackName")}",
                    (o.optDouble("duration", 0.0) * 1000).toLong(),
                    "lr" + o.optLong("id", 0L)
                ) { lrc }
            }
            out
        } catch (_: Exception) {
            emptyList()
        }
    }
}

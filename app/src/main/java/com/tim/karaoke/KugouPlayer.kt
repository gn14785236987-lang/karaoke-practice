package com.tim.karaoke

import android.content.Context
import android.content.Intent
import android.net.Uri
import org.json.JSONObject
import java.net.URLEncoder

/**
 * 叫酷狗播指定的歌：先用酷狗曲庫搜尋拿到「目前正式版本」的歌曲編號（hash），
 * 再用酷狗自己的 App 連結 kugou://start.weixin?{"cmd":212,...} 播放。
 * 實測（2026-12-06）：用目前版本的 hash 播放，酷狗會維持人聲／伴唱模式；舊版 hash 沒有伴唱資源。
 * 連結格式不是官方公開的，酷狗改版可能失效。
 */
object KugouPlayer {
    /** payType 2＝酷狗要單獨購買（數位專輯），VIP 也不能播（實測 2026-12-09：太妍 Unspecial 會跳出購買畫面） */
    class Hit(val hash: String, val songName: String, val singer: String, val durationSec: Int, val albumAudioId: Long, val payType: Int = 0) {
        val needsPurchase get() = payType == 2
        val fileName get() = "$singer - $songName"
    }

    private val BAD = Regex("""(?i)(dj|remix|live|伴奏|伴唱|純音樂|纯音乐|铃声|鈴聲|加速|倍速|1\.\d+x|版\)|版）|演唱会|演唱會|翻唱|cover)""")

    /** find 回傳 null 時的原因（給事件記錄看） */
    @Volatile var lastError = ""

    /**
     * 在背景執行緒呼叫。歌名對不上時，再試「 - 」拆開的每一段，以及去掉《…》說明的歌名
     * （KKBOX 常寫成「棠棣賦 - 電視劇《兩京十五日》主題曲」「甲乙丙丁Strangers - 你我怎麼兩清」）
     */
    fun find(title: String, artist: String): Hit? {
        findOne(title, artist)?.let { return it }
        if (lastError.startsWith("連不上")) return null
        val err = lastError
        val alts = LinkedHashSet<String>()
        title.split(" - ").map { it.trim() }.filter { it.length >= 2 }.forEach { alts += it }
        alts += title.replace(Regex("""[《〈].*?[》〉]"""), " ").replace(Regex("""\s*-\s*(電視劇|电视剧|電影|电影|影集|網劇|网剧|劇集|剧集|動畫|动画).*$"""), "").trim()
        alts.remove(title)
        for (t in alts) if (t.isNotBlank()) findOne(t, artist)?.let { return it }
        lastError = err
        return null
    }

    /** 連不上酷狗曲庫會重試 3 次（每次隔 2 秒），和「真的沒有這首」分開記錄 */
    private fun findOne(title: String, artist: String): Hit? {
        val want = LyricsFetcher.canonicalKey(title, artist)
        // 空白要編成 %20：酷狗搜尋把「+」當成字面，會搜到一堆標題含「Shape Of You Ed Sheeran」的翻唱，正版反而不在前 20 筆
        val kw = URLEncoder.encode(if (artist.isNotBlank()) "$title $artist" else title, "UTF-8").replace("+", "%20")
        var info: org.json.JSONArray? = null
        for (attempt in 1..3) {
            val json = LyricsFetcher.httpGetPublic("http://mobilecdn.kugou.com/api/v3/search/song?format=json&keyword=$kw&page=1&pagesize=20")
            info = try { json?.let { JSONObject(it).optJSONObject("data")?.optJSONArray("info") } } catch (_: Exception) { null }
            if (info != null) break
            if (attempt < 3) try { Thread.sleep(2000) } catch (_: InterruptedException) { }
        }
        if (info == null) { lastError = "連不上酷狗曲庫（試了 3 次）"; return null }
        val wantBad = BAD.containsMatchIn(title)
        var best: Hit? = null
        var bestScore = Int.MIN_VALUE
        for (i in 0 until info.length()) {
            val o = info.optJSONObject(i) ?: continue
            val hash = o.optString("hash")
            if (hash.length != 32) continue
            val song = o.optString("songname")
            val singer = o.optString("singername")
            if (song.contains("试听") || song.contains("試聽")) continue   // 「19秒试听版片段」之類的試聽片段，不是完整歌
            val key = LyricsFetcher.canonicalKey(song, singer)
            var score = 0
            if (key == want) score += 100
            else if (key.substringBefore('|') == want.substringBefore('|')) score += 40   // 歌名對、歌手寫法不同
            else continue
            if (!wantBad && BAD.containsMatchIn(o.optString("filename") + song)) score -= 60  // DJ、倍速、演唱會版
            if (o.optInt("privilege") >= 8) score += 5
            // 要另外買數位專輯的版本排後面：同一位歌手有別的版本就用別的；但不能因此換成別的歌手的同名歌（扣分要小於 100-40）
            if (o.optInt("pay_type") == 2) score -= 30
            score -= i   // 搜尋排序越前面越好
            if (score > bestScore) {
                bestScore = score
                best = Hit(hash, song, singer, o.optInt("duration"), o.optLong("album_audio_id"), o.optInt("pay_type"))
            }
        }
        if (best == null) lastError = if (info.length() == 0) "酷狗曲庫搜不到" else "搜尋結果的歌名／歌手都對不上（第一筆是「${info.optJSONObject(0)?.optString("filename")}」）"
        return best
    }

    fun play(ctx: Context, h: Hit) {
        val j = JSONObject()
            .put("cmd", 212)
            .put("jsonStr", JSONObject()
                .put("hash", h.hash).put("filename", h.fileName).put("bitrate", 128)
                .put("duration", h.durationSec).put("extname", "mp3")
                .put("album_audio_id", h.albumAudioId).put("expand", ""))
        val uri = Uri.parse("kugou://start.weixin?" + URLEncoder.encode(j.toString(), "UTF-8").replace("+", "%20"))
        ctx.startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}

package com.tim.karaoke

import android.app.Notification
import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadata
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException

/**
 * 目前歌曲的封面。依序找，前面的有就不用後面的：
 * 1. 播放器媒體資訊裡的圖 2. 媒體資訊裡的圖片網址 3. 播放器通知上的大圖 4. 酷狗曲庫搜尋（歌名＋歌手）
 * 播放器常常先送歌名、晚一點才換圖，所以換歌後會持續重看，圖變了才通知。
 * 全部在背景執行緒做；onCover 在主執行緒呼叫，bitmap 是已輕微模糊、可直接當背景的圖；null＝這首找不到封面。
 */
class CoverArt(ctx: Context, private val onCover: (bitmap: Bitmap?, theme: CoverTheme?, source: String) -> Unit) {
    private val app = ctx.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()

    // 主執行緒
    private var key = ""
    private var since = 0L
    private var lastPoll = 0L
    private var closed = false
    @Volatile private var busy = false

    // 以下只在 io 執行緒讀寫
    private var ioKey = ""
    private var shown = 0
    private var hasCover = false
    private var toldNone = false
    private var uriTried = ""
    private var uriBitmap: Bitmap? = null
    private var webTried = false
    private var webBitmap: Bitmap? = null

    /** 主執行緒約每秒呼叫一次；allowWeb＝前三種都沒有時可以上酷狗曲庫查 */
    fun poll(songKey: String, title: String, artist: String, durationMs: Long, allowWeb: Boolean) {
        if (closed || songKey.isEmpty()) return
        val now = SystemClock.elapsedRealtime()
        if (songKey != key) { key = songKey; since = now; lastPoll = 0 }
        val age = now - since
        // 換歌後 10 秒內每次都看，之後放慢（省電）
        if (busy || (age > 10_000 && now - lastPoll < 5_000)) return
        lastPoll = now
        busy = true
        try {
            io.execute {
                try { look(songKey, title, artist, durationMs, allowWeb, age) }
                catch (t: Throwable) { android.util.Log.w("Karaoke", "cover failed", t) }
                finally { busy = false }
            }
        } catch (_: RejectedExecutionException) { busy = false }
    }

    fun close() { closed = true; io.shutdownNow() }

    private fun look(k: String, title: String, artist: String, dur: Long, allowWeb: Boolean, age: Long) {
        if (k != ioKey) {
            ioKey = k; shown = 0; hasCover = false; toldNone = false
            uriTried = ""; uriBitmap = null; webTried = false; webBitmap = null
        }
        val c = MediaState.controller
        val meta = c?.metadata
        val pkg = c?.packageName.orEmpty()
        var src = "播放器媒體資訊"
        var bmp = meta?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
            ?: meta?.getBitmap(MediaMetadata.METADATA_KEY_ART)
            ?: meta?.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON)
        if (bmp == null) { src = "播放器提供的圖片網址"; bmp = fromUri(meta) }
        if (bmp == null) { src = "播放器通知"; bmp = LyricListenerService.instance?.playerNotificationArt(pkg) }
        // 先給播放器 2 秒送圖，真的沒有才上網查；每首只查一次
        if (bmp == null && allowWeb && (webTried || age >= 2_000)) {
            src = "酷狗曲庫"
            if (!webTried) { webTried = true; webBitmap = CoverSearch.find(k, title, artist, dur)?.let { download(it) } }
            bmp = webBitmap
        }
        if (bmp == null) {
            // 還在等圖時先保留上一首的顏色，確定沒有才退回原本配色，避免每次換歌都閃一下
            if (!hasCover && !toldNone && age >= 6_000) { toldNone = true; post(k, null, null, "找不到封面") }
            return
        }
        // 縮成小圖取色；內容和上次一樣就不用重算
        val soft = if (bmp.config == Bitmap.Config.HARDWARE) bmp.copy(Bitmap.Config.ARGB_8888, false) ?: return else bmp
        val small = Bitmap.createScaledBitmap(soft, SAMPLE, SAMPLE, true)
        val px = IntArray(SAMPLE * SAMPLE)
        small.getPixels(px, 0, SAMPLE, 0, 0, SAMPLE, SAMPLE)
        val sig = px.contentHashCode()
        if (hasCover && sig == shown) return
        shown = sig; hasCover = true
        post(k, softened(soft), CoverColors.themeFrom(px), src)
    }

    private fun softened(b: Bitmap): Bitmap {
        val k = BLUR_SIZE.toFloat() / maxOf(b.width, b.height)
        val w = (b.width * k).toInt().coerceAtLeast(1); val h = (b.height * k).toInt().coerceAtLeast(1)
        val s = Bitmap.createScaledBitmap(b, w, h, true)
        val px = IntArray(w * h)
        s.getPixels(px, 0, w, 0, 0, w, h)
        return Bitmap.createBitmap(CoverColors.blur(px, w, h, 2), w, h, Bitmap.Config.ARGB_8888)
    }

    private fun post(k: String, b: Bitmap?, t: CoverTheme?, src: String) = main.post {
        if (closed || k != key) return@post   // 查到時已經換歌
        LyricListenerService.instance?.log("封面 $src")
        onCover(b, t, src)
    }

    private fun fromUri(meta: MediaMetadata?): Bitmap? {
        val u = meta?.getString(MediaMetadata.METADATA_KEY_ALBUM_ART_URI)
            ?: meta?.getString(MediaMetadata.METADATA_KEY_ART_URI)
            ?: meta?.getString(MediaMetadata.METADATA_KEY_DISPLAY_ICON_URI)
        if (u.isNullOrBlank()) return null
        if (u == uriTried) return uriBitmap
        uriTried = u
        uriBitmap = if (u.startsWith("http")) download(u) else try {
            val uri = Uri.parse(u)
            // 只讀播放器分享的 content://，不讀 file:// 等其他路徑
            if (uri.scheme != ContentResolver.SCHEME_CONTENT) null
            else app.contentResolver.openInputStream(uri)?.use { decode(readLimited(it)) }
        } catch (_: Exception) { null }   // 播放器沒授權給其他 App 讀
        return uriBitmap
    }

    private fun download(url: String): Bitmap? = try {
        val c = URL(CoverSearch.https(url)).openConnection() as HttpURLConnection
        c.connectTimeout = 8000; c.readTimeout = 8000
        try { if (c.responseCode in 200..299) c.inputStream.use { decode(readLimited(it)) } else null }
        finally { c.disconnect() }
    } catch (_: Exception) { null }

    private fun readLimited(s: java.io.InputStream): ByteArray? {
        val out = ByteArrayOutputStream(); val buf = ByteArray(16 * 1024)
        while (true) {
            val n = s.read(buf)
            if (n < 0) return out.toByteArray()
            out.write(buf, 0, n)
            if (out.size() > MAX_BYTES) return null
        }
    }

    /** 背景會模糊、取色只要小圖，解到約 400 px 就夠 */
    private fun decode(b: ByteArray?): Bitmap? {
        b ?: return null
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(b, 0, b.size, o)
        var s = 1
        while (minOf(o.outWidth, o.outHeight) / (s * 2) >= 400) s *= 2
        return BitmapFactory.decodeByteArray(b, 0, b.size, BitmapFactory.Options().apply { inSampleSize = s })
    }

    private companion object {
        const val SAMPLE = 48
        const val BLUR_SIZE = 384
        const val MAX_BYTES = 6 * 1024 * 1024
    }
}

/** 用歌名＋歌手到酷狗曲庫找封面網址（跟歌詞搜尋同一個介面） */
object CoverSearch {
    fun find(songKey: String, title: String, artist: String, durationMs: Long): String? {
        val kw = ChineseConverter.toSimplified("${LyricsFetcher.cleanTitle(title)} $artist".trim())
        val json = LyricsFetcher.httpGetPublic(
            "http://mobilecdn.kugou.com/api/v3/search/song?format=json&keyword=${URLEncoder.encode(kw, "UTF-8")}&page=1&pagesize=10"
        ) ?: return null
        return pick(json, songKey, durationMs)
    }

    /** 歌名、歌手都要對得上（同名不同人的封面不能拿來用），再挑長度最接近的 */
    fun pick(json: String, songKey: String, durationMs: Long): String? = try {
        val info = JSONObject(json).optJSONObject("data")?.optJSONArray("info")
        (0 until (info?.length() ?: 0)).map { info!!.getJSONObject(it) }
            .filter { LyricsFetcher.canonicalKey(it.optString("songname"), it.optString("singername")) == songKey }
            .filter { coverOf(it).isNotEmpty() }
            .minByOrNull { if (durationMs > 0) kotlin.math.abs(it.optLong("duration") * 1000 - durationMs) else 0L }
            ?.let { https(coverOf(it).replace("{size}", "400")) }
    } catch (_: Exception) { null }

    private fun coverOf(o: JSONObject) = o.optJSONObject("trans_param")?.optString("union_cover").orEmpty()

    /** App 只對曲庫搜尋開放明文 http，圖片一律改走 https */
    fun https(u: String) = if (u.startsWith("http://")) "https://" + u.removePrefix("http://") else u
}

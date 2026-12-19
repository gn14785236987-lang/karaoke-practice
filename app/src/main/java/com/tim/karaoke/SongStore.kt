package com.tim.karaoke

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.Properties

/**
 * 每首歌一個資料夾：files/songs/<id>/
 *   meta.properties  標題、歌手、各檔名、延遲、升降調…
 *   accomp.*         伴奏
 *   notes.txt        音準線（UltraStar 格式）
 *   lyrics.txt       歌詞（LRC / KRC）
 *   original.*       原唱（自動產生音準線用，可選）
 */
/** 歌曲資料夾名／雲端 songId：識別碼的 MD5 */
fun songIdOf(key: String): String =
    java.security.MessageDigest.getInstance("MD5").digest(key.toByteArray()).joinToString("") { "%02x".format(it) }

class SongEntry(val dir: File) {
    private val props = Properties()
    private val metaFile = File(dir, "meta.properties")

    init {
        if (metaFile.exists()) metaFile.inputStream().use { props.load(it.reader(Charsets.UTF_8)) }
    }

    val id: String get() = dir.name
    var title: String
        get() = props.getProperty("title", "")
        set(v) { props.setProperty("title", v) }
    var artist: String
        get() = props.getProperty("artist", "")
        set(v) { props.setProperty("artist", v) }
    var accompName: String
        get() = props.getProperty("accomp", "")
        set(v) { props.setProperty("accomp", v) }
    var originalName: String
        get() = props.getProperty("original", "")
        set(v) { props.setProperty("original", v) }
    var notesSource: String
        get() = props.getProperty("notesSource", "")
        set(v) { props.setProperty("notesSource", v) }
    var latencyMs: Int
        get() = props.getProperty("latencyMs", "120").toIntOrNull() ?: 120
        set(v) { props.setProperty("latencyMs", v.toString()) }
    var keyShift: Int
        get() = props.getProperty("keyShift", "0").toIntOrNull() ?: 0
        set(v) { props.setProperty("keyShift", v.toString()) }
    /** 歌詞來源說明（懸浮歌詞顯示用） */
    var lyricsSourceLabel: String
        get() = props.getProperty("lyricsSource", "")
        set(v) { props.setProperty("lyricsSource", v) }
    /** 學旋律時那個版本的歌曲長度（ms），用來提醒不同版本可能對不上 */
    var durationMs: Long
        get() = props.getProperty("durationMs", "0").toLongOrNull() ?: 0L
        set(v) { props.setProperty("durationMs", v.toString()) }
    var bestScore: Double
        get() = props.getProperty("best", "0").toDoubleOrNull() ?: 0.0
        set(v) { props.setProperty("best", v.toString()) }

    val accompFile get() = accompName.takeIf { it.isNotEmpty() }?.let { File(dir, it) }?.takeIf { it.exists() }
    val originalFile get() = originalName.takeIf { it.isNotEmpty() }?.let { File(dir, it) }?.takeIf { it.exists() }
    val notesFile get() = File(dir, "notes.txt")
    val lyricsFile get() = File(dir, "lyrics.txt")
    /** 學旋律的原始音高軌跡（gzip），用來重新產生音準線 */
    val trackFile get() = File(dir, "track.bin")
    val hasNotes get() = notesFile.exists()
    /** 這首的音準線是學旋律 v3 錄的（algo.txt），v2 以前的要重錄 */
    val isV3 get() = try { File(dir, "algo.txt").readText().trim() == "v3" } catch (_: Exception) { false }
    val hasLyrics get() = lyricsFile.exists()

    val displayName get() = if (artist.isBlank()) title.ifBlank { "(未命名)" } else "$title - $artist"

    fun save() {
        dir.mkdirs()
        metaFile.outputStream().use { props.store(it.writer(Charsets.UTF_8), null) }
    }

    /** 載入音準線＋歌詞。沒有歌詞檔時用音準線裡的歌詞。 */
    fun load(): Loaded {
        val song = if (hasNotes) UltraStar.parse(UltraStar.decode(notesFile.readBytes())) else null
        val lyrics: List<LyricLine> = if (hasLyrics) Lrc.parse(lyricsFile.readText(Charsets.UTF_8))
        else song?.phrases?.map { phraseToLine(it) } ?: emptyList()
        return Loaded(song, lyrics)
    }

    class Loaded(val song: SongData?, val lyrics: List<LyricLine>)

    companion object {
        fun phraseToLine(p: Phrase): LyricLine {
            val sb = StringBuilder()
            val words = ArrayList<Word>()
            for (n in p.notes) {
                val t = if (n.text.trim() == "~") "" else n.text
                if (t.isEmpty()) continue
                val from = sb.length
                sb.append(t)
                words += Word(n.startMs, n.durMs, from, sb.length)
            }
            return LyricLine(p.startMs, sb.toString(), words)
        }
    }
}

object SongStore {
    private fun root(ctx: Context) = File(ctx.filesDir, "songs").apply { mkdirs() }

    fun list(ctx: Context): List<SongEntry> =
        root(ctx).listFiles()?.filter { it.isDirectory }?.map { SongEntry(it) }
            ?.sortedByDescending { it.dir.lastModified() } ?: emptyList()

    fun get(ctx: Context, id: String) = SongEntry(File(root(ctx), id))

    fun create(ctx: Context): SongEntry =
        SongEntry(File(root(ctx), System.currentTimeMillis().toString()).apply { mkdirs() })

    fun delete(entry: SongEntry) {
        entry.dir.deleteRecursively()
    }

    fun displayName(ctx: Context, uri: Uri): String {
        ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) return c.getString(0) ?: ""
        }
        return uri.lastPathSegment ?: ""
    }

    fun ext(name: String, fallback: String): String {
        val i = name.lastIndexOf('.')
        val e = if (i >= 0) name.substring(i + 1).lowercase() else ""
        return if (e.length in 2..4 && e.all { it.isLetterOrDigit() }) e else fallback
    }

    fun copyUri(ctx: Context, uri: Uri, dest: File) {
        ctx.contentResolver.openInputStream(uri)!!.use { input ->
            dest.outputStream().use { input.copyTo(it) }
        }
    }

    fun readUriBytes(ctx: Context, uri: Uri): ByteArray =
        ctx.contentResolver.openInputStream(uri)!!.use { it.readBytes() }

    /**
     * 下載伴奏連結到 dest（不含副檔名），回傳實際檔案。
     * 會跟隨轉址（含 http↔https）；回應是網頁時丟出錯誤（代表貼的是網頁連結不是音檔下載連結）。
     */
    fun download(url: String, destNoExt: File, progress: (Long, Long) -> Unit): File {
        var u = URL(url.trim())
        var conn: HttpURLConnection
        var redirects = 0
        while (true) {
            conn = u.openConnection() as HttpURLConnection
            conn.instanceFollowRedirects = false
            conn.connectTimeout = 15_000
            conn.readTimeout = 30_000
            conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 15) KaraokePractice/0.1")
            val code = conn.responseCode
            if (code in 300..399) {
                val loc = conn.getHeaderField("Location") ?: throw IllegalStateException("轉址沒有目的地")
                conn.disconnect()
                u = URL(u, loc)
                if (++redirects > 8) throw IllegalStateException("轉址太多次")
                continue
            }
            if (code !in 200..299) {
                conn.disconnect()
                throw IllegalStateException("伺服器回應 $code")
            }
            break
        }
        try {
            val type = conn.contentType?.lowercase() ?: ""
            if (type.startsWith("text/html")) throw IllegalStateException("這個連結是網頁，不是音檔。請在網站上複製「下載連結」")
            val e = when {
                "mpeg" in type || "mp3" in type -> "mp3"
                "mp4" in type || "m4a" in type || "aac" in type -> "m4a"
                "wav" in type -> "wav"
                "flac" in type -> "flac"
                "ogg" in type -> "ogg"
                "zip" in type -> "zip"
                else -> ext(u.path ?: "", "mp3")
            }
            val total = conn.contentLengthLong
            val f = File(destNoExt.parentFile, destNoExt.name + "." + e)
            conn.inputStream.use { input ->
                f.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    var done = 0L
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        done += n
                        progress(done, total)
                    }
                }
            }
            if (f.length() < 50_000) {
                val txt = try { f.readText().take(300) } catch (_: Exception) { "" }
                val len = f.length()
                f.delete()
                if ("AccessDenied" in txt || "Access Denied" in txt)
                    throw IllegalStateException("網站拒絕下載（Access Denied）。連結可能過期，或這個網站只允許特定 App 匯入")
                throw IllegalStateException("下載到的檔案太小（$len bytes），不是音檔或壓縮檔")
            }
            return f
        } finally {
            conn.disconnect()
        }
    }
}

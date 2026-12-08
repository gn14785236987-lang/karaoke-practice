package com.tim.karaoke

import android.content.Context
import android.media.MediaMetadataRetriever
import android.util.Base64
import java.io.File
import java.nio.charset.Charset
import java.util.zip.ZipFile

/**
 * 一鍵匯入：貼連結 → 下載 → （zip 就解開）→ 伴奏 / 音準線 / 歌詞自動就位。
 * 全部在背景執行緒呼叫。
 */
object SongImporter {
    private val AUDIO = setOf("mp3", "m4a", "aac", "wav", "flac", "ogg", "opus", "wma")
    private val GUIDE = Regex("""人聲|人声|伴唱|原唱|原曲|導唱|导唱|示範|示范|guide|vocal|orig|原版|_yc""", RegexOption.IGNORE_CASE)
    private val ACCOMP = Regex("""無人聲|无人声|去人聲|去人声|伴奏|accomp|inst|karaoke|off.?vocal|_bz|消音|純音樂|纯音乐""", RegexOption.IGNORE_CASE)

    class Report(val entry: SongEntry, val lines: List<String>, val ready: Boolean)

    fun fromLink(ctx: Context, url: String, title: String, artist: String, progress: (String) -> Unit): Report {
        val entry = SongStore.create(ctx)
        entry.title = title
        entry.artist = artist
        entry.save()
        try {
            progress("下載中…")
            val f = SongStore.download(url, File(entry.dir, "download")) { done, total ->
                progress(if (total > 0) "下載中… ${done * 100 / total}%" else "下載中… ${done / 1024} KB")
            }
            val log = ArrayList<String>()
            installFile(ctx, entry, f, log, progress)
            f.delete()
            autoSetup(ctx, entry, log, progress)
            return Report(entry, log, entry.accompFile != null)
        } catch (e: Exception) {
            SongStore.delete(entry)
            throw e
        }
    }

    /** 從其他 App「用練歌開啟／分享」進來的檔案（音檔或 zip） */
    fun fromUri(ctx: Context, uri: android.net.Uri, progress: (String) -> Unit): Report {
        val entry = SongStore.create(ctx)
        try {
            val name = SongStore.displayName(ctx, uri)
            entry.title = guessTitle(name)
            entry.save()
            progress("讀取檔案…")
            val tmp = File(entry.dir, "import." + SongStore.ext(name, "mp3"))
            SongStore.copyUri(ctx, uri, tmp)
            val log = ArrayList<String>()
            installFile(ctx, entry, tmp, log, progress)
            tmp.delete()
            autoSetup(ctx, entry, log, progress)
            return Report(entry, log, entry.accompFile != null)
        } catch (e: Exception) {
            SongStore.delete(entry)
            throw e
        }
    }

    /** 下載的檔案：zip → 解開分類；音檔 → 當伴奏 */
    fun installFile(ctx: Context, entry: SongEntry, f: File, log: MutableList<String>, progress: (String) -> Unit) {
        val head = ByteArray(4)
        f.inputStream().use { it.read(head) }
        val isZip = head[0] == 'P'.code.toByte() && head[1] == 'K'.code.toByte()
        if (!isZip) {
            val dest = File(entry.dir, "accomp." + f.extension.ifEmpty { "mp3" })
            f.copyTo(dest, true)
            entry.accompName = dest.name
            entry.save()
            log += "伴奏：" + f.name
            return
        }
        progress("解壓縮…")
        val zip = openZip(f)
        zip.use { z ->
            val entries = z.entries().toList().filter { e ->
                val n = e.name.substringAfterLast('/')
                !e.isDirectory && !e.name.startsWith("__MACOSX") && !n.startsWith("._")
            }
            val names = entries.joinToString("、") { it.name.substringAfterLast('/') }
            log += "壓縮檔內容：$names"
            val audios = entries.filter { SongStore.ext(it.name, "") in AUDIO }
            val guide = audios.firstOrNull { val n = it.name.substringAfterLast('/'); GUIDE.containsMatchIn(n) && !ACCOMP.containsMatchIn(n) }
            val accomp = audios.firstOrNull { ACCOMP.containsMatchIn(it.name.substringAfterLast('/')) && it != guide }
                ?: audios.filter { it != guide }.maxByOrNull { it.size }
                ?: guide
            if (accomp != null) {
                val dest = File(entry.dir, "accomp." + SongStore.ext(accomp.name, "mp3"))
                z.getInputStream(accomp).use { i -> dest.outputStream().use { i.copyTo(it) } }
                entry.accompName = dest.name
                log += "伴奏：" + accomp.name.substringAfterLast('/') + if (accomp == guide) "（只有原曲，唱的時候會聽到人聲）" else ""
            }
            if (guide != null && guide != accomp) {
                val dest = File(entry.dir, "original." + SongStore.ext(guide.name, "mp3"))
                z.getInputStream(guide).use { i -> dest.outputStream().use { i.copyTo(it) } }
                entry.originalName = dest.name
                log += "人聲／原曲：" + guide.name.substringAfterLast('/')
            }
            if (entry.title.isBlank()) (accomp ?: guide)?.let { entry.title = guessTitle(it.name) }

            // 歌詞
            var lyricsText: String? = null
            var ultraStar: String? = null
            var midiBytes: ByteArray? = null
            for (e in entries) {
                val ext = SongStore.ext(e.name, "")
                val bytes by lazy { z.getInputStream(e).use { it.readBytes() } }
                when (ext) {
                    "mid", "midi", "kar" -> if (midiBytes == null) midiBytes = bytes
                    "lrc", "krc", "qrc", "txt" -> {
                        val text = if (bytes.size > 4 && String(bytes, 0, 4, Charsets.US_ASCII) == "krc1")
                            LyricsFetcher.decodeKrc(Base64.encodeToString(bytes, Base64.NO_WRAP)) ?: continue
                        else UltraStar.decode(bytes)
                        if (ext == "txt" && text.contains("#BPM", true)) { ultraStar = text; continue }
                        if (lyricsText == null && Lrc.parse(text).isNotEmpty()) lyricsText = text
                    }
                }
            }
            lyricsText?.let {
                saveLyrics(ctx, entry, it)
                log += "歌詞：壓縮檔內附"
            }
            when {
                ultraStar != null -> {
                    entry.notesFile.writeText(ultraStar!!, Charsets.UTF_8)
                    entry.notesSource = "UltraStar（壓縮檔內附）"
                    log += "音準線：UltraStar 檔"
                }
                midiBytes != null -> try {
                    val r = Midi.parse(midiBytes!!)
                    require(r.notes.size >= 8) { "音符太少" }
                    val starts = if (entry.hasLyrics) Lrc.parse(entry.lyricsFile.readText()).map { it.timeMs } else emptyList()
                    val phrases = Midi.toPhrases(r.notes, starts)
                    entry.notesFile.writeText(UltraStar.write(entry.title, entry.artist, phrases, entry.accompName), Charsets.UTF_8)
                    entry.notesSource = "MIDI 評分檔"
                    log += "音準線：MIDI 評分檔（${r.notes.size} 個音符）"
                } catch (e: Exception) {
                    log += "MIDI 讀取失敗：${e.message}"
                }
            }
        }
        entry.save()
    }

    /** 補齊缺的：歌詞線上搜尋、音準線用伴唱自動產生 */
    fun autoSetup(ctx: Context, entry: SongEntry, log: MutableList<String>, progress: (String) -> Unit) {
        val notesHaveLyrics = entry.hasNotes && try {
            val s = UltraStar.parse(UltraStar.decode(entry.notesFile.readBytes()))
            s.notes.count { it.text.isNotBlank() } >= s.notes.size / 2
        } catch (_: Exception) { false }

        if (!entry.hasLyrics && !notesHaveLyrics && entry.title.isNotBlank()) {
            progress("搜尋歌詞…")
            try {
                ChineseConverter.ensureLoaded(ctx)
                val c = LyricsFetcher.search(entry.title, entry.artist, durationMs(entry.accompFile)).firstOrNull()
                val text = c?.fetch()
                if (c != null && text != null) {
                    saveLyrics(ctx, entry, text)
                    log += "歌詞：線上 ${c.label}（不對可在編輯裡重選）"
                } else log += "歌詞：線上找不到"
            } catch (e: Exception) {
                log += "歌詞搜尋失敗：${e.message}"
            }
        }
        if (!entry.hasNotes && entry.originalFile != null && entry.hasLyrics) {
            try {
                log += generateFromOriginal(entry, progress) + "（實驗）"
            } catch (e: Exception) {
                log += "自動產生音準線失敗：${e.message}"
            }
        }
        if (!entry.hasNotes) log += "沒有音準線：可以唱、會顯示你的音高，但不評分"
        entry.save()
    }

    fun saveLyrics(ctx: Context, entry: SongEntry, raw: String): Int {
        // 存原文；簡／繁在顯示時依「動態歌詞設定」的開關轉換（練唱、懸浮共用同一個開關）
        val text = raw
        val lines = Lrc.parse(text)
        require(lines.isNotEmpty()) { "看不懂這個歌詞格式（需要 LRC / KRC / QRC）" }
        entry.lyricsFile.writeText(text, Charsets.UTF_8)
        return lines.size
    }

    /** 原唱/伴唱 → 音高軌跡 → 音符 → notes.txt；回傳訊息 */
    fun generateFromOriginal(entry: SongEntry, progress: (String) -> Unit): String {
        val orig = entry.originalFile ?: throw IllegalStateException("沒有人聲或原曲檔")
        val pcm = AudioDecoder.decodeMono(orig) { p -> progress("解碼音檔… ${(p * 100).toInt()}%") }
        val track = NoteGenerator.pitchTrack(pcm.data, pcm.sampleRate) { p -> progress("分析音高… ${(p * 100).toInt()}%") }
        val lines = Lrc.parse(entry.lyricsFile.readText(Charsets.UTF_8))
        val phrases = NoteGenerator.generate(track, lines)
        val scored = phrases.sumOf { p -> p.notes.count { it.scored } }
        require(scored > 0) { "抓不到可用的音高" }
        entry.notesFile.writeText(UltraStar.write(entry.title, entry.artist, phrases, entry.accompName), Charsets.UTF_8)
        entry.notesSource = "自動產生（實驗）"
        entry.save()
        return "音準線：用人聲／原曲自動產生 ${phrases.sumOf { it.notes.size }} 個音符"
    }

    fun durationMs(f: File?): Long {
        f ?: return 0
        val r = MediaMetadataRetriever()
        return try {
            r.setDataSource(f.absolutePath)
            r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0
        } catch (_: Exception) { 0 } finally { r.release() }
    }

    /** zip 檔名可能是 UTF-8 或 GBK（中文 Windows 壓的） */
    private fun openZip(f: File): ZipFile {
        try {
            val z = ZipFile(f, Charsets.UTF_8)
            try { z.entries().toList(); return z } catch (e: Exception) { z.close() }
        } catch (_: Exception) {}
        return ZipFile(f, Charset.forName("GB18030"))
    }

    /** 「周杰倫 - 晴天 (伴奏).mp3」→「周杰倫 - 晴天」 */
    fun guessTitle(path: String): String =
        path.substringAfterLast('/').substringBeforeLast('.')
            .replace(Regex("""[(（\[【][^)）\]】]*[)）\]】]"""), " ")
            .replace(Regex("""伴奏|伴唱|原唱|原曲|人聲|人声|消音|純音樂|纯音乐|_bz|_yc""", RegexOption.IGNORE_CASE), " ")
            .replace(Regex("""[\s_]+"""), " ").trim(' ', '-', '_')
}

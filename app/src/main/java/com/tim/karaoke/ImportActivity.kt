package com.tim.karaoke

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Typeface
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Bundle
import android.text.InputType
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.io.File

/** 新增／編輯歌曲：伴奏、音準線、歌詞 */
class ImportActivity : Activity() {
    private lateinit var entry: SongEntry
    private var isNew = false
    @Volatile private var busy = false

    private lateinit var titleEdit: EditText
    private lateinit var artistEdit: EditText
    private lateinit var urlEdit: EditText
    private lateinit var accompStatus: TextView
    private lateinit var notesStatus: TextView
    private lateinit var lyricsStatus: TextView
    private lateinit var progress: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val id = intent.getStringExtra("id")
        entry = if (id != null) SongStore.get(this, id) else { isNew = true; SongStore.create(this) }
        title = if (isNew) "新增歌曲" else "編輯歌曲"
        buildUi()
        refresh()
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun header(root: LinearLayout, t: String) {
        root.addView(TextView(this).apply {
            text = t; textSize = 18f; typeface = Typeface.DEFAULT_BOLD
            setPadding(0, dp(20), 0, dp(4))
        })
    }

    private fun hint(root: LinearLayout, t: String) {
        root.addView(TextView(this).apply { text = t; textSize = 12f; alpha = 0.7f })
    }

    private fun button(root: LinearLayout, t: String, onClick: () -> Unit) {
        root.addView(Button(this).apply { text = t; isAllCaps = false; setOnClickListener { onClick() } })
    }

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(32))
        }
        titleEdit = EditText(this).apply { hint = "歌名"; setText(entry.title) }
        artistEdit = EditText(this).apply { hint = "歌手"; setText(entry.artist) }
        root.addView(titleEdit)
        root.addView(artistEdit)

        header(root, "1. 伴奏")
        accompStatus = TextView(this)
        root.addView(accompStatus)
        button(root, "選擇手機裡的伴奏檔（音檔或 zip 包）") {
            pick(REQ_ACCOMP, arrayOf("audio/*", "video/mp4", "application/zip", "application/x-zip-compressed", "application/octet-stream"))
        }
        urlEdit = EditText(this).apply {
            hint = "或貼上伴奏下載連結（例如伴奏之聲的下載連結）"
            inputType = InputType.TYPE_TEXT_VARIATION_URI
        }
        root.addView(urlEdit)
        button(root, "從連結下載伴奏") { downloadAccomp() }

        header(root, "2. 音準線（評分用）")
        notesStatus = TextView(this)
        root.addView(notesStatus)
        button(root, "匯入 MIDI 或 UltraStar .txt 檔") { pick(REQ_NOTES, arrayOf("*/*")) }
        button(root, "用人聲或原曲檔自動產生（實驗）") { generateFromOriginal() }
        hint(root, "自動產生需要先有歌詞（最好是逐字歌詞），再選人聲或原曲音檔。人聲最準；原曲混著伴奏，抓到的音高可能不準，只能當參考。")

        header(root, "3. 歌詞")
        lyricsStatus = TextView(this)
        root.addView(lyricsStatus)
        button(root, "線上搜尋逐字歌詞（酷狗／LRCLIB）") { searchLyrics() }
        button(root, "匯入 LRC / KRC 檔") { pick(REQ_LYRICS, arrayOf("*/*")) }
        hint(root, "沒有歌詞檔時，會直接用音準線（UltraStar）裡的歌詞。簡體歌詞會自動轉繁體。")

        progress = TextView(this).apply { setPadding(0, dp(16), 0, 0) }
        root.addView(progress)
        button(root, "完成") { saveMeta(); finish() }

        setContentNoTitle(ScrollView(this).apply { addView(root); avoidSystemBars() })
    }

    private fun refresh() {
        accompStatus.text = entry.accompFile?.let { "✓ 已有伴奏（${it.length() / 1024} KB）" } ?: "✗ 尚未加入"
        notesStatus.text = if (entry.hasNotes) {
            val n = try { UltraStar.parse(UltraStar.decode(entry.notesFile.readBytes())).notes.size } catch (_: Exception) { 0 }
            "✓ $n 個音符（${entry.notesSource.ifEmpty { "UltraStar" }}）"
        } else "✗ 尚未加入（沒有音準線也能唱，只是不評分）"
        lyricsStatus.text = if (entry.hasLyrics) {
            val lines = try { Lrc.parse(entry.lyricsFile.readText()) } catch (_: Exception) { emptyList() }
            val word = lines.any { it.words.isNotEmpty() }
            "✓ ${lines.size} 行（${if (word) "逐字" else "逐行"}）"
        } else "✗ 尚未加入"
    }

    private fun saveMeta() {
        entry.title = titleEdit.text.toString().trim()
        entry.artist = artistEdit.text.toString().trim()
        entry.save()
    }

    private fun pick(req: Int, types: Array<String>) {
        if (busy) return toast("處理中，請稍候")
        saveMeta()
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_MIME_TYPES, types)
        }
        startActivityForResult(i, req)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data ?: return
        if (resultCode != RESULT_OK) return
        when (requestCode) {
            REQ_ACCOMP -> background("複製伴奏…") {
                val name = SongStore.displayName(this, uri)
                val tmp = File(entry.dir, "import." + SongStore.ext(name, "mp3"))
                SongStore.copyUri(this, uri, tmp)
                entry.accompFile?.delete()
                if (entry.title.isEmpty()) entry.title = SongImporter.guessTitle(name)
                val log = ArrayList<String>()
                SongImporter.installFile(this, entry, tmp, log) { m -> runOnUiThread { progress.text = m } }
                tmp.delete()
                runOnUiThread { titleEdit.setText(entry.title) }
                log.joinToString("\n").ifEmpty { "伴奏已加入" }
            }
            REQ_NOTES -> background("讀取音準檔…") {
                val bytes = SongStore.readUriBytes(this, uri)
                if (bytes.size > 4 && String(bytes, 0, 4, Charsets.US_ASCII) == "MThd") {
                    val r = Midi.parse(bytes)
                    require(r.notes.isNotEmpty()) { "MIDI 裡找不到旋律" }
                    val starts = if (entry.hasLyrics) Lrc.parse(entry.lyricsFile.readText()).map { it.timeMs } else emptyList()
                    entry.notesFile.writeText(
                        UltraStar.write(entry.title, entry.artist, Midi.toPhrases(r.notes, starts), entry.accompName), Charsets.UTF_8
                    )
                    entry.notesSource = "MIDI 匯入"
                    entry.save()
                    return@background "已從 MIDI 匯入 ${r.notes.size} 個音符"
                }
                val text = UltraStar.decode(bytes)
                val song = UltraStar.parse(text)
                require(song.notes.isNotEmpty()) { "檔案裡沒有音符，可能不是 UltraStar 格式" }
                entry.notesFile.writeText(text, Charsets.UTF_8)
                entry.notesSource = "UltraStar 匯入"
                if (entry.title.isEmpty()) entry.title = song.title
                if (entry.artist.isEmpty()) entry.artist = song.artist
                entry.save()
                "已匯入 ${song.notes.size} 個音符"
            }
            REQ_LYRICS -> background("讀取歌詞…") {
                val text = UltraStar.decode(SongStore.readUriBytes(this, uri))
                saveLyrics(text)
            }
            REQ_ORIGINAL -> background("解碼音檔…") { runGeneration(uri) }
        }
    }

    /** 存歌詞（簡轉繁），回傳訊息 */
    private fun saveLyrics(raw: String): String =
        "歌詞已儲存（${SongImporter.saveLyrics(this, entry, raw)} 行）"

    private fun downloadAccomp() {
        val url = urlEdit.text.toString().trim()
        if (!url.startsWith("http")) return toast("請貼上 http/https 開頭的下載連結")
        saveMeta()
        background("下載中…") {
            val f = SongStore.download(url, File(entry.dir, "accomp_dl")) { done, total ->
                val msg = if (total > 0) "下載中… ${done * 100 / total}%" else "下載中… ${done / 1024} KB"
                runOnUiThread { progress.text = msg }
            }
            val dest = File(entry.dir, "accomp." + f.extension)
            entry.accompFile?.takeIf { it != dest }?.delete()
            if (!f.renameTo(dest)) { f.copyTo(dest, true); f.delete() }
            entry.accompName = dest.name
            entry.save()
            "伴奏下載完成（${dest.length() / 1024} KB）"
        }
    }

    private fun accompDurationMs(): Long {
        val f = entry.accompFile ?: return 0
        val r = MediaMetadataRetriever()
        return try {
            r.setDataSource(f.absolutePath)
            r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0
        } catch (_: Exception) { 0 } finally { r.release() }
    }

    private fun searchLyrics() {
        saveMeta()
        if (entry.title.isBlank()) return toast("請先輸入歌名")
        if (busy) return toast("處理中，請稍候")
        busy = true
        progress.text = "搜尋歌詞…"
        Thread {
            val list = try {
                ChineseConverter.ensureLoaded(this)
                LyricsFetcher.search(entry.title, entry.artist, accompDurationMs())
            } catch (_: Exception) { emptyList() }
            runOnUiThread {
                busy = false
                progress.text = ""
                if (list.isEmpty()) return@runOnUiThread toast("找不到歌詞")
                val labels = list.map { c ->
                    val d = c.durationMs / 1000
                    "${c.label}  (${d / 60}:${"%02d".format(d % 60)})"
                }.toTypedArray()
                AlertDialog.Builder(this).setTitle("選擇歌詞")
                    .setItems(labels) { _, i ->
                        background("下載歌詞…") {
                            val text = list[i].fetch() ?: throw IllegalStateException("下載失敗")
                            saveLyrics(text)
                        }
                    }.show()
            }
        }.start()
    }

    private fun generateFromOriginal() {
        if (!entry.hasLyrics) {
            AlertDialog.Builder(this)
                .setMessage("自動產生音準線需要先有歌詞（用來切出每個字／每句的時間）。請先在第 3 步加入歌詞，最好是逐字歌詞。")
                .setPositiveButton("知道了", null).show()
            return
        }
        val orig = entry.originalFile
        if (orig != null) {
            AlertDialog.Builder(this)
                .setMessage("要用之前匯入的人聲／原曲重新產生，還是選新的檔案？")
                .setPositiveButton("用之前的") { _, _ -> background("解碼音檔…") { runGeneration(null) } }
                .setNegativeButton("選新檔") { _, _ -> pick(REQ_ORIGINAL, arrayOf("audio/*", "video/mp4")) }
                .show()
        } else pick(REQ_ORIGINAL, arrayOf("audio/*", "video/mp4"))
    }

    /** 背景執行緒：解碼原唱 → 音高軌跡 → 音符 → 存成 notes.txt */
    private fun runGeneration(uri: Uri?): String {
        if (uri != null) {
            val name = SongStore.displayName(this, uri)
            val dest = File(entry.dir, "original." + SongStore.ext(name, "mp3"))
            entry.originalFile?.takeIf { it != dest }?.delete()
            SongStore.copyUri(this, uri, dest)
            entry.originalName = dest.name
            entry.save()
        }
        return SongImporter.generateFromOriginal(entry) { m -> runOnUiThread { progress.text = m } }
    }

    private fun background(start: String, job: () -> String) {
        if (busy) return toast("處理中，請稍候")
        busy = true
        progress.text = start
        Thread {
            val msg = try { job() } catch (e: Exception) { "失敗：${e.message ?: e.javaClass.simpleName}" }
            runOnUiThread {
                busy = false
                progress.text = msg
                refresh()
            }
        }.start()
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

    override fun onDestroy() {
        // 新增但什麼都沒加就離開 → 刪掉空資料夾
        if (isNew && !busy && entry.accompFile == null && !entry.hasNotes && !entry.hasLyrics) SongStore.delete(entry)
        super.onDestroy()
    }

    companion object {
        const val REQ_ACCOMP = 1
        const val REQ_NOTES = 2
        const val REQ_LYRICS = 3
        const val REQ_ORIGINAL = 4
    }
}

package com.tim.karaoke

import android.app.Activity
import android.app.AlertDialog
import android.os.Bundle
import android.widget.ArrayAdapter
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 跟唱模式學過旋律的歌：清單、刪除有問題的音準線、看學旋律紀錄 */
class LearnedActivity : Activity() {
    private lateinit var list: ListView
    private lateinit var header: TextView
    private lateinit var logText: TextView
    private var items: List<SongEntry> = emptyList()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pad = (16 * resources.displayMetrics.density).toInt()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }
        header = TextView(this).apply { textSize = 18f }
        root.addView(header)
        val row = LinearLayout(this)
        row.addView(android.widget.Button(this).apply { text = "匯出全部"; setOnClickListener { exportAll() } },
            LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(android.widget.Button(this).apply { text = "匯入"; setOnClickListener { pickImport() } },
            LinearLayout.LayoutParams(0, -2, 1f))
        root.addView(row)
        root.addView(android.widget.Button(this).apply { text = "整理全部音準線（去雜點、修長音）"; setOnClickListener { reprocessAll() } })
        root.addView(TextView(this).apply {
            text = "匯出／匯入時選擇位置的畫面裡可以直接選「雲端硬碟」，就會存到 Google 雲端硬碟。\n點一首：單首匯出或刪除音準線（刪除後自動學旋律會重新錄）"
            textSize = 13f
        })
        list = ListView(this)
        root.addView(list, LinearLayout.LayoutParams(-1, 0, 2f))
        root.addView(TextView(this).apply { text = "\n學旋律紀錄（最新在上）"; textSize = 15f })
        logText = TextView(this).apply { textSize = 12f; setTextIsSelectable(true) }
        root.addView(android.widget.ScrollView(this).apply { addView(logText) }, LinearLayout.LayoutParams(-1, 0, 1f))
        root.avoidSystemBars()
        setContentNoTitle(root)
        list.setOnItemClickListener { _, _, pos, _ -> itemMenu(items[pos]) }
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun refresh() {
        val base = File(filesDir, "companion")
        items = (base.listFiles() ?: emptyArray())
            .filter { it.isDirectory }
            .map { SongEntry(it) }
            .filter { it.hasNotes }
            .sortedByDescending { it.notesFile.lastModified() }
        header.text = "已學旋律：${items.size} 首"
        val fmt = SimpleDateFormat("MM/dd HH:mm", Locale.TAIWAN)
        list.adapter = object : ArrayAdapter<SongEntry>(this, android.R.layout.simple_list_item_2, android.R.id.text1, items) {
            override fun getView(position: Int, convertView: android.view.View?, parent: android.view.ViewGroup): android.view.View {
                val v = super.getView(position, convertView, parent)
                val e = items[position]
                v.findViewById<TextView>(android.R.id.text1).text = e.displayName
                v.findViewById<TextView>(android.R.id.text2).text =
                    "${fmt.format(Date(e.notesFile.lastModified()))}｜${noteCount(e)} 個音符｜${e.notesSource.ifEmpty { "—" }}"
                return v
            }
        }
        val log = File(base, "learn_log.txt")
        logText.text = if (log.exists()) log.readLines().takeLast(200).reversed().joinToString("\n") else "（還沒有紀錄）"
    }

    /**
     * 有原始音高軌跡的歌：用新演算法整首重新產生（修長音、八度錯誤、雜點）；
     * 舊的歌只有音準線：只能修八度錯誤和孤立雜點，長音要重錄才修得到。
     */
    private fun reprocessAll() {
        AlertDialog.Builder(this).setTitle("整理 ${items.size} 首的音準線？")
            .setMessage("有原始錄音資料的歌會整首重新產生；之前錄的歌只有音準線，只能修八度錯誤和孤立雜點，拖太長的長音要重錄才能修。")
            .setPositiveButton("整理") { _, _ ->
                Thread {
                    var regen = 0; var cleaned = 0; var fail = 0
                    for (e in items) try {
                        val phrases = if (e.trackFile.exists()) {
                            val track = NoteGenerator.decodeTrack(e.trackFile.readBytes())
                            val dur = track.size.toLong() * NoteGenerator.HOP_MS
                            val lines = if (e.hasLyrics) Lrc.parse(e.lyricsFile.readText()) else
                                (0 until dur step 8000).map { LyricLine(it, "") }
                            regen++
                            // v3 錄的軌跡用 v3 切音；其他：八度修正＋補洞＋去顫音（長音延續要重錄才有原始數據）
                            if (File(e.dir, "algo.txt").takeIf { it.exists() }?.readText()?.trim() == "v3") LearnV3.generate(track, lines)
                            else NoteGenerator.generateV2(track, lines)
                        } else {
                            cleaned++
                            NoteGenerator.cleanup(UltraStar.parse(UltraStar.decode(e.notesFile.readBytes())).phrases)
                        }
                        if (phrases.isNotEmpty()) e.notesFile.writeText(UltraStar.write(e.title, e.artist, phrases), Charsets.UTF_8)
                    } catch (_: Exception) { fail++ }
                    runOnUiThread {
                        Toast.makeText(this, "重新產生 $regen 首、去雜點 $cleaned 首" + if (fail > 0) "、失敗 $fail 首" else "", Toast.LENGTH_LONG).show()
                        refresh()
                    }
                }.start()
            }.setNegativeButton("取消", null).show()
    }

    private fun noteCount(e: SongEntry): Int = try {
        e.notesFile.readLines().count { it.startsWith(":") || it.startsWith("*") }
    } catch (_: Exception) { 0 }

    private fun itemMenu(e: SongEntry) {
        AlertDialog.Builder(this)
            .setTitle(e.displayName)
            .setItems(arrayOf("匯出這首", "上傳到共享歌庫", "刪除音準線")) { _, w ->
                when (w) {
                    0 -> export(listOf(e), safeName(e.displayName))
                    1 -> if (!Cloud.canUpload) Toast.makeText(this, "要在「共享歌庫」用擁有者或管理員帳號登入才能上傳", Toast.LENGTH_LONG).show()
                         else Cloud.upload(e) { err -> Toast.makeText(this, err?.let { "上傳失敗：$it" } ?: "已上傳", Toast.LENGTH_LONG).show() }
                    else -> confirmDelete(e)
                }
            }
            .show()
    }

    // ───────── 匯出／匯入 ─────────
    // zip 內容：<歌曲資料夾名>/notes.txt、lyrics.txt、meta.properties，加一個 karaoke-learned.txt 標記版本。
    // 資料夾名＝「歌名|歌手」的 MD5，換手機匯入後跟酷狗播放的歌一樣對得起來。
    private var pendingExport: List<SongEntry> = emptyList()

    private fun safeName(s: String) = s.replace(Regex("""[\\/:*?"<>|]"""), "_").take(60)

    private fun exportAll() {
        if (items.isEmpty()) return Toast.makeText(this, "還沒有學過的歌", Toast.LENGTH_SHORT).show()
        export(items, "全部${items.size}首")
    }

    /** 一般使用者只能匯出自己學的；從共享歌庫下載的不能匯出（避免整包帶走） */
    private fun exportable(e: SongEntry) = Cloud.canUpload || !e.notesSource.startsWith("共享歌庫")

    private fun export(all: List<SongEntry>, label: String) {
        val list = all.filter { exportable(it) }
        if (list.isEmpty()) return Toast.makeText(this, "從共享歌庫下載的歌不能匯出，只能匯出自己學的", Toast.LENGTH_LONG).show()
        if (list.size < all.size) Toast.makeText(this, "共享歌庫下載的 ${all.size - list.size} 首不會匯出", Toast.LENGTH_LONG).show()
        pendingExport = list
        val day = SimpleDateFormat("yyyyMMdd", Locale.TAIWAN).format(Date())
        startActivityForResult(
            android.content.Intent(android.content.Intent.ACTION_CREATE_DOCUMENT).apply {
                addCategory(android.content.Intent.CATEGORY_OPENABLE)
                type = "application/zip"
                putExtra(android.content.Intent.EXTRA_TITLE, "練歌旋律_${label}_$day.zip")
            }, REQ_EXPORT
        )
    }

    private fun pickImport() {
        startActivityForResult(
            android.content.Intent(android.content.Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(android.content.Intent.CATEGORY_OPENABLE)
                type = "*/*"
                putExtra(android.content.Intent.EXTRA_MIME_TYPES, arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream"))
            }, REQ_IMPORT
        )
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: android.content.Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data ?: return
        if (resultCode != RESULT_OK) return
        when (requestCode) {
            REQ_EXPORT -> writeZip(uri, pendingExport)
            REQ_IMPORT -> askImport(uri)
        }
    }

    private fun writeZip(uri: android.net.Uri, list: List<SongEntry>) {
        Thread {
            val msg = try {
                var bytes = 0L
                contentResolver.openOutputStream(uri)!!.use { os ->
                    val counting = object : java.io.FilterOutputStream(os) {
                        override fun write(b: Int) { bytes++; out.write(b) }
                        override fun write(b: ByteArray, off: Int, len: Int) { bytes += len; out.write(b, off, len) }
                    }
                    java.util.zip.ZipOutputStream(counting).use { zip ->
                        zip.putNextEntry(java.util.zip.ZipEntry(MARKER))
                        zip.write("karaoke-learned v1\n${list.size}\n".toByteArray())
                        zip.closeEntry()
                        for (e in list) for (f in FILES) {
                            val file = java.io.File(e.dir, f)
                            if (!file.exists()) continue
                            zip.putNextEntry(java.util.zip.ZipEntry("${e.dir.name}/$f"))
                            file.inputStream().use { it.copyTo(zip) }
                            zip.closeEntry()
                        }
                    }
                }
                "已匯出 ${list.size} 首（${"%.1f".format(bytes / 1024.0)} KB）"
            } catch (ex: Exception) { "匯出失敗：${ex.message}" }
            runOnUiThread { Toast.makeText(this, msg, Toast.LENGTH_LONG).show() }
        }.start()
    }

    private fun askImport(uri: android.net.Uri) {
        AlertDialog.Builder(this)
            .setTitle("匯入")
            .setMessage("這台手機已經學過的歌要怎麼處理？")
            .setPositiveButton("略過，只加新的") { _, _ -> readZip(uri, overwrite = false) }
            .setNeutralButton("用匯入的覆蓋") { _, _ -> readZip(uri, overwrite = true) }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun readZip(uri: android.net.Uri, overwrite: Boolean) {
        Thread {
            val msg = try {
                val base = java.io.File(filesDir, "companion")
                val ok = Regex("""^([0-9a-f]{32})/(notes\.txt|lyrics\.txt|meta\.properties|track\.bin)$""")
                // 先讀進記憶體（檔案都很小），確認是練歌的匯出檔再寫入
                val files = HashMap<String, HashMap<String, ByteArray>>()
                var marker = false
                contentResolver.openInputStream(uri)!!.use { ins ->
                    java.util.zip.ZipInputStream(ins).use { zip ->
                        var total = 0L
                        while (true) {
                            val en = zip.nextEntry ?: break
                            if (en.name == MARKER) { marker = true; continue }
                            val m = ok.matchEntire(en.name) ?: continue     // 不認得的路徑一律忽略
                            val b = zip.readBytes()
                            total += b.size
                            require(total < 200L * 1024 * 1024) { "檔案太大" }
                            files.getOrPut(m.groupValues[1]) { HashMap() }[m.groupValues[2]] = b
                        }
                    }
                }
                require(marker) { "這不是練歌匯出的檔案" }
                var added = 0; var replaced = 0; var skipped = 0
                for ((dir, fs) in files) {
                    if (!fs.containsKey("notes.txt")) continue
                    val d = java.io.File(base, dir)
                    val exists = java.io.File(d, "notes.txt").exists()
                    if (exists && !overwrite) { skipped++; continue }
                    d.mkdirs()
                    for ((name, b) in fs) java.io.File(d, name).writeBytes(b)
                    if (exists) replaced++ else added++
                }
                "匯入完成：新增 $added 首、覆蓋 $replaced 首、略過 $skipped 首"
            } catch (ex: Exception) { "匯入失敗：${ex.message}" }
            runOnUiThread { Toast.makeText(this, msg, Toast.LENGTH_LONG).show(); refresh() }
        }.start()
    }

    companion object {
        const val REQ_EXPORT = 21
        const val REQ_IMPORT = 22
        const val MARKER = "karaoke-learned.txt"
        val FILES = listOf("notes.txt", "lyrics.txt", "meta.properties", "track.bin")
    }

    private fun confirmDelete(e: SongEntry) {
        AlertDialog.Builder(this)
            .setTitle(e.displayName)
            .setMessage("刪除這首的音準線？歌詞會保留，之後可以重新學旋律。")
            .setPositiveButton("刪除") { _, _ ->
                e.notesFile.delete()
                e.notesSource = ""
                e.save()
                Toast.makeText(this, "已刪除", Toast.LENGTH_SHORT).show()
                refresh()
            }
            .setNegativeButton("取消", null)
            .show()
    }
}

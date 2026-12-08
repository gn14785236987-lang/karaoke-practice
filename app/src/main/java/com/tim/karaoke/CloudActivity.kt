package com.tim.karaoke

import android.app.Activity
import android.app.AlertDialog
import android.os.Bundle
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 共享歌庫：Google 登入、下載（自選版本，預設擁有者版）、上傳（擁有者／管理員）、管理員設定（擁有者） */
class CloudActivity : Activity() {
    private lateinit var status: TextView
    private lateinit var loginBtn: Button
    private lateinit var uploadBtn: Button
    private lateinit var adminBtn: Button
    private lateinit var reportBtn: Button
    private lateinit var downloadAllBtn: Button
    private lateinit var list: ListView
    private var songs: List<Cloud.CloudSong> = emptyList()
    /** 目前清單上顯示的歌（搜尋過濾後）；點擊、長按都以它為準 */
    private var shown: List<Cloud.CloudSong> = emptyList()
    private var query = ""
    private val fmt = SimpleDateFormat("MM/dd HH:mm", Locale.TAIWAN)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ChineseConverter.ensureLoaded(this)
        val pad = (16 * resources.displayMetrics.density).toInt()
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, pad, pad, pad) }
        root.addView(TextView(this).apply { text = "共享歌庫"; textSize = 20f })
        status = TextView(this).apply { textSize = 13f; setPadding(0, pad / 2, 0, pad / 2) }
        root.addView(status)
        loginBtn = Button(this).apply { setOnClickListener { loginOrOut() } }
        root.addView(loginBtn)
        val row = LinearLayout(this)
        val w = { LinearLayout.LayoutParams(0, -2, 1f) }
        downloadAllBtn = Button(this).apply { text = "下載全部新歌"; setOnClickListener { downloadAllNew() } }
        row.addView(downloadAllBtn, w())
        uploadBtn = Button(this).apply { text = "上傳我學的歌"; setOnClickListener { uploadMine() } }
        row.addView(uploadBtn, w())
        root.addView(row)
        adminBtn = Button(this).apply { text = "管理員設定"; setOnClickListener { manageAdmins() } }
        root.addView(adminBtn)
        reportBtn = Button(this).apply { text = "問題回報"; setOnClickListener { showReports() } }
        root.addView(reportBtn)
        root.addView(TextView(this).apply {
            text = "點一首歌：選版本下載（擁有者的版本排第一、預設選它）。✓＝這台手機已經有\n長按一首歌：用酷狗音樂播放" +
                if (Cloud.role == "owner") "、刪除整首" else ""
            textSize = 12f; setPadding(0, pad / 2, 0, 0)
        })
        // 搜尋：歌名或歌手，簡體、繁體都找得到（兩邊都轉成簡體再比）
        root.addView(android.widget.EditText(this).apply {
            hint = "🔍 搜尋歌名或歌手（簡繁都可以）"; isSingleLine = true
            addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(t: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(t: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(e: android.text.Editable?) { query = e?.toString().orEmpty(); showList() }
            })
        })
        list = ListView(this)
        root.addView(list, LinearLayout.LayoutParams(-1, 0, 1f))
        root.avoidSystemBars()
        setContentNoTitle(root)
        // 一般使用者的清單只有一行說明文字（songs 是空的），點了不做事，避免越界當機
        list.setOnItemClickListener { _, _, pos, _ -> shown.getOrNull(pos)?.let { pickVersion(it) } }
        // 長按：用酷狗播放（確認酷狗有沒有這首）；擁有者另外可以整首刪除
        list.setOnItemLongClickListener { _, _, pos, _ ->
            val song = shown.getOrNull(pos)
            if (song == null) false else { longMenu(song); true }
        }
        updateUi()
        Cloud.refresh { err ->
            err?.let { toast(it) }; updateUi(); loadSongs()
            // 從設定的「問題回報」進來：直接打開回報清單
            if (intent.getBooleanExtra(EXTRA_REPORTS, false) && Cloud.canUpload) showReports()
        }
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()
    private fun localDir(s: Cloud.CloudSong): String =
        LyricsFetcher.canonicalKey(s.title, s.artist).let { if (it.isEmpty()) s.id else songIdOf(it) }
    private fun localHas(s: Cloud.CloudSong) = File(filesDir, "companion/${localDir(s)}/notes.txt").exists()

    private fun updateUi() {
        val signed = Cloud.uid != null
        status.text = if (signed) "已登入：${Cloud.email}（${Cloud.roleName(Cloud.role)}）" else "尚未登入。用 Google 帳號登入後就能下載大家學過的旋律"
        loginBtn.text = if (signed) "登出" else "用 Google 帳號登入"
        uploadBtn.visibility = if (Cloud.canUpload) android.view.View.VISIBLE else android.view.View.GONE
        adminBtn.visibility = if (Cloud.role == "owner") android.view.View.VISIBLE else android.view.View.GONE
        reportBtn.visibility = if (Cloud.canUpload) android.view.View.VISIBLE else android.view.View.GONE
        // 一般使用者看不到歌庫列表，「下載全部新歌」對他沒有作用，直接藏起來
        downloadAllBtn.visibility = if (Cloud.canUpload) android.view.View.VISIBLE else android.view.View.GONE
    }

    private fun loginOrOut() {
        if (Cloud.uid != null) {
            Cloud.signOut(this); songs = emptyList(); showList(); updateUi(); return
        }
        Cloud.signIn(this) { err ->
            runOnUiThread {
                err?.let { toast(it) }
                updateUi()
                if (Cloud.uid != null) loadSongs()
            }
        }
    }

    private fun loadSongs() {
        if (Cloud.uid == null) return
        if (!Cloud.canUpload) {
            // 一般使用者看不到整個歌庫：播歌時 App 會自動找這首有沒有音準線
            songs = emptyList()
            list.adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1,
                listOf("播放歌曲時，App 會自動到共享歌庫找這首的音準線，有就自動下載。"))
            return
        }
        Cloud.listSongs { l, err ->
            if (l == null) return@listSongs toast("讀取歌庫失敗：$err")
            // 同一首歌新舊識別碼各有一筆時，只留新的（ID 等於正規化識別碼的那筆）
            songs = l.groupBy { localDir(it) }.values.map { g -> g.firstOrNull { it.id == localDir(it) } ?: g.first() }
                .sortedBy { it.display }
            showList()
        }
    }

    private fun norm(t: String) = ChineseConverter.toSimplified(t).lowercase().replace(Regex("""\s+"""), "")

    private fun showList() {
        val q = norm(query)
        shown = if (q.isEmpty()) songs else songs.filter { norm(it.title + it.artist).contains(q) || norm(it.display).contains(q) }
        list.adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1,
            shown.map { (if (localHas(it)) "✓ " else "　 ") + it.display })
        if (Cloud.uid != null) status.text = "已登入：${Cloud.email}（${Cloud.roleName(Cloud.role)}）｜歌庫 ${songs.size} 首" +
            if (q.isNotEmpty()) "｜找到 ${shown.size} 首" else ""
    }

    private fun longMenu(s: Cloud.CloudSong) {
        val items = arrayListOf("用酷狗音樂播放（確認酷狗有沒有這首）")
        if (Cloud.role == "owner") items.add("刪除整首歌")
        AlertDialog.Builder(this).setTitle(s.display)
            .setItems(items.toTypedArray()) { _, i -> if (i == 0) playOnKugou(s) else confirmDeleteSong(s) }
            .show()
    }

    private fun playOnKugou(s: Cloud.CloudSong) {
        toast("在酷狗曲庫找「${s.title}」…")
        Thread {
            val h = try { KugouPlayer.find(s.title, s.artist) } catch (_: Exception) { null }
            runOnUiThread {
                if (h == null) toast("酷狗曲庫找不到這首") else {
                    toast("找到：${h.fileName}（${h.durationSec / 60}:${"%02d".format(h.durationSec % 60)}）")
                    try { KugouPlayer.play(this, h) } catch (e: Exception) { toast("叫不起酷狗：${e.message}") }
                }
            }
        }.start()
    }

    private fun pickVersion(s: Cloud.CloudSong) {
        Cloud.versions(s.id) { vs, err ->
            if (vs.isNullOrEmpty()) return@versions toast(err?.let { "讀取失敗：$it" } ?: "這首沒有版本")
            val labels = vs.mapIndexed { i, v ->
                (if (i == 0) "★ " else "") + "${v.uploaderName}（${Cloud.roleName(v.role)}）｜${v.noteCount} 個音符｜${fmt.format(Date(v.updatedMs))}"
            }.toTypedArray()
            AlertDialog.Builder(this)
                .setTitle(s.display + if (localHas(s)) "（本機已有，下載會覆蓋）" else "")
                .setItems(labels) { _, i -> Cloud.saveLocal(this, s, vs[i]); toast("已下載：${s.display}"); showList() }
                .setNegativeButton("取消", null)
                .apply {
                    if (Cloud.role == "owner" || vs.any { it.uploaderUid == Cloud.uid }) setNeutralButton("刪除版本…") { _, _ -> deleteVersion(s, vs) }
                }
                .show()
        }
    }

    private fun deleteVersion(s: Cloud.CloudSong, vs: List<Cloud.Version>) {
        val mine = vs.filter { Cloud.role == "owner" || it.uploaderUid == Cloud.uid }
        val whole = Cloud.role == "owner"
        val labels = (if (whole) listOf("🗑 整首歌（全部版本）") else emptyList()) +
            mine.map { "${it.uploaderName}（${Cloud.roleName(it.role)}）" }
        AlertDialog.Builder(this).setTitle("刪除哪個版本？")
            .setItems(labels.toTypedArray()) { _, which ->
                if (whole && which == 0) return@setItems confirmDeleteSong(s)
                val i = if (whole) which - 1 else which
                com.google.firebase.firestore.FirebaseFirestore.getInstance()
                    .collection("songs").document(s.id).collection("versions").document(mine[i].uploaderUid).delete()
                    .addOnSuccessListener { toast("已刪除") }
                    .addOnFailureListener { toast("刪除失敗：${it.message}") }
            }.setNegativeButton("取消", null).show()
    }

    /** 擁有者：確認後刪除整首歌（雲端所有版本＋歌曲），不會動到任何手機裡已下載的檔案 */
    private fun confirmDeleteSong(s: Cloud.CloudSong) {
        if (Cloud.role != "owner") return toast("只有擁有者可以刪除整首歌")
        AlertDialog.Builder(this).setTitle("刪除整首歌？")
            .setMessage("${s.display}\n\n會刪掉共享歌庫裡這首的所有版本，刪了不能復原。已經下載到手機裡的不受影響。")
            .setPositiveButton("刪除") { _, _ ->
                Cloud.deleteSong(s.id) { err ->
                    if (err != null) toast("刪除失敗：$err（如果是權限錯誤，安全規則可能還沒更新）")
                    else { toast("已刪除：${s.display}"); loadSongs() }
                }
            }.setNegativeButton("取消", null).show()
    }

    /** 本機沒有的歌全部下載，每首用排第一的版本（擁有者優先） */
    private fun downloadAllNew() {
        val todo = songs.filter { !localHas(it) }
        if (todo.isEmpty()) return toast("沒有新歌")
        var left = todo.size; var ok = 0
        for (s in todo) Cloud.versions(s.id) { vs, _ ->
            vs?.firstOrNull()?.let { Cloud.saveLocal(this, s, it); ok++ }
            if (--left == 0) { toast("下載了 $ok 首"); showList() }
        }
    }

    /** 上傳本機學過的歌（從歌庫下載來的不重傳） */
    private fun uploadMine() {
        val mine = (File(filesDir, "companion").listFiles() ?: emptyArray())
            .filter { it.isDirectory }.map { SongEntry(it) }
            .filter { it.hasNotes && !it.notesSource.startsWith("共享歌庫") }
        if (mine.isEmpty()) return toast("沒有自己學過的歌可以上傳")
        AlertDialog.Builder(this).setTitle("上傳 ${mine.size} 首？")
            .setMessage("每首歌每個人只有一個版本，再傳一次會更新你自己的那一版，不會動到別人的。")
            .setPositiveButton("上傳") { _, _ ->
                var left = mine.size; var ok = 0; var lastErr: String? = null
                for (e in mine) Cloud.upload(e) { err ->
                    if (err == null) ok++ else lastErr = err
                    if (--left == 0) { toast("上傳成功 $ok 首" + (lastErr?.let { "；失敗：$it" } ?: "")); loadSongs() }
                }
            }.setNegativeButton("取消", null).show()
    }

    private fun showReports() {
        Cloud.listReports { rs, err ->
            if (rs == null) return@listReports toast("讀取失敗：$err（如果是權限錯誤，安全規則可能還沒更新）")
            if (rs.isEmpty()) return@listReports toast("目前沒有回報")
            fun typeName(t: String) = when (t) { "pitch" -> "音準線落差大"; "lyrics" -> "歌詞問題"; else -> "其他" }
            val labels = rs.map {
                "${fmt.format(Date(it.atMs))}｜${typeName(it.type)}｜${it.title} - ${it.artist}\n" +
                    "${it.reporter}｜${it.player.substringAfterLast('.')}｜${it.notesSource}" +
                    (if (it.lyricOff != 0L) "｜回報者歌詞偏移 ${it.lyricOff} ms" else "") +
                    (if (it.note.isNotBlank()) "\n「${it.note}」" else "")
            }.toTypedArray()
            markReportsSeen(this, rs.maxOf { it.atMs })
            AlertDialog.Builder(this).setTitle("問題回報（${rs.size}）點一則處理")
                .setItems(labels) { _, i -> reportActions(rs[i]) }
                .setNegativeButton("關閉", null).show()
        }
    }

    /** 點一則回報：看這首的版本（下載／刪版本）、刪整首（擁有者）、標記已處理 */
    private fun reportActions(r: Cloud.Report) {
        val song = Cloud.CloudSong(r.songId, r.title, r.artist)
        val acts = ArrayList<Pair<String, () -> Unit>>()
        if (r.songId.isNotEmpty()) {
            acts += "看這首的版本（下載／刪除版本）" to { pickVersion(song) }
            if (Cloud.role == "owner") acts += "🗑 刪除整首歌" to { confirmDeleteSong(song) }
        }
        acts += "✓ 標記已處理（刪除這則回報）" to {
            Cloud.deleteReport(r.id) { e -> toast(e?.let { "失敗：$it" } ?: "已刪除回報"); if (e == null) showReports() }
        }
        AlertDialog.Builder(this).setTitle("${r.title} - ${r.artist}")
            .setItems(acts.map { it.first }.toTypedArray()) { _, i -> acts[i].second() }
            .setNegativeButton("返回") { _, _ -> showReports() }.show()
    }

    private fun manageAdmins() {
        Cloud.listUsers { users, err ->
            if (users == null) return@listUsers toast("讀取失敗：$err")
            val others = users.filter { it.uid != Cloud.uid }
            if (others.isEmpty()) return@listUsers toast("還沒有其他人登入過")
            AlertDialog.Builder(this).setTitle("點一下切換管理員")
                .setItems(others.map { "${it.email}　${Cloud.roleName(it.role)}" }.toTypedArray()) { _, i ->
                    val u = others[i]
                    val toAdmin = u.role != "admin"
                    Cloud.setAdmin(u.uid, toAdmin) { e2 ->
                        toast(e2?.let { "失敗：$it" } ?: "${u.email} 現在是${if (toAdmin) "管理員" else "使用者"}")
                    }
                }.setNegativeButton("關閉", null).show()
        }
    }

    companion object {
        const val EXTRA_REPORTS = "reports"
        private const val PREF = "reports"

        /** 看過回報清單後記下最新一則的時間，之後只提醒比這更新的 */
        fun markReportsSeen(ctx: android.content.Context, atMs: Long) {
            val p = ctx.getSharedPreferences(PREF, android.content.Context.MODE_PRIVATE)
            if (atMs > p.getLong("seenAt", 0L)) p.edit().putLong("seenAt", atMs).apply()
        }

        /** 擁有者／管理員：還沒看過的回報數；查詢失敗或沒權限回 0 */
        fun countNewReports(ctx: android.content.Context, done: (Int) -> Unit) {
            if (!Cloud.canUpload) return done(0)
            val seen = ctx.getSharedPreferences(PREF, android.content.Context.MODE_PRIVATE).getLong("seenAt", 0L)
            Cloud.listReports { rs, _ -> done(rs?.count { it.atMs > seen } ?: 0) }
        }
    }
}

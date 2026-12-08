package com.tim.karaoke

import android.content.Context
import android.widget.Toast
import java.io.File

/**
 * 懸浮「願」按鈕：聽到喜歡、還沒有音準線的歌，按一下就許願。
 * 平常完全不查詢，按下去才在背景依序：本機有沒有 → 共享歌庫有沒有（有就直接下載）→ 都沒有才加入願望清單。
 */
object QuickWish {
    @Volatile private var busy = false

    fun run(ctx: Context, title: String, artist: String) {
        val app = ctx.applicationContext
        fun toast(s: String) = Toast.makeText(app, s, Toast.LENGTH_SHORT).show()
        if (title.isBlank()) return toast("還沒偵測到正在播的歌")
        val k = LyricsFetcher.canonicalKey(title, artist)
        if (k.isEmpty()) return toast("歌名無法辨識")
        val id = songIdOf(k)
        if (File(app.filesDir, "companion/$id/notes.txt").exists()) return toast("「$title」已經有音準線了")
        if (Cloud.uid == null) return toast("要先在「共享歌庫」用 Google 登入才能許願")
        if (busy) return toast("處理中…")
        busy = true
        toast("許願：查詢「$title」…")
        try {
            // 一般使用者也能用歌曲識別碼直接查單首
            Cloud.versionsAny(listOf(id)) { vs, _ ->
                val v = vs?.firstOrNull()
                if (v != null) {
                    busy = false
                    try { Cloud.saveLocal(app, Cloud.CloudSong(id, title, artist), v); toast("共享歌庫已經有「$title」，已下載音準線") }
                    catch (e: Exception) { toast("下載失敗：${e.message}") }
                    return@versionsAny
                }
                Cloud.addWish(title, artist) { r ->
                    busy = false
                    when (r) {
                        null -> { markWished(app, k); toast("已把「$title」加入願望清單，有人錄好就會自動下載") }
                        "dup" -> { markWished(app, k); toast("你已經許過「$title」了") }
                        "exists" -> toast("共享歌庫已經有「$title」，開跟唱畫面就會下載")
                        else -> toast("許願失敗：$r")
                    }
                }
            }
        } catch (e: Exception) {
            busy = false
            toast("許願失敗：${e.message}")
        }
    }

    /** 跟跟唱畫面的「已加入願望清單」共用標記 */
    private fun markWished(ctx: Context, k: String) {
        try { ctx.getSharedPreferences("wished", Context.MODE_PRIVATE).edit().putBoolean(k, true).apply() } catch (_: Exception) { }
    }
}

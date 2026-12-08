package com.tim.karaoke

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.provider.Settings

/** 第一次打開的簡短引導（三步），之後按首頁「？」可以再看 */
object Guide {
    private const val PREF = "guideShown"

    fun firstTime(ctx: Context) = !ctx.getSharedPreferences("settings", Context.MODE_PRIVATE).getBoolean(PREF, false)

    private val pages = listOf(
        "1／3　開權限" to "允許「通知存取權」，App 才知道你正在播哪首歌、播到哪裡。\n（不會讀你的通知內容）",
        "2／3　播歌" to "用酷狗、YouTube Music 或 Spotify 播一首歌，\n再回來按「🎤 開始練唱」。",
        "3／3　開唱" to "跟著畫面上的音準線唱，唱準會亮起並計分。\n\n還沒有音準線的歌，按「加入願望清單」，有人錄好你就能用。",
    )

    /** 去開權限回來後，接著顯示下一頁 */
    private var resumeAt = -1
    fun resume(act: Activity) { val i = resumeAt; resumeAt = -1; if (i >= 0) show(act, i) }

    fun show(act: Activity, i: Int = 0) {
        if (act.isFinishing) return
        act.getSharedPreferences("settings", Context.MODE_PRIVATE).edit().putBoolean(PREF, true).apply()
        val (title, msg) = pages[i]
        val b = AlertDialog.Builder(act).setTitle(title).setMessage(msg)
        if (i == 0 && !MediaState.listenerEnabled(act)) {
            b.setPositiveButton("前往開啟") { _, _ ->
                resumeAt = i + 1
                act.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
            }
            b.setNeutralButton("下一步") { _, _ -> show(act, i + 1) }
        } else if (i < pages.lastIndex) {
            b.setPositiveButton("下一步") { _, _ -> show(act, i + 1) }
        } else {
            b.setPositiveButton("開始", null)
        }
        if (i < pages.lastIndex) b.setNegativeButton("略過", null)
        b.show()
    }
}

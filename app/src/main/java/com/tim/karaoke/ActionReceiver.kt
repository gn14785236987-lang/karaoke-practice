package com.tim.karaoke

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** 通知列按鈕：顯示/隱藏、鎖定/解鎖（鎖定後懸浮窗不吃觸控，只能從這裡或 App 解鎖） */
class ActionReceiver : BroadcastReceiver() {
    companion object {
        const val TOGGLE_OVERLAY = "com.tim.lyricfloat.TOGGLE_OVERLAY"
        const val TOGGLE_LOCK = "com.tim.lyricfloat.TOGGLE_LOCK"
    }

    override fun onReceive(context: Context, intent: Intent) {
        val sp = Prefs.get(context)
        val cfg = Config(sp)
        when (intent.action) {
            TOGGLE_OVERLAY -> sp.edit().putBoolean(Prefs.OVERLAY, !cfg.overlay).apply()
            TOGGLE_LOCK -> sp.edit().putBoolean(Prefs.LOCKED, !cfg.locked).apply()
        }
    }
}

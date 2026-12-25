package com.tim.karaoke

import android.content.Context
import android.content.SharedPreferences

/** 所有設定集中在這裡；懸浮窗與服務都監聽 SharedPreferences 變化即時套用。 */
object Prefs {
    const val NAME = "float"   // 跟練歌的 settings 分開，避免設定名稱撞在一起
    const val OVERLAY = "overlay_enabled"
    const val LOCKED = "locked"
    const val BG_COLOR = "bg_color"
    const val BG_ALPHA = "bg_alpha"
    const val TEXT_COLOR = "text_color"
    const val HL_COLOR = "hl_color"
    const val TEXT_SIZE = "text_size"
    const val FULL_TEXT_SIZE = "full_text_size"
    const val WIDTH_PCT = "width_pct"
    const val POS_X = "pos_x"
    const val POS_Y = "pos_y"
    /** 獨立的「願」懸浮按鈕：開關與位置 */
    const val WISH_BTN = "wish_btn"
    const val WISH_X = "wish_x"
    const val WISH_Y = "wish_y"
    const val S2T = "s2t"
    const val ALLOWED_PKGS = "allowed_pkgs"
    const val SEEN_PKGS = "seen_pkgs"
    const val HIDE_PAUSED = "hide_paused"
    const val SHADOW = "shadow"
    const val WORD_MODE = "word_mode"
    /** 唱到的字跳起、放大的強度：0 關、1 小、2 中、3 大（懸浮歌詞與跟唱畫面共用） */
    const val WORD_POP = "word_pop"
    const val BLOCK_KUGOU_AUTOPLAY = "block_kugou_autoplay"

    fun get(c: Context): SharedPreferences =
        c.applicationContext.getSharedPreferences(NAME, Context.MODE_PRIVATE)
}

class Config(val sp: SharedPreferences) {
    val overlay get() = sp.getBoolean(Prefs.OVERLAY, false)
    val locked get() = sp.getBoolean(Prefs.LOCKED, false)
    /** RGB，不含 alpha */
    val bgColor get() = sp.getInt(Prefs.BG_COLOR, 0x000000)
    /** 0..100 (%) */
    val bgAlpha get() = sp.getInt(Prefs.BG_ALPHA, 45)
    val textColor get() = sp.getInt(Prefs.TEXT_COLOR, 0xFFFFFF)
    val hlColor get() = sp.getInt(Prefs.HL_COLOR, 0xFFD54F)
    val textSize get() = sp.getInt(Prefs.TEXT_SIZE, 18)
    val widthPct get() = sp.getInt(Prefs.WIDTH_PCT, 92)
    val posX get() = sp.getInt(Prefs.POS_X, -1)
    val posY get() = sp.getInt(Prefs.POS_Y, -1)
    val s2t get() = sp.getBoolean(Prefs.S2T, true)
    val allowedPkgs: Set<String> get() = sp.getStringSet(Prefs.ALLOWED_PKGS, null) ?: MusicApps.defaultAllowed
    val seenPkgs: Set<String> get() = sp.getStringSet(Prefs.SEEN_PKGS, null) ?: emptySet()

    /** 套件名完全相同，或是其子套件（例：com.kugou.android.lite） */
    fun isAllowed(pkg: String) = allowedPkgs.any { pkg == it || pkg.startsWith("$it.") }

    fun setAllowed(pkg: String, on: Boolean) {
        val set = HashSet(allowedPkgs)
        if (on) set += pkg else set -= pkg
        sp.edit().putStringSet(Prefs.ALLOWED_PKGS, set).apply()
    }

    fun markSeen(pkg: String) {
        if (pkg in seenPkgs) return
        sp.edit().putStringSet(Prefs.SEEN_PKGS, HashSet(seenPkgs) + pkg).apply()
    }
    val hidePaused get() = sp.getBoolean(Prefs.HIDE_PAUSED, false)
    val shadow get() = sp.getBoolean(Prefs.SHADOW, true)
    val wordMode get() = sp.getBoolean(Prefs.WORD_MODE, true)
    val wordPop get() = sp.getInt(Prefs.WORD_POP, 2)
    val blockKugouAutoplay get() = sp.getBoolean(Prefs.BLOCK_KUGOU_AUTOPLAY, true)

    fun offsetFor(songKey: String) = sp.getInt("off_" + songKey.hashCode(), 0)
    fun setOffset(songKey: String, v: Int) = sp.edit().putInt("off_" + songKey.hashCode(), v).apply()

    companion object {
        fun argb(rgb: Int, alphaPct: Int): Int {
            val a = (alphaPct.coerceIn(0, 100) * 255 / 100) shl 24
            return a or (rgb and 0xFFFFFF)
        }
        fun opaque(rgb: Int) = argb(rgb, 100)
    }
}

/** 常見音樂 App。預設全部允許；YouTube（影片）等不在清單內的 App 預設不抓歌詞 */
object MusicApps {
    val known = linkedMapOf(
        "com.kugou.android" to "酷狗音樂",
        "com.google.android.apps.youtube.music" to "YouTube Music",
        "com.netease.cloudmusic" to "網易雲音樂",
        "com.tencent.qqmusic" to "QQ 音樂",
        "com.skysoft.kkbox.android" to "KKBOX",
        "com.spotify.music" to "Spotify",
        "com.apple.android.music" to "Apple Music",
        "cn.kuwo.player" to "酷我音樂",
        "com.sec.android.app.music" to "Samsung Music",
    )
    val defaultAllowed: Set<String> = known.keys
}

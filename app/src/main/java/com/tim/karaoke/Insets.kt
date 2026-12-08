package com.tim.karaoke

import android.view.View
import android.view.WindowInsets

/**
 * Android 15 起 App 強制滿版（edge-to-edge），內容會跑到狀態列、導航列底下。
 * 在原本 padding 上加上系統列＋瀏海＋鍵盤的高度。
 */
fun View.avoidSystemBars() {
    val l = paddingLeft
    val t = paddingTop
    val r = paddingRight
    val b = paddingBottom
    setOnApplyWindowInsetsListener { v, insets ->
        val i = insets.getInsets(
            WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime()
        )
        v.setPadding(l + i.left, t + i.top, r + i.right, b + i.bottom)
        insets
    }
    requestApplyInsets()
}

/**
 * 三星 One UI 的 DeviceDefault 主題即使用 NoActionBar 仍可能留下標題列「練歌」，
 * 而且標題列會把狀態列高度吃掉，導致內容上緣被蓋住。
 * 這裡強制拿掉標題列再放內容，讓 avoidSystemBars() 拿到正確的狀態列高度。
 */
fun android.app.Activity.setContentNoTitle(view: View) {
    try {
        requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
    } catch (_: Exception) {
    }
    setContentView(view)
    actionBar?.hide()
}

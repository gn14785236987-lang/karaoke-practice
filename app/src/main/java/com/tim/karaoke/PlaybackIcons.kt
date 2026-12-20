package com.tim.karaoke

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ImageSpan
import android.widget.TextView

/** 自己畫的白色播放圖示（不用 emoji，避免三星把 ⏸ 畫成黃底方塊） */
enum class MediaIcon { PREV, PLAY, PAUSE, NEXT }

class MediaIconDrawable(private val type: MediaIcon, private val sizePx: Int, color: Int = Color.WHITE) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color; style = Paint.Style.FILL }
    init { setBounds(0, 0, sizePx, sizePx) }
    override fun getIntrinsicWidth() = sizePx
    override fun getIntrinsicHeight() = sizePx
    override fun draw(c: Canvas) {
        val b = bounds
        val s = b.width().toFloat()
        val l = b.left.toFloat(); val t = b.top.toFloat()
        fun tri(x0: Float, x1: Float) = Path().apply {   // x0 = 底邊、x1 = 尖端
            moveTo(l + x0 * s, t + 0.18f * s); lineTo(l + x1 * s, t + 0.5f * s); lineTo(l + x0 * s, t + 0.82f * s); close()
        }
        when (type) {
            MediaIcon.PLAY -> c.drawPath(tri(0.25f, 0.82f), paint)
            MediaIcon.PAUSE -> {
                c.drawRoundRect(l + 0.24f * s, t + 0.18f * s, l + 0.42f * s, t + 0.82f * s, 0.04f * s, 0.04f * s, paint)
                c.drawRoundRect(l + 0.58f * s, t + 0.18f * s, l + 0.76f * s, t + 0.82f * s, 0.04f * s, 0.04f * s, paint)
            }
            MediaIcon.NEXT -> {
                c.drawPath(tri(0.18f, 0.68f), paint)
                c.drawRect(l + 0.70f * s, t + 0.18f * s, l + 0.82f * s, t + 0.82f * s, paint)
            }
            MediaIcon.PREV -> {
                c.drawRect(l + 0.18f * s, t + 0.18f * s, l + 0.30f * s, t + 0.82f * s, paint)
                c.drawPath(tri(0.82f, 0.32f), paint)
            }
        }
    }
    override fun setAlpha(a: Int) { paint.alpha = a }
    override fun setColorFilter(cf: ColorFilter?) { paint.colorFilter = cf }
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT
}

/** 把 TextView 的內容換成圖示（大小跟著字級） */
internal fun TextView.setMediaIcon(type: MediaIcon, color: Int = Color.WHITE) {
    val key = type to color
    if (tag == key) return
    tag = key
    val px = (textSize * 1.15f).toInt().coerceAtLeast(8)
    text = SpannableString(" ").apply {
        setSpan(ImageSpan(MediaIconDrawable(type, px, color), ImageSpan.ALIGN_BOTTOM), 0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }
    contentDescription = when (type) { MediaIcon.PREV -> "上一首"; MediaIcon.NEXT -> "下一首"; MediaIcon.PLAY -> "播放"; MediaIcon.PAUSE -> "暫停" }
}

internal fun TextView.showPlaybackState(playing: Boolean, color: Int = Color.WHITE) = setMediaIcon(if (playing) MediaIcon.PAUSE else MediaIcon.PLAY, color)

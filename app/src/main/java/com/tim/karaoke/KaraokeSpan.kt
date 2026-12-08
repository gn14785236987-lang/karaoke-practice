package com.tim.karaoke

import android.graphics.LinearGradient
import android.graphics.Shader
import android.text.SpannableString
import android.text.Spanned
import android.text.TextPaint
import android.text.style.CharacterStyle
import android.text.style.ForegroundColorSpan
import android.text.style.UpdateAppearance
import android.widget.TextView

/** 一個字（或一段）由左到右漸層填色：x0~x1 是這段文字在 TextView 版面裡的水平位置，p 是填滿比例 */
class WipeSpan(
    private val x0: Float, private val x1: Float, private val p: Float,
    private val fill: Int, private val base: Int,
) : CharacterStyle(), UpdateAppearance {
    override fun updateDrawState(tp: TextPaint) {
        // 填色邊緣留一點柔和過渡（約字寬 8%），看起來像 KTV 的掃過效果
        val edge = 0.08f
        val a = (p - edge / 2).coerceIn(0f, 1f)
        val b = (p + edge / 2).coerceIn(0f, 1f)
        tp.shader = LinearGradient(
            x0, 0f, x1, 0f,
            intArrayOf(fill, fill, base, base), floatArrayOf(0f, a, b, 1f), Shader.TileMode.CLAMP
        )
    }
}

object Karaoke {
    /**
     * 產生目前這句的逐字填色文字。
     * tv：顯示這句的 TextView（已排版過同樣文字時，用它的版面算每個字的位置做漸層；否則退回整字變色）
     * lineEndMs：沒有逐字時間的歌詞，整句用到下一句開始的時間來填色
     */
    fun span(line: LyricLine, pos: Long, fill: Int, base: Int, tv: TextView?, lineEndMs: Long): CharSequence {
        val text = line.text
        val ss = SpannableString(text)
        if (text.isEmpty()) return ss
        val layout = tv?.layout?.takeIf { tv.text?.toString() == text }
        fun xAt(off: Int): Float {
            val l = layout!!
            return if (off >= text.length) l.getLineRight(l.getLineForOffset(text.length - 1))
            else l.getPrimaryHorizontal(off)
        }
        fun wipe(from: Int, to: Int, p: Float) {
            if (p <= 0f) return
            if (p >= 1f) { ss.setSpan(ForegroundColorSpan(fill), from, to, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE); return }
            if (layout != null && layout.getLineForOffset(from) == layout.getLineForOffset((to - 1).coerceAtLeast(from))) {
                val x0 = xAt(from); val x1 = xAt(to)
                if (x1 > x0 + 1) { ss.setSpan(WipeSpan(x0, x1, p, fill, base), from, to, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE); return }
            }
            if (p >= 0.5f) ss.setSpan(ForegroundColorSpan(fill), from, to, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        if (line.words.isNotEmpty()) {
            for (w in line.words) {
                if (w.startMs > pos) break
                val p = if (w.durMs <= 0) 1f else ((pos - w.startMs).toFloat() / w.durMs).coerceIn(0f, 1f)
                wipe(w.from, w.to.coerceAtMost(text.length), p)
            }
        } else {
            // 逐行歌詞：整句一起由左到右掃過（多行時一行一行掃）
            val dur = (lineEndMs - line.timeMs).coerceIn(1000, 10_000)
            val p = ((pos - line.timeMs).toFloat() / dur).coerceIn(0f, 1f)
            if (layout == null || layout.lineCount <= 1) wipe(0, text.length, p)
            else {
                val n = layout.lineCount
                for (li in 0 until n) {
                    val lp = (p * n - li).coerceIn(0f, 1f)
                    wipe(layout.getLineStart(li), layout.getLineEnd(li), lp)
                }
            }
        }
        return ss
    }
}

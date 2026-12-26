package com.tim.karaoke

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Shader
import android.os.SystemClock
import android.text.TextPaint
import android.widget.TextView

/** 逐字動畫的時間計算（純邏輯，不碰 Android，可單元測試） */
object WordPop {
    /** 一個字：text 的 [from, to)，從 startMs 唱到 startMs+durMs；pop＝要不要跳動 */
    class Seg(val from: Int, val to: Int, val startMs: Long, val durMs: Long, val pop: Boolean)

    private const val ATTACK = 90f    // 唱到時彈起來
    private const val SETTLE = 180f   // 從最高點落到「正在唱」的大小
    private const val RELEASE = 160f  // 唱完回到原本大小
    private const val HOLD = 0.35f    // 長音期間維持的放大比例

    /** 強度設定 0～3（關／小／中／大）→ 最大放大比例與跳起高度（字級的倍數） */
    fun scaleOf(level: Int) = floatArrayOf(0f, 0.15f, 0.28f, 0.42f)[level.coerceIn(0, 3)]
    fun liftOf(level: Int) = floatArrayOf(0f, 0.08f, 0.15f, 0.22f)[level.coerceIn(0, 3)]

    private fun sung(t: Float): Float = when {
        t <= 0f -> 0f
        t < ATTACK -> 1f - (1f - t / ATTACK).let { it * it }
        t < ATTACK + SETTLE -> 1f - (1f - HOLD) * (t - ATTACK) / SETTLE
        else -> HOLD
    }

    /** 跳動量 0～1。只由播放位置決定，所以暫停會停住、拖進度不會亂 */
    fun amount(pos: Long, startMs: Long, durMs: Long): Float {
        val t = (pos - startMs).toFloat()
        val end = maxOf(durMs.toFloat(), ATTACK)
        return if (t <= end) sung(t) else sung(end) * (1f - (t - end) / RELEASE).coerceAtLeast(0f)
    }

    fun progress(pos: Long, startMs: Long, durMs: Long): Float = when {
        pos < startMs -> 0f
        durMs <= 0 -> 1f
        else -> ((pos - startMs).toFloat() / durMs).coerceIn(0f, 1f)
    }

    private fun isCjk(c: Char) = c in '\u3040'..'\u30FF' || c in '\u3400'..'\u9FFF' || c in '\uAC00'..'\uD7AF' || c in '\uF900'..'\uFAFF'

    /**
     * 把一句拆成要分開畫的字。lineOf：字元在第幾行（自動換行）；lineCount：總行數。
     * 有逐字時間：一個 Word 一段；一個 Word 有好幾個中文字、或跨行時再依字數均分時間。
     * 沒有逐字時間：一行一段，整句時間均分給每行，只填色、不跳（沒有每個字的時間，跳了也對不上）。
     */
    fun segments(line: LyricLine, endMs: Long, lineCount: Int, lineOf: (Int) -> Int): List<Seg> {
        val n = line.text.length
        val out = ArrayList<Seg>()
        if (n == 0) return out
        if (line.words.isEmpty()) {
            val dur = (endMs - line.timeMs).coerceIn(1000, 10_000)
            val rows = lineCount.coerceAtLeast(1)
            var from = 0
            for (i in 1..n) if (i == n || lineOf(i) != lineOf(from)) {
                out += Seg(from, i, line.timeMs + dur * lineOf(from) / rows, dur / rows, false)
                from = i
            }
            return out
        }
        // 沒有時間的字：到 start 就變色；跨行要拆開，每段只能畫在自己那一行
        fun untimed(a: Int, b: Int, start: Long) {
            var from = a
            for (i in a + 1..b) if (i == b || lineOf(i) != lineOf(from)) { out += Seg(from, i, start, 0, false); from = i }
        }
        var done = 0
        for (w in line.words) {
            val a = w.from.coerceIn(done, n); val b = w.to.coerceIn(a, n)
            if (a > done) untimed(done, a, w.startMs)   // 沒有時間的空隙字，跟著下一個字變色
            if (b == a) continue
            var from = a
            for (i in a + 1..b) if (i == b || isCjk(line.text[i]) || isCjk(line.text[i - 1]) || lineOf(i) != lineOf(from)) {
                out += Seg(from, i, w.startMs + w.durMs * (from - a) / (b - a), w.durMs * (i - from) / (b - a), true)
                from = i
            }
            done = b
        }
        if (done < n) untimed(done, n, line.words.last().let { it.startMs + it.durMs })
        return out
    }
}

/**
 * 卡拉 OK 歌詞：逐字由左到右填色，唱到的字跳起、放大。
 * 文字排版仍交給 TextView，只有繪製自己來：放大不會推擠旁邊的字、不會讓整句抖動，也不用每一幀重新 setText 排版。
 * 懸浮歌詞與跟唱畫面共用。showPlain() 就是一般文字。
 */
class KaraokeTextView(context: Context) : TextView(context) {
    private class Glyph(val seg: WordPop.Seg, val end: Int, val x0: Float, val x1: Float, val baseline: Float, val cy: Float)

    private var line: LyricLine? = null
    private var endMs = 0L
    private var pos = 0L
    private var posAt = 0L
    private var fill = 0
    private var base = 0
    private var level = 0
    private var running = false
    private var glyphs: List<Glyph>? = null
    private val tp = TextPaint()
    /** 唱過的字的同色柔光不透明度 0～1；0＝不畫（懸浮歌詞保留自己的陰影設定） */
    var glow = 0f
        set(v) { if (field != v) { field = v; invalidate() } }

    /**
     * running：呼叫端更新得比較慢（懸浮窗每 50ms）時設 true，跳動期間會自己補畫中間的幀；
     * 每幀都會呼叫的畫面、或暫停時設 false。
     */
    fun showLine(l: LyricLine, endMs: Long, pos: Long, fill: Int, base: Int, level: Int, running: Boolean) {
        if (line == l && this.endMs == endMs && this.pos == pos && this.fill == fill && this.base == base &&
            this.level == level && this.running == running && !running) return
        if (line != l || this.endMs != endMs) glyphs = null
        line = l; this.endMs = endMs; this.pos = pos; posAt = SystemClock.uptimeMillis()
        this.fill = fill; this.base = base; this.level = level; this.running = running
        if (text.toString() != l.text) text = l.text
        invalidate()
    }

    fun showPlain(t: CharSequence) {
        val was = line != null
        line = null; glyphs = null
        if (text !== t && (t !is String || text.toString() != t)) text = t
        if (was) invalidate()
    }

    override fun onTextChanged(t: CharSequence?, start: Int, before: Int, after: Int) {
        super.onTextChanged(t, start, before, after)
        glyphs = null
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        glyphs = null
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        glyphs = null
        super.onLayout(changed, l, t, r, b)
    }

    /** 每個字的位置只在排版改變時算一次 */
    private fun measureGlyphs(l: LyricLine, lay: android.text.Layout): List<Glyph> {
        val out = ArrayList<Glyph>()
        val n = l.text.length
        val rows = minOf(lay.lineCount, maxLines)
        for (s in WordPop.segments(l, endMs, lay.lineCount) { lay.getLineForOffset(it.coerceAtMost(n - 1)) }) {
            val row = lay.getLineForOffset(s.from)
            if (row >= rows) break
            // 超過行數被「…」截掉的字不畫（「…」在 onDraw 補）
            val cut = if (lay.getEllipsisCount(row) > 0) lay.getLineStart(row) + lay.getEllipsisStart(row) else n
            if (s.from >= cut) continue
            val to = minOf(s.to, cut)
            val x1 = if (to >= lay.getLineEnd(row)) lay.getLineRight(row) else lay.getPrimaryHorizontal(to)
            val baseline = lay.getLineBaseline(row).toFloat()
            out += Glyph(s, to, lay.getPrimaryHorizontal(s.from), x1, baseline, baseline - textSize * 0.36f)
        }
        return out
    }

    override fun onDraw(c: Canvas) {
        val l = line
        val lay = layout
        if (l == null || lay == null || lay.text.length != l.text.length) { super.onDraw(c); return }
        val gs = glyphs ?: measureGlyphs(l, lay).also { glyphs = it }
        // 呼叫端兩次更新之間用經過的時間推算；最多推 100ms，停止更新就不會自己一直跑下去
        val now = pos + if (running) (SystemClock.uptimeMillis() - posAt).coerceIn(0, 100) else 0
        tp.set(paint)
        c.save()
        c.translate(totalPaddingLeft.toFloat(), totalPaddingTop.toFloat())
        val maxScale = WordPop.scaleOf(level); val maxLift = WordPop.liftOf(level) * textSize
        var moving = false
        // 兩輪：先畫沒在跳的字，再畫跳起來的，放大的字才會疊在鄰字上面
        for (popping in 0..1) for (g in gs) {
            val s = g.seg
            val a = if (level > 0 && s.pop) WordPop.amount(now, s.startMs, s.durMs) else 0f
            if ((a > 0f) != (popping == 1)) continue
            val p = WordPop.progress(now, s.startMs, s.durMs)
            if (glow > 0f) {
                // 光暈跟著這個字唱到的比例亮起來
                val ga = (glow * p * 255).toInt()
                if (ga > 0) tp.setShadowLayer(textSize * GLOW_RADIUS, 0f, 0f, (fill and 0x00FFFFFF) or (ga shl 24)) else tp.clearShadowLayer()
            }
            tp.shader = null
            when {
                p <= 0f -> tp.color = base
                p >= 1f -> tp.color = fill
                else -> {
                    // 填色邊緣留約 8% 字寬的柔和過渡
                    tp.color = fill
                    if (g.x1 > g.x0 + 1) tp.shader = LinearGradient(
                        g.x0, 0f, g.x1, 0f, intArrayOf(fill, fill, base, base),
                        floatArrayOf(0f, (p - 0.04f).coerceIn(0f, 1f), (p + 0.04f).coerceIn(0f, 1f), 1f), Shader.TileMode.CLAMP
                    ) else if (p < 0.5f) tp.color = base
                }
            }
            if (a > 0f) {
                moving = true
                c.save()
                c.translate(0f, -maxLift * a)
                val k = 1f + maxScale * a
                c.scale(k, k, (g.x0 + g.x1) / 2f, g.cy)
                c.drawText(l.text, s.from, g.end, g.x0, g.baseline, tp)
                c.restore()
            } else c.drawText(l.text, s.from, g.end, g.x0, g.baseline, tp)
        }
        tp.shader = null
        for (row in 0 until minOf(lay.lineCount, maxLines)) if (lay.getEllipsisCount(row) > 0) {
            tp.color = base
            c.drawText("…", lay.getPrimaryHorizontal(lay.getLineStart(row) + lay.getEllipsisStart(row)), lay.getLineBaseline(row).toFloat(), tp)
        }
        c.restore()
        // 懸浮窗：只有字正在跳時才補幀（約 40 fps），其餘時間照呼叫端的節奏，省電
        if (running && moving) postInvalidateDelayed(25)
    }

    companion object {
        /** 柔光範圍（字級的倍數） */
        private const val GLOW_RADIUS = 0.28f
    }
}

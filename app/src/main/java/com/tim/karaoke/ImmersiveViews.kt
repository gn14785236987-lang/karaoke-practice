package com.tim.karaoke

import android.animation.ObjectAnimator
import android.animation.PropertyValuesHolder
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.view.MotionEvent
import android.view.View
import android.view.animation.AccelerateDecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.TextView

/**
 * 沉浸式介面的背景：封面圖＋由上而下加深的底色。
 * 上區看得出是哪張專輯、中區壓暗讓歌詞突出、下區漸漸變深黑讓按鈕突出。
 * 每次換圖只合成一張小圖（之後放大），平常重畫幾乎不花時間；換圖時新舊兩張交疊淡入。
 */
class BackdropView(ctx: Context) : View(ctx) {
    private var cover: Bitmap? = null
    private var theme = CoverTheme.DEFAULT
    private var now: Bitmap? = null
    private var old: Bitmap? = null
    private var fade = 1f
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
    private val area = Rect()

    /** 換成新的封面與配色；之後用 setFade(0→1) 推進淡入 */
    fun change(c: Bitmap?, t: CoverTheme) {
        // 上一次淡入還沒完就又換歌：從目前看到的樣子接著淡入，不會跳一下
        old = if (width > 0 && now != null) snapshot() else null
        cover = c; theme = t
        now = if (width > 0) compose() else null
        fade = if (old == null) 1f else 0f
        invalidate()
    }

    fun setFade(f: Float) {
        if (old == null) return
        fade = f
        if (f >= 1f) old = null
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        area.set(0, 0, w, h); old = null; fade = 1f
        now = if (w > 0 && h > 0) compose() else null
    }

    override fun onDraw(c: Canvas) = blend(c, area)

    private fun blend(c: Canvas, dst: Rect) {
        old?.let { paint.alpha = 255; c.drawBitmap(it, null, dst, paint) }
        now?.let { paint.alpha = if (old == null) 255 else (fade * 255).toInt(); c.drawBitmap(it, null, dst, paint) }
    }

    private fun blank() = Bitmap.createBitmap((width / SCALE).coerceAtLeast(1), (height / SCALE).coerceAtLeast(1), Bitmap.Config.ARGB_8888)

    private fun snapshot() = blank().also { blend(Canvas(it), Rect(0, 0, it.width, it.height)) }

    private fun compose(): Bitmap {
        val out = blank(); val c = Canvas(out)
        val w = out.width.toFloat(); val h = out.height.toFloat()
        val img = cover
        c.drawColor(theme.bgMid)
        img?.let {
            val k = maxOf(w / it.width, h / it.height)
            val iw = it.width * k; val ih = it.height * k
            c.drawBitmap(it, null, RectF((w - iw) / 2, (h - ih) / 2, (w + iw) / 2, (h + ih) / 2), Paint(Paint.FILTER_BITMAP_FLAG))
        }
        fun a(rgb: Int, alpha: Float) = (rgb and 0x00FFFFFF) or ((if (img == null) 255 else (alpha * 255).toInt()) shl 24)
        c.drawRect(0f, 0f, w, h, Paint(Paint.DITHER_FLAG).apply {
            shader = LinearGradient(0f, 0f, 0f, h,
                intArrayOf(a(theme.bgTop, theme.scrimTop), a(theme.bgTop, theme.scrimTop), a(theme.bgMid, theme.scrimMid),
                    a(theme.bgMid, theme.scrimMid), a(theme.bgBottom, 0.95f), a(theme.bgBottom, 1f)),
                STOPS, Shader.TileMode.CLAMP)
        })
        return out
    }

    private companion object {
        const val SCALE = 3
        val STOPS = floatArrayOf(0f, 0.26f, 0.42f, 0.64f, 0.84f, 1f)
    }
}

/** 三處同色柔光的強度，以播放鈕為基準：唱過的字 30%、進度條 15%（維護者指定） */
object Glow {
    /** 播放鈕光暈最亮處的不透明度（0～255），20% */
    const val BUTTON = 51
    /** 字的筆畫細，模糊後字緣平均只剩約 36%；先除回來，看到的才是按鈕的 30% */
    const val LYRIC = BUTTON / 255f * 0.30f / 0.36f
    const val PROGRESS = BUTTON * 15 / 100
}

/** 播放鈕外圈的柔光：從按鈕邊緣的 20% 不透明度往外淡到 0 */
private class GlowView(ctx: Context) : View(ctx) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG)
    var color = 0
        set(v) { if (field != v) { field = v; rebuild(); invalidate() } }

    private fun rebuild() {
        val r = minOf(width, height) / 2f
        if (r <= 0f) return
        fun a(alpha: Int) = (color and 0x00FFFFFF) or (alpha shl 24)
        val edge = 1f / PlayButtonCell.GLOW
        paint.shader = RadialGradient(width / 2f, height / 2f, r,
            intArrayOf(a(Glow.BUTTON), a(Glow.BUTTON), a(Glow.BUTTON * 2 / 5), a(0)), floatArrayOf(0f, edge, (edge + 1f) / 2f, 1f), Shader.TileMode.CLAMP)
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) = rebuild()

    override fun onDraw(c: Canvas) {
        if (paint.shader != null) c.drawCircle(width / 2f, height / 2f, minOf(width, height) / 2f, paint)
    }
}

/** 播放鈕本體：由左上到右下的微弱漸層 */
private class PlayDisc : android.graphics.drawable.Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG)
    var color = 0
        set(v) { if (field != v) { field = v; rebuild(); invalidateSelf() } }

    private fun rebuild() {
        val b = bounds
        if (b.isEmpty) return
        paint.shader = LinearGradient(b.left.toFloat(), b.top.toFloat(), b.right.toFloat(), b.bottom.toFloat(),
            CoverColors.mix(color, -1, 0.16f), CoverColors.mix(color, 0xFF000000.toInt(), 0.12f), Shader.TileMode.CLAMP)
    }

    override fun onBoundsChange(b: Rect) = rebuild()
    override fun draw(c: Canvas) {
        val b = bounds
        c.drawCircle(b.exactCenterX(), b.exactCenterY(), minOf(b.width(), b.height()) / 2f, paint)
    }
    override fun setAlpha(a: Int) { paint.alpha = a }
    override fun setColorFilter(f: android.graphics.ColorFilter?) { paint.colorFilter = f }
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = android.graphics.PixelFormat.TRANSLUCENT
}

/** 播放鈕＋光暈。播放中光暈緩慢呼吸，暫停就停；按下去縮一點、放開彈回來。經典介面只剩圖示 */
@SuppressLint("ViewConstructor", "ClickableViewAccessibility")
class PlayButtonCell(ctx: Context, private val button: TextView) : FrameLayout(ctx) {
    private val glow = GlowView(ctx)
    private val disc = PlayDisc()
    private var breathing = false
    private var modern = false
    private val breath = ObjectAnimator.ofPropertyValuesHolder(glow,
        PropertyValuesHolder.ofFloat(SCALE_X, REST, 1f), PropertyValuesHolder.ofFloat(SCALE_Y, REST, 1f),
        PropertyValuesHolder.ofFloat(ALPHA, 0.6f, 1f),
    ).apply {
        duration = 1900; repeatCount = ValueAnimator.INFINITE; repeatMode = ValueAnimator.REVERSE
        interpolator = AccelerateDecelerateInterpolator()
    }

    init {
        addView(glow, LayoutParams(-1, -1))
        addView(button)
        rest(0)
        button.setOnTouchListener { v, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> v.animate().scaleX(0.92f).scaleY(0.92f).setDuration(80).setInterpolator(null).start()
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                    v.animate().scaleX(1f).scaleY(1f).setDuration(280).setInterpolator(OvershootInterpolator(3f)).start()
            }
            false   // 點擊照常交給 onClick
        }
    }

    /** size：按鈕直徑；經典介面不畫圓底與光暈 */
    fun style(modern: Boolean, size: Int) {
        this.modern = modern
        glow.visibility = if (modern) VISIBLE else GONE
        button.background = if (modern) disc else null
        button.layoutParams = if (modern) LayoutParams(size, size, android.view.Gravity.CENTER) else LayoutParams(-1, -2)
        if (!modern) breathe(false)
    }

    fun tint(accent: Int) { glow.color = accent; disc.color = accent }

    fun breathe(on: Boolean) {
        val want = on && modern
        if (want == breathing) return
        breathing = want
        if (want) { glow.animate().cancel(); breath.start() } else { breath.cancel(); rest(300) }
    }

    private fun rest(ms: Long) {
        if (ms == 0L) { glow.scaleX = REST; glow.scaleY = REST; glow.alpha = 0.6f }
        else glow.animate().scaleX(REST).scaleY(REST).alpha(0.6f).setDuration(ms).start()
    }

    companion object {
        /** 光暈直徑是按鈕的幾倍 */
        const val GLOW = 1.45f
        private const val REST = 0.88f
    }
}

/** 進度條：走過的部分帶一點柔光；圓點可縮小，但元件大小（觸控範圍）不變 */
class GlowSeekBar(ctx: Context) : android.widget.SeekBar(ctx) {
    private class Thumb(d: android.graphics.drawable.Drawable) : android.graphics.drawable.DrawableWrapper(d) {
        var k = 1f
            set(v) { field = v; invalidateSelf() }
        override fun draw(c: Canvas) {
            val s = c.save()
            c.scale(k, k, bounds.exactCenterX(), bounds.exactCenterY())
            super.draw(c)
            c.restoreToCount(s)
        }
    }

    private val dot = thumb?.let { Thumb(it) }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG)
    private val band = Paint(Paint.DITHER_FLAG)
    private val reach = 9 * resources.displayMetrics.density

    init {
        val off = thumbOffset
        if (dot != null) { thumb = dot; thumbOffset = off }
    }

    /** 圓點的大小比例 */
    var dotScale: Float
        get() = dot?.k ?: 1f
        set(v) { dot?.k = v }

    /** 柔光顏色；0＝不畫 */
    var glowColor = 0
        set(v) { if (field != v) { field = v; paint.shader = null; invalidate() } }

    override fun onDraw(c: Canvas) {
        val x0 = paddingLeft.toFloat()
        val x1 = x0 + (width - paddingLeft - paddingRight) * progress / max.coerceAtLeast(1)
        if (glowColor != 0 && x1 > x0) {
            // 中段上下漸淡，兩端各接半圈，頭尾才不會硬切
            if (paint.shader == null) {
                val rgb = glowColor and 0x00FFFFFF
                val a = rgb or (Glow.PROGRESS shl 24); val b = rgb or ((Glow.PROGRESS / 2) shl 24)
                paint.shader = RadialGradient(0f, 0f, reach, intArrayOf(a, b, rgb), floatArrayOf(0f, 0.45f, 1f), Shader.TileMode.CLAMP)
                band.shader = LinearGradient(0f, -reach, 0f, reach, intArrayOf(rgb, b, a, b, rgb),
                    floatArrayOf(0f, 0.275f, 0.5f, 0.725f, 1f), Shader.TileMode.CLAMP)
            }
            val s = c.save()
            c.translate(x0, paddingTop + (height - paddingTop - paddingBottom) / 2f)
            c.drawRect(-reach, -reach, 0f, reach, paint)
            c.drawRect(0f, -reach, x1 - x0, reach, band)
            c.translate(x1 - x0, 0f)
            c.drawRect(0f, -reach, reach, reach, paint)
            c.restoreToCount(s)
        }
        super.onDraw(c)
    }
}

/** 細線圖示：同一個線寬、圓頭，底部功能列與設定齒輪共用 */
class LineIcon(private val kind: Kind, private val sizePx: Int, color: Int) : android.graphics.drawable.Drawable() {
    enum class Kind { TEXT_SIZE, TIMING, MIC, MIC_OFF, SETTINGS }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 1.5f; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
        this.color = color
    }
    private val path = android.graphics.Path()

    init { setBounds(0, 0, sizePx, sizePx); build() }

    fun tint(c: Int) { if (paint.color != c) { paint.color = c; invalidateSelf() } }

    /** 畫在 24×24 的格子上 */
    private fun build() = path.run {
        fun line(x0: Float, y0: Float, x1: Float, y1: Float) { moveTo(x0, y0); lineTo(x1, y1) }
        when (kind) {
            Kind.TEXT_SIZE -> {   // 大 T、小 T
                line(3f, 5.5f, 14f, 5.5f); line(8.5f, 5.5f, 8.5f, 19f)
                line(14f, 11.5f, 21f, 11.5f); line(17.5f, 11.5f, 17.5f, 19f)
            }
            Kind.TIMING -> {      // 時鐘
                addCircle(12f, 12f, 8.5f, android.graphics.Path.Direction.CW)
                moveTo(12f, 7.5f); lineTo(12f, 12f); lineTo(15.2f, 14f)
            }
            Kind.MIC, Kind.MIC_OFF -> {
                addRoundRect(9f, 3f, 15f, 14f, 3f, 3f, android.graphics.Path.Direction.CW)
                addArc(5.5f, 5f, 18.5f, 17.5f, 0f, 180f)
                line(12f, 17.5f, 12f, 21f)
                if (kind == Kind.MIC_OFF) line(4f, 3.5f, 20f, 20.5f)
            }
            Kind.SETTINGS -> {    // 八齒齒輪外框＋中心圓
                val teeth = 8; val step = 2 * Math.PI / teeth
                for (i in 0 until teeth) for ((off, r) in listOf(-0.30 to 7.0, -0.19 to 9.3, 0.19 to 9.3, 0.30 to 7.0)) {
                    val a = (i + off) * step
                    val x = (12 + r * Math.cos(a)).toFloat(); val y = (12 + r * Math.sin(a)).toFloat()
                    if (isEmpty) moveTo(x, y) else lineTo(x, y)
                }
                close()
                addCircle(12f, 12f, 3f, android.graphics.Path.Direction.CW)
            }
        }
    }

    override fun getIntrinsicWidth() = sizePx
    override fun getIntrinsicHeight() = sizePx
    override fun draw(c: Canvas) {
        val s = c.save()
        c.translate(bounds.left.toFloat(), bounds.top.toFloat())
        c.scale(bounds.width() / 24f, bounds.height() / 24f)
        c.drawPath(path, paint)
        c.restoreToCount(s)
    }
    override fun setAlpha(a: Int) { paint.alpha = a }
    override fun setColorFilter(f: android.graphics.ColorFilter?) { paint.colorFilter = f }
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = android.graphics.PixelFormat.TRANSLUCENT
}

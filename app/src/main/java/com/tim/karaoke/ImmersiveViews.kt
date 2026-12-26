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
            intArrayOf(a(51), a(51), a(20), a(0)), floatArrayOf(0f, edge, (edge + 1f) / 2f, 1f), Shader.TileMode.CLAMP)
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

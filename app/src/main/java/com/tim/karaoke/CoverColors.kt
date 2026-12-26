package com.tim.karaoke

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

/** 跟唱畫面（沉浸式）的一組配色。強調色以外的元件一律用不同透明度的白色，不放在這裡 */
data class CoverTheme(
    /** 背景三區的底色：上（標題、音準線）、中（歌詞）、下（操作按鈕） */
    val bgTop: Int, val bgMid: Int, val bgBottom: Int,
    /** 強調色：當前歌詞、播放鈕與光暈、進度條、音準指示線、麥克風啟用 */
    val accent: Int,
    /** 畫在強調色上的圖示 */
    val onAccent: Int,
    /** 底色蓋住封面圖的不透明度（上區、中區）；封面越亮蓋越多，字才看得清楚 */
    val scrimTop: Float, val scrimMid: Float,
) {
    /** 往另一組配色過渡，f 0～1 */
    fun towards(o: CoverTheme, f: Float) = CoverTheme(
        CoverColors.mix(bgTop, o.bgTop, f), CoverColors.mix(bgMid, o.bgMid, f), CoverColors.mix(bgBottom, o.bgBottom, f),
        CoverColors.mix(accent, o.accent, f), CoverColors.mix(onAccent, o.onAccent, f),
        scrimTop + (o.scrimTop - scrimTop) * f, scrimMid + (o.scrimMid - scrimMid) * f,
    )

    companion object {
        /** 沒有封面時的原本配色（深藍＋薄荷綠） */
        val DEFAULT = CoverTheme(
            bgTop = 0xFF0A1329.toInt(), bgMid = 0xFF14233C.toInt(), bgBottom = 0xFF05070D.toInt(),
            accent = CoverColors.MINT, onAccent = 0xFF092137.toInt(), scrimTop = 0.6f, scrimMid = 0.8f,
        )
    }
}

/** 從封面像素挑主色並產生配色（純邏輯，不碰 Android，可單元測試） */
object CoverColors {
    // 強調色固定用這六個：亮度、飽和度相近，任何專輯都不會太刺眼（維護者指定的色系）
    const val MINT = 0xFF72F1CA.toInt()        // 黑白灰 → 薄荷綠
    const val ICE = 0xFF8CCBFA.toInt()         // 藍、青 → 冰晶藍
    const val LAVENDER = 0xFFC2A8FA.toInt()    // 紫 → 薰衣草紫
    const val CORAL = 0xFFFA9A9E.toInt()       // 紅、桃紅 → 珊瑚粉
    const val CHAMPAGNE = 0xFFEBCB90.toInt()   // 棕、橘、黃 → 香檳金
    const val EMERALD = 0xFF66DB9E.toInt()     // 綠 → 翡翠綠

    /** 主色相 → 強調色；null＝黑白灰 */
    fun accentFor(hue: Float?): Int = when {
        hue == null -> MINT
        hue < 14f || hue >= 318f -> CORAL
        hue < 68f -> CHAMPAGNE
        hue < 168f -> EMERALD
        hue < 252f -> ICE
        else -> LAVENDER
    }

    private const val BINS = 24
    /** 平均彩度低於這個值視為黑白封面 */
    private const val MIN_CHROMA = 0.025f
    /** 強調色對歌詞區背景的最低對比（WCAG 一般文字 4.5:1） */
    const val MIN_CONTRAST = 4.5
    /** 白字對上區背景的最低對比；上區還有半透明白字，所以抓高一點 */
    const val TOP_CONTRAST = 7.0

    private fun r(c: Int) = (c shr 16) and 0xFF
    private fun g(c: Int) = (c shr 8) and 0xFF
    private fun b(c: Int) = c and 0xFF
    private fun rgb(r: Int, g: Int, b: Int) = (0xFF shl 24) or (r shl 16) or (g shl 8) or b

    /** h 0～360、s/l 0～1 */
    fun hsl(h: Float, s: Float, l: Float): Int {
        val a = s * min(l, 1 - l)
        fun f(n: Int): Int {
            val k = (n + h / 30f) % 12f
            return ((l - a * max(-1f, min(min(k - 3f, 9f - k), 1f))) * 255f + 0.5f).toInt().coerceIn(0, 255)
        }
        return rgb(f(0), f(8), f(4))
    }

    fun hueOf(c: Int): Float {
        val r = r(c); val g = g(c); val b = b(c)
        val mx = maxOf(r, g, b); val d = (mx - minOf(r, g, b)).toFloat()
        if (d == 0f) return 0f
        val h = when (mx) {
            r -> (g - b) / d
            g -> (b - r) / d + 2f
            else -> (r - g) / d + 4f
        } * 60f
        return (h + 360f) % 360f
    }

    fun luminance(c: Int): Double {
        fun lin(v: Int): Double { val x = v / 255.0; return if (x <= 0.04045) x / 12.92 else ((x + 0.055) / 1.055).pow(2.4) }
        return 0.2126 * lin(r(c)) + 0.7152 * lin(g(c)) + 0.0722 * lin(b(c))
    }

    fun contrast(a: Int, b: Int): Double {
        val x = luminance(a); val y = luminance(b)
        return (max(x, y) + 0.05) / (min(x, y) + 0.05)
    }

    fun mix(under: Int, over: Int, alpha: Float): Int {
        fun m(a: Int, b: Int) = (a + (b - a) * alpha + 0.5f).toInt().coerceIn(0, 255)
        return rgb(m(r(under), r(over)), m(g(under), g(over)), m(b(under), b(over)))
    }

    /** 兩色看起來是否分得開（用來避免唱到的字和歌詞底色太像） */
    fun distinct(a: Int, b: Int) = abs(r(a) - r(b)) + abs(g(a) - g(b)) + abs(b(a) - b(b)) >= 110

    /** 最有代表性的色相；黑白封面回傳 null */
    fun mainHue(pixels: IntArray): Float? {
        if (pixels.isEmpty()) return null
        val w = FloatArray(BINS); val x = FloatArray(BINS); val y = FloatArray(BINS)
        var total = 0f
        for (p in pixels) {
            val mx = maxOf(r(p), g(p), b(p)); val mn = minOf(r(p), g(p), b(p))
            // 以彩度加權：大片但灰暗的底色不會蓋過真正有顏色的部分；近黑、近灰的雜訊不算
            val chroma = (mx - mn) / 255f
            if (mx < 32 || chroma < 0.08f) continue
            val h = hueOf(p)
            val i = (h / 360f * BINS).toInt().coerceIn(0, BINS - 1)
            val rad = h / 180f * PI.toFloat()
            w[i] += chroma; x[i] += chroma * cos(rad); y[i] += chroma * sin(rad)
            total += chroma
        }
        if (total / pixels.size < MIN_CHROMA) return null
        // 連同左右鄰格一起比，避免同一個顏色剛好被切成兩格而輸掉
        fun around(a: FloatArray, i: Int) = a[(i + BINS - 1) % BINS] + a[i] + a[(i + 1) % BINS]
        val best = (0 until BINS).maxByOrNull { around(w, it) + w[it] } ?: return null
        val deg = atan2(around(y, best), around(x, best)) * 180f / PI.toFloat()
        return (deg + 360f) % 360f
    }

    /** 封面裡偏亮的部分（亮度第 95 百分位）：字要蓋得過最亮的地方，不能只看平均 */
    private fun bright(pixels: IntArray): Int {
        val s = pixels.sortedBy { luminance(it) }
        return s[(s.size - 1) * 95 / 100]
    }

    /** 從 least 開始加深，直到 fg 在封面最亮處也有足夠對比 */
    private fun scrim(least: Float, base: Int, bright: Int, fg: Int, need: Double): Float {
        var a = least
        while (a < 0.95f && contrast(fg, mix(bright, base, a)) < need) a += 0.01f
        return a
    }

    /** 輕微模糊（方框模糊兩次，結果接近高斯）。自己做是因為系統的即時模糊要 Android 12 以上 */
    fun blur(px: IntArray, w: Int, h: Int, radius: Int): IntArray {
        var src = px
        repeat(2) {
            src = blurRows(src, w, h, radius)      // 模糊每列並轉置
            src = blurRows(src, h, w, radius)      // 再做一次＝模糊每欄並轉回來
        }
        return src
    }

    private fun blurRows(s: IntArray, w: Int, h: Int, rad: Int): IntArray {
        val out = IntArray(s.size); val n = 2 * rad + 1
        for (y in 0 until h) {
            var r = 0; var g = 0; var b = 0
            fun at(x: Int) = s[y * w + x.coerceIn(0, w - 1)]
            for (x in -rad..rad) { val c = at(x); r += r(c); g += g(c); b += b(c) }
            for (x in 0 until w) {
                out[x * h + y] = rgb(r / n, g / n, b / n)
                val add = at(x + rad + 1); val sub = at(x - rad)
                r += r(add) - r(sub); g += g(add) - g(sub); b += b(add) - b(sub)
            }
        }
        return out
    }

    /** 沒有可用像素時回傳 null（呼叫端用原本配色） */
    fun themeFrom(pixels: IntArray): CoverTheme? {
        if (pixels.isEmpty()) return null
        val hue = mainHue(pixels)
        fun tone(s: Float, l: Float) = hsl(hue ?: 0f, if (hue == null) 0f else s, l)
        val accent = accentFor(hue)
        val top = tone(0.50f, 0.11f); val mid = tone(0.50f, 0.08f)
        val hi = bright(pixels)
        return CoverTheme(
            bgTop = top, bgMid = mid, bgBottom = tone(0.40f, 0.02f),
            accent = accent, onAccent = hsl(hueOf(accent), 0.55f, 0.12f),
            scrimTop = scrim(0.50f, top, hi, -1, TOP_CONTRAST),
            scrimMid = scrim(0.84f, mid, hi, accent, MIN_CONTRAST),
        )
    }
}

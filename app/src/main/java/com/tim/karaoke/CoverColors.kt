package com.tim.karaoke

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

/** 跟唱畫面（沉浸式）的一組配色 */
data class CoverTheme(
    val bgTop: Int, val bgMid: Int, val bgBottom: Int,
    /** 主色：進度條、播放鈕、分數、「現在」線、唱到的字 */
    val accent: Int,
    /** 畫在主色上的圖示 */
    val onAccent: Int,
    /** 還沒唱的音準線 */
    val note: Int,
    /** 工具列文字、歌手 */
    val soft: Int, val dim: Int,
    /** 提示卡底色 */
    val card: Int,
) {
    companion object {
        /** 沒有封面時的原本配色（深藍＋薄荷綠） */
        val DEFAULT = CoverTheme(
            bgTop = 0xFF0A1329.toInt(), bgMid = 0xFF192C49.toInt(), bgBottom = 0xFF0A1022.toInt(),
            accent = 0xFF72F1CA.toInt(), onAccent = 0xFF092137.toInt(), note = 0xFF93A4E6.toInt(),
            soft = 0xFFDAE6F7.toInt(), dim = 0xFFB9C5DA.toInt(), card = 0xE61A2233.toInt(),
        )
    }
}

/** 從封面像素挑主色並產生配色（純邏輯，不碰 Android，可單元測試） */
object CoverColors {
    /** 封面圖疊在背景上的不透明度 */
    const val BACKDROP_ALPHA = 0.18f
    private const val BINS = 24
    /** 平均彩度低於這個值視為黑白封面 */
    private const val MIN_CHROMA = 0.035f
    /** 主色對背景的最低對比（WCAG 一般文字 4.5:1） */
    const val MIN_CONTRAST = 4.5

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

    private fun average(pixels: IntArray): Int {
        var r = 0L; var g = 0L; var b = 0L
        for (p in pixels) { r += r(p); g += g(p); b += b(p) }
        val n = pixels.size
        return rgb((r / n).toInt(), (g / n).toInt(), (b / n).toInt())
    }

    /** 沒有可用像素時回傳 null（呼叫端用原本配色） */
    fun themeFrom(pixels: IntArray): CoverTheme? {
        if (pixels.isEmpty()) return null
        val hue = mainHue(pixels)
        val h = hue ?: 0f
        fun tone(s: Float, l: Float) = hsl(h, if (hue == null) 0f else s, l)
        val mid = tone(0.50f, 0.18f)
        // 文字實際疊在「漸層＋淡淡的封面」上，用這個顏色算對比；淺色封面時主色會自動調亮
        val behind = mix(mid, average(pixels), BACKDROP_ALPHA)
        var accent = CoverTheme.DEFAULT.accent   // 黑白封面：背景用中性灰，主色維持薄荷綠，否則會和白色歌詞分不開
        var onAccent = CoverTheme.DEFAULT.onAccent
        if (hue != null) {
            var l = 0.66f
            accent = hsl(h, 0.85f, l)
            while (contrast(accent, behind) < MIN_CONTRAST && l < 0.88f) { l += 0.02f; accent = hsl(h, 0.85f, l) }
            onAccent = hsl(h, 0.55f, 0.12f)
        }
        return CoverTheme(
            bgTop = tone(0.55f, 0.09f), bgMid = mid, bgBottom = tone(0.55f, 0.07f),
            accent = accent, onAccent = onAccent,
            note = tone(0.18f, 0.68f),   // 彩度壓低：才不會和唱準（綠）／普通（黃）／沒準（紅）混淆
            soft = tone(0.45f, 0.91f), dim = tone(0.25f, 0.80f),
            card = (tone(0.35f, 0.15f) and 0x00FFFFFF) or (0xE6 shl 24),
        )
    }
}

package com.tim.karaoke

import kotlin.math.ln
import kotlin.math.sqrt

/**
 * YIN 基頻偵測（de Cheveigné & Kawahara 2002）。
 * 已用 Python 原型以合成人聲驗證：E2~A#5、含雜訊/顫音，誤差 < 50 cents（評分容差為 ±100 cents）。
 *
 * bufferSize 必須 ≥ 2 × (sampleRate / fmin)。
 * 44.1 kHz、fmin 70 Hz → tauMax 630 → bufferSize 2048 可用。
 */
class Yin(
    private val sampleRate: Int,
    val bufferSize: Int,
    fmin: Double = 70.0,
    fmax: Double = 1100.0,
    private val threshold: Double = 0.15,
) {
    private val tauMin = (sampleRate / fmax).toInt().coerceAtLeast(2)
    private val tauMax = (sampleRate / fmin).toInt()
    private val w = bufferSize - tauMax
    private val d = DoubleArray(tauMax + 2)

    /** 上一次 detect 的信心值 0~1（1 - CMND 最小值） */
    var lastConfidence = 0.0
        private set

    init {
        require(w >= tauMax) { "bufferSize $bufferSize 太小，至少需 ${2 * tauMax}" }
    }

    /** analyze() 的結果：嚴格門檻（=threshold）與寬鬆門檻各自的第一個谷底；沒有就是 -1 / 1 */
    var strictHz = -1.0; private set
    var strictD = 1.0; private set
    var looseHz = -1.0; private set
    var looseD = 1.0; private set

    /**
     * 一次算出兩種門檻的結果（學旋律比對測試用）：
     * strict 跟 detect() 完全一樣；loose 用比較寬的門檻，給「已經在唱長音」時延續用。
     */
    fun analyze(buf: FloatArray, offset: Int = 0, looseThreshold: Double = 0.45) {
        strictHz = detect(buf, offset)
        strictD = if (strictHz > 0) 1.0 - lastConfidence else 1.0
        if (strictHz > 0) { looseHz = strictHz; looseD = strictD; return }
        // d[] 已經是這一窗的 CMND，直接再找寬鬆門檻的第一個谷底
        var tau = tauMin
        var found = -1
        while (tau <= tauMax) {
            if (d[tau] < looseThreshold) {
                while (tau + 1 <= tauMax && d[tau + 1] < d[tau]) tau++
                found = tau
                break
            }
            tau++
        }
        if (found < 0) { looseHz = -1.0; looseD = 1.0; return }
        var shift = 0.0
        if (found in 1 until tauMax) {
            val a = d[found - 1]; val b = d[found]; val c = d[found + 1]
            val den = a + c - 2 * b
            if (den != 0.0) shift = 0.5 * (a - c) / den
        }
        looseHz = sampleRate / (found + shift)
        looseD = d[found]
    }

    fun clearAnalysis() { strictHz = -1.0; strictD = 1.0; looseHz = -1.0; looseD = 1.0 }

    /**
     * 學旋律 v3 用：上一次 detect()/analyze() 這一窗所有 CMND < loose 的局部谷（v3 會再挑 3 個候選、整首找最佳路徑）。
     * 依週期由短到長寫進 lags／qs／midis，最多 max 個（太多時留排序分數最小的），回傳個數。
     * midi 用拋物線內插，偏移超過半格就不內插（跟 Python 原型 _midi(safe=True) 一樣）。
     */
    fun valleys(max: Int, lags: IntArray, qs: FloatArray, midis: FloatArray, loose: Double = 0.45): Int {
        var n = 0
        for (t in tauMin..tauMax) {
            val q = d[t]
            if (q >= loose || q >= d[t - 1] || q > d[minOf(t + 1, tauMax)]) continue
            val score = q + V3_BIAS * ln(t.toDouble() / tauMin) / LN2
            var slot = n
            if (n == max) {
                // 滿了：換掉分數最大的那個（如果新的比較好）
                var worst = 0; var ws = -1.0
                for (k in 0 until n) {
                    val s = qs[k] + V3_BIAS * ln(lags[k].toDouble() / tauMin) / LN2
                    if (s > ws) { ws = s; worst = k }
                }
                if (score >= ws) continue
                for (k in worst until n - 1) { lags[k] = lags[k + 1]; qs[k] = qs[k + 1]; midis[k] = midis[k + 1] }
                slot = n - 1
            } else n++
            var shift = 0.0
            if (t < tauMax) {
                val a = d[t - 1]; val c = d[t + 1]
                val den = a + c - 2 * q
                if (den != 0.0) shift = 0.5 * (a - c) / den
                if (kotlin.math.abs(shift) > 0.5) shift = 0.0
            }
            lags[slot] = t; qs[slot] = q.toFloat()
            midis[slot] = (69.0 + 12.0 * ln(sampleRate / (t + shift) / 440.0) / LN2).toFloat()
        }
        return n
    }

    private companion object {
        const val V3_BIAS = 0.05
        val LN2 = ln(2.0)
    }

    /** 回傳基頻 Hz；偵測不到回傳 -1 */
    fun detect(buf: FloatArray, offset: Int = 0): Double {
        // 1) difference function
        for (tau in 1..tauMax) {
            var s = 0.0
            var i = offset
            val end = offset + w
            while (i < end) {
                val df = (buf[i] - buf[i + tau]).toDouble()
                s += df * df
                i++
            }
            d[tau] = s
        }
        // 2) cumulative mean normalized difference
        d[0] = 1.0
        var running = 0.0
        for (tau in 1..tauMax) {
            running += d[tau]
            d[tau] = if (running > 0) d[tau] * tau / running else 1.0
        }
        // 3) absolute threshold → 第一個低於門檻的谷底
        var tau = tauMin
        var found = -1
        while (tau <= tauMax) {
            if (d[tau] < threshold) {
                while (tau + 1 <= tauMax && d[tau + 1] < d[tau]) tau++
                found = tau
                break
            }
            tau++
        }
        if (found < 0) {
            lastConfidence = 0.0
            return -1.0
        }
        // 4) parabolic interpolation
        var shift = 0.0
        if (found in 1 until tauMax) {
            val a = d[found - 1]
            val b = d[found]
            val c = d[found + 1]
            val den = a + c - 2 * b
            if (den != 0.0) shift = 0.5 * (a - c) / den
        }
        lastConfidence = (1.0 - d[found]).coerceIn(0.0, 1.0)
        return sampleRate / (found + shift)
    }
}

object PitchUtil {
    private val LN2 = ln(2.0)
    private val NAMES = arrayOf("C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B")

    fun hzToMidi(hz: Double): Double = 69.0 + 12.0 * ln(hz / 440.0) / LN2

    fun midiName(midi: Int): String = NAMES[((midi % 12) + 12) % 12] + (midi / 12 - 1)

    /** 把 (唱的 - 目標) 折到 [-6, 6)：容許唱高/低八度 */
    fun foldedDiff(sung: Double, target: Double): Double {
        val x = sung - target + 6.0
        return ((x % 12.0) + 12.0) % 12.0 - 6.0
    }

    fun rms(buf: FloatArray, offset: Int, len: Int): Double {
        var s = 0.0
        for (i in offset until offset + len) s += buf[i] * buf[i]
        return sqrt(s / len)
    }
}

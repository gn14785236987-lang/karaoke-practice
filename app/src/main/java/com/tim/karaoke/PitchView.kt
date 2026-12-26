package com.tim.karaoke

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.View

/**
 * 音準條畫面（類似全民K歌）：
 * - 橫軸時間，往左捲；直線為「現在」
 * - 灰色條＝要唱的音；唱過後依命中率變綠/黃/紅；金色外框＝加倍分音符
 * - 青色線＝你的音高（已折到最接近的八度）
 */
class PitchView(ctx: Context) : View(ctx) {
    /** 比對測試：外框線（A＝原本錄的線，橘色；B＝新算法，青色），不參與計分 */
    var compareA: List<Note> = emptyList()
        set(v) { field = v; invalidate() }
    var compareB: List<Note> = emptyList()
        set(v) { field = v; invalidate() }
    private val cmpPaintA = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = 0xFFFF9800.toInt() }
    private val cmpPaintB = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = 0xFF00E5FF.toInt() }
    /** 沉浸式介面的主色（「現在」指示線），跟隨封面時會換 */
    private var themeNow = 0xFF72F1CA.toInt()
    fun setAccent(c: Int) {
        if (themeNow == c) return
        themeNow = c
        if (immersiveStyle) { nowPaint.color = (c and 0x00FFFFFF) or (0xCC shl 24); invalidate() }
    }
    var immersiveStyle = false
        set(v) {
            field = v
            setBackgroundColor(if (v) 0 else 0xFF121826.toInt())
            nowPaint.color = if (v) (themeNow and 0x00FFFFFF) or (0xCC shl 24) else 0xCCFF4081.toInt()
            nowPaint.strokeWidth = (if (v) 1.2f else 2f) * dp
            cPaint.color = if (v) 0x30FFFFFF else 0x44FFFFFF   // 沉浸式的格線暗 30%，不搶音準線
            invalidate()
        }
    var notes: List<Note> = emptyList()
        set(v) { field = v; computeRange() }
    var keyShift = 0
        set(v) { field = v; computeRange() }
    var scorer: Scorer? = null
    var timeMs = 0L
        set(v) { field = v; invalidate() }

    private val pastMs = 2500L
    private val futureMs = 5000L
    /** 畫在左上角的提示字（例如懸浮練唱的麥克風停了）；null＝不顯示 */
    var hint: String? = null
        set(v) { if (field != v) { field = v; invalidate() } }
    private val hintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFAB40.toInt(); isFakeBoldText = true }

    private var lo = 48.0
    private var hi = 72.0

    private class Pt(val t: Long, val midi: Float, val hit: Boolean)
    private val points = ArrayDeque<Pt>()
    private val lock = Any()

    private val dp = resources.displayMetrics.density
    private val gridPaint = Paint().apply { color = 0x22FFFFFF; strokeWidth = 1f }
    private val cPaint = Paint().apply { color = 0x44FFFFFF; strokeWidth = 1f }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x88FFFFFF.toInt(); textSize = 10 * dp }
    private val notePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val goldPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 2 * dp; color = 0xFFFFD54F.toInt()
    }
    private val nowPaint = Paint().apply { color = 0xCCFF4081.toInt(); strokeWidth = 2 * dp }
    private val tracePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeWidth = 3 * dp; strokeCap = Paint.Cap.ROUND
    }
    private val rect = RectF()
    private val regPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 11 * dp; isFakeBoldText = true }

    /** 引導模式：顯示偏高／偏低 */
    var guide = false
    @Volatile private var guideDiff = Double.NaN
    @Volatile private var guideIdx = -1
    @Volatile private var guideAt = 0L
    private val guidePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 15 * dp; isFakeBoldText = true }
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 3 * dp; color = 0xFF69F0AE.toInt()
    }

    fun setGuide(diff: Double, noteIdx: Int) {
        guideDiff = diff; guideIdx = noteIdx; guideAt = android.os.SystemClock.elapsedRealtime()
    }

    /** 是否在音符上標示發聲方式（依音高推估） */
    var showRegister = true
        set(v) { field = v; invalidate() }
    /** 換聲點（MIDI）：≤chestTop 真聲、≤mixTop 混聲、以上頭聲/假音。依整首歌音域自動判斷男/女聲 */
    var chestTop = 64
        private set
    var mixTop = 69
        private set
    var femaleRange = false
        private set

    init {
        setBackgroundColor(0xFF121826.toInt())
    }

    /** 歌手聲部：null＝依音域自動判斷 */
    var voiceOverride: Boolean? = null   // true＝女聲、false＝男聲
        set(v) { field = v; computeRange() }

    private fun computeRange() {
        val p = notes.filter { it.pitched }.map { it.pitch + keyShift }
        if (p.isEmpty()) { lo = 45.0; hi = 79.0; return }
        val raw = notes.filter { it.pitched }.map { it.pitch }.sorted()
        // 只看音高分不準男女（高音男歌手中位數也常到 G4~A4），預設用 B4 當界線，可在畫面上點一下切換
        femaleRange = voiceOverride ?: (raw[raw.size / 2] >= 71)
        chestTop = 64                                   // E4
        mixTop = if (femaleRange) 72 else 69            // 女 C5／男 A4
        // 學過的歌：直接用整首的最高／最低音當上下限（上方多留一格給「真/混/頭假」標字），不再隨段落變動
        var a = p.min() - 2.0
        var b = p.max() + 3.0
        if (b - a < 12) { val c = (a + b) / 2; a = c - 6; b = c + 6 }
        lo = a; hi = b
        invalidate()
    }

    /**
     * 自動調整高度：只看畫面上（過去 2.5 秒～未來 5 秒，再多看 2 秒）的音符，
     * 上下各留 3 個半音，至少顯示 12 個半音。整首歌一起算的話，少數極高/極低音會把畫面壓扁或擠到邊緣。
     */
    private fun targetRange(t: Long): Pair<Double, Double>? {
        var mn = Int.MAX_VALUE; var mx = Int.MIN_VALUE
        for (n in notes) {
            if (!n.pitched || n.endMs < t - pastMs || n.startMs > t + futureMs + 2000) continue
            val v = n.pitch + keyShift
            if (v < mn) mn = v
            if (v > mx) mx = v
        }
        if (mn == Int.MAX_VALUE) return null
        var a = mn - 3.0
        var b = mx + 3.0
        if (b - a < 12) { val c = (a + b) / 2; a = c - 6; b = c + 6 }
        return a to b
    }

    fun addPoint(t: Long, midi: Double, hit: Boolean) = synchronized(lock) {
        points.addLast(Pt(t, if (midi.isNaN()) Float.NaN else midi.toFloat(), hit))
        while (points.size > 600) points.removeFirst()
    }

    fun clearPoints() = synchronized(lock) { points.clear() }

    /** 超出音域的聲音貼在上下邊緣，不會消失 */
    private fun clampM(m: Float): Double = m.toDouble().coerceIn(lo + 0.3, hi - 0.3)

    /** 依學到的旋律音高推估發聲方式（不是分析音色，只看音高落在哪個區段） */
    fun register(pitch: Int): Pair<String, Int> = when {
        pitch <= chestTop -> "真" to 0xFFFFB74D.toInt()
        pitch <= mixTop -> "混" to 0xFFCE93D8.toInt()
        else -> "頭/假" to 0xFF4DD0E1.toInt()
    }

    fun registerLegend(): String {
        val c = PitchUtil.midiName(chestTop); val m = PitchUtil.midiName(mixTop); val h = PitchUtil.midiName(mixTop + 1)
        return "發聲推估（${if (femaleRange) "女" else "男"}歌手，點這行切換）：真聲≤$c｜混聲～$m｜頭聲/假音≥$h"
    }

    private fun x(t: Long): Float = ((t - (timeMs - pastMs)).toFloat() / (pastMs + futureMs)) * width
    private fun y(m: Double): Float = (height * (1 - (m - lo) / (hi - lo))).toFloat()

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)

        val w = width.toFloat()
        val semi = height / (hi - lo).toFloat()

        // 半音格線，C 音加標籤。音準區縮小時，標籤會疊在一起的那幾條就不畫
        val label = labelPaint.textSize * 1.2f
        var m = kotlin.math.ceil(lo).toInt()
        while (m <= hi) {
            val yy = y(m.toDouble())
            if (m % 12 == 0 || (immersiveStyle && semi * 3 >= label && (m % 12 == 4 || m % 12 == 7))) {
                canvas.drawLine(0f, yy, w, yy, cPaint)
                canvas.drawText(PitchUtil.midiName(m), 4 * dp, yy - 2 * dp, labelPaint)
            } else if (!immersiveStyle) canvas.drawLine(0f, yy, w, yy, gridPaint)
            m++
        }

        // 音符
        val from = timeMs - pastMs
        val to = timeMs + futureMs
        val sc = scorer
        for ((i, n) in notes.withIndex()) {
            if (n.endMs < from || n.startMs > to) continue
            val mid = if (n.pitched) (n.pitch + keyShift).toDouble() else lo + 1.0
            val yc = y(mid)
            rect.set(x(n.startMs), yc - semi * 0.4f, x(n.endMs), yc + semi * 0.4f)
            notePaint.color = when {
                !n.scored -> 0x33FFFFFF
                sc != null && n.startMs < timeMs && sc.touched(i) -> {
                    val s = sc.noteScore(i)
                    when {
                        s >= 0.7 -> if (immersiveStyle) 0xFF72F1CA.toInt() else 0xFF4CAF50.toInt()
                        s >= 0.4 -> 0xFFFFC107.toInt()
                        else -> 0xFFE57373.toInt()
                    }
                }
                else -> if (immersiveStyle) 0x99FFFFFF.toInt() else 0x88B0BEC5.toInt()
            }
            val r = semi * 0.4f
            canvas.drawRoundRect(rect, r, r, notePaint)
            if (n.type == '*') canvas.drawRoundRect(rect, r, r, goldPaint)
            if (guide && i == guideIdx && !guideDiff.isNaN() && kotlin.math.abs(guideDiff) <= 0.5 &&
                android.os.SystemClock.elapsedRealtime() - guideAt < 300) {
                canvas.drawRoundRect(rect, r, r, glowPaint)     // 唱準：音符亮起
            }
            val reg = if (n.pitched) register(n.pitch).first else null
            val prevReg = notes.getOrNull(i - 1)?.takeIf { it.pitched && n.startMs - it.endMs < 1500 }?.let { register(it.pitch).first }
            if (showRegister && reg != null && reg != prevReg) {   // 只在換聲區時標示，避免擠在一起
                val (label, color) = register(n.pitch)
                regPaint.color = color
                canvas.drawText(label, rect.left + 2 * dp, rect.top - 2 * dp, regPaint)
            }
        }

        // 比對測試的外框線（A 比 B 框大一點，重疊時兩個都看得到）
        for ((list, paint, k) in listOf(Triple(compareA, cmpPaintA, 0.5f), Triple(compareB, cmpPaintB, 0.32f))) {
            paint.strokeWidth = 1.5f * dp
            for (n in list) {
                if (!n.pitched || n.endMs < from || n.startMs > to) continue
                val yc = y((n.pitch + keyShift).toDouble())
                rect.set(x(n.startMs), yc - semi * k, x(n.endMs), yc + semi * k)
                canvas.drawRect(rect, paint)
            }
        }

        // 你的音高軌跡
        synchronized(lock) {
            var prev: Pt? = null
            for (p in points) {
                if (p.t < from - 200) { prev = null; continue }
                if (!p.midi.isNaN() && prev != null && !prev.midi.isNaN() && p.t - prev.t < 80) {
                    tracePaint.color = if (p.hit) (if (immersiveStyle) 0xFF72F1CA.toInt() else 0xFF00E5FF.toInt()) else 0xFFECEFF1.toInt()
                    canvas.drawLine(x(prev.t), y(clampM(prev.midi)), x(p.t), y(clampM(p.midi)), tracePaint)
                }
                prev = p
            }
            val last = points.lastOrNull()
            if (guide && last != null && !last.midi.isNaN() && !guideDiff.isNaN() &&
                android.os.SystemClock.elapsedRealtime() - guideAt < 300) {
                val d = guideDiff
                val (txt, col) = when {
                    kotlin.math.abs(d) <= 0.5 -> "✓ 準" to 0xFF69F0AE.toInt()
                    d < 0 -> "↑ 偏低 %.1f".format(-d) to 0xFFFFAB40.toInt()
                    else -> "↓ 偏高 %.1f".format(d) to 0xFFFF5252.toInt()
                }
                guidePaint.color = col
                canvas.drawText(txt, x(timeMs) + 10 * dp, y(clampM(last.midi)) - 8 * dp, guidePaint)
            }
            if (last != null && !last.midi.isNaN() && timeMs - last.t < 300) {
                tracePaint.color = if (last.hit) (if (immersiveStyle) 0xFF72F1CA.toInt() else 0xFF00E5FF.toInt()) else Color.WHITE
                canvas.drawCircle(x(last.t), y(clampM(last.midi)), 5 * dp, tracePaint)
            }
        }

        val nx = x(timeMs)
        canvas.drawLine(nx, 0f, nx, height.toFloat(), nowPaint)
        if (immersiveStyle) {
            val marker = android.graphics.Path().apply {
                moveTo(nx - 5 * dp, 0f); lineTo(nx + 5 * dp, 0f); lineTo(nx, 8 * dp); close()
            }
            canvas.drawPath(marker, nowPaint)
        }
        hint?.let {
            hintPaint.textSize = 12 * dp
            canvas.drawText(it, 6 * dp, 14 * dp, hintPaint)
        }
    }
}

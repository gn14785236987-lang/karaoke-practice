package com.tim.karaoke

import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.min

/**
 * 學旋律 v3（v3.1，2026-12 用 ChatGPT 的 Python 原型 pitch_algo.py 移植）。
 *
 * 跟 v2 的差別：
 * - 每格保留 YIN 的 3 個候選週期，整首用動態規劃找「最平順」的路徑（少單格誤判、少八度跳）
 * - 用附近 1.8 秒的嚴格音高當參考，壓低「比附近低 8 半音以上」的倍週期候選
 * - 偏離附近音域時，YIN 也有對應的八度候選才換過去；沒有就刪掉短的離群點
 * - 切音改用動態規劃（音高平方誤差＋換音代價），再用前後 4 秒的鄰音修八度
 *
 * 三首實測（放生、有一種悲傷、不為誰而作的歌）：相鄰音符大跳 40 → 31；
 * 不為誰而作的歌 175 秒、231 秒兩段經頻譜確認 v3.1 對、v2 錯（林俊傑第二諧波很強，v2 判成高八度）。
 * 需要錄音時存下每格的局部谷（RawTrack.hasValleys），舊錄音要重錄才有。
 */
object LearnV3 {
    private const val SR = 11025.0
    private const val T0 = 11            // 最短週期（1000 Hz）
    private const val LO = 40; private const val HI = 84
    private const val STRICT = 0.20f
    private const val LEVEL = 0.01f
    private const val FLOOR = 0.0015f
    private const val REF = 300
    private const val GUIDE = 180
    private const val PRIOR = 0.08
    private const val K = 3
    private const val BIAS = 0.05
    private const val MOVE = 0.055
    private const val CAP = 0.52
    private const val TAIL = 0.015f
    private const val LINK = 11
    private const val TOL = 1.35f
    private const val MIN_RUN = 5
    private const val BRIDGE = 18
    private const val MATCH = 1.1f
    private const val RADIUS = 4
    private const val BAND = 1.3f
    private const val FREE = 12; private const val WORD = 8
    private const val PENALTY = 21.0
    private const val SNAP = 60L
    private const val CONTEXT = 100
    private const val OUTLIER = 8.5f
    private const val MARGIN = 0.16f
    private const val PROTECT = 65
    private const val LOSS = 4.0
    private const val NEAR_MS = 4000L
    private const val PROTECT_MS = 800L
    private const val SUPPORT_MS = 500L
    private const val NEIGHBORS = 4
    private const val DROP_MS = 400L
    private val LN2 = ln(2.0)

    private fun lagMidi(t: Int) = (69.0 + 12.0 * ln(SR / t / 440.0) / LN2)

    /** 音高軌跡：每 10 ms 一格 MIDI，沒有可靠音高是 NaN（對應 Python pitch_track） */
    fun track(r: NoteGenerator.RawTrack): FloatArray {
        val n = r.size
        val V = NoteGenerator.RawTrack.V
        val rms = FloatArray(n) { val v = r.rms[it]; if (v.isNaN()) 0f else v }
        // 最近 3 秒最大音量（含這格）
        val peak = FloatArray(n)
        run {
            val dq = ArrayDeque<Int>()
            for (i in 0 until n) {
                while (dq.isNotEmpty() && rms[dq.last()] <= rms[i]) dq.removeLast()
                dq.addLast(i)
                while (dq.first() <= i - REF) dq.removeFirst()
                peak[i] = maxOf(0f, rms[dq.first()])
            }
        }
        fun validFrame(i: Int) = rms[i] >= maxOf(FLOOR, peak[i] * TAIL) || rms[i] >= LEVEL
        // 附近音域參考：每格第一個（最短週期）嚴格谷，每 10 格更新一次中位數
        val guide = FloatArray(n) { Float.NaN }
        for (i in 0 until n) {
            if (!validFrame(i) || rms[i] < LEVEL) continue
            for (k in i * V until i * V + r.vN[i]) if (r.vQ[k] < STRICT) { guide[i] = lagMidi(r.vLag[k].toInt()).toFloat(); break }
        }
        val center = FloatArray(n) { Float.NaN }
        val buf = FloatArray(2 * GUIDE + 1)
        var i0 = 0
        while (i0 < n) {
            var c = 0
            for (j in i0 - GUIDE..i0 + GUIDE) if (j in 0 until n && !guide[j].isNaN()) buf[c++] = guide[j]
            if (c >= 10) {
                java.util.Arrays.sort(buf, 0, c)
                val med = if (c % 2 == 1) buf[c / 2] else (buf[c / 2 - 1] + buf[c / 2]) / 2f
                for (j in i0 until min(n, i0 + 10)) center[j] = med
            }
            i0 += 10
        }
        // 每格挑 K 個候選：分數 = CMND + 倍週期代價 + 偏低代價
        val cm = Array(n) { FloatArray(K) }
        val cq = Array(n) { FloatArray(K) }
        val cost = Array(n) { DoubleArray(K) { Double.POSITIVE_INFINITY } }
        val ok = BooleanArray(n)
        val sc = DoubleArray(V)
        for (i in 0 until n) {
            if (!validFrame(i)) continue
            val cnt = r.vN[i].toInt()
            for (k in 0 until cnt) {
                val t = r.vLag[i * V + k].toInt()
                var s = r.vQ[i * V + k] + BIAS * ln(t.toDouble() / T0) / LN2
                if (!center[i].isNaN()) {
                    val delta = lagMidi(t) - center[i]
                    s += PRIOR * ((-delta - 8) / 7).coerceIn(0.0, 1.0)
                }
                sc[k] = s
            }
            val used = BooleanArray(cnt)
            for (slot in 0 until min(K, cnt)) {
                var best = -1
                for (k in 0 until cnt) if (!used[k] && (best < 0 || sc[k] < sc[best])) best = k
                used[best] = true
                val m = r.vMidi[i * V + best]
                cm[i][slot] = m; cq[i][slot] = r.vQ[i * V + best]
                cost[i][slot] = if (m < LO || m > HI) Double.POSITIVE_INFINITY else sc[best]
                if (cost[i][slot].isFinite()) ok[i] = true
            }
        }
        // 動態規劃：每段連續有候選的格子，找總代價最小的路徑
        val pick = IntArray(n)
        var a = 0
        while (a < n) {
            if (!ok[a]) { a++; continue }
            var b = a
            while (b < n && ok[b]) b++
            val back = Array(b - a) { IntArray(K) }
            var prev = cost[a].copyOf()
            for (j in a + 1 until b) {
                val cur = DoubleArray(K)
                for (c in 0 until K) {
                    var bv = Double.POSITIVE_INFINITY; var bk = 0
                    for (p in 0 until K) {
                        val v = prev[p] + min(CAP, MOVE * abs(cm[j - 1][p] - cm[j][c]))
                        if (v < bv) { bv = v; bk = p }
                    }
                    back[j - a][c] = bk
                    cur[c] = cost[j][c] + bv
                }
                prev = cur
            }
            var last = 0
            for (c in 1 until K) if (prev[c] < prev[last]) last = c
            pick[b - 1] = last
            for (j in b - 1 downTo a + 1) pick[j - 1] = back[j - a][pick[j]]
            a = b
        }
        val m0 = FloatArray(n) { if (ok[it]) cm[it][pick[it]] else Float.NaN }
        val strict = BooleanArray(n) { ok[it] && cq[it][pick[it]] < STRICT && rms[it] >= LEVEL }
        val y = sweep(m0, strict, LINK, TOL)
        // 偏離附近音域：YIN 有對應的八度候選才換過去
        val local = median(y, CONTEXT, 10)
        val diff = FloatArray(n) { y[it] - local[it] }
        val far = BooleanArray(n) { abs(diff[it]) >= OUTLIER }
        a = 0
        while (a < n) {
            if (!far[a]) { a++; continue }
            var b = a
            while (b < n && far[b]) b++
            if (b - a <= PROTECT) for (j in a until b) {
                val shift = if (diff[j] < -16) (12 * ln(3.0) / LN2).toFloat() else 12f
                val target = y[j] - Math.signum(diff[j]) * shift
                var sup = -1
                for (k in 0 until K) {
                    if (cost[j][k].isFinite() && abs(cm[j][k] - target) < MATCH && cq[j][k] <= cq[j][pick[j]] + MARGIN) { sup = k; break }
                }
                if (sup >= 0) y[j] = cm[j][sup]
                else if (b - a < MIN_RUN || abs(diff[j]) > 16) y[j] = Float.NaN
            }
            a = b
        }
        dropShortRuns(y, MIN_RUN)
        fill(y, BRIDGE, MATCH, rms)
        // 平滑：每段內 9 格，只平均中位數附近 ±1.3 半音的值
        a = 0
        while (a < n) {
            if (y[a].isNaN()) { a++; continue }
            var b = a
            while (b < n && !y[b].isNaN()) b++
            val z = y.copyOfRange(a, b)
            val med = median(z, RADIUS, 1)
            for (j in z.indices) {
                var s = 0f; var c = 0
                for (q in j - RADIUS..j + RADIUS) if (q in z.indices && abs(z[q] - med[j]) <= BAND) { s += z[q]; c++ }
                y[a + j] = if (c > 0) s / c else Float.NaN
            }
            a = b
        }
        return y
    }

    private fun sweep(m: FloatArray, strict: BooleanArray, gap: Int, tol: Float): FloatArray {
        val y = FloatArray(m.size) { if (strict[it]) m[it] else Float.NaN }
        for (dir in 0..1) {
            var last = -10_000
            val range = if (dir == 0) m.indices else m.indices.reversed()
            for (i in range) {
                if (strict[i] || (abs(i - last) <= gap && abs(m[i] - m[last]) <= tol)) { y[i] = m[i]; last = i }
            }
        }
        return y
    }

    /** 中位數（有效值 ≥ need 才算；偶數個取偏上那個，跟 Python 原型相同） */
    private fun median(y: FloatArray, r: Int, need: Int): FloatArray {
        val tmp = FloatArray(2 * r + 1)
        return FloatArray(y.size) { i ->
            var c = 0
            for (j in i - r..i + r) if (j in y.indices && !y[j].isNaN()) tmp[c++] = y[j]
            if (c < need) Float.NaN else { java.util.Arrays.sort(tmp, 0, c); tmp[c / 2] }
        }
    }

    private fun dropShortRuns(y: FloatArray, minRun: Int) {
        var a = 0
        while (a < y.size) {
            if (y[a].isNaN()) { a++; continue }
            var b = a
            while (b < y.size && !y[b].isNaN()) b++
            if (b - a < minRun) for (j in a until b) y[j] = Float.NaN
            a = b
        }
    }

    private fun fill(y: FloatArray, gap: Int, tol: Float, rms: FloatArray) {
        var a = 0
        while (a < y.size) {
            if (!y[a].isNaN()) { a++; continue }
            var b = a
            while (b < y.size && y[b].isNaN()) b++
            if (a > 0 && b < y.size && b - a <= gap && abs(y[a - 1] - y[b]) <= tol) {
                var quiet = false
                for (j in a until b) if (rms[j] < FLOOR) quiet = true
                if (!quiet) for (j in a until b) y[j] = y[a - 1] + (y[b] - y[a - 1]) * (j - a + 1) / (b - a + 1)
            }
            a = b
        }
    }

    // ───────── 切音 ─────────

    class N(val startMs: Long, val endMs: Long, val pitch: Int, val tag: Int = -1)

    /** 動態規劃切音：最小化音高平方誤差＋每次換音代價 PENALTY；最短 h 格。回傳 [起格, 終格, 音高] */
    private fun split(x: FloatArray, from: Int, to: Int, h: Int): List<IntArray> {
        val n = to - from
        if (n < h) return emptyList()
        var mn = Float.MAX_VALUE; var mx = -Float.MAX_VALUE
        for (i in from until to) { mn = minOf(mn, x[i]); mx = maxOf(mx, x[i]) }
        val lo = maxOf(LO, mn.toInt()); val hi = minOf(HI, (mx + 0.99999f).toInt())
        val np = hi - lo + 1
        if (np <= 0) return emptyList()
        val sums = Array(n + 1) { DoubleArray(np) }
        for (i in 0 until n) for (k in 0 until np) {
            val d = (x[from + i] - (lo + k)).toDouble()
            sums[i + 1][k] = sums[i][k] + min(LOSS, d * d)
        }
        val best = DoubleArray(n + 1) { Double.POSITIVE_INFINITY }
        best[0] = -PENALTY
        val start = IntArray(np)
        val v = DoubleArray(np) { Double.POSITIVE_INFINITY }
        val pathA = IntArray(n + 1); val pathP = IntArray(n + 1)
        for (b in h..n) {
            val a = b - h
            var bk = 0; var bt = Double.POSITIVE_INFINITY
            for (k in 0 until np) {
                val cand = best[a] + PENALTY - sums[a][k]
                if (cand < v[k]) { start[k] = a; v[k] = cand }
                val total = sums[b][k] + v[k]
                if (total < bt) { bt = total; bk = k }
            }
            best[b] = bt
            pathA[b] = start[bk]; pathP[b] = lo + bk
        }
        val out = ArrayList<IntArray>()
        var e = n
        while (e > 0) { out += intArrayOf(from + pathA[e], from + e, pathP[e]); e = pathA[e] }
        out.reverse()
        return out
    }

    /**
     * 切音（對應 Python to_notes）：words = null 整首自由切；否則逐字切，每個音符的 tag 是字的索引。
     * 回傳的音符已經過 clean（鄰音修八度、刪極端離群短音）。
     */
    fun notes(y: FloatArray, words: List<LongArray>? = null): List<N> {
        val end = y.size * 10L
        val out = ArrayList<N>()
        val regions = words?.withIndex()?.sortedBy { it.value[0] }?.map { Triple(it.value[0], it.value[1], it.index) }
            ?: listOf(Triple(0L, end, -1))
        for ((l0, r0, tag) in regions) {
            val left = maxOf(0L, l0, out.lastOrNull()?.endMs ?: 0L)
            val right = minOf(end, r0)
            if (right <= left) continue
            val first = ((left + 9) / 10).toInt()
            val last = ((right + 9) / 10).toInt().coerceAtMost(y.size)
            val part = ArrayList<LongArray>()
            var a = first
            while (a < last) {
                if (!(y[a] >= LO && y[a] <= HI)) { a++; continue }
                var b = a
                while (b < last && y[b] >= LO && y[b] <= HI) b++
                for (s in split(y, a, b, if (words == null) FREE else WORD))
                    part += longArrayOf(s[0] * 10L, minOf(right, s[1] * 10L), s[2].toLong())
                a = b
            }
            if (words != null && part.isNotEmpty()) {
                if (part[0][0] - left <= SNAP) part[0][0] = left
                if (right - part.last()[1] <= SNAP) part.last()[1] = right
            }
            for (p in part) out += N(p[0], p[1], p[2].toInt(), tag)
        }
        return clean(out, words == null)
    }

    private fun clean(notes: List<N>, merge: Boolean): List<N> {
        val out = ArrayList<N>()
        for ((i, n) in notes.withIndex()) {
            var p = n.pitch
            val near = ArrayList<LongArray>()   // [音高, 權重]
            for ((j, o) in notes.withIndex()) {
                if (j != i && o.endMs > n.startMs - NEAR_MS && o.startMs < n.endMs + NEAR_MS)
                    near += longArrayOf(o.pitch.toLong(), minOf(o.endMs - o.startMs, PROTECT_MS))
            }
            near.sortWith(compareBy<LongArray>({ it[0] }, { it[1] }))
            var total = near.sumOf { it[1] }
            if (total >= SUPPORT_MS && n.endMs - n.startMs < PROTECT_MS && near.size >= NEIGHBORS) {
                var v = 0L
                for (x in near) { v = x[0]; total -= 2 * x[1]; if (total <= 0) break }
                val alt = if (v > p) p + 12 else p - 12
                val dist = abs(v - p)
                if (dist in 9..16 && alt in LO..HI) {
                    val before = near.sumOf { minOf(abs(it[0] - p), 12L) * it[1] }
                    val after = near.sumOf { minOf(abs(it[0] - alt), 12L) * it[1] }
                    if (after < before) p = alt
                } else if (dist > 16 && n.endMs - n.startMs < DROP_MS) continue
            }
            val prev = out.lastOrNull()
            if (merge && prev != null && prev.pitch == p && n.startMs == prev.endMs) out[out.size - 1] = N(prev.startMs, n.endMs, p, prev.tag)
            else out += N(n.startMs, n.endMs, p, n.tag)
        }
        return out
    }

    /**
     * 產生音準線：有逐字時間的行逐字切，沒有的行用整首自由切的結果（只取行開始後 12 秒內，跟 v1/v2 相同）。
     * 字沒有音符時放一個不計分的音符保留歌詞（跟 v1/v2 相同）。
     */
    fun generate(y: FloatArray, lines: List<LyricLine>): List<Phrase> {
        val words = ArrayList<LongArray>()
        val owner = ArrayList<IntArray>()   // [行, 字]
        lines.forEachIndexed { li, line -> line.words.forEachIndexed { wi, w -> words += longArrayOf(w.startMs, w.startMs + w.durMs); owner += intArrayOf(li, wi) } }
        val byWord = if (words.isEmpty()) emptyList() else notes(y, words)
        val free = if (lines.any { it.words.isEmpty() }) notes(y) else emptyList()
        val totalMs = y.size * 10L
        val phrases = ArrayList<Phrase>()
        var lastPitch = 60
        var wordIdx = 0
        for ((li, line) in lines.withIndex()) {
            val out = ArrayList<Note>()
            if (line.words.isNotEmpty()) {
                for (w in line.words) {
                    val idx = wordIdx++
                    val text = line.text.substring(w.from, w.to)
                    // 同一個字裡：同音高的相鄰音符併成一個（子音、換氣造成的小缺口不切開），
                    // 音符之間接起來、頭尾 0.2 秒內延伸到字頭字尾（跟 v2 一樣）。
                    // Python 原型只測過整首自由切，逐字切實錄《Shape of You》會切成一堆短碎音（短於 0.1 秒 32 → 127 個）
                    val mine = ArrayList<N>()
                    for (nn in byWord.filter { it.tag == idx }) {
                        val p = mine.lastOrNull()
                        if (p != null && p.pitch == nn.pitch) mine[mine.size - 1] = N(p.startMs, nn.endMs, p.pitch, p.tag) else mine += nn
                    }
                    if (mine.isEmpty()) { out += Note(w.startMs, w.durMs.coerceAtLeast(1), lastPitch, text, 'F'); continue }
                    val wEnd = w.startMs + w.durMs
                    mine.forEachIndexed { k, nn ->
                        val st = if (k == 0 && nn.startMs - w.startMs <= 200) w.startMs else nn.startMs
                        val en = if (k == mine.size - 1) (if (wEnd - nn.endMs <= 200) wEnd else nn.endMs) else mine[k + 1].startMs
                        out += Note(st, (en - st).coerceAtLeast(1), nn.pitch, if (k == 0) text else "~")
                    }
                    lastPitch = mine.last().pitch
                }
            } else {
                val end = minOf(lines.getOrNull(li + 1)?.timeMs ?: totalMs, line.timeMs + 12_000)
                free.filter { it.startMs >= line.timeMs && it.startMs < end }.forEachIndexed { k, nn ->
                    out += Note(nn.startMs, (minOf(nn.endMs, end) - nn.startMs).coerceAtLeast(1), nn.pitch, if (k == 0) line.text else "")
                }
            }
            if (out.isNotEmpty()) phrases += Phrase(out)
        }
        return phrases
    }
}

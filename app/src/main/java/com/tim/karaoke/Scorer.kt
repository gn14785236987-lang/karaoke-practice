package com.tim.karaoke

import kotlin.math.abs

/**
 * 逐音框評分。
 * - 每個音框（約 23 ms）落在某個音符時間內 → 計入該音符；音高在容差內（可差八度）→ 命中
 * - 音符分數 = 命中音框 / 該音符內的音框數（沒出聲也算音框 → 算沒唱到）
 * - 總分 = Σ(音符分數 × 長度 × 權重) / Σ(長度 × 權重) × 100，只算已經唱過的音符
 * - 饒舌音符（R/G）：有出聲就算命中
 */
class Scorer(private val notes: List<Note>) {
    var toleranceSemis = 1.0
    /** 新手模式：一個音唱中 60% 的時間就算滿分 */
    var lenient = false
    var keyShift = 0

    private val frames = IntArray(notes.size)
    private val hits = IntArray(notes.size)
    private val lock = Any()
    private val index = java.util.IdentityHashMap<Note, Int>().apply {
        notes.forEachIndexed { i, n -> put(n, i) }
    }

    class Frame(val noteIndex: Int, val hit: Boolean, val displayMidi: Double)

    fun reset() = synchronized(lock) {
        frames.fill(0)
        hits.fill(0)
    }

    /** 回傳時間點所在音符索引，不在任何音符內回傳 -1 */
    fun noteAt(t: Long): Int {
        var lo = 0
        var hi = notes.size - 1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val n = notes[mid]
            when {
                t < n.startMs -> hi = mid - 1
                t >= n.endMs -> lo = mid + 1
                else -> return mid
            }
        }
        return -1
    }

    /** 最接近時間點的音符（給畫面把人聲軌跡折到同一八度用） */
    private fun nearest(t: Long): Int {
        if (notes.isEmpty()) return -1
        var best = -1
        var bestD = Long.MAX_VALUE
        // notes 依時間排序；用二分找插入點再比左右
        var lo = 0
        var hi = notes.size - 1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (notes[mid].startMs <= t) lo = mid + 1 else hi = mid - 1
        }
        for (i in intArrayOf(hi, hi + 1)) {
            if (i !in notes.indices) continue
            val n = notes[i]
            val dist = if (t < n.startMs) n.startMs - t else if (t > n.endMs) t - n.endMs else 0
            if (dist < bestD && notes[i].pitched) { bestD = dist; best = i }
        }
        return best
    }

    /** midi = NaN 表示沒出聲／偵測不到 */
    fun addFrame(t: Long, midi: Double): Frame {
        val idx = noteAt(t)
        var hit = false
        if (idx >= 0) {
            val n = notes[idx]
            if (n.scored) {
                hit = when {
                    midi.isNaN() -> false
                    !n.pitched -> true
                    else -> abs(PitchUtil.foldedDiff(midi, (n.pitch + keyShift).toDouble())) <= toleranceSemis
                }
                synchronized(lock) {
                    frames[idx]++
                    if (hit) hits[idx]++
                }
            }
        }
        val display = if (midi.isNaN()) Double.NaN else {
            val ref = if (idx >= 0 && notes[idx].pitched) idx else nearest(t)
            if (ref < 0) midi else {
                val target = (notes[ref].pitch + keyShift).toDouble()
                target + PitchUtil.foldedDiff(midi, target)
            }
        }
        return Frame(idx, hit, display)
    }

    /** 音符的目標音高（含升降調）；不在音符內或不計音高回傳 null */
    fun noteAtPitch(i: Int): Double? =
        notes.getOrNull(i)?.takeIf { it.pitched }?.let { (it.pitch + keyShift).toDouble() }

    fun noteScore(i: Int): Double = synchronized(lock) {
        if (frames[i] == 0) 0.0 else {
            val r = hits[i].toDouble() / frames[i]
            if (lenient) minOf(1.0, r / 0.6) else r
        }
    }

    /** 有沒有唱到過（給畫面上色：還沒經過的音符不上色） */
    fun touched(i: Int): Boolean = synchronized(lock) { frames[i] > 0 }

    /** 0~100；upToMs 之前結束的音符才計入（結束後傳 Long.MAX_VALUE 算全部） */
    fun total(upToMs: Long = Long.MAX_VALUE): Double {
        var num = 0.0
        var den = 0.0
        for (i in notes.indices) {
            val n = notes[i]
            if (!n.scored || n.endMs > upToMs) continue
            val w = n.durMs * n.weight
            num += noteScore(i) * w
            den += w
        }
        return if (den == 0.0) 0.0 else curve(num / den * 100)
    }

    fun phraseScore(p: Phrase): Double {
        var num = 0.0
        var den = 0.0
        for (n in p.notes) {
            if (!n.scored) continue
            val i = index[n] ?: continue
            val w = n.durMs * n.weight
            num += noteScore(i) * w
            den += w
        }
        return if (den == 0.0) 0.0 else curve(num / den * 100)
    }

    companion object {
        /**
         * 顯示用分數曲線（使用者回饋：原始 60 多分其實已經唱得不錯）：
         * 0～60 → 0～80（×4/3），60～100 → 80～100（×0.5）。中段約加 20 分，高分不會爆表，滿分仍是 100。
         * 例：30→40、45→60、50→67、60→80、70→85、80→90、90→95。
         */
        fun curve(raw: Double): Double {
            val r = raw.coerceIn(0.0, 100.0)
            return if (r <= 60) r * 4 / 3 else 80 + (r - 60) * 0.5
        }

        fun grade(score: Double): String = when {
            score >= 90 -> "SSS"
            score >= 80 -> "SS"
            score >= 70 -> "S"
            score >= 60 -> "A"
            score >= 45 -> "B"
            else -> "C"
        }

        fun phraseWord(score: Double): String = when {
            score >= 85 -> "Perfect"
            score >= 65 -> "Great"
            score >= 40 -> "Good"
            else -> "Miss"
        }
    }
}

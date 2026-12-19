package com.tim.karaoke

import kotlin.math.roundToInt

/**
 * 【實驗】從原唱音訊自動產生音準線。
 *
 * 做法：整首歌每 10 ms 算一次 YIN 音高 → 依歌詞時間切段 → 每段取穩定音高當音符。
 * - 有逐字歌詞（KRC）：每個字一個音符；一個字裡音高明顯變化（轉音）會再切成多個音符
 * - 只有逐行歌詞（LRC）：整句依音高變化自動切音符
 *
 * 限制（誠實說明）：原唱是人聲＋伴奏混在一起，YIN 抓到的可能是伴奏樂器而不是人聲，
 * 結果只能當參考。要準確的音準線，建議在電腦用 UltraSinger（人聲分離＋AI 音高）產生 UltraStar 檔再匯入。
 */
object NoteGenerator {
    const val HOP_MS = 10

    /** 每 HOP_MS 一個值：MIDI（浮點）或 NaN（無聲/偵測不到） */
    fun pitchTrack(pcm: FloatArray, sampleRate: Int, progress: (Float) -> Unit = {}): FloatArray {
        val bufSize = Integer.highestOneBit((sampleRate / 80.0 * 2).toInt()) * 2   // ≥ 2×tauMax
        val yin = Yin(sampleRate, bufSize, fmin = 80.0, fmax = 1000.0, threshold = 0.2)
        val hop = sampleRate * HOP_MS / 1000
        val count = if (pcm.size < bufSize) 0 else (pcm.size - bufSize) / hop + 1
        // 整首 RMS，當作靜音門檻的基準
        val globalRms = PitchUtil.rms(pcm, 0, pcm.size).coerceAtLeast(1e-6)
        val out = FloatArray(count)
        for (k in 0 until count) {
            val off = k * hop
            val r = PitchUtil.rms(pcm, off, bufSize)
            out[k] = if (r < globalRms * 0.15) Float.NaN else {
                val hz = yin.detect(pcm, off)
                if (hz <= 0 || yin.lastConfidence < 0.6) Float.NaN else PitchUtil.hzToMidi(hz).toFloat()
            }
            if (k % 2000 == 0) progress(k.toFloat() / count)
        }
        return out
    }

    /** 5 點中值濾波（忽略 NaN；有效點 < 3 → NaN） */
    fun median5(track: FloatArray): FloatArray = medianN(track, 2)

    /** (2r+1) 點中值濾波（忽略 NaN；有效點不到一半 → NaN） */
    fun medianN(track: FloatArray, r: Int): FloatArray {
        val out = FloatArray(track.size)
        val tmp = FloatArray(2 * r + 1)
        for (i in track.indices) {
            var n = 0
            for (j in i - r..i + r) {
                if (j < 0 || j >= track.size) continue
                val v = track[j]
                if (!v.isNaN()) tmp[n++] = v
            }
            out[i] = if (n < r + 1) Float.NaN else {
                java.util.Arrays.sort(tmp, 0, n)
                tmp[n / 2]
            }
        }
        return out
    }

    class Segment(val startMs: Long, val endMs: Long, val pitch: Int)

    /**
     * 把 [fromMs, toMs) 之間的音高切成穩定段。
     * 先四捨五入到半音，同半音連續成一段；短於 minMs 的段併入前一段。
     */
    fun segments(smoothed: FloatArray, fromMs: Long, toMs: Long, minMs: Long = 120): List<Segment> {
        val a = (fromMs / HOP_MS).toInt().coerceAtLeast(0)
        val b = (toMs / HOP_MS).toInt().coerceAtMost(smoothed.size)
        val raw = ArrayList<IntArray>()   // [startFrame, endFrame(excl), pitch]
        var i = a
        while (i < b) {
            val v = smoothed[i]
            if (v.isNaN()) { i++; continue }
            val p = v.roundToInt()
            var j = i + 1
            // 遲滯：離目前半音 0.75 以內都算同一個音，避免在兩個半音之間抖動切出一堆碎音符
            while (j < b && !smoothed[j].isNaN() && kotlin.math.abs(smoothed[j] - p) < 0.75f) j++
            raw += intArrayOf(i, j, p)
            i = j
        }
        val minFrames = (minMs / HOP_MS).toInt()
        val merged = ArrayList<IntArray>()
        for (s in raw) {
            val len = s[1] - s[0]
            val last = merged.lastOrNull()
            when {
                len >= minFrames -> {
                    // 與前一段同音高且間隔很短（< minMs）→ 接起來
                    if (last != null && last[2] == s[2] && s[0] - last[1] < minFrames) last[1] = s[1]
                    else merged += s.copyOf()
                }
                last != null && s[0] - last[1] < minFrames -> last[1] = s[1]
                else -> {}  // 孤立短段丟掉
            }
        }
        return merged.map { Segment(it[0].toLong() * HOP_MS, it[1].toLong() * HOP_MS, it[2]) }
    }

    /** 由逐字/逐行歌詞＋音高軌跡產生句子與音符 */
    fun generate(track: FloatArray, lines: List<LyricLine>): List<Phrase> =
        cleanup(generateRaw(track, lines))

    private fun generateRaw(track: FloatArray, lines: List<LyricLine>): List<Phrase> {
        val sm = medianN(dropLow(track), 3)
        val phrases = ArrayList<Phrase>()
        val totalMs = track.size.toLong() * HOP_MS
        for ((li, line) in lines.withIndex()) {
            val notes = ArrayList<Note>()
            if (line.words.isNotEmpty()) {
                var lastPitch = 60
                for (w in line.words) {
                    val text = line.text.substring(w.from, w.to)
                    val segs = segments(sm, w.startMs, w.startMs + w.durMs, minMs = 80)
                    if (segs.isEmpty()) {
                        // 抓不到音高：自由唱（不計分），保留歌詞
                        notes += Note(w.startMs, w.durMs.coerceAtLeast(1), lastPitch, text, 'F')
                        continue
                    }
                    // 第一段／最後一段只在差距 0.2 秒內才延伸到字的開頭／結尾：
                    // 逐字歌詞的字長常包含字後面的停頓，整段延伸會讓長音拖得太長
                    val wEnd = w.startMs + w.durMs
                    segs.forEachIndexed { k, s ->
                        val st = if (k == 0 && s.startMs - w.startMs <= 200) w.startMs else s.startMs
                        val en = if (k == segs.size - 1) (if (wEnd - s.endMs <= 200) wEnd else s.endMs) else segs[k + 1].startMs
                        notes += Note(st, (en - st).coerceAtLeast(1), s.pitch, if (k == 0) text else "~")
                    }
                    lastPitch = segs.last().pitch
                }
            } else {
                val end = lines.getOrNull(li + 1)?.timeMs ?: totalMs
                val to = minOf(end, line.timeMs + 12_000)
                val segs = segments(sm, line.timeMs, to)
                segs.forEachIndexed { k, s ->
                    notes += Note(s.startMs, s.endMs - s.startMs, s.pitch, if (k == 0) line.text else "")
                }
            }
            if (notes.isNotEmpty()) phrases += Phrase(notes)
        }
        return phrases
    }

    /** 人聲不會低於 E2（MIDI 40）或高於 C6（MIDI 84）：超出的多半是偵測錯誤 */
    private fun dropLow(track: FloatArray) = FloatArray(track.size) {
        val v = track[it]; if (v.isNaN() || v < 40f || v > 84f) Float.NaN else v
    }

    /**
     * 去雜點：跟前後約 4 秒內的音（依長度加權的中位數）比較，
     * - 差 9 個半音以上、移一個八度後差 5 個半音以內 → 判定為八度錯誤，移回來
     * - 移了還是差很多、而且是短音（< 0.4 秒）→ 改成不計分（灰色，不會被扣分）
     * 只改音高與類型，不改時間，舊的音準線也能套用。
     */
    fun cleanup(phrases: List<Phrase>): List<Phrase> {
        val all = phrases.flatMap { it.notes }.filter { it.pitched }
        if (all.size < 5) return phrases
        fun localMedian(n: Note): Double {
            val near = all.filter { it !== n && it.endMs > n.startMs - 4000 && it.startMs < n.endMs + 4000 }
            if (near.isEmpty()) return n.pitch.toDouble()
            val sorted = near.sortedBy { it.pitch }
            val total = sorted.sumOf { it.durMs }
            var acc = 0L
            for (x in sorted) { acc += x.durMs; if (acc * 2 >= total) return x.pitch.toDouble() }
            return sorted.last().pitch.toDouble()
        }
        return phrases.map { ph ->
            Phrase(ph.notes.map { n ->
                if (!n.pitched) return@map n
                val m = localMedian(n)
                val d = n.pitch - m
                when {
                    kotlin.math.abs(d) < 9 -> n
                    kotlin.math.abs(d - 12) <= 5 -> n.copy(pitch = n.pitch - 12)
                    kotlin.math.abs(d + 12) <= 5 -> n.copy(pitch = n.pitch + 12)
                    n.durMs < 400 -> n.copy(type = 'F')
                    else -> n
                }
            })
        }
    }

    // ───────── 學旋律 v2（比對測試中）：長音延續＋補洞 ─────────

    /** 學旋律原始數據，每 HOP_MS 一格。rms = NaN 表示那格沒收到聲音（沒播放或還沒到） */
    class RawTrack(val size: Int) {
        val rms = FloatArray(size) { Float.NaN }
        val hzS = FloatArray(size) { -1f }    // 嚴格門檻（0.2）第一個谷底的 Hz，沒有 = -1
        val dS = FloatArray(size) { 1f }
        val hzL = FloatArray(size) { -1f }    // 寬鬆門檻（0.45）
        val dL = FloatArray(size) { 1f }
        val peak = FloatArray(size) { Float.NaN }   // 分析窗內最大振幅（看有沒有削波，1.0 = 滿格）
        /** v3 用：每格 CMND < 0.45 的局部谷（最多 V 個），週期由短到長；有存才能用 v3 */
        var hasValleys = false
        val vN = ByteArray(size)
        val vLag = ShortArray(size * V)
        val vQ = FloatArray(size * V)
        val vMidi = FloatArray(size * V)
        companion object { const val V = 6 }
    }

    /** v1：跟正式錄製完全相同的判斷（音量 ≥ 0.01、嚴格門檻、信心 ≥ 0.6） */
    fun gateV1(r: RawTrack): FloatArray = FloatArray(r.size) { i ->
        val rms = r.rms[i]
        if (rms.isNaN() || rms < 0.01f || r.hzS[i] <= 0f || 1f - r.dS[i] < 0.6f) Float.NaN
        else PitchUtil.hzToMidi(r.hzS[i].toDouble()).toFloat()
    }

    /**
     * v2：遲滯判斷（跟 pYIN「一旦在唱就不輕易斷」同概念，但不用機率模型）。
     * - 進入：跟 v1 一樣嚴格
     * - 先做逐格八度修正（octaveFix）
     * - 延續：前一個有聲格在 MAX_GAP 內、音高差 ≤ 1 半音，就放寬成
     *   寬鬆門檻 CMND < 0.45、音量 ≥ 最近 3 秒最大音量的 3%（約 -30 dB，最低 0.0015）
     * - 往前、往後各掃一次再取聯集：長音的尾巴（越唱越小）和開頭（慢慢起音）都救得回來
     */
    fun gateV2(r: RawTrack): FloatArray {
        val strict = octaveFix(gateV1(r))
        val n = r.size
        // 最近 3 秒的最大音量（往前看）
        val ref = FloatArray(n)
        val win = 300
        val dq = ArrayDeque<Int>()
        for (i in 0 until n) {
            val v = r.rms[i]
            if (!v.isNaN()) {
                while (dq.isNotEmpty() && r.rms[dq.last()] <= v) dq.removeLast()
                dq.addLast(i)
            }
            while (dq.isNotEmpty() && dq.first() <= i - win) dq.removeFirst()
            ref[i] = if (dq.isEmpty()) 0f else r.rms[dq.first()]
        }
        fun loose(i: Int): Float {
            val rms = r.rms[i]
            if (rms.isNaN() || r.hzL[i] <= 0f || r.dL[i] >= 0.45f) return Float.NaN
            if (rms < maxOf(0.0015f, ref[i] * 0.03f)) return Float.NaN
            return PitchUtil.hzToMidi(r.hzL[i].toDouble()).toFloat()
        }
        val out = strict.copyOf()
        fun sweep(range: IntProgression) {
            var last = Float.NaN; var lastAt = -10_000
            for (i in range) {
                val s = strict[i]
                if (!s.isNaN()) { last = s; lastAt = i; continue }
                if (last.isNaN() || kotlin.math.abs(i - lastAt) > MAX_GAP) continue
                val m = loose(i)
                if (!m.isNaN() && kotlin.math.abs(m - last) <= 1.0f) {
                    out[i] = m; last = m; lastAt = i
                }
            }
        }
        sweep(0 until n)
        sweep(n - 1 downTo 0)
        return octaveFix(out)
    }

    /**
     * 八度修正（逐格）：跟前後 0.3 秒內有音高的格子的中位數比，剛好差一個八度（±1.5 半音）就移回來。
     * 《棠棣賦》實測：YIN 抓到低八度（2 倍週期）的格數約是高八度的 2 倍，句內 ≥9 半音的跳動 72 → 21。
     */
    fun octaveFix(track: FloatArray, r: Int = 30): FloatArray {
        val out = track.copyOf()
        val tmp = FloatArray(2 * r + 1)
        for (i in track.indices) {
            val v = track[i]
            if (v.isNaN()) continue
            var c = 0
            for (j in i - r..i + r) if (j in track.indices && !track[j].isNaN()) tmp[c++] = track[j]
            if (c < 5) continue
            java.util.Arrays.sort(tmp, 0, c)
            val d = v - tmp[c / 2]
            if (kotlin.math.abs(d - 12f) <= 1.5f) out[i] = v - 12f
            else if (kotlin.math.abs(d + 12f) <= 1.5f) out[i] = v + 12f
        }
        return out
    }

    /** v2 延續時允許的最大空白（格數，10 ms 一格） */
    const val MAX_GAP = 20

    /**
     * v2 前處理：
     * 1) 補洞：空白 ≤ 0.2 秒、前後音高差 ≤ 1 半音 → 線性補起來（長音中間斷斷續續不會被切碎丟掉）
     * 2) 去顫音：約 0.11 秒滑動平均（顫音一般 5～7 Hz，平均後不會在兩個半音之間跳來跳去）
     */
    fun prepareV2(track: FloatArray): FloatArray {
        val t = track.copyOf()
        var i = 0
        while (i < t.size) {
            if (!t[i].isNaN()) { i++; continue }
            val a = i - 1
            var b = i
            while (b < t.size && t[b].isNaN()) b++
            if (a >= 0 && b < t.size && b - a - 1 <= MAX_GAP && kotlin.math.abs(t[b] - t[a]) <= 1.0f) {
                for (k in a + 1 until b) t[k] = t[a] + (t[b] - t[a]) * (k - a) / (b - a)
            }
            i = b
        }
        val r = 5
        return FloatArray(t.size) { k ->
            if (t[k].isNaN()) Float.NaN else {
                var sum = 0f; var c = 0
                for (j in k - r..k + r) if (j in t.indices && !t[j].isNaN()) { sum += t[j]; c++ }
                sum / c
            }
        }
    }

    /** v2 產生音準線。舊歌只有 v1 軌跡也能用（八度修正＋補洞＋去顫音，《棠棣賦》模擬覆蓋 +3～5%）；長音延續要重錄才有 */
    fun generateV2(track: FloatArray, lines: List<LyricLine>): List<Phrase> =
        cleanup(generateRaw(prepareV2(octaveFix(track)), lines))

    /** 統計：有音高的格數、計分音符數、計分音符總長（秒） */
    fun stats(track: FloatArray, phrases: List<Phrase>): String {
        val voiced = track.count { !it.isNaN() }
        val ns = phrases.flatMap { it.notes }.filter { it.scored && it.pitched }
        return "有音高 %.1f 秒｜計分音符 %d 個｜音符總長 %.1f 秒".format(voiced / 100.0, ns.size, ns.sumOf { it.durMs } / 1000.0)
    }

    fun encodeRaw(r: RawTrack): ByteArray {
        val bos = java.io.ByteArrayOutputStream()
        java.io.DataOutputStream(java.util.zip.GZIPOutputStream(bos)).use { out ->
            // 格式版本 3：每格 6 個 float＋v3 局部谷；版本 2：每格 6 個 float（多了 peak）；版本 1 開頭直接是格數
            out.writeInt(if (r.hasValleys) -3 else -2)
            out.writeInt(r.size)
            for (i in 0 until r.size) {
                out.writeFloat(r.rms[i]); out.writeFloat(r.hzS[i]); out.writeFloat(r.dS[i]); out.writeFloat(r.hzL[i]); out.writeFloat(r.dL[i])
                out.writeFloat(r.peak[i])
                if (r.hasValleys) {
                    val n = r.vN[i].toInt()
                    out.writeByte(n)
                    for (k in i * RawTrack.V until i * RawTrack.V + n) { out.writeShort(r.vLag[k].toInt()); out.writeFloat(r.vQ[k]); out.writeFloat(r.vMidi[k]) }
                }
            }
        }
        return bos.toByteArray()
    }

    fun decodeRaw(b: ByteArray): RawTrack =
        java.io.DataInputStream(java.util.zip.GZIPInputStream(b.inputStream())).use { inp ->
            val first = inp.readInt()
            val v3 = first == -3
            val v2 = first == -2 || v3
            val n = if (v2) inp.readInt() else first
            require(n in 0..2_000_000)
            RawTrack(n).also { r ->
                r.hasValleys = v3
                for (i in 0 until n) {
                    r.rms[i] = inp.readFloat(); r.hzS[i] = inp.readFloat(); r.dS[i] = inp.readFloat(); r.hzL[i] = inp.readFloat(); r.dL[i] = inp.readFloat()
                    if (v2) r.peak[i] = inp.readFloat()
                    if (v3) {
                        val c = inp.readUnsignedByte()
                        require(c <= RawTrack.V)
                        r.vN[i] = c.toByte()
                        for (k in i * RawTrack.V until i * RawTrack.V + c) { r.vLag[k] = inp.readShort(); r.vQ[k] = inp.readFloat(); r.vMidi[k] = inp.readFloat() }
                    }
                }
            }
        }

    // ───────── 原始音高軌跡存檔（之後演算法改進可以重新產生，不用重錄） ─────────
    /** 每 10 ms 一個值，存成 MIDI×100 的 16 位元整數，NaN 存 Short.MIN_VALUE，gzip 壓縮 */
    fun encodeTrack(track: FloatArray): ByteArray {
        val bos = java.io.ByteArrayOutputStream()
        java.io.DataOutputStream(java.util.zip.GZIPOutputStream(bos)).use { out ->
            out.writeInt(track.size)
            for (v in track) out.writeShort(if (v.isNaN()) Short.MIN_VALUE.toInt() else (v * 100).roundToInt())
        }
        return bos.toByteArray()
    }

    fun decodeTrack(b: ByteArray): FloatArray =
        java.io.DataInputStream(java.util.zip.GZIPInputStream(b.inputStream())).use { inp ->
            val n = inp.readInt()
            require(n in 0..2_000_000)
            FloatArray(n) { val s = inp.readShort(); if (s == Short.MIN_VALUE) Float.NaN else s / 100f }
        }
}

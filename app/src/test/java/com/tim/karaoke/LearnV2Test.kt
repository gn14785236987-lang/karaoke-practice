package com.tim.karaoke

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

/** 學旋律 v2（比對測試中）：長音尾巴變小聲、信心變差時，v1 會斷掉，v2 要接得起來 */
class LearnV2Test {
    private val hz = 220.0   // A3 = MIDI 57

    /** 前 1 秒正常；1～2 秒長音尾巴：音量掉到 0.006、嚴格門檻抓不到，寬鬆門檻抓得到；2～3 秒靜音 */
    private fun fadingLongNote(): NoteGenerator.RawTrack {
        val r = NoteGenerator.RawTrack(300)
        for (i in 0 until 300) {
            when {
                i < 100 -> { r.rms[i] = 0.1f; r.hzS[i] = hz.toFloat(); r.dS[i] = 0.05f; r.hzL[i] = hz.toFloat(); r.dL[i] = 0.05f }
                i < 200 -> {
                    // 帶 6 Hz、±0.4 半音的顫音
                    val f = (hz * Math.pow(2.0, 0.4 * sin(2 * PI * 6 * i / 100.0) / 12)).toFloat()
                    r.rms[i] = 0.006f; r.hzS[i] = -1f; r.dS[i] = 1f; r.hzL[i] = f; r.dL[i] = 0.3f
                }
                else -> { r.rms[i] = 0.00005f }
            }
        }
        return r
    }

    @Test fun v1KeepsOldBehaviour() {
        val v1 = NoteGenerator.gateV1(fadingLongNote())
        assertEquals(100, v1.count { !it.isNaN() })
        assertEquals(57f, v1[50], 0.01f)
    }

    @Test fun v2ContinuesFadingLongNote() {
        val v2 = NoteGenerator.gateV2(fadingLongNote())
        val voiced = v2.count { !it.isNaN() }
        assertTrue("v2 應該接上長音尾巴，實際 $voiced 格", voiced >= 195)
        assertTrue("靜音段不能被補", v2.drop(205).all { it.isNaN() })
    }

    @Test fun v2DoesNotJumpToOtherNote() {
        val r = fadingLongNote()
        for (i in 100 until 200) r.hzL[i] = (hz * 1.5).toFloat()   // 差 7 個半音：不是同一個音，不能延續
        val v2 = NoteGenerator.gateV2(r)
        assertEquals(100, v2.count { !it.isNaN() })
    }

    @Test fun prepareV2FillsShortGapsOnly() {
        val t = FloatArray(200) { 60f }
        for (i in 50 until 65) t[i] = Float.NaN     // 0.15 秒、同音 → 補
        for (i in 120 until 160) t[i] = Float.NaN   // 0.4 秒 → 不補
        val p = NoteGenerator.prepareV2(t)
        assertTrue((50 until 65).all { !p[it].isNaN() })
        assertTrue((120 until 160).all { p[it].isNaN() })
    }

    @Test fun v2KeepsLongNoteAsOneNote() {
        val v2 = NoteGenerator.gateV2(fadingLongNote())
        val lines = listOf(LyricLine(0, "長音"))
        val notes = NoteGenerator.generateV2(v2, lines).flatMap { it.notes }.filter { it.pitched }
        val total = notes.sumOf { it.durMs }
        assertTrue("v2 長音總長應接近 2 秒，實際 $total ms", total >= 1800)
        assertTrue("顫音不該切成一堆碎音符，實際 ${notes.size} 個", notes.size <= 2)
    }

    @Test fun rawRoundTrip() {
        val r = fadingLongNote()
        val b = NoteGenerator.decodeRaw(NoteGenerator.encodeRaw(r))
        assertEquals(r.size, b.size)
        assertEquals(r.hzL[150], b.hzL[150], 0f)
    }

    @Test fun octaveFixMovesIsolatedOctaveErrors() {
        val t = FloatArray(100) { 60f }
        for (i in 40 until 50) t[i] = 48f          // 0.1 秒抓到低八度
        val f = NoteGenerator.octaveFix(t)
        assertTrue((40 until 50).all { kotlin.math.abs(f[it] - 60f) < 0.01f })
        val leap = FloatArray(200) { if (it < 100) 60f else 67f }   // 真正的五度跳進不能被改
        assertTrue(NoteGenerator.octaveFix(leap).contentEquals(leap))
    }
}

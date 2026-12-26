package com.tim.karaoke

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/** 封面取色：抓得到主色，而且不管什麼封面都看得清楚 */
class CoverColorsTest {
    private fun hueGap(a: Float, b: Float) = abs((a - b + 540f) % 360f - 180f)

    @Test fun vividPartWinsOverDullBackground() {
        // 八成灰黑底、兩成紅
        val px = IntArray(1000) { if (it < 800) 0xFF202226.toInt() else 0xFFD02020.toInt() }
        assertTrue(hueGap(CoverColors.mainHue(px)!!, 0f) < 8f)
    }

    /** 紅色跨在 0 度兩側，平均後仍要是紅，不能變成青色 */
    @Test fun redAcrossZeroDegrees() {
        val px = IntArray(100) { CoverColors.hsl(if (it % 2 == 0) 354f else 6f, 0.8f, 0.5f) }
        assertTrue(hueGap(CoverColors.mainHue(px)!!, 0f) < 5f)
    }

    @Test fun blackAndWhiteCoverKeepsMintAccent() {
        val px = IntArray(100) { if (it % 2 == 0) 0xFFF0F0F0.toInt() else 0xFF101010.toInt() }
        assertNull(CoverColors.mainHue(px))
        assertEquals(CoverTheme.DEFAULT.accent, CoverColors.themeFrom(px)!!.accent)
        assertNull(CoverColors.themeFrom(IntArray(0)))
    }

    /** 各種色相、深淺的封面：主色與白字對實際背景都要看得清楚，色相要跟封面一致 */
    @Test fun readableForEveryHue() {
        val states = intArrayOf(0xFF72F1CA.toInt(), 0xFFFFC107.toInt(), 0xFFE57373.toInt())
        for (h in 0 until 360 step 10) for (s in floatArrayOf(0.3f, 0.6f, 1f)) for (l in floatArrayOf(0.2f, 0.5f, 0.8f)) {
            val c = CoverColors.hsl(h.toFloat(), s, l)
            val t = CoverColors.themeFrom(IntArray(64) { c })!!
            val msg = "h=$h s=$s l=$l"
            val behind = CoverColors.mix(t.bgMid, c, CoverColors.BACKDROP_ALPHA)
            assertTrue(msg, CoverColors.contrast(t.accent, behind) >= CoverColors.MIN_CONTRAST)
            assertTrue(msg, CoverColors.contrast(-1, behind) >= CoverColors.MIN_CONTRAST)
            assertTrue(msg, CoverColors.contrast(t.onAccent, t.accent) >= CoverColors.MIN_CONTRAST)
            assertTrue(msg, hueGap(CoverColors.hueOf(t.accent), h.toFloat()) < 8f)
            for (x in states) assertTrue("$msg 音準線和唱過的顏色太像", CoverColors.distinct(t.note, x))
        }
    }

    @Test fun picksCoverOnlyForSameSongAndArtist() {
        fun song(n: String, a: String, d: Int, u: String) =
            """{"songname":"$n","singername":"$a","duration":$d,"trans_param":{"union_cover":"$u"}}"""
        val json = """{"data":{"info":[
            ${song("ABC", "別人", 200, "http://x.com/{size}/other.jpg")},
            ${song("ABC", "Tester", 90, "http://x.com/{size}/short.jpg")},
            ${song("ABC", "Tester", 201, "http://x.com/{size}/right.jpg")},
            ${song("ABC", "Tester", 200, "")}]}}"""
        val key = LyricsFetcher.canonicalKey("ABC", "Tester")
        assertEquals("https://x.com/400/right.jpg", CoverSearch.pick(json, key, 200_000))
        assertNull(CoverSearch.pick(json, LyricsFetcher.canonicalKey("ABC", "沒有這個人"), 200_000))
        assertNull(CoverSearch.pick("壞掉的內容", key, 0))
    }
}

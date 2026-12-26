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

    @Test fun accentFamilies() {
        fun accent(rgb: Long) = CoverColors.themeFrom(IntArray(64) { rgb.toInt() })!!.accent
        assertEquals("深藍", CoverColors.ICE, accent(0xFF1B2F6B))
        assertEquals("紫", CoverColors.LAVENDER, accent(0xFF5B2C83))
        assertEquals("紅", CoverColors.CORAL, accent(0xFFB01C24))
        assertEquals("棕", CoverColors.CHAMPAGNE, accent(0xFF6B4226))
        assertEquals("綠", CoverColors.EMERALD, accent(0xFF2E6B3A))
        assertEquals("深灰", CoverColors.MINT, accent(0xFF2B2B2D))
    }

    /** 各種色相、深淺，再加上全白、黑底白塊的封面：歌詞區的強調色、上區的白字都要看得清楚 */
    @Test fun readableForEveryCover() {
        val covers = ArrayList<IntArray>()
        for (h in 0 until 360 step 10) for (s in floatArrayOf(0.3f, 0.6f, 1f)) for (l in floatArrayOf(0.2f, 0.5f, 0.8f))
            covers += IntArray(64) { CoverColors.hsl(h.toFloat(), s, l) }
        covers += IntArray(64) { -1 }
        covers += IntArray(100) { if (it < 80) 0xFF000000.toInt() else -1 }
        for (px in covers) {
            val t = CoverColors.themeFrom(px)!!
            val msg = "%08x".format(px[px.size - 1])
            val c = px[px.size - 1]   // 最亮的那塊
            assertTrue(msg, CoverColors.contrast(t.accent, CoverColors.mix(c, t.bgMid, t.scrimMid)) >= CoverColors.MIN_CONTRAST)
            assertTrue(msg, CoverColors.contrast(-1, CoverColors.mix(c, t.bgTop, t.scrimTop)) >= CoverColors.TOP_CONTRAST)
            assertTrue(msg, CoverColors.contrast(t.onAccent, t.accent) >= CoverColors.MIN_CONTRAST)
            assertTrue("$msg 唱到的字要和白色歌詞分得開", CoverColors.distinct(t.accent, -1))
        }
    }

    @Test fun themeTransitionStartsAndEndsExactly() {
        val a = CoverTheme.DEFAULT; val b = CoverColors.themeFrom(IntArray(64) { 0xFFB01C24.toInt() })!!
        assertEquals(a, a.towards(b, 0f))
        assertEquals(b.accent, a.towards(b, 1f).accent)
    }

    @Test fun blurKeepsFlatAreasAndLayout() {
        val flat = IntArray(12 * 7) { 0xFF336699.toInt() }
        assertTrue(CoverColors.blur(flat, 12, 7, 2).all { it == 0xFF336699.toInt() })
        // 左黑右白的非正方形圖：模糊後左邊仍黑、右邊仍白（沒有轉置錯）
        val half = IntArray(40 * 9) { if (it % 40 < 20) 0xFF000000.toInt() else -1 }
        val out = CoverColors.blur(half, 40, 9, 2)
        assertEquals(0xFF000000.toInt(), out[4 * 40 + 2]); assertEquals(-1, out[4 * 40 + 37])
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

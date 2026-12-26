package com.tim.karaoke

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 逐字跳動、放大的時間計算 */
class WordPopTest {
    @Test fun popsWhenSungAndReturnsToRest() {
        assertEquals(0f, WordPop.amount(999, 1000, 300), 0f)
        assertTrue("唱到後 90ms 要到最高點", WordPop.amount(1090, 1000, 300) > 0.99f)
        assertEquals("唱完 160ms 後回到原本大小", 0f, WordPop.amount(1300 + 160, 1000, 300), 0.001f)
        assertEquals("長音期間維持一點放大", 0.35f, WordPop.amount(2500, 1000, 3000), 0.001f)
    }

    /** 不管字多短多長，相鄰 5ms 的變化都要小，否則看起來會閃一下 */
    @Test fun motionHasNoJumps() {
        for (dur in longArrayOf(0, 40, 90, 150, 270, 1200)) {
            var prev = 0f
            for (t in -20L..2000L step 5) {
                val a = WordPop.amount(t, 0, dur)
                assertTrue("dur=$dur t=$t", a in 0f..1f && kotlin.math.abs(a - prev) < 0.13f)
                prev = a
            }
        }
    }

    @Test fun splitsWordWithSeveralChineseCharsEvenly() {
        val segs = WordPop.segments(LyricLine(0, "晴天love", listOf(Word(0, 400, 0, 2), Word(400, 300, 2, 6))), 0, 1) { 0 }
        assertEquals(listOf(0 to 1, 1 to 2, 2 to 6), segs.map { it.from to it.to })
        assertEquals(listOf(0L, 200L, 400L), segs.map { it.startMs })
        assertTrue(segs.all { it.pop })
    }

    /** 每個字元剛好畫一次：逐字時間沒涵蓋到的字也不能漏掉 */
    @Test fun coversEveryCharacterOnce() {
        val l = LyricLine(0, "(我) 愛你!", listOf(Word(0, 100, 1, 2), Word(100, 100, 4, 5), Word(200, 100, 5, 6)))
        val segs = WordPop.segments(l, 0, 2) { if (it < 4) 0 else 1 }
        assertEquals((0 until l.text.length).toList(), segs.flatMap { it.from until it.to })
    }

    /** 倒數圓點：每秒填滿一顆，填滿剛好開唱；後面的歌詞開唱前不變色，換行也要拆開 */
    @Test fun countdownFillsLikeLyrics() {
        val lines = listOf(LyricLine(10_000, "第一句歌詞"))
        assertEquals(null, Lrc.leadInLine(lines, -1, 6_999, true))
        val l = Lrc.leadInLine(lines, -1, 8_500, true)!!
        assertEquals("●●● 第一句歌詞", l.text)
        val segs = WordPop.segments(l, 0, 2) { if (it < 6) 0 else 1 }
        assertEquals(listOf(0 to 1, 1 to 2, 2 to 3, 3 to 6, 6 to 9), segs.map { it.from to it.to })
        fun fill(t: Long) = segs.map { WordPop.progress(t, it.startMs, it.durMs) }
        assertEquals(listOf(1f, 0.5f, 0f, 0f, 0f), fill(8_500))
        assertEquals(listOf(1f, 1f, 0.999f, 0f, 0f), fill(9_999))
        assertEquals("同一次倒數每幀都要相等，畫面才不用重新排版", l, Lrc.leadInLine(lines, -1, 9_200, true))
    }

    @Test fun lineTimedLyricsFillRowByRowWithoutPop() {
        val segs = WordPop.segments(LyricLine(1000, "一二三四"), 5000, 2) { if (it < 2) 0 else 1 }
        assertEquals(listOf(1000L, 3000L), segs.map { it.startMs })
        assertTrue(segs.none { it.pop })
        assertEquals(0.5f, WordPop.progress(2000, segs[0].startMs, segs[0].durMs), 0.001f)
    }
}

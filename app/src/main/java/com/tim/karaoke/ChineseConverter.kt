package com.tim.karaoke

import android.content.Context

/**
 * 簡體 → 台灣繁體（含台灣慣用詞），等同 OpenCC s2twp 的兩段轉換：
 *   1) STPhrases + STCharacters（最大正向匹配）
 *   2) TWPhrases + TWVariantsPhrases + TWVariants
 * 字典來自 OpenCC (Apache-2.0)，放在 assets/opencc。
 */
object ChineseConverter {
    @Volatile private var stage1: HashMap<String, String>? = null
    @Volatile private var stage2: HashMap<String, String>? = null
    @Volatile private var ts: HashMap<String, String>? = null
    private var max1 = 1
    private var max2 = 1
    private var maxTs = 1

    val ready get() = stage1 != null && stage2 != null

    @Synchronized
    fun ensureLoaded(ctx: Context) {
        if (ready) return
        val a = HashMap<String, String>(65536)
        load(ctx, "STPhrases", a)
        load(ctx, "STCharacters", a)
        val b = HashMap<String, String>(2048)
        load(ctx, "TWPhrases", b)
        load(ctx, "TWVariantsPhrases", b)
        load(ctx, "TWVariants", b)
        val t = HashMap<String, String>(8192)
        load(ctx, "TSPhrases", t)
        load(ctx, "TSCharacters", t)
        maxTs = t.keys.maxOfOrNull { it.length } ?: 1
        ts = t
        max1 = a.keys.maxOfOrNull { it.length } ?: 1
        max2 = b.keys.maxOfOrNull { it.length } ?: 1
        stage2 = b
        stage1 = a
    }

    private fun load(ctx: Context, name: String, m: HashMap<String, String>) {
        try {
            ctx.assets.open("opencc/$name.txt").bufferedReader(Charsets.UTF_8).useLines { seq ->
                seq.forEach { line ->
                    if (line.isEmpty() || line.startsWith("#")) return@forEach
                    val tab = line.indexOf('\t')
                    if (tab <= 0) return@forEach
                    val key = line.substring(0, tab)
                    if (m.containsKey(key)) return@forEach
                    val v = line.substring(tab + 1).trim()
                    val sp = v.indexOf(' ')
                    m[key] = if (sp > 0) v.substring(0, sp) else v
                }
            }
        } catch (_: Exception) {
        }
    }

    fun convert(s: String): String {
        val a = stage1 ?: return s
        val b = stage2 ?: return s
        return mm(mm(s, a, max1), b, max2)
    }

    /** 繁 → 簡（搜尋酷狗用；酷狗曲庫以簡體為主） */
    fun toSimplified(s: String): String {
        val t = ts ?: return s
        return mm(s, t, maxTs)
    }

    private fun mm(s: String, m: HashMap<String, String>, maxLen: Int): String {
        val sb = StringBuilder(s.length + 4)
        var i = 0
        while (i < s.length) {
            var l = minOf(maxLen, s.length - i)
            var matched = false
            while (l > 0) {
                val v = m[s.substring(i, i + l)]
                if (v != null) {
                    sb.append(v); i += l; matched = true
                    break
                }
                l--
            }
            if (!matched) {
                sb.append(s[i]); i++
            }
        }
        return sb.toString()
    }

    /** 簡轉繁；整句轉換後長度不變就直接沿用逐字範圍，否則逐字各自轉換 */
    fun convLine(l: LyricLine): LyricLine {
        val t = convert(l.text)
        if (l.words.isEmpty() || t.length == l.text.length) return l.copy(text = t)
        val sb = StringBuilder()
        val ws = l.words.map { w ->
            val part = convert(l.text.substring(w.from, w.to))
            val f = sb.length
            sb.append(part)
            w.copy(from = f, to = sb.length)
        }
        return LyricLine(l.timeMs, sb.toString(), ws)
    }
}

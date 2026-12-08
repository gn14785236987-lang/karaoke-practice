package com.tim.karaoke

import android.content.Context
import java.io.File

/**
 * 懸浮歌詞與跟唱共用的歌詞儲存：存在學旋律同一個資料夾（companion/<歌曲ID>/lyrics.txt），
 * 歌曲 ID 用跨播放器的正規化識別碼。在跟唱換過的歌詞懸浮窗也會用，反之亦然。
 * key 格式沿用懸浮歌詞服務的「歌名|歌手」。
 */
class LyricsCache(private val ctx: Context) {
    private fun entry(key: String): SongEntry? {
        val t = key.substringBefore('|')
        val a = key.substringAfter('|', "")
        val k = LyricsFetcher.canonicalKey(t, a)
        if (k.isEmpty()) return null
        return SongEntry(File(ctx.filesDir, "companion/${songIdOf(k)}")).also {
            if (it.title.isEmpty()) { it.title = t; it.artist = a; it.save() }
        }
    }

    fun get(key: String): Pair<String, String>? = try {
        val e = entry(key)
        if (e == null || !e.hasLyrics) null else (e.lyricsSourceLabel.ifEmpty { "已存歌詞" } to e.lyricsFile.readText(Charsets.UTF_8))
    } catch (_: Exception) {
        null
    }

    fun put(key: String, source: String, lrc: String) {
        try {
            val e = entry(key) ?: return
            SongImporter.saveLyrics(ctx, e, lrc)
            e.lyricsSourceLabel = source
            e.save()
        } catch (_: Exception) {
        }
    }

    fun remove(key: String) {
        entry(key)?.lyricsFile?.delete()
    }

    /** 清除所有歌詞（音準線保留），之後會重新下載 */
    fun clear() {
        File(ctx.filesDir, "companion").listFiles()?.forEach { File(it, "lyrics.txt").delete() }
    }
}

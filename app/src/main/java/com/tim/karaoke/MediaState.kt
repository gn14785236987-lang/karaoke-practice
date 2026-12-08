package com.tim.karaoke

import android.content.ComponentName
import android.content.Context
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.SystemClock
import android.provider.Settings
import android.service.notification.NotificationListenerService


/**
 * 目前正在播放的音樂 App（優先酷狗）：歌名、歌手、長度、播放位置。
 * 用輪詢（每秒 refresh 一次），不需要常駐服務。
 */
object MediaState {
    /** 安全調進度：播放器不支援（如 Spotify 免費版）或丟例外時回傳 false，不讓 App 當掉 */
    fun safeSeek(c: MediaController?, ms: Long): Boolean {
        if (c == null) return false
        return try {
            val acts = c.playbackState?.actions ?: 0L
            if (acts and PlaybackState.ACTION_SEEK_TO == 0L) return false
            c.transportControls.seekTo(ms.coerceAtLeast(0L)); true
        } catch (t: Throwable) {
            android.util.Log.w("Karaoke", "seek failed", t); false
        }
    }

    @Volatile var controller: MediaController? = null
        private set

    fun listenerEnabled(ctx: Context): Boolean {
        val s = Settings.Secure.getString(ctx.contentResolver, "enabled_notification_listeners") ?: return false
        return s.contains(ctx.packageName)
    }

    private fun isPlaying(c: MediaController) = c.playbackState?.state == PlaybackState.STATE_PLAYING

    /** 重新挑選播放中的 App：播放中優先，其次酷狗，其次目前這個 */
    fun refresh(ctx: Context) {
        val list = try {
            ctx.getSystemService(MediaSessionManager::class.java)
                .getActiveSessions(ComponentName(ctx, LyricListenerService::class.java))
        } catch (_: Exception) {
            emptyList()
        }
        val cur = controller
        val pick = list.firstOrNull { isPlaying(it) && it.packageName.startsWith("com.kugou") }
            ?: list.firstOrNull { isPlaying(it) }
            ?: list.firstOrNull { cur != null && it.sessionToken == cur.sessionToken }
            ?: list.firstOrNull { it.packageName.startsWith("com.kugou") }
            ?: list.firstOrNull()
        controller = pick
    }

    val playing: Boolean get() = controller?.let { isPlaying(it) } ?: false
    val packageName: String get() = controller?.packageName ?: ""
    // 酷狗開「車載／藍牙歌詞」時，媒體資訊的標題會被換成歌詞或「歌手全名」，歌手欄變成縮寫；
    // 但它通知列上的標題／內文仍是正確的歌名／歌手 → 酷狗以通知為準。
    @Volatile var notifPkg = ""
    @Volatile var notifTitle = ""
    @Volatile var notifArtist = ""

    /**
     * 修正標題／歌手：只在「車載歌詞」那種樣子時才用通知的值——
     * 媒體資訊的歌手是通知歌手的縮寫（Tank vs Tank吕建忠）。其他不一致不亂改，交給 metaConsistent 判斷。
     */
    fun fixMeta(pkg: String, t: String, a: String): Pair<String, String> {
        if (!pkg.startsWith("com.kugou") || pkg != notifPkg || notifTitle.isBlank()) return t to a
        val carLyric = a.isNotBlank() && notifArtist != a && notifArtist.startsWith(a)
        return if (carLyric || a.isBlank()) notifTitle to notifArtist.ifBlank { a } else t to a
    }

    /** 酷狗的媒體資訊和通知列（修正後）是否一致；不一致時不要學旋律，免得存錯歌名 */
    val metaConsistent: Boolean get() {
        val pkg = packageName
        if (!pkg.startsWith("com.kugou") || pkg != notifPkg || notifTitle.isBlank()) return true
        return title == notifTitle && (notifArtist.isBlank() || artist == notifArtist)
    }

    private val rawTitle get() = controller?.metadata?.getString(MediaMetadata.METADATA_KEY_TITLE) ?: ""
    private val rawArtist get() = controller?.metadata?.getString(MediaMetadata.METADATA_KEY_ARTIST) ?: ""
    val title: String get() = fixMeta(packageName, rawTitle, rawArtist).first
    val artist: String get() = fixMeta(packageName, rawTitle, rawArtist).second
    val durationMs: Long get() = controller?.metadata?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0L

    /** 播放位置（ms）：最後回報位置 + 經過時間 × 速度 */
    fun position(): Long {
        val s = controller?.playbackState ?: return 0
        var p = s.position
        if (s.state == PlaybackState.STATE_PLAYING && s.lastPositionUpdateTime > 0) {
            p += ((SystemClock.elapsedRealtime() - s.lastPositionUpdateTime) * s.playbackSpeed).toLong()
        }
        return p.coerceAtLeast(0)
    }

    /** 歌曲識別：去掉 (Live)、伴奏 等字樣，避免人聲／原曲／伴奏被當成不同首 */
    val songKey: String
        get() = LyricsFetcher.canonicalKey(title, artist)

    /** 舊版識別碼（v0.1.43 以前）：共享歌庫裡舊上傳的歌用這個當 ID */
    val legacyKey: String
        get() {
            val t = LyricsFetcher.cleanTitle(title).replace(Regex("""\s*[-–]\s*(伴奏|伴唱|原唱|原曲|人聲|人声).*$"""), "")
            return if (t.isBlank()) "" else "$t|$artist"
        }
}

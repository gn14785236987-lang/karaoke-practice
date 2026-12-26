package com.tim.karaoke

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Intent
import android.content.SharedPreferences
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSession
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.service.notification.NotificationListenerService
import java.util.concurrent.Executors

/**
 * 核心：透過通知存取權限讀取其他 App 的 MediaSession（酷狗），
 * 取得歌名/歌手/長度/播放位置，抓歌詞，驅動懸浮窗，並可 seek。
 */
class LyricListenerService : NotificationListenerService(),
    SharedPreferences.OnSharedPreferenceChangeListener {

    companion object {
        @Volatile var instance: LyricListenerService? = null
        const val CHANNEL = "control"
        const val NOTIF_ID = 1001
    }

    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()
    private var msm: MediaSessionManager? = null
    lateinit var cfg: Config
        private set
    private var overlay: OverlayController? = null

    private var controller: MediaController? = null
    private var state: PlaybackState? = null

    // ---- 目前歌曲狀態（主執行緒讀寫）----
    var songKey = ""; private set
    var title = ""; private set
    var artist = ""; private set
    var durationMs = 0L; private set
    var source = ""; private set
    var statusText = ""; private set
    val playerPackage get() = controller?.packageName ?: ""
    val canSeek get() = ((state?.actions ?: 0L) and PlaybackState.ACTION_SEEK_TO) != 0L
    var lines: List<LyricLine> = emptyList(); private set

    /** 全螢幕歌詞開著時，懸浮窗先收起來 */
    var fullscreenOpen = false
        set(v) { field = v; render() }
    private var candidates: List<Candidate> = emptyList()
    private var candIdx = -1
    private var generation = 0

    private fun component() = ComponentName(this, LyricListenerService::class.java)

    private val sessionsListener = MediaSessionManager.OnActiveSessionsChangedListener { list ->
        onSessions(list ?: emptyList())
    }

    /**
     * 監聽「所有」活躍的媒體 session，而不只目前這個：
     * 任何一個 App 開始播放，就切換過去（以最新播放的 App 為準）。
     */
    private inner class Watcher(val c: MediaController) : MediaController.Callback() {
        override fun onMetadataChanged(metadata: MediaMetadata?) {
            log("${shortPkg(c)} META ${metadata?.getString(MediaMetadata.METADATA_KEY_TITLE)} dur=${metadata?.getLong(MediaMetadata.METADATA_KEY_DURATION)}")
            if (isCurrent(c)) onMeta(metadata)
        }

        override fun onPlaybackStateChanged(s: PlaybackState?) {
            log("${shortPkg(c)} STATE ${stateName(s)} pos=${s?.position} spd=${s?.playbackSpeed} upd=${s?.lastPositionUpdateTime}")
            if (guardKugouAutoPlay(c, s)) return
            if (isActiveState(s) && !isCurrent(c) && allowed(c)) {
                switchTo(c)
                return
            }
            if (isCurrent(c)) {
                state = s
                // 目前的暫停/停止了，而另一個正在播 → 切過去
                if (!isActiveState(s)) {
                    watchers.values.firstOrNull { it.c !== c && allowed(it.c) && isActiveState(it.c.playbackState) }
                        ?.let { switchTo(it.c); return }
                }
                render()
                scheduleTick()
            }
        }

        override fun onSessionDestroyed() {
            log("${shortPkg(c)} SESSION_DESTROYED")
            if (isKugou(c)) markKugouGone()
            main.post { refreshSessions() }
        }
    }

    // ---- 事件記錄（診斷用）----
    private val eventLog = ArrayDeque<String>()

    fun log(msg: String) {
        val t = android.text.format.DateFormat.format("HH:mm:ss", System.currentTimeMillis())
        val ms = System.currentTimeMillis() % 1000
        eventLog.addLast("$t.${"%03d".format(ms)} $msg")
        while (eventLog.size > 300) eventLog.removeFirst()
    }

    fun eventLogText(): String = eventLog.joinToString("\n")

    fun clearLog() = eventLog.clear()

    private fun stateName(s: PlaybackState?): String = when (s?.state) {
        null -> "null"
        PlaybackState.STATE_NONE -> "NONE"
        PlaybackState.STATE_STOPPED -> "STOPPED"
        PlaybackState.STATE_PAUSED -> "PAUSED"
        PlaybackState.STATE_PLAYING -> "PLAYING"
        PlaybackState.STATE_BUFFERING -> "BUFFERING"
        PlaybackState.STATE_CONNECTING -> "CONNECTING"
        PlaybackState.STATE_ERROR -> "ERROR"
        PlaybackState.STATE_SKIPPING_TO_NEXT -> "SKIP_NEXT"
        PlaybackState.STATE_SKIPPING_TO_PREVIOUS -> "SKIP_PREV"
        else -> s.state.toString()
    }

    private fun shortPkg(c: MediaController) = c.packageName.substringAfterLast('.')

    // ---- 酷狗被清除後自動播放的防護 ----
    private var kugouGoneAt = 0L
    var lastEvent = ""; private set

    private fun isKugou(c: MediaController) = c.packageName.startsWith("com.kugou")

    private fun markKugouGone() {
        kugouGoneAt = SystemClock.elapsedRealtime()
    }

    /** 酷狗 session 消失後 12 秒內又出現新的 session 並開始播放 → 視為自動復播，送出暫停 */
    private fun guardKugouAutoPlay(c: MediaController, s: PlaybackState?): Boolean {
        if (!cfg.blockKugouAutoplay || !isKugou(c) || !isActiveState(s)) return false
        if (kugouGoneAt == 0L || SystemClock.elapsedRealtime() - kugouGoneAt > 12_000) return false
        kugouGoneAt = 0L
        c.transportControls.pause()
        log("GUARD 送出暫停")
        lastEvent = "${android.text.format.DateFormat.format("HH:mm:ss", System.currentTimeMillis())} 酷狗被清除後自動播放，已幫你暫停"
        return true
    }

    private val watchers = LinkedHashMap<MediaSession.Token, Watcher>()

    private fun isActiveState(s: PlaybackState?) =
        s?.state == PlaybackState.STATE_PLAYING || s?.state == PlaybackState.STATE_BUFFERING

    private fun isCurrent(c: MediaController) = controller?.sessionToken == c.sessionToken

    private fun allowed(c: MediaController) = cfg.isAllowed(c.packageName)

    private fun switchTo(c: MediaController) {
        controller = c
        state = c.playbackState
        onMeta(c.metadata)
        render()
        scheduleTick()
    }

    private val tick = object : Runnable {
        override fun run() {
            FloatPitch.refreshIfChanged(this@LyricListenerService, title, artist)
            render()
            if (isPlaying()) main.postDelayed(this, 50)
        }
    }

    // ================= lifecycle =================

    override fun onListenerConnected() {
        super.onListenerConnected()
        instance = this
        log("LISTENER 連線 pid=${android.os.Process.myPid()} 收音=${if (FloatPitch.micOn(this)) "開" else "關"}")
        cfg = Config(Prefs.get(this))
        cfg.sp.registerOnSharedPreferenceChangeListener(this)
        io.execute { ChineseConverter.ensureLoaded(this) }
        createChannel()
        overlay = OverlayController(this, this)
        val m = getSystemService(MediaSessionManager::class.java)
        msm = m
        try {
            m.addOnActiveSessionsChangedListener(sessionsListener, component(), main)
        } catch (_: SecurityException) {
        }
        try { activeNotifications?.forEach { readPlayerNotif(it) } } catch (_: Exception) { }
        refreshSessions()
        postControlNotification()
        render()
    }

    override fun onNotificationPosted(sbn: android.service.notification.StatusBarNotification?) {
        sbn ?: return
        if (readPlayerNotif(sbn) && controller?.packageName == sbn.packageName) onMeta(controller?.metadata)
    }

    override fun onNotificationRemoved(sbn: android.service.notification.StatusBarNotification?) {
        sbn ?: return
        if (sbn.packageName == MediaState.notifPkg && (sbn.notification.flags and Notification.FLAG_ONGOING_EVENT) != 0) {
            MediaState.notifPkg = ""; MediaState.notifTitle = ""; MediaState.notifArtist = ""
        }
    }

    /** 目前播放器「媒體播放通知」上的大圖（封面）；只看這個播放器，不看其他 App 的通知。可在背景執行緒呼叫 */
    fun playerNotificationArt(pkg: String): android.graphics.Bitmap? {
        if (pkg.isEmpty()) return null
        return try {
            val n = activeNotifications?.filter { it.packageName == pkg }?.map { it.notification }
                ?.filter { it.extras?.containsKey(Notification.EXTRA_MEDIA_SESSION) == true || (it.flags and Notification.FLAG_ONGOING_EVENT) != 0 }
                ?.firstOrNull { it.getLargeIcon() != null } ?: return null
            (n.getLargeIcon()?.loadDrawable(this) as? android.graphics.drawable.BitmapDrawable)?.bitmap
        } catch (_: Exception) { null }
    }

    /** 記下酷狗通知上的歌名／歌手；有變動回傳 true */
    private fun readPlayerNotif(sbn: android.service.notification.StatusBarNotification): Boolean {
        if (!sbn.packageName.startsWith("com.kugou")) return false
        val ex = sbn.notification?.extras ?: return false
        val ongoing = (sbn.notification.flags and Notification.FLAG_ONGOING_EVENT) != 0
        if (!ex.containsKey(Notification.EXTRA_MEDIA_SESSION) && !ongoing) return false
        val t = ex.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val a = ex.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()
        if (t.isEmpty()) return false
        if (t == MediaState.notifTitle && a == MediaState.notifArtist && sbn.packageName == MediaState.notifPkg) return false
        MediaState.notifPkg = sbn.packageName; MediaState.notifTitle = t; MediaState.notifArtist = a
        return true
    }

    override fun onListenerDisconnected() {
        teardown()
        super.onListenerDisconnected()
        try {
            requestRebind(component())
        } catch (_: Exception) {
        }
    }

    override fun onDestroy() {
        teardown()
        io.shutdownNow()
        super.onDestroy()
    }

    private fun teardown() {
        main.removeCallbacks(tick)
        try {
            msm?.removeOnActiveSessionsChangedListener(sessionsListener)
        } catch (_: Exception) {
        }
        for (w in watchers.values) w.c.unregisterCallback(w)
        watchers.clear()
        controller = null
        overlay?.destroy()
        overlay = null
        if (this::cfg.isInitialized) cfg.sp.unregisterOnSharedPreferenceChangeListener(this)
        getSystemService(NotificationManager::class.java)?.cancel(NOTIF_ID)
        if (instance === this) instance = null
    }

    // ================= media session =================

    private fun refreshSessions() {
        val m = msm ?: return
        val list = try {
            m.getActiveSessions(component())
        } catch (_: SecurityException) {
            emptyList()
        }
        onSessions(list)
    }

    private fun onSessions(list: List<MediaController>) {
        log("SESSIONS [" + list.joinToString { shortPkg(it) + ":" + stateName(it.playbackState) + ":" + Integer.toHexString(it.sessionToken.hashCode()) } + "]")
        // 同步 watcher：新的註冊、消失的移除
        val tokens = list.map { it.sessionToken }.toSet()
        val iter = watchers.entries.iterator()
        while (iter.hasNext()) {
            val e = iter.next()
            if (e.key !in tokens) {
                if (isKugou(e.value.c)) markKugouGone()
                e.value.c.unregisterCallback(e.value); iter.remove()
            }
        }
        for (c in list) {
            cfg.markSeen(c.packageName)
            if (!watchers.containsKey(c.sessionToken)) {
                val w = Watcher(c)
                c.registerCallback(w, main)
                watchers[c.sessionToken] = w
                guardKugouAutoPlay(c, c.playbackState)
            }
        }

        val candidates = list.filter { allowed(it) }
        val cur = candidates.firstOrNull { isCurrent(it) }
        // 目前的還在播就維持；否則挑正在播的（清單順序＝系統判定的最近活躍）；都沒播就維持目前或第一個
        val pick = if (cur != null && isActiveState(cur.playbackState)) cur
        else candidates.firstOrNull { isActiveState(it.playbackState) } ?: cur ?: candidates.firstOrNull()

        if (pick == null) {
            if (controller != null) {
                controller = null; state = null; onMeta(null)
            }
            return
        }
        if (isCurrent(pick)) return
        switchTo(pick)
    }

    private fun onMeta(m: MediaMetadata?) {
        var t = m?.getString(MediaMetadata.METADATA_KEY_TITLE).orEmpty().trim()
        var a = (m?.getString(MediaMetadata.METADATA_KEY_ARTIST)
            ?: m?.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST)).orEmpty().trim()
        MediaState.fixMeta(controller?.packageName ?: "", t, a).let { t = it.first; a = it.second }
        if (a.isBlank() && t.contains(" - ")) {
            a = t.substringBefore(" - ").trim()
            t = t.substringAfter(" - ").trim()
        }
        val dur = m?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0L
        val key = "$t|$a"
        if (key == songKey) {
            if (dur > 0) durationMs = dur
            return
        }
        // 防呆：酷狗「車載/藍牙歌詞」模式會把每句歌詞塞進標題，造成標題一直變。
        if (t.isNotBlank() && a == artist && dur > 0 && dur == durationMs && position() > 3000 && lines.isEmpty().not()) {
            return
        }
        songKey = key
        title = t
        artist = a
        durationMs = dur
        lines = emptyList()
        candidates = emptyList()
        candIdx = -1
        source = ""
        if (t.isBlank()) {
            statusText = ""
            render(); return
        }
        statusText = "搜尋歌詞中…"
        render()
        loadLyrics(forceNetwork = false)
        FloatPitch.loadFor(this, t, a)
    }

    // ================= lyrics =================

    private class Loaded(val lines: List<LyricLine>, val source: String, val cands: List<Candidate>, val idx: Int)

    fun loadLyrics(forceNetwork: Boolean) {
        val key = songKey
        val t = title
        val a = artist
        val dur = durationMs
        if (t.isBlank()) return
        val gen = ++generation
        statusText = "搜尋歌詞中…"
        render()
        io.execute {
            ChineseConverter.ensureLoaded(this)
            val cache = LyricsCache(this)
            var res: Loaded? = null
            if (!forceNetwork) {
                val c = cache.get(key)
                if (c != null) {
                    val l = Lrc.parse(c.second)
                    if (l.isNotEmpty()) res = Loaded(l, c.first, emptyList(), -1)
                }
            }
            if (res == null) {
                val cands = LyricsFetcher.search(LyricsFetcher.cleanTitle(t), a, dur)
                for ((i, c) in cands.withIndex()) {
                    val lrc = c.fetch() ?: continue
                    val l = Lrc.parse(lrc)
                    if (l.size >= 3) {
                        cache.put(key, c.label, lrc)
                        res = Loaded(l, c.label, cands, i)
                        break
                    }
                }
                if (res == null) res = Loaded(emptyList(), "", cands, -1)
            }
            deliver(gen, res, "找不到歌詞")
        }
    }

    /** 搜尋這首歌的全部歌詞版本（給選單用）。結果在主執行緒回傳；等待期間換歌了就不回傳 */
    fun findCandidates(cb: (List<Candidate>) -> Unit) {
        val key = songKey
        val t = title
        val a = artist
        val dur = durationMs
        if (t.isBlank()) return cb(emptyList())
        if (candidates.isNotEmpty()) return cb(candidates)
        io.execute {
            val found = try {
                ChineseConverter.ensureLoaded(this)
                LyricsFetcher.search(LyricsFetcher.cleanTitle(t), a, dur)
            } catch (_: Exception) { emptyList() }
            main.post {
                if (key != songKey) return@post
                if (candidates.isEmpty()) candidates = found
                cb(candidates)
            }
        }
    }

    /** 目前用的是不是這個版本。從快取載入的只記得來源名稱，同名版本有好幾個時無法分辨，就都不標 */
    fun isCurrentCandidate(c: Candidate): Boolean =
        if (candIdx >= 0) candidates.getOrNull(candIdx) === c
        else c.label == source && candidates.count { it.label == source } == 1

    /** 直接換成選單裡點的那個版本；done(false)＝下載失敗，維持原本的歌詞 */
    fun useCandidate(c: Candidate, done: (Boolean) -> Unit) {
        val key = songKey
        val cands = candidates
        val gen = ++generation
        io.execute {
            val lrc = try { c.fetch() } catch (_: Exception) { null }
            val l = lrc?.let { Lrc.parse(it) }.orEmpty()
            if (lrc == null || l.isEmpty()) {
                main.post {
                    if (gen != generation) return@post
                    if (lines.isEmpty()) statusText = "找不到歌詞"
                    render()
                    done(false)
                }
                return@execute
            }
            LyricsCache(this).put(key, c.label, lrc)
            deliver(gen, Loaded(l, c.label, cands, cands.indexOf(c)), "")
            main.post { if (gen == generation) done(true) }
        }
    }

    private fun deliver(gen: Int, res: Loaded, emptyMsg: String) {
        val conv = cfg.s2t
        val out = if (conv) res.lines.map { convLine(it) } else res.lines
        main.post {
            if (gen != generation) return@post
            lines = out
            source = res.source
            candidates = res.cands
            candIdx = res.idx
            statusText = if (out.isEmpty()) emptyMsg else ""
            render()
            scheduleTick()
        }
    }

    private fun convLine(l: LyricLine) = ChineseConverter.convLine(l)

    fun clearCacheForCurrent() {
        if (songKey.isNotEmpty()) LyricsCache(this).remove(songKey)
    }

    // ================= playback =================

    fun isPlaying() = state?.state == PlaybackState.STATE_PLAYING

    fun position(): Long {
        val s = state ?: return 0L
        var p = s.position
        if (s.state == PlaybackState.STATE_PLAYING && s.lastPositionUpdateTime > 0) {
            p += ((SystemClock.elapsedRealtime() - s.lastPositionUpdateTime) * s.playbackSpeed).toLong()
        }
        if (durationMs > 0) p = p.coerceAtMost(durationMs)
        return p.coerceAtLeast(0L)
    }

    /** 跟練歌「對齊工具」共用：歌詞偏移存在 align 設定（每首歌×每個播放器），符號相反 */
    private fun alignKey(): String =
        "l_${songIdOf(LyricsFetcher.canonicalKey(title, artist))}_${playerPackage}"

    /** 音準線偏移（跟練歌對齊工具同一個設定） */
    fun notesOffset(): Long = if (songKey.isEmpty()) 0L else
        getSharedPreferences("align", MODE_PRIVATE).getLong(
            "n_${songIdOf(LyricsFetcher.canonicalKey(title, artist))}_${playerPackage}",
            getSharedPreferences("align", MODE_PRIVATE).getLong(CompanionActivity.NOTES_DEFAULT_PREF, 0L))

    fun offset(): Int = if (songKey.isEmpty()) 0 else
        -getSharedPreferences("align", MODE_PRIVATE).getLong(alignKey(), 0L).toInt()

    fun adjustOffset(deltaMs: Int) {
        if (songKey.isEmpty()) return
        getSharedPreferences("align", MODE_PRIVATE).edit().putLong(alignKey(), -(offset() + deltaMs).toLong()).apply()
        render()
    }

    fun seekTo(ms: Long) {
        log("CMD seekTo $ms")
        if (!MediaState.safeSeek(controller, ms)) {
            android.widget.Toast.makeText(this, "這個播放器不能調進度", android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    fun playPause() {
        val c = controller ?: return
        log("CMD playPause (目前 ${stateName(c.playbackState)})")
        // 直接讀播放器當下狀態，避免用到過時的快取
        try { if (isActiveState(c.playbackState)) c.transportControls.pause() else c.transportControls.play() } catch (_: Throwable) { }
    }

    fun skipToPrevious() {
        try { controller?.transportControls?.skipToPrevious() } catch (_: Throwable) { }
    }

    fun skipToNext() {
        try { controller?.transportControls?.skipToNext() } catch (_: Throwable) { }
    }

    /**
     * 開啟目前播放的 App（像點通知列上播放器的通知）。
     * 優先用播放器通知本身的點擊動作，其次 MediaSession 的 sessionActivity，最後直接開該 App。
     * 懸浮窗權限屬於「可從背景開啟畫面」的豁免；Android 14+ 送 PendingIntent 時要明確選擇使用這個豁免。
     */
    fun openPlayerApp(): Boolean {
        val c = controller
        val pkg = c?.packageName ?: MediaState.notifPkg
        if (pkg.isBlank()) { log("開啟播放 App：目前沒有播放器"); return false }
        val opts = if (android.os.Build.VERSION.SDK_INT >= 34)
            android.app.ActivityOptions.makeBasic()
                .setPendingIntentBackgroundActivityStartMode(android.app.ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED)
                .toBundle()
        else null
        fun sendPi(pi: PendingIntent?, how: String): Boolean {
            if (pi == null) return false
            return try {
                pi.send(this, 0, null, null, null, null, opts)
                log("開啟播放 App：$how ($pkg)"); true
            } catch (t: Throwable) { log("開啟播放 App：$how 失敗 ${t.javaClass.simpleName}"); false }
        }
        // 1. 播放器通知的點擊動作（有媒體工作階段的那則優先）
        val notif = try {
            activeNotifications?.filter { it.packageName == pkg && it.notification.contentIntent != null }
                ?.sortedByDescending {
                    (if (it.notification.extras?.containsKey(Notification.EXTRA_MEDIA_SESSION) == true) 2 else 0) +
                        (if ((it.notification.flags and Notification.FLAG_ONGOING_EVENT) != 0) 1 else 0)
                }?.firstOrNull()
        } catch (_: Throwable) { null }
        if (sendPi(notif?.notification?.contentIntent, "通知點擊動作")) return true
        // 2. MediaSession 指定的畫面
        if (sendPi(try { c?.sessionActivity } catch (_: Throwable) { null }, "sessionActivity")) return true
        // 3. 直接開 App（已在背景就帶回前景）
        return try {
            val i = packageManager.getLaunchIntentForPackage(pkg) ?: run { log("開啟播放 App：找不到 $pkg 的啟動畫面"); return false }
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
            startActivity(i)
            log("開啟播放 App：啟動畫面 ($pkg)"); true
        } catch (t: Throwable) { log("開啟播放 App：啟動失敗 ${t.javaClass.simpleName}"); false }
    }

    fun displayTitle(): String {
        val s = if (artist.isNotBlank()) "$title - $artist" else title
        return if (cfg.s2t) ChineseConverter.convert(s) else s
    }

    class Display(val line1: String, val line2: String, val current: LyricLine?, val pos: Long)

    /** 雙行：目前句 / 下一句；current 與 pos 供逐字高亮 */
    fun currentDisplay(): Display {
        if (title.isBlank()) return Display("", "", null, 0)
        if (lines.isEmpty()) return Display(statusText.ifEmpty { "♪" }, displayTitle(), null, 0)
        val p = position() + offset()
        val i = Lrc.indexAt(lines, p)
        // 逐字模式：圓點跟歌詞一樣填滿；逐字關閉時用 line1（每秒少一顆）
        Lrc.leadIn(lines, i, p)?.let { return Display(it, lines[i + 1].text, Lrc.leadInLine(lines, i, p, withText = false), p) }
        return if (i < 0) Display(displayTitle(), lines[0].text, null, p)
        else Display(lines[i].text, lines.getOrNull(i + 1)?.text ?: "", lines[i], p)
    }

    fun shouldShowOverlay(): Boolean {
        if (fullscreenOpen) return false
        if (!cfg.overlay) return false
        if (controller == null || title.isBlank()) return false
        if (cfg.hidePaused && !isPlaying()) return false
        return true
    }

    private fun render() {
        overlay?.render()
    }

    private fun scheduleTick() {
        main.removeCallbacks(tick)
        main.post(tick)
    }

    // ================= settings / notification =================

    override fun onSharedPreferenceChanged(sp: SharedPreferences?, key: String?) {
        when {
            key == Prefs.S2T -> loadLyrics(forceNetwork = false)
            key == Prefs.ALLOWED_PKGS -> refreshSessions()
            key == Prefs.SEEN_PKGS -> {}
            key != null && key.startsWith("off_") -> render()
            else -> {
                overlay?.applySettings()
                render()
            }
        }
        if (key == Prefs.OVERLAY || key == Prefs.LOCKED) postControlNotification()
        // 懸浮歌詞隱藏 → 懸浮練唱不收音（FloatMicService 自己看 shouldShowOverlay 關麥克風）；再顯示 → 依原本開關恢復
        if (key == Prefs.OVERLAY) {
            // 打開懸浮歌詞時「願」按鈕也一起打開；隱藏懸浮歌詞時「願」保留（各自獨立）
            if (cfg.overlay) cfg.sp.edit().putBoolean(Prefs.WISH_BTN, true).apply()
            // 隱藏時服務留著待命、只關麥克風（背景重開麥克風服務會被 Android 14+ 擋）；顯示時若服務不在就試著開
            if (cfg.overlay && FloatPitch.enabled(this)) try { FloatPitch.start(this) } catch (_: Exception) { }
        }
    }

    private fun createChannel() {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        val ch = NotificationChannel(CHANNEL, "懸浮歌詞控制", NotificationManager.IMPORTANCE_LOW)
        ch.setShowBadge(false)
        nm.createNotificationChannel(ch)
    }

    private fun actionIntent(action: String, req: Int): PendingIntent =
        PendingIntent.getBroadcast(
            this, req,
            Intent(this, ActionReceiver::class.java).setAction(action),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

    fun postControlNotification() {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val shown = cfg.overlay
        val locked = cfg.locked
        val n = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_note)
            .setContentTitle("動態歌詞＋練歌")
            .setContentText(
                (if (shown) "懸浮歌詞顯示中" else "懸浮歌詞已隱藏") + (if (locked) "（已鎖定）" else "")
            )
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(
                Notification.Action.Builder(
                    null as android.graphics.drawable.Icon?, if (shown) "隱藏" else "顯示",
                    actionIntent(ActionReceiver.TOGGLE_OVERLAY, 1)
                ).build()
            )
            .addAction(
                Notification.Action.Builder(
                    null as android.graphics.drawable.Icon?, if (locked) "解鎖" else "鎖定",
                    actionIntent(ActionReceiver.TOGGLE_LOCK, 2)
                ).build()
            )
            .build()
        try {
            nm.notify(NOTIF_ID, n)
        } catch (_: SecurityException) {
        }
    }
}

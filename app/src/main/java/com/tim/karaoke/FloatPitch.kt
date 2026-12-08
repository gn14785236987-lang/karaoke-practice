package com.tim.karaoke

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.IBinder
import java.io.File

/**
 * 懸浮練唱（勾選才開）：懸浮窗上方多一條迷你音準線，顯示你唱的音高。
 * 背景用麥克風要前景服務（通知列會常駐「懸浮練唱中」），比較耗電，所以預設關閉。
 */
object FloatPitch {
    const val PREF = "float_pitch"

    @Volatile var notes: List<Note> = emptyList()
        private set
    @Volatile var scorer: Scorer? = null
        private set
    @Volatile private var loadedFor = ""
    /** 懸浮窗註冊的接收者：每個音框呼叫一次 */
    @Volatile var sink: ((Long, Double, Boolean) -> Unit)? = null

    fun enabled(ctx: Context) = Prefs.get(ctx).getBoolean(PREF, false)

    /** 練唱收音（跟唱、練唱、懸浮練唱共用）：關掉就只顯示音準線，不開麥克風、不評分 */
    const val MIC_PREF = "practice_mic"
    fun micOn(ctx: Context) = Prefs.get(ctx).getBoolean(MIC_PREF, true)
    fun setMic(ctx: Context, on: Boolean) {
        Prefs.get(ctx).edit().putBoolean(MIC_PREF, on).apply()
        if (!on) stop(ctx) else if (enabled(ctx)) try { start(ctx) } catch (_: Exception) { }
    }

    /** 讀進來的音準線檔案修改時間（-1＝還沒讀；0＝當時沒有檔案）：同一首歌中途下載、學完或整理後會自動重讀 */
    @Volatile private var loadedStamp = -1L
    @Volatile private var lastCheck = 0L

    private fun notesFile(ctx: Context, k: String) = File(ctx.filesDir, "companion/${songIdOf(k)}/notes.txt")

    /** 換歌時載入這首的音準線（跟唱、學旋律、共享歌庫下載的都在同一個資料夾） */
    fun loadFor(ctx: Context, title: String, artist: String) {
        val k = LyricsFetcher.canonicalKey(title, artist)
        val stamp = if (k.isEmpty()) 0L else notesFile(ctx, k).lastModified()   // 檔案不存在時是 0
        if (k == loadedFor && stamp == loadedStamp) return
        val sameSong = k == loadedFor
        loadedFor = k
        loadedStamp = stamp
        // 換歌才先清空；同一首只是檔案更新就保留舊的線，讀好再換，避免閃一下
        if (!sameSong) { notes = emptyList(); scorer = null }
        status = if (k.isEmpty()) "沒有歌名，無法找音準線" else "讀取音準線中…"
        log("PITCH load「$title / $artist」key=$k id=${if (k.isEmpty()) "-" else songIdOf(k)} 檔案=${if (stamp > 0) "有" else "沒有"} 簡繁字典=${if (ChineseConverter.ready) "已載入" else "未載入"}")
        if (k.isEmpty()) return
        Thread {
            val e = SongEntry(File(ctx.filesDir, "companion/${songIdOf(k)}"))
            var err = ""
            val s = try { if (e.hasNotes) e.load().song else null } catch (ex: Exception) { err = ex.toString(); null }
            if (loadedFor != k || loadedStamp != stamp) return@Thread
            // 先設 scorer 再設 notes：懸浮窗是看 notes 換了沒才一起取 scorer
            scorer = s?.let { Scorer(it.notes) }
            notes = s?.notes ?: emptyList()
            status = when {
                err.isNotEmpty() -> "音準線讀取失敗"
                s == null -> "這首還沒有音準線"
                s.notes.isEmpty() -> "這首的音準線是空的"
                else -> ""
            }
            log("PITCH 讀完 key=$k 音符=${s?.notes?.size ?: 0}${if (err.isNotEmpty()) " 錯誤=$err" else ""}")
            // 本機沒有 → 像跟唱畫面一樣查共享歌庫、有就下載。以前只有跟唱畫面會下載，
            // 收音關掉後 App 在背景常被系統收掉，跟唱畫面不在了，切到本機沒有的歌就一直沒有線
            if (s == null && err.isEmpty()) main.post { fetchFromCloud(ctx.applicationContext, k, title, artist) }
        }.start()
    }

    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    @Volatile private var cloudTried = ""

    private fun fetchFromCloud(ctx: Context, k: String, title: String, artist: String) {
        if (loadedFor != k || cloudTried == k) return
        if (Cloud.uid == null) { status = "這首還沒有音準線（未登入共享歌庫）"; return }
        if (Learner.capturing && Learner.key == k) return
        cloudTried = k
        status = "本機沒有，查詢共享歌庫中…"
        val id = songIdOf(k)
        val t0 = LyricsFetcher.cleanTitle(title).replace(Regex("""\s*[-–]\s*(伴奏|伴唱|原唱|原曲|人聲|人声).*$"""), "")
        val legacy = if (t0.isBlank()) id else songIdOf("$t0|$artist")
        try {
            Cloud.lookup(k) { ids -> Cloud.versionsAny(listOf(id) + ids + legacy) { vs, err ->
                val v = vs?.firstOrNull()
                log("PITCH 共享歌庫 key=$k ${if (v != null) "有，下載（${v.uploaderName}）" else if (err != null) "查詢失敗 $err" else "沒有"}")
                if (v != null) {
                    try { Cloud.saveLocal(ctx, Cloud.CloudSong(id, title, artist), v) } catch (e: Exception) { log("PITCH 存檔失敗 $e") }
                    if (loadedFor == k) loadFor(ctx, title, artist)     // 檔案時間變了 → 重讀
                } else {
                    if (err != null) cloudTried = ""                    // 查詢失敗下次再試
                    if (loadedFor == k) status = if (err != null) "共享歌庫查詢失敗" else "這首還沒有音準線（共享歌庫也沒有）"
                }
            } }
        } catch (e: Exception) {
            cloudTried = ""
            status = "共享歌庫查詢失敗"
            log("PITCH 共享歌庫例外 $e")
        }
    }

    /** 懸浮窗沒有音準線時顯示的原因（空字串＝有線） */
    @Volatile var status = ""

    /** 寫到「複製事件記錄」裡，方便回報時看是哪一步出問題 */
    private fun log(msg: String) {
        val svc = LyricListenerService.instance ?: return
        android.os.Handler(android.os.Looper.getMainLooper()).post { svc.log(msg) }
    }

    /** 播放中每 2 秒檢查一次這首的音準線檔案有沒有變（只看修改時間，很便宜） */
    fun refreshIfChanged(ctx: Context, title: String, artist: String) {
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - lastCheck < 2000) return
        lastCheck = now
        if (title.isBlank() || !enabled(ctx)) return
        loadFor(ctx, title, artist)
    }

    /** 麥克風服務是否真的在收音（被系統回收或開不起來時是 false，懸浮窗會提示點一下恢復） */
    @Volatile var micRunning = false

    fun start(ctx: Context) {
        if (!micOn(ctx)) return
        if (ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return
        ctx.startForegroundService(Intent(ctx, FloatMicService::class.java))
    }

    fun stop(ctx: Context) = ctx.stopService(Intent(ctx, FloatMicService::class.java))
}

class FloatMicService : Service() {
    @Volatile private var running = false
    private var thread: Thread? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("float_mic", "懸浮練唱", NotificationManager.IMPORTANCE_LOW))
        val n = Notification.Builder(this, "float_mic")
            .setContentTitle("懸浮練唱")
            .setContentText("播放中才開麥克風；暫停或隱藏懸浮歌詞時自動關麥克風")
            .setSmallIcon(R.drawable.ic_note)
            .setOngoing(true)
            .build()
        try {
            startForeground(2001, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } catch (_: Exception) {
            stopSelf(); return START_NOT_STICKY
        }
        if (!running) {
            running = true
            thread = Thread({ loop() }, "float-mic").apply { start() }
        }
        return START_STICKY
    }

    /** 要不要真的開麥克風：在播放、懸浮歌詞顯示中、練唱收音開著。暫停或隱藏時關掉麥克風，服務留著待命 */
    private fun wantMic(): Boolean {
        val svc = LyricListenerService.instance ?: return false
        return try { svc.isPlaying() && svc.shouldShowOverlay() && FloatPitch.micOn(this) } catch (_: Exception) { false }
    }

    @SuppressLint("MissingPermission")
    private fun openRec(sr: Int, bufSize: Int): AudioRecord? {
        val r = try {
            AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, sr, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT, bufSize)
        } catch (_: Exception) { return null }
        if (r.state != AudioRecord.STATE_INITIALIZED) { r.release(); return null }
        return try { r.startRecording(); r } catch (_: Exception) { r.release(); null }
    }

    private fun closeRec(r: AudioRecord?) {
        if (r == null) return
        try { r.stop() } catch (_: Exception) { }
        try { r.release() } catch (_: Exception) { }
    }

    private fun loop() {
        val sr = 44100
        val size = 2048
        val hop = 1024
        val minBuf = AudioRecord.getMinBufferSize(sr, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val bufSize = maxOf(minBuf, hop * 4)
        val yin = Yin(sr, size)
        val shorts = ShortArray(hop)
        val buf = FloatArray(size)
        val windowDelayMs = (size / 2) * 1000L / sr
        val latency = getSharedPreferences("settings", MODE_PRIVATE).getInt("companionLatency", 150)
        var r: AudioRecord? = null
        var errors = 0
        var idleSince = 0L
        try {
            while (running) {
                // 暫停／隱藏：超過 1.5 秒就關麥克風（拖進度時的短暫暫停不關），恢復播放再開
                if (!wantMic()) {
                    val now = android.os.SystemClock.elapsedRealtime()
                    if (idleSince == 0L) idleSince = now
                    if (r != null && now - idleSince > 1500) { closeRec(r); r = null; FloatPitch.micRunning = false }
                    if (r == null) { Thread.sleep(200); continue }
                } else idleSince = 0L
                if (r == null) {
                    r = openRec(sr, bufSize)
                    if (r == null) {
                        if (++errors > 5) { stopSelf(); return }
                        Thread.sleep(500L * errors); continue
                    }
                    FloatPitch.micRunning = true
                }
                var got = 0
                var err = false
                while (got < hop && running) {
                    val n = r.read(shorts, got, hop - got)
                    if (n < 0) { err = true; break }
                    if (n == 0) { Thread.sleep(10); continue }
                    got += n
                }
                if (err) {
                    // 讀取出錯（音訊服務重啟、麥克風被搶走等）：重開麥克風，連續失敗就停
                    FloatPitch.micRunning = false
                    closeRec(r); r = null
                    if (++errors > 5) { stopSelf(); return }
                    Thread.sleep(500L * errors)
                    continue
                }
                if (got < hop) continue
                errors = 0
                System.arraycopy(buf, hop, buf, 0, size - hop)
                for (i in 0 until hop) buf[size - hop + i] = shorts[i] / 32768f
                val svc = LyricListenerService.instance ?: continue
                if (!svc.isPlaying()) continue
                val sc = FloatPitch.scorer
                val sink = FloatPitch.sink ?: continue
                val t = svc.position() - svc.notesOffset() - windowDelayMs - latency
                val rms = PitchUtil.rms(buf, 0, size)
                val midi = if (rms < 0.01) Double.NaN else {
                    val hz = yin.detect(buf)
                    if (hz <= 0 || yin.lastConfidence < 0.5) Double.NaN else PitchUtil.hzToMidi(hz)
                }
                if (sc == null) { sink(t, midi, false); continue }   // 沒有音準線：只畫你的音高
                val fr = sc.addFrame(t, midi)
                sink(t, fr.displayMidi, fr.hit)
            }
        } catch (_: InterruptedException) {
        } finally {
            running = false
            FloatPitch.micRunning = false
            closeRec(r)
        }
    }

    override fun onDestroy() {
        running = false
        FloatPitch.micRunning = false
        thread?.join(500)
        super.onDestroy()
    }
}

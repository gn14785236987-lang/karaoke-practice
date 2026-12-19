package com.tim.karaoke

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper

/**
 * 學旋律：錄下音樂 App 正在播放的聲音（人聲或原曲），每 10 ms 算一次音高，
 * 依音樂 App 回報的播放位置寫進 Learner.track。
 *
 * Android 規定錄製其他 App 的聲音要用 MediaProjection（會跳出系統同意畫面）＋前景服務；
 * 而且對方 App 可以禁止被錄（禁止的話收到的是靜音）。
 */
class CaptureService : Service() {
    private var projection: MediaProjection? = null
    @Volatile private var running = false
    private var thread: Thread? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) { stopSelf(); return START_NOT_STICKY }
        if (intent?.getBooleanExtra(EXTRA_MIC, false) == true) return startMic()
        val code = intent?.getIntExtra("code", 0) ?: 0
        @Suppress("DEPRECATION")
        val data = intent?.getParcelableExtra<Intent>("data")
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CH, "學旋律", NotificationManager.IMPORTANCE_LOW))
        val n = Notification.Builder(this, CH)
            .setContentTitle("練歌：正在學旋律")
            .setContentText("請用「人聲」模式把歌播完")
            .setSmallIcon(R.drawable.ic_note)
            .setOngoing(true)
            .build()
        startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        if (data == null) { Learner.error = "沒有取得錄音授權"; stopSelf(); return START_NOT_STICKY }
        try {
            val p = getSystemService(MediaProjectionManager::class.java).getMediaProjection(code, data)
            p.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() {
                    if (running) Learner.stopReason = "系統中止了錄製（通常是螢幕鎖定或關閉，Android 15 起鎖螢幕會自動停止）"
                    running = false
                }
            }, Handler(Looper.getMainLooper()))
            projection = p
            running = true
            thread = Thread({ loop(p) }, "capture").apply { start() }
        } catch (e: Exception) {
            Learner.error = "無法開始錄製：${e.message}"
            stopSelf()
        }
        return START_NOT_STICKY
    }

    /**
     * 麥克風學旋律（擁有者／管理員）：酷狗沒有「人聲」版的歌，改錄自己唱的聲音。
     * 不用 MediaProjection，前景服務類型是 microphone；要從 App 畫面上啟動（Android 14+ 規定）。
     */
    private fun startMic(): Int {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CH, "學旋律", NotificationManager.IMPORTANCE_LOW))
        val n = Notification.Builder(this, CH)
            .setContentTitle("練歌：正在用麥克風學旋律")
            .setContentText("戴耳機聽歌、對著麥克風從頭唱到尾")
            .setSmallIcon(R.drawable.ic_note)
            .setOngoing(true)
            .build()
        try {
            startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } catch (e: Exception) {
            Learner.error = "無法開麥克風：${e.message}"; stopSelf(); return START_NOT_STICKY
        }
        // 唱的人聽到歌再唱出來有延遲（耳機＋收音），沿用練唱的延遲補償設定
        micLatency = getSharedPreferences("settings", MODE_PRIVATE).getInt("companionLatency", 150).toLong()
        running = true
        thread = Thread({ loop(null) }, "capture-mic").apply { start() }
        return START_NOT_STICKY
    }

    private var micLatency = 0L

    @android.annotation.SuppressLint("MissingPermission")
    private fun loop(p: MediaProjection?) {
        val sr = 44100
        val factor = 4                      // → 11025 Hz
        val asr = sr / factor
        val win = 512
        val hop = asr / 100                 // 10 ms
        val mic = p == null
        val rec = try {
            if (mic) AudioRecord(android.media.MediaRecorder.AudioSource.VOICE_RECOGNITION, sr,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, sr * 2)
            else playbackRecord(p!!, sr)
        } catch (e: SecurityException) {
            Learner.error = "沒有麥克風權限"; stopSelf(); return
        } catch (e: Exception) {
            Learner.error = (if (mic) "無法開麥克風：" else "無法錄製播放聲音：") + e.message; stopSelf(); return
        }
        if (rec.state != AudioRecord.STATE_INITIALIZED) {
            rec.release(); Learner.error = if (mic) "麥克風被其他 App 占用或無法使用" else "無法錄製播放聲音"; stopSelf(); return
        }
        val latency = if (mic) micLatency else 0L
        loopWith(rec, sr, factor, asr, win, hop, latency, mic)
    }

    private fun playbackRecord(p: MediaProjection, sr: Int): AudioRecord {
        val cfg = AudioPlaybackCaptureConfiguration.Builder(p)
            .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
            .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
            .addMatchingUsage(AudioAttributes.USAGE_GAME)
            .build()
        return AudioRecord.Builder()
            .setAudioFormat(
                AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(sr).setChannelMask(AudioFormat.CHANNEL_IN_MONO).build()
            )
            .setBufferSizeInBytes(sr * 2)
            .setAudioPlaybackCaptureConfig(cfg)
            .build()
    }

    private fun loopWith(rec: AudioRecord, sr: Int, factor: Int, asr: Int, win: Int, hop: Int, latency: Long, mic: Boolean) {
        val yin = Yin(asr, win, fmin = 80.0, fmax = 1000.0, threshold = 0.2)
        val chunk = ShortArray(sr / 25)     // 40 ms
        val ring = FloatArray(win)
        val vLags = IntArray(NoteGenerator.RawTrack.V)
        val vQs = FloatArray(NoteGenerator.RawTrack.V)
        val vMidis = FloatArray(NoteGenerator.RawTrack.V)
        var acc = 0f
        var accN = 0
        var sinceHop = 0
        var filled = 0
        var silentMs = 0L
        var logTick = 0
        rec.startRecording()
        try {
            while (running) {
                val n = rec.read(chunk, 0, chunk.size)
                if (n <= 0) continue
                val pos = Learner.position?.invoke()
                val total = n / factor
                var k = 0
                for (i in 0 until n) {
                    acc += chunk[i] / 32768f; accN++
                    if (accN < factor) continue
                    System.arraycopy(ring, 1, ring, 0, win - 1)
                    ring[win - 1] = acc / factor
                    acc = 0f; accN = 0; k++
                    if (filled < win) filled++
                    if (++sinceHop < hop || filled < win) continue
                    sinceHop = 0
                    if (pos == null) continue
                    // 這個分析窗中心對應的歌曲時間
                    val t = pos - ((total - k) + win / 2) * 1000L / asr - latency
                    val r = PitchUtil.rms(ring, 0, win)
                    Learner.level = r.toFloat()
                    if (r < 1e-4) silentMs += 10
                    else Learner.loudMs += 10
                    // 原始數據（比對測試用）：有一點聲音就分析，記下音量與兩種門檻的結果
                    if (r >= 1e-4) yin.analyze(ring) else yin.clearAnalysis()
                    var pk = 0f
                    for (q in 0 until win) { val a = kotlin.math.abs(ring[q]); if (a > pk) pk = a }
                    Learner.putRaw(t, r.toFloat(), yin.strictHz, yin.strictD, yin.looseHz, yin.looseD, pk)
                    // 學旋律 v3：這一窗所有局部谷（v3 會整首挑候選、找最平順的路徑）
                    val vn = if (r >= 1e-4) yin.valleys(NoteGenerator.RawTrack.V, vLags, vQs, vMidis) else 0
                    Learner.putValleys(t, vn, vLags, vQs, vMidis)
                    // 正式音準線（v1，跟以前完全一樣）：音量 ≥ 0.01 且嚴格門檻有抓到
                    val midi = if (r < 0.01) Float.NaN else {
                        val hz = yin.strictHz
                        if (hz <= 0 || 1.0 - yin.strictD < 0.6) Float.NaN else PitchUtil.hzToMidi(hz).toFloat()
                    }
                    Learner.put(t, midi)
                }
                if (++logTick % 250 == 0) android.util.Log.i("KaraokeLearn", "loudMs=${Learner.loudMs} silentMs=$silentMs level=${Learner.level} pos=$pos")
                // 「人聲」模式的前奏本來就是無聲，所以要等很久都沒聲音才判定錄不到
                if (Learner.key.isEmpty()) silentMs = 0
                if (Learner.loudMs == 0L && silentMs > 90_000) {
                    Learner.error = if (mic) "90 秒都沒收到你的聲音：確認麥克風沒被其他 App 占用、有對著麥克風唱"
                        else "播放了 90 秒都沒收到聲音：可能錄製權限沒選「整個螢幕」，或音樂 App 不允許被錄"
                    running = false
                }
            }
        } finally {
            rec.stop()
            rec.release()
            stopSelf()
        }
    }

    override fun onDestroy() {
        running = false
        thread?.join(500)
        projection?.stop()
        projection = null
        android.util.Log.i("KaraokeLearn", "service end: loudMs=${Learner.loudMs} reason=${Learner.stopReason} error=${Learner.error}")
        if (Learner.capturing) Learner.pendingFinish = true
        Learner.capturing = false
        super.onDestroy()
    }

    companion object {
        const val CH = "learn"
        const val ACTION_STOP = "stop"
        /** 用麥克風錄自己唱（不錄播放的聲音） */
        const val EXTRA_MIC = "mic"
    }
}

/** 學旋律的共用狀態（服務寫、畫面讀） */
object Learner {
    @Volatile var key = ""
    @Volatile var capturing = false
    /** 這次學旋律是用麥克風錄自己唱（存檔時標示來源） */
    @Volatile var micSource = false
    @Volatile var error: String? = null
    @Volatile var loudMs = 0L
    /** 最近一次收到的播放聲音音量（RMS，0~1） */
    @Volatile var level = 0f
    /** 錄製自己結束（不是按「完成」）時設為 true，畫面看到後自動存檔 */
    @Volatile var pendingFinish = false
    @Volatile var durationMs = 0L
    @Volatile var stopReason: String? = null
    /** 畫面用：每抓到一點播放聲音的音高就通知（學旋律時畫面顯示播放聲音，不顯示麥克風） */
    @Volatile var onPoint: ((Long, Float) -> Unit)? = null
    /** 目前播放位置；回傳 null 表示沒在播放（不記錄） */
    @Volatile var position: (() -> Long?)? = null
    @Volatile var track = FloatArray(0)
    @Volatile var visited = BooleanArray(0)

    /** 自動學旋律：整段錄製期間一直開著，換歌時切到下一首 */
    @Volatile var auto = false
    @Volatile var autoDone = 0

    /** 手動學一首 */
    fun start(key: String, durationMs: Long) {
        auto = false
        micSource = false
        begin(key, durationMs)
        error = null
        pendingFinish = false
        stopReason = null
        capturing = true
    }

    /** 自動模式開始：先不指定歌，等畫面判斷目前這首要不要學 */
    fun startAuto() {
        auto = true
        micSource = false
        autoDone = 0
        key = ""
        error = null
        pendingFinish = false
        stopReason = null
        capturing = true
    }

    /** 開始記錄某一首（清空軌跡） */
    fun begin(key: String, durationMs: Long) {
        val n = ((durationMs.coerceAtLeast(60_000) + 10_000) / NoteGenerator.HOP_MS).toInt()
        track = FloatArray(n) { Float.NaN }
        raw = NoteGenerator.RawTrack(n)
        visited = BooleanArray(n)
        loudMs = 0
        level = 0f
        this.durationMs = durationMs
        this.key = key
    }

    /** 自動模式：這首不學（已學過）或剛存完，暫停記錄 */
    fun idle() { key = "" }

    /** 原始數據：每 10 ms 一格，音量、嚴格/寬鬆門檻的 Hz 與 CMND 值（沒分析的格子 rms = NaN） */
    @Volatile var raw = NoteGenerator.RawTrack(0)

    fun putRaw(tMs: Long, rms: Float, hzS: Double, dS: Double, hzL: Double, dL: Double, peak: Float) {
        val i = (tMs / NoteGenerator.HOP_MS).toInt()
        val rw = raw
        if (i < 0 || i >= rw.size) return
        rw.rms[i] = rms; rw.hzS[i] = hzS.toFloat(); rw.dS[i] = dS.toFloat(); rw.hzL[i] = hzL.toFloat(); rw.dL[i] = dL.toFloat(); rw.peak[i] = peak
    }

    fun putValleys(tMs: Long, n: Int, lags: IntArray, qs: FloatArray, midis: FloatArray) {
        val i = (tMs / NoteGenerator.HOP_MS).toInt()
        val rw = raw
        if (i < 0 || i >= rw.size) return
        rw.hasValleys = true
        val V = NoteGenerator.RawTrack.V
        rw.vN[i] = n.toByte()
        for (k in 0 until n) { rw.vLag[i * V + k] = lags[k].toShort(); rw.vQ[i * V + k] = qs[k]; rw.vMidi[i * V + k] = midis[k] }
    }

    fun put(tMs: Long, midi: Float) {
        val i = (tMs / NoteGenerator.HOP_MS).toInt()
        if (i < 0 || i >= track.size) return
        track[i] = midi
        visited[i] = true
        onPoint?.invoke(tMs, midi)
    }

    fun coverage(durationMs: Long): Double {
        val n = (durationMs / NoteGenerator.HOP_MS).toInt().coerceIn(1, visited.size.coerceAtLeast(1))
        var c = 0
        for (i in 0 until minOf(n, visited.size)) if (visited[i]) c++
        return c.toDouble() / n
    }
}

package com.tim.karaoke

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.os.Bundle
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import kotlin.math.pow

class SingActivity : Activity() {
    private lateinit var entry: SongEntry
    private var song: SongData? = null
    private var lyrics: List<LyricLine> = emptyList()
    private var scorer: Scorer? = null

    private var player: MediaPlayer? = null
    @Volatile private var recording = false
    private var recThread: Thread? = null

    private lateinit var pitchView: PitchView
    private lateinit var scoreText: TextView
    private lateinit var lineText: TextView
    private lateinit var nextText: TextView
    private lateinit var judgeText: TextView
    private lateinit var playBtn: Button
    private lateinit var keyText: TextView
    private lateinit var latText: TextView
    private lateinit var noteText: TextView

    private var gradedPhrase = -1
    @Volatile private var lastMidi = Double.NaN

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        entry = SongStore.get(this, intent.getStringExtra("id") ?: run { finish(); return })
        val loaded = try { entry.load() } catch (e: Exception) {
            Toast.makeText(this, "讀取失敗：${e.message}", Toast.LENGTH_LONG).show(); finish(); return
        }
        song = loaded.song
        lyrics = loaded.lyrics
        song?.let { scorer = Scorer(it.notes).apply { keyShift = entry.keyShift } }
        buildUi()
        if (entry.accompFile == null) {
            Toast.makeText(this, "這首歌還沒有伴奏檔", Toast.LENGTH_LONG).show(); finish(); return
        }
        if (FloatPitch.micOn(this) && checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 1)
        preparePlayer()
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xFF0B0F1A.toInt())
        }
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(12), dp(8), dp(12), dp(8))
            gravity = Gravity.CENTER_VERTICAL
        }
        top.addView(TextView(this).apply {
            text = entry.displayName; setTextColor(Color.WHITE); textSize = 16f
        }, LinearLayout.LayoutParams(0, -2, 1f))
        scoreText = TextView(this).apply {
            setTextColor(0xFFFFD54F.toInt()); textSize = 22f; typeface = Typeface.DEFAULT_BOLD
            text = if (scorer == null) "無音準線" else "0"
        }
        top.addView(scoreText)
        root.addView(top)

        val pitchBox = android.widget.FrameLayout(this)
        pitchView = PitchView(this).apply {
            notes = song?.notes ?: emptyList()
            keyShift = entry.keyShift
            scorer = this@SingActivity.scorer
        }
        pitchBox.addView(pitchView, android.widget.FrameLayout.LayoutParams(-1, -1))
        judgeText = TextView(this).apply {
            textSize = 26f; typeface = Typeface.DEFAULT_BOLD; setTextColor(0xFFFF4081.toInt())
            gravity = Gravity.CENTER; visibility = View.INVISIBLE
        }
        pitchBox.addView(judgeText, android.widget.FrameLayout.LayoutParams(-1, -2, Gravity.TOP))
        noteText = TextView(this).apply {
            textSize = 12f; setTextColor(0x99FFFFFF.toInt()); setPadding(dp(8), dp(4), dp(8), dp(4))
        }
        pitchBox.addView(noteText, android.widget.FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.END))
        root.addView(pitchBox, LinearLayout.LayoutParams(-1, 0, 1.2f))

        lineText = TextView(this).apply {
            textSize = 24f; setTextColor(Color.WHITE); gravity = Gravity.CENTER
            setPadding(dp(12), dp(16), dp(12), dp(4))
        }
        nextText = TextView(this).apply {
            textSize = 18f; setTextColor(0x88FFFFFF.toInt()); gravity = Gravity.CENTER
            setPadding(dp(12), dp(4), dp(12), dp(8))
        }
        val lyricBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
            addView(lineText); addView(nextText)
        }
        root.addView(lyricBox, LinearLayout.LayoutParams(-1, 0, 0.8f))

        val bar1 = LinearLayout(this).apply { gravity = Gravity.CENTER; setPadding(dp(8), 0, dp(8), 0) }
        playBtn = Button(this).apply { text = "▶ 開始"; setOnClickListener { togglePlay() } }
        bar1.addView(playBtn)
        bar1.addView(Button(this).apply { text = "重唱"; setOnClickListener { restart() } })
        root.addView(bar1)

        val bar2 = LinearLayout(this).apply { gravity = Gravity.CENTER; setPadding(dp(8), 0, dp(8), dp(16)) }
        bar2.addView(Button(this).apply { text = "降調"; setOnClickListener { changeKey(-1) } })
        keyText = TextView(this).apply { setTextColor(Color.WHITE); setPadding(dp(8), 0, dp(8), 0) }
        bar2.addView(keyText)
        bar2.addView(Button(this).apply { text = "升調"; setOnClickListener { changeKey(1) } })
        bar2.addView(Button(this).apply { text = "延遲−"; setOnClickListener { changeLatency(-20) } })
        latText = TextView(this).apply { setTextColor(Color.WHITE); setPadding(dp(8), 0, dp(8), 0) }
        bar2.addView(latText)
        bar2.addView(Button(this).apply { text = "延遲＋"; setOnClickListener { changeLatency(20) } })
        root.addView(bar2)

        root.avoidSystemBars()
        setContentNoTitle(root)
        updateLabels()
    }

    private fun updateLabels() {
        val k = entry.keyShift
        keyText.text = if (k == 0) "原調" else if (k > 0) "+$k" else "$k"
        latText.text = "${entry.latencyMs}ms"
    }

    private fun preparePlayer() {
        val f = entry.accompFile ?: return
        player = MediaPlayer().apply {
            setDataSource(f.absolutePath)
            setOnCompletionListener { onFinished() }
            prepare()
        }
    }

    private fun applyKey() {
        val p = player ?: return
        if (!p.isPlaying) return
        try {
            p.playbackParams = p.playbackParams.setPitch(2.0.pow(entry.keyShift / 12.0).toFloat()).setSpeed(1f)
        } catch (e: Exception) {
            Toast.makeText(this, "這支手機不支援變調：${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun togglePlay() {
        val p = player ?: return
        if (p.isPlaying) {
            p.pause()
            stopRecording()
            playBtn.text = "▶ 繼續"
        } else {
            p.start()
            applyKey()
            startRecording()
            playBtn.text = "⏸ 暫停"
            pitchView.postOnAnimation(tick)
        }
    }

    private fun restart() {
        val p = player ?: return
        p.pause()
        stopRecording()
        p.seekTo(0)
        scorer?.reset()
        pitchView.clearPoints()
        gradedPhrase = -1
        pitchView.timeMs = 0
        scoreText.text = if (scorer == null) "無音準線" else if (!FloatPitch.micOn(this)) "不收音" else "0"
        playBtn.text = "▶ 開始"
    }

    private fun changeKey(d: Int) {
        entry.keyShift = (entry.keyShift + d).coerceIn(-6, 6)
        entry.save()
        scorer?.keyShift = entry.keyShift
        pitchView.keyShift = entry.keyShift
        applyKey()
        updateLabels()
    }

    private fun changeLatency(d: Int) {
        entry.latencyMs = (entry.latencyMs + d).coerceIn(-200, 800)
        entry.save()
        updateLabels()
    }

    /** 畫面更新：每一幀 */
    private val tick = object : Runnable {
        override fun run() {
            val p = player ?: return
            val pos = p.currentPosition.toLong()
            pitchView.timeMs = pos
            updateLyrics(pos)
            updateScore(pos)
            val m = lastMidi
            noteText.text = if (m.isNaN()) "" else PitchUtil.midiName(Math.round(m).toInt())
            if (p.isPlaying) pitchView.postOnAnimation(this)
        }
    }

    private fun updateLyrics(pos: Long) {
        val i = Lrc.indexAt(lyrics, pos)
        val cur = lyrics.getOrNull(i)
        if (cur == null) {
            lineText.text = ""
            nextText.text = lyrics.firstOrNull()?.text ?: ""
            return
        }
        val ss = SpannableString(cur.text)
        val sung = 0xFF00E5FF.toInt()
        if (cur.words.isNotEmpty()) {
            for (w in cur.words) {
                if (w.startMs > pos) break
                ss.setSpan(ForegroundColorSpan(sung), w.from, w.to, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        } else {
            ss.setSpan(ForegroundColorSpan(sung), 0, cur.text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        lineText.text = ss
        nextText.text = lyrics.getOrNull(i + 1)?.text ?: ""
    }

    private fun updateScore(pos: Long) {
        if (!FloatPitch.micOn(this)) return
        val sc = scorer ?: return
        val s = song ?: return
        scoreText.text = "%.0f".format(sc.total(pos))
        // 句子結束 → 顯示評語
        for (k in gradedPhrase + 1 until s.phrases.size) {
            val ph = s.phrases[k]
            if (ph.endMs > pos) break
            gradedPhrase = k
            if (ph.notes.none { it.scored }) continue
            val ps = sc.phraseScore(ph)
            judgeText.text = Scorer.phraseWord(ps)
            judgeText.visibility = View.VISIBLE
            judgeText.removeCallbacks(hideJudge)
            judgeText.postDelayed(hideJudge, 1200)
        }
    }

    private val hideJudge = Runnable { judgeText.visibility = View.INVISIBLE }

    @SuppressLint("MissingPermission")
    private fun startRecording() {
        if (recording) return
        if (!FloatPitch.micOn(this)) return   // 練唱收音關閉：只看音準線
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            Toast.makeText(this, "沒有麥克風權限，只播放不評分", Toast.LENGTH_SHORT).show()
            return
        }
        recording = true
        recThread = Thread({ recordLoop() }, "pitch").apply { start() }
    }

    private fun stopRecording() {
        recording = false
        recThread?.join(500)
        recThread = null
    }

    @SuppressLint("MissingPermission")
    private fun recordLoop() {
        val sr = 44100
        val size = 2048
        val hop = 1024
        val minBuf = AudioRecord.getMinBufferSize(sr, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val rec = try {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION, sr, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuf, hop * 4)
            )
        } catch (e: Exception) {
            runOnUiThread { Toast.makeText(this, "麥克風開啟失敗：${e.message}", Toast.LENGTH_SHORT).show() }
            recording = false
            return
        }
        if (rec.state != AudioRecord.STATE_INITIALIZED) {
            rec.release(); recording = false; return
        }
        val yin = Yin(sr, size)
        val shorts = ShortArray(hop)
        val buf = FloatArray(size)
        // 分析窗中心落在「最新讀到的資料往前 size/2」
        val windowDelayMs = (size / 2) * 1000L / sr
        rec.startRecording()
        try {
            while (recording) {
                var got = 0
                while (got < hop && recording) {
                    val n = rec.read(shorts, got, hop - got)
                    if (n <= 0) break
                    got += n
                }
                if (got < hop) continue
                System.arraycopy(buf, hop, buf, 0, size - hop)
                for (i in 0 until hop) buf[size - hop + i] = shorts[i] / 32768f
                val p = player ?: break
                val pos = try { p.currentPosition.toLong() } catch (_: Exception) { break }
                val t = pos - windowDelayMs - entry.latencyMs
                val rms = PitchUtil.rms(buf, 0, size)
                val midi = if (rms < 0.01) Double.NaN else {
                    val hz = yin.detect(buf)
                    if (hz <= 0 || yin.lastConfidence < 0.5) Double.NaN else PitchUtil.hzToMidi(hz)
                }
                lastMidi = midi
                val sc = scorer
                if (sc != null) {
                    val fr = sc.addFrame(t, midi)
                    pitchView.addPoint(t, fr.displayMidi, fr.hit)
                } else {
                    pitchView.addPoint(t, midi, false)
                }
            }
        } finally {
            rec.stop()
            rec.release()
        }
    }

    private fun onFinished() {
        stopRecording()
        playBtn.text = "▶ 開始"
        if (!FloatPitch.micOn(this)) return   // 沒收音就沒有分數
        val sc = scorer ?: return
        val s = song ?: return
        val total = sc.total()
        val best = entry.bestScore
        if (total > best) { entry.bestScore = total; entry.save() }
        val sb = StringBuilder()
        sb.append("總分 %.1f　等級 %s\n".format(total, Scorer.grade(total)))
        sb.append(if (total > best) "🎉 新紀錄！（之前 %.1f）\n\n".format(best) else "最佳紀錄 %.1f\n\n".format(best))
        s.phrases.forEachIndexed { i, ph ->
            if (ph.notes.none { it.scored }) return@forEachIndexed
            val ps = sc.phraseScore(ph)
            sb.append("%2d. %-4s %3.0f  %s\n".format(i + 1, Scorer.grade(ps), ps, ph.text.take(14)))
        }
        AlertDialog.Builder(this)
            .setTitle("演唱結果")
            .setMessage(sb.toString())
            .setPositiveButton("再唱一次") { _, _ -> restart() }
            .setNegativeButton("關閉", null)
            .show()
    }

    override fun onPause() {
        super.onPause()
        player?.let { if (it.isPlaying) togglePlay() }
    }

    override fun onDestroy() {
        stopRecording()
        player?.release()
        player = null
        super.onDestroy()
    }
}

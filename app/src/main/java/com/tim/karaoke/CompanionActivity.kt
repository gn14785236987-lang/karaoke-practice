package com.tim.karaoke

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.security.MessageDigest

/**
 * 跟唱模式：音樂在酷狗（或其他音樂 App）播放，這裡顯示歌詞、你的音高、評分。
 * 評分需要這首歌的音準線：第一次用酷狗「人聲」（或「原曲」）播放時按「學旋律」產生。
 */
class CompanionActivity : Activity() {
    private lateinit var pitchView: PitchView
    private lateinit var titleText: TextView
    private lateinit var artistText: TextView
    private lateinit var screenRoot: FrameLayout
    private lateinit var contentRoot: LinearLayout
    private lateinit var backdrop: BackdropView
    private lateinit var toolsRow: LinearLayout
    private lateinit var micTool: TextView
    /** 沉浸式介面目前的配色：預設深藍＋薄荷綠，抓到封面就換成封面的顏色 */
    private var look = CoverTheme.DEFAULT
    private var coverTheme: CoverTheme? = null
    private var coverBitmap: android.graphics.Bitmap? = null
    private var coverSource = "還沒開始播放"
    private val coverArt by lazy { CoverArt(this) { b, t, src -> onCover(b, t, src) } }
    private lateinit var topBar: LinearLayout
    private lateinit var scoreText: TextView
    private lateinit var infoText: TextView
    private lateinit var lineText: KaraokeTextView
    private lateinit var nextText: KaraokeTextView
    private lateinit var judgeText: TextView
    private lateinit var learnBtn: Button
    private lateinit var latText: TextView
    private lateinit var permBox: LinearLayout

    @Volatile private var entry: SongEntry? = null
    @Volatile private var song: SongData? = null
    @Volatile private var scorer: Scorer? = null
    private var lyrics: List<LyricLine> = emptyList()
    private var key = ""
    private var loadingKey = ""
    private var lastRefresh = 0L
    private var lastPos = 0L
    private var gradedPhrase = -1
    private var resultShownFor = ""

    @Volatile private var recording = false
    private var recThread: Thread? = null
    private var latencyMs: Int
        get() = getSharedPreferences("settings", MODE_PRIVATE).getInt("companionLatency", 150)
        set(v) { getSharedPreferences("settings", MODE_PRIVATE).edit().putInt("companionLatency", v).apply() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        // 歌曲識別要用到繁簡轉換，先載入；舊資料夾改名
        ChineseConverter.ensureLoaded(this)
        migrateIds()
        buildUi()
        // 只記錄「學的那首歌」播放中的聲音；換歌或暫停時不記
        Learner.position = { if (MediaState.playing && MediaState.songKey == Learner.key) MediaState.position() else null }
        pitchView.showRegister = prefs.getBoolean("showRegister", false)
        Cloud.refresh { checkNewReports() }   // 已登入的話先取得角色，學好的歌才能自動上傳
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun buildUi() {
        screenRoot = FrameLayout(this)
        backdrop = BackdropView(this).apply { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }
        screenRoot.addView(backdrop, FrameLayout.LayoutParams(-1, -1))
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        contentRoot = root
        screenRoot.addView(root, FrameLayout.LayoutParams(-1, -1))
        val top = LinearLayout(this).apply {
            setPadding(dp(12), dp(8), dp(12), dp(4)); gravity = Gravity.CENTER_VERTICAL
        }
        titleText = TextView(this).apply {
            setTextColor(Color.WHITE); textSize = 16f; text = "等待音樂播放…"
            maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END
        }
        artistText = TextView(this).apply {
            setTextColor(0xFFB9C5DA.toInt()); textSize = 13f; maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        val titleStack = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(titleText, LinearLayout.LayoutParams(-1, -2))
            addView(artistText, LinearLayout.LayoutParams(-1, -2))
        }
        top.addView(titleStack, LinearLayout.LayoutParams(0, -2, 1f))
        scoreText = TextView(this).apply { setTextColor(0xFFFFD54F.toInt()); textSize = 22f; typeface = Typeface.DEFAULT_BOLD }
        top.addView(scoreText)
        topBar = top
        top.addView(android.widget.ImageView(this).apply {
            setImageDrawable(LineIcon(LineIcon.Kind.SETTINGS, dp(24), 0xE6FFFFFF.toInt()))
            setPadding(dp(14), dp(10), dp(6), dp(10)); contentDescription = "設定"
            setOnClickListener { settingsDialog() }
        })
        root.addView(top)
        infoText = TextView(this).apply {
            setTextColor(0xAAFFFFFF.toInt()); textSize = 12f; setPadding(dp(12), 0, dp(12), dp(4))
            setOnClickListener { toggleVoice() }
        }
        root.addView(infoText)

        permBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(12), dp(8), dp(12), dp(8)); visibility = View.GONE
            addView(TextView(this@CompanionActivity).apply {
                setTextColor(Color.WHITE)
                text = "需要開啟權限，才知道你正在播哪首歌"
            })
            addView(Button(this@CompanionActivity).apply {
                text = "前往開啟"
                setOnClickListener { startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
            })
        }
        root.addView(permBox)

        val box = FrameLayout(this)
        pitchView = PitchView(this)
        box.addView(pitchView, FrameLayout.LayoutParams(-1, -1))
        judgeText = TextView(this).apply {
            textSize = 26f; typeface = Typeface.DEFAULT_BOLD; setTextColor(0xFFFF4081.toInt())
            gravity = Gravity.CENTER; visibility = View.INVISIBLE
        }
        box.addView(judgeText, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))
        noNotesScroll = android.widget.ScrollView(this).apply {
            isFillViewport = false
            isVerticalScrollBarEnabled = true
            addView(buildNoNotesCard(), FrameLayout.LayoutParams(-1, -2))
            visibility = View.GONE
        }
        box.addView(noNotesScroll, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
        pitchBox = box
        box.addOnLayoutChangeListener { _, _, t, _, b, _, ot, _, ob ->
            if (b - t != ob - ot) box.post {
                val w = (box.layoutParams as LinearLayout.LayoutParams).weight
                // 之前存的比例太小（或換了螢幕）：撐到最小高度；已是下限就不再動，避免一直重排
                if (box.height < dp(56) && (2f * dp(56) / (box.height + lyricBoxView.height).coerceAtLeast(1)).coerceIn(0.3f, 1f) > w + 0.001f) setRatio(w)
                fitNoNotesCard()
            }
        }
        root.addView(box, LinearLayout.LayoutParams(-1, 0, pitchRatio))
        // 分隔線：上下拖曳調整音準條／歌詞比例（會記住）
        val divider = View(this).apply {
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(0x33FFFFFF); cornerRadius = dp(3).toFloat()
            }
        }
        val handle = FrameLayout(this).apply {
            addView(divider, FrameLayout.LayoutParams(dp(60), dp(5), Gravity.CENTER))
            setOnTouchListener(dragDivider)
        }
        root.addView(handle, LinearLayout.LayoutParams(-1, dp(22)))

        lineText = KaraokeTextView(this).apply {
            textSize = 24f; setTextColor(Color.WHITE); gravity = Gravity.CENTER; setPadding(dp(12), dp(16), dp(12), dp(4))
        }
        nextText = KaraokeTextView(this).apply {
            textSize = 18f; setTextColor(0x88FFFFFF.toInt()); gravity = Gravity.CENTER; setPadding(dp(12), dp(4), dp(12), dp(8))
        }
        twoLineBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
            clipChildren = false   // 跳起、放大的字會超出自己那一行
            addView(lineText); addView(nextText)
        }
        // 整首歌詞：可上下拖曳瀏覽，點一句就跳到那裡播放（等於拖播放器的進度條）
        lyricList = android.widget.ListView(this).apply {
            this.divider = null; isVerticalScrollBarEnabled = false; selector = android.graphics.drawable.ColorDrawable(0)
            clipChildren = false   // 跳起、放大的字會超出自己那一行
            isVerticalFadingEdgeEnabled = true; setFadingEdgeLength(dp(44))   // 上下邊緣淡出，不硬切
            adapter = lyricAdapter
            setOnItemClickListener { _, _, pos, _ -> seekToLine(pos) }
            setOnScrollListener(object : android.widget.AbsListView.OnScrollListener {
                override fun onScrollStateChanged(v: android.widget.AbsListView?, state: Int) {
                    if (state != android.widget.AbsListView.OnScrollListener.SCROLL_STATE_IDLE && !autoScrolling)
                        userScrollUntil = SystemClock.elapsedRealtime() + 4000
                    if (state == android.widget.AbsListView.OnScrollListener.SCROLL_STATE_IDLE) autoScrolling = false
                }
                override fun onScroll(v: android.widget.AbsListView?, a: Int, b: Int, c: Int) {}
            })
        }
        val lyricBox = FrameLayout(this).apply {
            addView(twoLineBox, FrameLayout.LayoutParams(-1, -1))
            addView(lyricList, FrameLayout.LayoutParams(-1, -1))
        }
        lyricBoxView = lyricBox
        root.addView(lyricBox, LinearLayout.LayoutParams(-1, 0, 2f - pitchRatio))

        // 底部只在學旋律時出現（完成／停止自動）
        val bar = LinearLayout(this).apply { gravity = Gravity.CENTER; setPadding(dp(8), 0, dp(8), dp(16)) }
        learnBtn = Button(this).apply { text = "學旋律"; visibility = View.GONE; setOnClickListener { toggleLearn() } }
        bar.addView(learnBtn, LinearLayout.LayoutParams(0, -2, 1f))
        latText = TextView(this)   // 延遲數值改在設定裡顯示
        root.addView(buildAlignBar())
        root.addView(buildControls())
        root.addView(buildPracticeTools())
        root.addView(bar)
        root.avoidSystemBars()
        setContentNoTitle(screenRoot)
        applyImmersiveLook()
        updateLat()
        applyLyricStyle()
        applyUiScale()
        applyLyricMode()
    }

    // 沉浸介面只調整顯示；播放、收音、評分及錄歌資料流沿用原本邏輯。
    private var immersiveLook: Boolean
        get() = prefs.getBoolean("immersiveLook", true)
        set(v) { prefs.edit().putBoolean("immersiveLook", v).apply() }

    private fun updateSongHeader() {
        // 只改顯示：歌詞轉繁體時，歌名、歌手也一起轉（懸浮歌詞本來就這樣）
        fun shown(s: String) = if (s2tNow) ChineseConverter.convert(s) else s
        val title = shown(MediaState.title)
        val artist = shown(MediaState.artist)
        titleText.text = if (title.isBlank()) "等待音樂播放…" else if (immersiveLook) title
            else title + if (artist.isNotBlank()) " - " + artist else ""
        artistText.text = artist
        artistText.visibility = if (immersiveLook && artist.isNotBlank()) View.VISIBLE else View.GONE
    }

    /** 畫面配色跟隨封面（只有沉浸式介面） */
    private var followCover: Boolean
        get() = prefs.getBoolean("followCover", true)
        set(v) { prefs.edit().putBoolean("followCover", v).apply() }
    /** 唱到的字也跟隨封面；自己挑了顏色就關掉 */
    private var hlFollowCover: Boolean
        get() = prefs.getBoolean("hlFollowCover", true)
        set(v) { prefs.edit().putBoolean("hlFollowCover", v).apply() }

    private fun pollCover() {
        if (immersiveLook) coverArt.poll(MediaState.songKey, MediaState.title, MediaState.artist, MediaState.durationMs, allowWeb = followCover)
    }

    private fun onCover(b: android.graphics.Bitmap?, t: CoverTheme?, src: String) {
        coverSource = src
        coverBitmap = b
        coverTheme = t
        applyTheme()
    }

    private var themeAnim: android.animation.ValueAnimator? = null
    /** 要過渡到的配色；look 是畫面上目前（可能過渡到一半）的配色 */
    private var lookTarget = CoverTheme.DEFAULT

    /** 換成目前封面的配色：背景圖和強調色一起在 800ms 內過渡 */
    private fun applyTheme() {
        val ct = coverTheme
        lookTarget = when {
            !immersiveLook || ct == null -> CoverTheme.DEFAULT
            followCover -> ct
            else -> CoverTheme.DEFAULT.copy(scrimTop = ct.scrimTop, scrimMid = ct.scrimMid)
        }
        themeAnim?.cancel()
        val from = look; val to = lookTarget
        backdrop.change(coverBitmap, to)
        themeAnim = android.animation.ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 800
            addUpdateListener {
                val f = it.animatedValue as Float
                look = if (f >= 1f) to else from.towards(to, f)
                backdrop.setFade(f)
                paintAccent()
            }
            start()
        }
        applyLyricStyle()
    }

    /** 強調色只給：當前歌詞（hlColor）、播放鈕與光暈、進度條、音準指示線、麥克風啟用；其餘用不同透明度的白色 */
    private fun paintAccent() {
        val modern = immersiveLook
        pitchView.setAccent(look.accent)
        playCell.tint(look.accent)
        ctlPlay.showPlaybackState(MediaState.playing, if (modern) look.onAccent else Color.WHITE)
        ctlSeek.progressTintList = if (modern) android.content.res.ColorStateList.valueOf(look.accent) else null
        ctlSeek.glowColor = if (modern) look.accent else 0
        updateMicTool()
    }

    private fun applyImmersiveLook() {
        val modern = immersiveLook
        screenRoot.setBackgroundColor(0xFF0B0F1A.toInt())
        scoreText.setTextColor(if (modern) Color.WHITE else 0xFFFFD54F.toInt())
        judgeText.setTextColor(if (modern) Color.WHITE else 0xFFFF4081.toInt())
        artistText.setTextColor(0xB3FFFFFF.toInt())
        ctlSeek.thumbTintList = if (modern) android.content.res.ColorStateList.valueOf(Color.WHITE) else null
        ctlSeek.dotScale = if (modern) 0.8f else 1f
        ctlSeek.progressBackgroundTintList = if (modern) android.content.res.ColorStateList.valueOf(0x66FFFFFF) else null
        (noNotesCard.background as android.graphics.drawable.GradientDrawable).setColor(if (modern) 0xB3000000.toInt() else 0xE61A2233.toInt())
        backdrop.visibility = if (modern) View.VISIBLE else View.GONE
        titleText.gravity = if (modern) Gravity.CENTER else Gravity.START
        // 沉浸式：分數放左邊、齒輪在右邊，兩邊一樣寬，歌名才會在正中間
        topBar.removeView(scoreText)
        topBar.addView(scoreText, if (modern) 0 else 1)
        scoreText.minWidth = if (modern) dp(44) else 0
        scoreText.gravity = Gravity.CENTER
        artistText.gravity = Gravity.CENTER
        titleText.typeface = if (modern) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        pitchView.immersiveStyle = modern
        toolsRow.visibility = if (modern && !ctlCollapsed) View.VISIBLE else View.GONE
        setRatio(pitchRatio)
        updateSongHeader()
        applyUiScale()
        applyCtlScale()
        applyTheme()
    }

    private fun buildPracticeTools(): LinearLayout {
        val row = LinearLayout(this).apply {
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(2), dp(12), dp(8))
        }
        fun tool(label: String, icon: LineIcon.Kind, onClick: () -> Unit): TextView = TextView(this).apply {
            setIcon(icon, 0xCCFFFFFF.toInt())
            text = label; setTextColor(0xCCFFFFFF.toInt()); textSize = 13f
            gravity = Gravity.CENTER; minimumHeight = dp(48)
            setOnClickListener { onClick() }
        }.also { row.addView(it, LinearLayout.LayoutParams(0, -2, 1f)) }
        tool("歌詞大小", LineIcon.Kind.TEXT_SIZE) {
            val preview = TextView(this).apply {
                textSize = 16f; text = "歌詞大小：$lyricSize"
                setPadding(dp(20), dp(12), dp(20), 0)
            }
            val slider = android.widget.SeekBar(this).apply {
                max = 26; progress = (lyricSize - 14).coerceIn(0, 26)
                setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(s: android.widget.SeekBar?, v: Int, user: Boolean) {
                        lyricSize = v + 14; preview.text = "歌詞大小：$lyricSize"; applyLyricStyle()
                    }
                    override fun onStartTrackingTouch(s: android.widget.SeekBar?) {}
                    override fun onStopTrackingTouch(s: android.widget.SeekBar?) {}
                })
            }
            AlertDialog.Builder(this).setTitle("歌詞大小").setView(LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL; addView(preview); addView(slider)
            }).setPositiveButton("完成", null).show()
        }
        tool("時間校正", LineIcon.Kind.TIMING) {
            if (key.isEmpty()) Toast.makeText(this, "先播放一首歌", Toast.LENGTH_SHORT).show()
            else alignBar.visibility = if (alignBar.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        }
        micTool = tool("練唱收音", LineIcon.Kind.MIC) {
            setPracticeMic(!(FloatPitch.micOn(this) && checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED))
        }
        toolsRow = row
        return row
    }

    private fun TextView.setIcon(kind: LineIcon.Kind, color: Int) {
        compoundDrawablePadding = dp(4)
        setCompoundDrawables(null, LineIcon(kind, dp(20), color), null, null)
    }

    private var micIcon: LineIcon.Kind? = null
    private fun updateMicTool() {
        if (!::micTool.isInitialized) return
        val wanted = FloatPitch.micOn(this)
        val allowed = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        micTool.text = if (!wanted) "收音關閉" else if (allowed) "收音開啟" else "收音未授權"
        val color = if (wanted && allowed) look.accent else 0xCCFFFFFF.toInt()
        micTool.setTextColor(color)
        val kind = if (wanted && allowed) LineIcon.Kind.MIC else LineIcon.Kind.MIC_OFF
        if (kind != micIcon) { micIcon = kind; micTool.setIcon(kind, color) }
        else (micTool.compoundDrawables[1] as? LineIcon)?.tint(color)
    }

    private fun setPracticeMic(on: Boolean) {
        FloatPitch.setMic(this, on)
        if (on) {
            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
                requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 1)
            else startRecording()
        } else {
            stopRecording(); pitchView.clearPoints(); scoreText.text = ""
        }
        updateMicTool()
    }

    private fun updateLat() { latText.text = "${latencyMs}ms" }

    /** 簡轉繁開關：跟動態歌詞設定共用 */
    private val s2tNow get() = Config(Prefs.get(this)).s2t
    private var s2tUsed: Boolean? = null

    override fun onResume() {
        super.onResume()
        resumed = true
        updateMicTool()
        // 在動態歌詞設定改了簡／繁 → 回來時重新載入歌詞
        val cur = s2tNow
        if (s2tUsed != null && s2tUsed != cur) { key = ""; lastRefresh = 0 }
        s2tUsed = cur
        // 學旋律中：音高點要畫在「目前這個畫面」上（叫歌切回來、或畫面被重建時重新接上）
        if (Learner.capturing) Learner.onPoint = { t, m -> pitchView.addPoint(t, m.toDouble(), false) }
        val ok = MediaState.listenerEnabled(this)
        permBox.visibility = if (ok) View.GONE else View.VISIBLE
        if (!FloatPitch.micOn(this)) stopRecording()
        else if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 1)
        else startRecording()
        pitchView.postOnAnimation(tick)
        checkNewReports()
    }

    private var reportsCheckedAt = 0L
    private var newReports = 0
    /** 擁有者／管理員：有新的問題回報就提醒一次（最多每 5 分鐘查一次） */
    private fun checkNewReports() {
        if (!Cloud.canUpload) return
        val now = System.currentTimeMillis()
        if (now - reportsCheckedAt < 5 * 60_000) return
        reportsCheckedAt = now
        CloudActivity.countNewReports(this) { n ->
            if (n > newReports) Toast.makeText(this, "收到 $n 則新的問題回報：⚙ →「管理」→「問題回報」查看", Toast.LENGTH_LONG).show()
            newReports = n
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) startRecording()
        updateMicTool()
    }

    override fun onPause() {
        super.onPause()
        resumed = false
        // 切去酷狗切換人聲／原曲／伴奏時，麥克風也停；回來再開
        stopRecording()
        pitchView.removeCallbacks(tick)
        playCell.breathe(false)
    }

    // ───────── 每一幀 ─────────
    private val tick = object : Runnable {
        override fun run() {
            val now = SystemClock.elapsedRealtime()
            syncMic(now)
            if (now - lastRefresh > 1000) {
                lastRefresh = now
                MediaState.refresh(this@CompanionActivity)
                onSongMaybeChanged()
                pollCover()
                updateInfo()
            }
            val pos = MediaState.position()
            if (pos + 3000 < lastPos) {   // 往回拉或重播 → 重新計分
                scorer?.reset(); pitchView.clearPoints(); gradedPhrase = -1
            }
            lastPos = pos
            // 對齊：歌詞、音準線各自相對歌曲的偏移（每首歌、每個播放器分開記）
            pitchView.timeMs = pos - notesOff
            updateLyrics(pos - lyricOff)
            updateScore(pos - notesOff)
            if (now - lastCtl > 250) { lastCtl = now; updateControls(pos) }
            pitchView.postOnAnimation(this)
        }
    }

    private fun updateInfo() {
        val pkg = MediaState.packageName
        val learn = if (Learner.capturing && Learner.auto) {
            val cur = when {
                Learner.key.isNotEmpty() -> "這首學習中 ${(Learner.coverage(Learner.durationMs) * 100).toInt()}%"
                learnedV3(key) -> "這首已有 v3，跳過"
                else -> "等待下一首"
            }
            if (wishMode) "願望清單排程中｜已學 ${Learner.autoDone} 首｜$wishStatus"
            else if (listMode) "排隊錄歌中｜已學 ${Learner.autoDone} 首｜$listStatus"
            else "自動學旋律中｜已學 ${Learner.autoDone} 首｜$cur"
        } else if (Learner.capturing && Learner.key == key) {
            val lv = Learner.level
            val heard = if (lv < 1e-4f) "沒收到聲音" else "有收到聲音"
            "學旋律中 ${(Learner.coverage(MediaState.durationMs) * 100).toInt()}%｜$heard"
        } else ""
        val lines = ArrayList<String>()
        if (pkg.isEmpty()) lines += "請先在音樂 App 播放歌曲"
        if (learn.isNotEmpty()) lines += learn
        if (song != null && pitchView.showRegister) lines += pitchView.registerLegend()
        run {
            val ld = entry?.durationMs ?: 0L
            val pd = MediaState.durationMs
            if (song != null && ld > 0 && pd > 0 && kotlin.math.abs(pd - ld) > 3000)
                lines += "⚠ 這個版本長度不同，音準線可能對不上"
        }
        infoText.text = lines.joinToString("\n")
        infoText.visibility = if (lines.isEmpty()) View.GONE else View.VISIBLE
        updateNoNotesCard()
        learnBtn.visibility = if (Learner.capturing) View.VISIBLE else View.GONE
        val now = MediaState.songKey
        autoTick()
        if (Learner.capturing && !Learner.auto && now.isNotEmpty() && now != Learner.key) {
            // 酷狗播完自動跳下一首（或手動換歌）→ 自動結束並存下剛剛那首
            Learner.capturing = false
            stopService(Intent(this, CaptureService::class.java))
            finishLearning("歌曲已切換，自動存下上一首")
        }
        if (Learner.capturing && !Learner.auto && now == Learner.key && Learner.durationMs > 0 &&
            MediaState.position() >= Learner.durationMs - 1500) {
            // 播到最後 1.5 秒 → 自動完成
            Learner.capturing = false
            stopService(Intent(this, CaptureService::class.java))
            finishLearning("歌曲播完，自動完成")
        }
        if (Learner.pendingFinish && !Learner.capturing) {
            Learner.pendingFinish = false
            if (Learner.auto) stopAuto(Learner.stopReason ?: Learner.error ?: "錄製已停止")
            else finishLearning(Learner.stopReason ?: "錄製已停止")
        }
        Learner.error?.let {
            Learner.error = null
            AlertDialog.Builder(this).setTitle("學旋律失敗").setMessage(it).setPositiveButton("知道了", null).show()
            learnBtn.text = "學旋律"
        }
        if (!Learner.capturing && learnBtn.text.toString() != "學旋律") { learnBtn.text = "學旋律"; setDim(false) }
    }

    // ───────── 播放控制（進度條、上一首、播放／暫停、下一首） ─────────
    private lateinit var ctlBox: LinearLayout
    private lateinit var ctlSeek: GlowSeekBar
    private lateinit var ctlPos: TextView
    private lateinit var ctlDur: TextView
    private lateinit var ctlPlay: TextView
    private lateinit var playCell: PlayButtonCell
    private val ctlBtns = ArrayList<TextView>()
    private lateinit var ctlPrev: TextView
    private lateinit var ctlNext: TextView
    private var ctlSeeking = false
    private var lastCtl = 0L
    private var ctlScale: Float
        get() = prefs.getFloat("ctlScale", 1f)
        set(v) { prefs.edit().putFloat("ctlScale", v).apply() }

    private fun mmss(ms: Long) = "%d:%02d".format(ms / 60000, ms / 1000 % 60)

    private fun buildControls(): LinearLayout {
        ctlPos = TextView(this).apply { setTextColor(0xAAFFFFFF.toInt()) }
        ctlDur = TextView(this).apply { setTextColor(0xAAFFFFFF.toInt()) }
        ctlSeek = GlowSeekBar(this).apply {
            setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: android.widget.SeekBar, v: Int, user: Boolean) {
                    if (user) ctlPos.text = mmss(v * 1000L)
                }
                override fun onStartTrackingTouch(sb: android.widget.SeekBar) { ctlSeeking = true }
                override fun onStopTrackingTouch(sb: android.widget.SeekBar) {
                    ctlSeeking = false
                    if (!MediaState.safeSeek(MediaState.controller, sb.progress * 1000L))
                        Toast.makeText(this@CompanionActivity, "這個播放器不能調進度", Toast.LENGTH_SHORT).show()
                    else { userScrollUntil = 0 }
                }
            })
        }
        fun btn(t: String, f: () -> Unit) = TextView(this).apply {
            text = t; setTextColor(Color.WHITE); gravity = Gravity.CENTER
            setOnClickListener { try { f() } catch (_: Throwable) { } }
        }.also { ctlBtns += it }
        val tc = { MediaState.controller?.transportControls }
        ctlPlay = btn("") { if (MediaState.playing) tc()?.pause() else tc()?.play() }
        val row1 = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(ctlPos); addView(ctlSeek, LinearLayout.LayoutParams(0, -2, 1f)); addView(ctlDur)
        }
        val w = { LinearLayout.LayoutParams(0, -2, 1f) }
        val row2 = LinearLayout(this).apply {
            gravity = Gravity.CENTER
            addView(btn("") { tc()?.skipToPrevious() }.also { ctlPrev = it }, w())
            playCell = PlayButtonCell(this@CompanionActivity, ctlPlay)
            addView(playCell, w())
            addView(btn("") { tc()?.skipToNext() }.also { ctlNext = it }, w())
        }
        ctlRows = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; addView(row1); addView(row2) }
        // 收合鈕：預設展開；收起來只剩一個小箭頭，畫面比較乾淨
        ctlToggle = TextView(this).apply {
            setTextColor(0x99FFFFFF.toInt()); textSize = 16f; gravity = Gravity.CENTER
            setPadding(0, dp(2), 0, dp(2))
            setOnClickListener { ctlCollapsed = !ctlCollapsed; applyCollapse() }
        }
        ctlBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(ctlToggle); addView(ctlRows)
        }
        applyCollapse()
        applyCtlScale()
        return ctlBox
    }

    private lateinit var ctlRows: LinearLayout
    private lateinit var ctlToggle: TextView
    private var ctlCollapsed: Boolean
        get() = prefs.getBoolean("ctlCollapsed", false)
        set(v) { prefs.edit().putBoolean("ctlCollapsed", v).apply() }

    private fun applyCollapse() {
        ctlRows.visibility = if (ctlCollapsed) View.GONE else View.VISIBLE
        if (::toolsRow.isInitialized) toolsRow.visibility = if (immersiveLook && !ctlCollapsed) View.VISIBLE else View.GONE
        ctlToggle.text = if (ctlCollapsed) "︿" else "﹀"
    }

    private fun applyCtlScale() {
        val k = ctlScale
        ctlPos.textSize = 12f * k; ctlDur.textSize = 12f * k
        for (b in ctlBtns) { b.textSize = 26f * k; b.setPadding(0, dp((6 * k).toInt()), 0, dp((6 * k).toInt())); b.tag = null }
        ctlPrev.setMediaIcon(MediaIcon.PREV); ctlNext.setMediaIcon(MediaIcon.NEXT)
        val modern = immersiveLook
        val size = dp((52 * k.coerceIn(0.85f, 1.4f)).toInt())
        // 光暈比按鈕大，外框要留到光暈的大小，否則會被切掉
        val cell = (size * PlayButtonCell.GLOW).toInt()
        playCell.layoutParams = LinearLayout.LayoutParams(if (modern) cell else 0, if (modern) cell else -2, if (modern) 0f else 1f)
        playCell.style(modern, size)
        ctlBox.setPadding(dp(12), 0, dp(12), if (modern) 0 else dp(8))   // 光暈外框已有留白
        ctlPlay.showPlaybackState(MediaState.playing, if (modern) look.onAccent else Color.WHITE)
        ctlSeek.minimumHeight = dp((24 * k).toInt())
        ctlSeek.scaleY = k.coerceAtMost(1.5f)
    }

    private fun updateControls(pos: Long) {
        if (!::ctlBox.isInitialized) return
        val c = MediaState.controller
        ctlBox.visibility = if (c == null) View.GONE else View.VISIBLE
        if (c == null) return
        val dur = MediaState.durationMs
        val canSeek = ((c.playbackState?.actions ?: 0L) and android.media.session.PlaybackState.ACTION_SEEK_TO) != 0L
        ctlSeek.isEnabled = canSeek && dur > 0
        ctlSeek.alpha = if (ctlSeek.isEnabled) 1f else 0.35f
        ctlSeek.max = (dur / 1000).toInt().coerceAtLeast(1)
        if (!ctlSeeking) { ctlSeek.progress = (pos / 1000).toInt(); ctlPos.text = mmss(pos.coerceAtLeast(0)) }
        ctlDur.text = if (dur > 0) mmss(dur) else "--:--"
        ctlPlay.showPlaybackState(MediaState.playing, if (immersiveLook) look.onAccent else Color.WHITE)
        playCell.breathe(MediaState.playing && resumed)
    }

    // ───────── 沒有音準線時的提示卡 ─────────
    private lateinit var noNotesCard: LinearLayout
    private lateinit var noNotesScroll: android.widget.ScrollView
    private lateinit var noNotesText: TextView
    private lateinit var wishBtn: Button
    private lateinit var loginBtn: Button
    private lateinit var learnHereBtn: Button
    private val wishedPrefs get() = getSharedPreferences("wished", MODE_PRIVATE)

    private fun buildNoNotesCard(): LinearLayout {
        noNotesText = TextView(this).apply {
            setTextColor(Color.WHITE); textSize = 15f; gravity = Gravity.CENTER; setPadding(0, 0, 0, dp(6))
        }
        loginBtn = Button(this).apply {
            text = "登入 Google 下載音準線"
            setOnClickListener {
                Cloud.signIn(this@CompanionActivity) { err ->
                    runOnUiThread {
                        if (err != null) Toast.makeText(this@CompanionActivity, "登入失敗：$err", Toast.LENGTH_SHORT).show()
                        else { cloudTried = ""; key = ""; lastRefresh = 0 }   // 重新載入並查雲端
                    }
                }
            }
        }
        wishBtn = Button(this).apply { text = "⭐ 加入願望清單"; setOnClickListener { addWishHere() } }
        learnHereBtn = Button(this).apply { text = "自己學這首"; alpha = 0.8f; setOnClickListener { manualLearn() } }
        noNotesCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; visibility = View.GONE
            setPadding(dp(12), dp(8), dp(12), dp(10))
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(0xE61A2233.toInt()); cornerRadius = dp(14).toFloat()
            }
            addView(noNotesText)
            // 按鈕並排：上下疊在矮螢幕放不下，第二個會被切掉（12/26 維護者回報）
            addView(LinearLayout(this@CompanionActivity).apply {
                gravity = Gravity.CENTER
                for (button in listOf(loginBtn, wishBtn, learnHereBtn)) {
                    button.isAllCaps = false; button.textSize = 13f; button.setTextColor(Color.WHITE); button.maxLines = 1
                    button.stateListAnimator = null
                    button.minWidth = 0; button.minimumWidth = 0; button.minHeight = 0; button.minimumHeight = 0
                    button.setPadding(dp(14), 0, dp(14), 0)
                    button.background = android.graphics.drawable.RippleDrawable(
                        android.content.res.ColorStateList.valueOf(0x40FFFFFF),
                        android.graphics.drawable.GradientDrawable().apply { setColor(0x2EFFFFFF); cornerRadius = dp(20).toFloat() }, null)
                    addView(button, LinearLayout.LayoutParams(-2, dp(40)).apply { leftMargin = dp(4); rightMargin = dp(4) })
                }
            }, LinearLayout.LayoutParams(-2, -2))
        }
        return noNotesCard
    }

    private fun updateNoNotesCard() {
        if (!::noNotesCard.isInitialized) return
        val show = key.isNotEmpty() && song == null && loadingKey != key && !Learner.capturing
        noNotesCard.visibility = if (show) View.VISIBLE else View.GONE
        noNotesScroll.visibility = noNotesCard.visibility
        if (!show) return
        val loggedIn = Cloud.uid != null
        val wished = wishedPrefs.getBoolean(key, false)
        noNotesText.text = if (cloudQuerying) "正在找音準線…" else "這首還沒有音準線"
        val btns = !cloudQuerying
        loginBtn.visibility = if (btns && !loggedIn) View.VISIBLE else View.GONE
        wishBtn.visibility = if (btns && loggedIn) View.VISIBLE else View.GONE
        wishBtn.isEnabled = !wished
        wishBtn.text = if (wished) "✓ 已加入願望清單" else "⭐ 加入願望清單"
        learnHereBtn.visibility = if (btns) View.VISIBLE else View.GONE
        fitNoNotesCard()
    }

    /** 音準區很矮時，提示框只留按鈕（按鈕文字本身就說得清楚），整顆按鈕才不會被切掉 */
    private fun fitNoNotesCard() {
        if (!::noNotesCard.isInitialized || pitchBox.height == 0) return
        val hasButtons = !cloudQuerying
        val compact = hasButtons && pitchBox.height < dp(66) + (noNotesText.textSize * 1.8f).toInt()
        noNotesText.visibility = if (compact) View.GONE else View.VISIBLE
        if (compact) noNotesCard.setPadding(dp(8), dp(4), dp(8), dp(4)) else noNotesCard.setPadding(dp(12), dp(8), dp(12), dp(10))
    }

    private fun addWishHere() {
        val k = key
        if (k.isEmpty()) return
        wishBtn.isEnabled = false
        Cloud.addWish(MediaState.title, MediaState.artist) { r ->
            runOnUiThread {
                when (r) {
                    null, "dup" -> {
                        wishedPrefs.edit().putBoolean(k, true).apply()
                        Toast.makeText(this, if (r == null) "已加入願望清單，有人錄好就會自動下載" else "你已經許過這首了", Toast.LENGTH_SHORT).show()
                    }
                    "exists" -> { Toast.makeText(this, "共享歌庫已經有這首，正在下載", Toast.LENGTH_SHORT).show(); cloudTried = ""; key = ""; lastRefresh = 0 }
                    else -> { wishBtn.isEnabled = true; Toast.makeText(this, "失敗：$r", Toast.LENGTH_SHORT).show() }
                }
                updateNoNotesCard()
            }
        }
    }

    private fun entryDir(k: String): File = File(filesDir, "companion/${songIdOf(k)}")

    /**
     * v0.1.44 起歌曲識別改成跨播放器的正規化格式：舊資料夾名不同的話改名過去。
     * 大部分酷狗歌曲新舊識別碼相同，不用動。
     */
    private fun migrateIds() {
        val base = File(filesDir, "companion")
        for (d in base.listFiles() ?: emptyArray()) {
            if (!d.isDirectory) continue
            val e = SongEntry(d)
            if (e.title.isEmpty()) continue
            val k = LyricsFetcher.canonicalKey(e.title, e.artist)
            if (k.isEmpty()) continue
            val target = File(base, songIdOf(k))
            if (target.name != d.name && !target.exists()) d.renameTo(target)
        }
    }

    private fun onSongMaybeChanged() {
        val k = MediaState.songKey
        if (k == key || k == loadingKey) return
        // 換歌：先結算上一首
        showResultIfAny()
        key = k
        cloudNote = if (Cloud.uid == null) "（登入共享歌庫就能下載別人學好的）" else ""
        song = null; scorer = null; lyrics = emptyList(); gradedPhrase = -1
        // 清空歌詞後要馬上通知列表，否則列表正在慣性捲動時會用舊的筆數去取資料而當機
        curLine = -1; lyricAdapter.notifyDataSetChanged()
        pitchView.notes = emptyList(); pitchView.scorer = null; pitchView.clearPoints()
        pitchView.compareA = emptyList(); pitchView.compareB = emptyList()
        scoreText.text = ""
        updateSongHeader()
        if (k.isEmpty()) return
        loadSong(k, MediaState.title, MediaState.artist, MediaState.durationMs, forceLyrics = false)
    }

    private fun loadSong(k: String, title: String, artist: String, dur: Long, forceLyrics: Boolean, pick: Int = 0,
                         chosen: Candidate? = null) {
        loadingKey = k
        Thread {
            val e = SongEntry(entryDir(k))
            if (e.title.isEmpty()) { e.title = title; e.artist = artist; e.save() }
            var msg: String? = null
            if (!e.hasLyrics || forceLyrics) {
                try {
                    ChineseConverter.ensureLoaded(this)
                    val list = if (chosen != null) listOf(chosen) else LyricsFetcher.search(title, artist, dur)
                    val c = list.getOrNull(pick % list.size.coerceAtLeast(1))
                    val text = c?.fetch()
                    if (c != null && text != null) {
                        SongImporter.saveLyrics(this, e, text)
                        msg = if (chosen != null) "歌詞：${c.label}" else "歌詞：${c.label}（${pick % list.size + 1}/${list.size}）"
                    } else msg = "找不到歌詞"
                } catch (ex: Exception) { msg = "歌詞載入失敗：${ex.message}" }
            }
            val loaded = try { e.load() } catch (_: Exception) { null }
            runOnUiThread {
                loadingKey = ""
                if (k != key) return@runOnUiThread
                entry = e
                lyrics = (loaded?.lyrics ?: emptyList()).let { ls -> if (s2tNow) ls.map { ChineseConverter.convLine(it) } else ls }
                curLine = -1; lyricAdapter.notifyDataSetChanged(); lyricList.setSelection(0)
                loadAlign()
                val s = loaded?.song
                song = s
                val sc = s?.let { Scorer(it.notes).apply { applyMode(this) } }
                scorer = sc
                val vp = getSharedPreferences("voice", MODE_PRIVATE)
                pitchView.voiceOverride = if (vp.contains(k)) vp.getBoolean(k, false) else null
                pitchView.notes = s?.notes ?: emptyList()
                loadCompare(e).let { (a, b) -> pitchView.compareA = a; pitchView.compareB = b }
                pitchView.scorer = sc
                scoreText.text = if (sc != null) "0" else ""
                msg?.let { Toast.makeText(this, it, Toast.LENGTH_SHORT).show() }
                updateInfo()
                // 本機沒有音準線 → 查共享歌庫（任何播放器都適用），有就自動下載
                if (s == null && Cloud.uid != null && !(Learner.capturing && Learner.key == k)) fetchFromCloud(k, title, artist)
            }
        }.start()
    }

    private var cloudTried = ""

    private fun fetchFromCloud(k: String, title: String, artist: String) {
        if (cloudTried == k) return
        cloudTried = k
        cloudNote = "　查詢共享歌庫中…"
        cloudQuerying = true
        updateInfo()
        val id = entryDir(k).name
        val legacy = songIdOf(MediaState.legacyKey)
        Cloud.lookup(k) { ids -> Cloud.versionsAny(listOf(id) + ids + legacy) { vs, err ->
            val v = vs?.firstOrNull()
            cloudQuerying = false
            cloudNote = when {
                v != null -> ""
                err != null -> "　共享歌庫查詢失敗"
                else -> "　共享歌庫也還沒有這首"
            }
            // 雲端沒有這首 → 以雲端願望清單為準更新「已加入願望清單」：
            // 本機標記只當快取，擁有者刪掉願望後，這裡會清掉標記、恢復可以許願
            if (v == null && err == null) Cloud.myWish(title, artist) { w ->
                if (w != null) {
                    wishedPrefs.edit().apply { if (w) putBoolean(k, true) else remove(k) }.apply()
                    if (k == key) updateNoNotesCard()
                }
            }
            if (v != null && k == key) {
                Cloud.saveLocal(this, Cloud.CloudSong(id, title, artist), v)
                Toast.makeText(this, "已從共享歌庫下載音準線（${v.uploaderName}，${Cloud.roleName(v.role)}）", Toast.LENGTH_LONG).show()
                key = ""; lastRefresh = 0      // 重新載入
            }
            updateInfo()
        } }
    }

    @Volatile private var cloudNote = ""
    @Volatile private var cloudQuerying = false

    private var lyricPick = 0
    /** 換歌詞：先搜尋，列出全部候選讓你直接點選（不用一個一個輪） */
    private fun reloadLyrics() {
        if (key.isEmpty()) return
        val k = key
        val title = MediaState.title; val artist = MediaState.artist; val dur = MediaState.durationMs
        Toast.makeText(this, "搜尋歌詞中…", Toast.LENGTH_SHORT).show()
        Thread {
            val list = try {
                ChineseConverter.ensureLoaded(this)
                LyricsFetcher.search(title, artist, dur)
            } catch (_: Exception) { emptyList() }
            runOnUiThread {
                if (isFinishing || k != key) return@runOnUiThread
                if (list.isEmpty()) return@runOnUiThread Toast.makeText(this, "找不到其他歌詞", Toast.LENGTH_SHORT).show()
                fun mmss(ms: Long) = if (ms <= 0) "" else "　%d:%02d".format(ms / 60000, ms / 1000 % 60)
                val labels = list.mapIndexed { i, c -> "${i + 1}. ${c.label}${mmss(c.durationMs)}" }.toTypedArray()
                AlertDialog.Builder(this)
                    .setTitle("選擇歌詞（歌曲長度${mmss(dur).trim().ifEmpty { "未知" }}）")
                    .setItems(labels) { _, which ->
                        loadSong(k, title, artist, dur, forceLyrics = true, chosen = list[which])
                    }
                    .setNegativeButton("取消", null)
                    .show()
            }
        }.start()
    }

    // ───────── 對齊（歌曲／歌詞／音準線） ─────────
    // 以「播放器的歌曲進度」為基準；歌詞偏移、音準線偏移 > 0 表示往後延（歌太晚到）。
    // 每首歌 × 每個播放器各記一組：同一首歌在酷狗和 YouTube Music 音源可能差幾百毫秒。
    @Volatile private var lyricOff = 0L
    @Volatile private var notesOff = 0L
    private lateinit var alignBar: LinearLayout
    private lateinit var lyricOffText: TextView
    private lateinit var notesOffText: TextView
    private val alignPrefs get() = getSharedPreferences("align", MODE_PRIVATE)
    /** 歌詞／音準線「連動」：記住使用者的選擇，不每次重開又變回連動 */
    private var alignLinked: Boolean
        get() = alignPrefs.getBoolean(LINKED_PREF, true)
        set(v) { alignPrefs.edit().putBoolean(LINKED_PREF, v).apply() }
    private fun alignKey() = "${songIdOf(key)}_${MediaState.packageName}"

    private fun loadAlign() {
        val k = alignKey()
        lyricOff = alignPrefs.getLong("l_$k", 0)
        // 沒調過的歌用這台手機的預設音準線偏移（最後一次手動調的值），不是固定 0
        notesOff = alignPrefs.getLong("n_$k", alignPrefs.getLong(NOTES_DEFAULT_PREF, 0))
        if (::alignBar.isInitialized) showOffsets()
    }

    private fun saveAlign(lyric: Boolean = true, notes: Boolean = true) {
        val k = alignKey()
        val ed = alignPrefs.edit()
        if (lyric) ed.putLong("l_$k", lyricOff)
        // 音準線偏移主要是這台手機的收音／播放延遲，每首差不多：手動調過就記成這台的預設，換新歌沿用
        if (notes) ed.putLong("n_$k", notesOff).putLong(NOTES_DEFAULT_PREF, notesOff)
        ed.apply()
        showOffsets()
        updateInfo()
    }

    private fun fmtOff(v: Long) = (if (v >= 0) "+" else "−") + "%.1f 秒".format(kotlin.math.abs(v) / 1000.0)
    private fun showOffsets() {
        lyricOffText.text = fmtOff(lyricOff)
        notesOffText.text = fmtOff(notesOff)
    }

    private fun shift(lyric: Boolean, notes: Boolean, d: Long) {
        if (key.isEmpty()) return
        if (lyric) lyricOff += d
        if (notes) notesOff += d
        pitchView.clearPoints(); scorer?.reset(); gradedPhrase = -1
        saveAlign(lyric, notes)
    }

    private fun buildAlignBar(): LinearLayout {
        fun small(t: String, f: () -> Unit) = Button(this).apply {
            text = t; textSize = 12f; minWidth = 0; minimumWidth = 0; setPadding(dp(6), 0, dp(6), 0)
            setOnClickListener { f() }
        }
        val w = { LinearLayout.LayoutParams(0, -2, 1f) }
        fun row(label: String, value: TextView, lyric: Boolean) = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(TextView(this@CompanionActivity).apply { text = label; setTextColor(Color.WHITE); textSize = 13f }, LinearLayout.LayoutParams(dp(56), -2))
            val both = { alignLinked }
            addView(small("−0.5") { shift(lyric || both(), !lyric || both(), -500) }, w())
            addView(small("−0.1") { shift(lyric || both(), !lyric || both(), -100) }, w())
            addView(value.apply { setTextColor(0xFFFFD54F.toInt()); gravity = Gravity.CENTER; textSize = 13f }, LinearLayout.LayoutParams(dp(72), -2))
            addView(small("+0.1") { shift(lyric || both(), !lyric || both(), 100) }, w())
            addView(small("+0.5") { shift(lyric || both(), !lyric || both(), 500) }, w())
        }
        lyricOffText = TextView(this); notesOffText = TextView(this)
        alignBar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(8), dp(4), dp(8), dp(4)); visibility = View.GONE
            setBackgroundColor(0xFF1A2233.toInt())
            addView(TextView(this@CompanionActivity).apply {
                text = "對齊（這首歌、這個播放器）：＋＝往後延。歌詞先出現就按＋"
                setTextColor(0xAAFFFFFF.toInt()); textSize = 11f
            })
            addView(row("歌詞", lyricOffText, true))
            addView(row("音準線", notesOffText, false))
            addView(LinearLayout(this@CompanionActivity).apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(android.widget.CheckBox(this@CompanionActivity).apply {
                    text = "連動"; setTextColor(Color.WHITE); textSize = 12f; isChecked = alignLinked
                    setOnCheckedChangeListener { _, c -> alignLinked = c }
                })
                addView(small("聽到這句開頭時按") { tapSync() }, w())
                // 重設：歌詞回 0；音準線回這台手機的預設（不是 0），預設本身不動
                addView(small("重設") { if (key.isNotEmpty()) {
                    lyricOff = 0; notesOff = alignPrefs.getLong(NOTES_DEFAULT_PREF, 0)
                    val k = alignKey()
                    alignPrefs.edit().putLong("l_$k", 0).remove("n_$k").apply()
                    showOffsets(); updateInfo()
                } })
                addView(small("關閉") { alignBar.visibility = View.GONE })
            })
        }
        showOffsets()
        return alignBar
    }

    /**
     * 點一下對齊：聽到歌手唱出「目前高亮這句（或下一句）」的第一個字時按。
     * 取離現在最近的句子開頭，算出偏移；連動時音準線一起移。
     */
    private fun tapSync() {
        if (lyrics.isEmpty() || key.isEmpty()) return
        val pos = MediaState.position()
        val i = Lrc.indexAt(lyrics, pos - lyricOff)
        val cand = listOfNotNull(lyrics.getOrNull(i), lyrics.getOrNull(i + 1))
        val line = cand.minByOrNull { kotlin.math.abs(pos - (it.timeMs + lyricOff)) } ?: return
        val newOff = pos - line.timeMs
        val d = newOff - lyricOff
        shift(true, alignLinked, d)
        Toast.makeText(this, "歌詞偏移 ${fmtOff(lyricOff)}" + if (alignLinked) "（音準線一起）" else "", Toast.LENGTH_SHORT).show()
    }

    // ───────── 回報問題 ─────────
    private fun reportDialog() {
        if (key.isEmpty()) return Toast.makeText(this, "先播放一首歌", Toast.LENGTH_SHORT).show()
        if (Cloud.uid == null) return Toast.makeText(this, "要先在「共享歌庫」用 Google 登入才能回報", Toast.LENGTH_LONG).show()
        val pad = dp(16)
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, pad / 2, pad, 0) }
        val types = arrayOf(
            "pitch" to "音準線落差太大，建議重錄",
            "lyrics" to "找不到歌詞，或歌詞跟歌曲對不上",
            "other" to "其他",
        )
        val rg = android.widget.RadioGroup(this)
        types.forEachIndexed { i, (_, t) -> rg.addView(android.widget.RadioButton(this).apply { id = 300 + i; text = t; isChecked = i == 0 }) }
        col.addView(rg)
        col.addView(TextView(this).apply {
            textSize = 12f; setPadding(0, dp(4), 0, dp(8))
            text = "‧ 音準線落差大：常見原因是用舊版（v0.1.42 以前）錄的，或錄的時候不是「人聲」模式。可以先到「已學歌曲清單」按「整理全部音準線」試試。\n" +
                "‧ 歌詞對不上：不同 App 的音源可能差幾百毫秒，先用「對齊工具」調整（設定 → 練唱）；整首差很多才回報。"
        })
        val note = android.widget.EditText(this).apply { hint = "補充說明（選填，例如第幾句開始不對）"; maxLines = 4 }
        col.addView(note)
        AlertDialog.Builder(this)
            .setTitle("回報：" + MediaState.title)
            .setView(android.widget.ScrollView(this).apply { addView(col) })
            .setPositiveButton("送出") { _, _ ->
                val type = types[(rg.checkedRadioButtonId - 300).coerceIn(0, 2)].first
                Cloud.report(
                    songIdOf(key), MediaState.title, MediaState.artist, type, note.text.toString().take(500),
                    MediaState.packageName, MediaState.durationMs, entry?.notesSource ?: "", lyricOff, notesOff,
                ) { err -> Toast.makeText(this, err?.let { "回報失敗：$it" } ?: "已回報，謝謝！", Toast.LENGTH_LONG).show() }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    // ───────── 整首歌詞 ─────────
    private lateinit var twoLineBox: LinearLayout
    private lateinit var lyricList: android.widget.ListView
    @Volatile private var userScrollUntil = 0L
    private var autoScrolling = false
    private var curLine = -1
    private var curPos = 0L
    /** 間奏結束前 3 秒：下一句前面的 ●●● 每秒填滿一顆，填滿就開唱 */
    private var countdownLine = -1
    private var fullLyrics: Boolean
        get() = prefs.getBoolean("fullLyrics", true)
        set(v) { prefs.edit().putBoolean("fullLyrics", v).apply() }

    private val lyricAdapter = object : android.widget.BaseAdapter() {
        override fun getCount() = lyrics.size
        override fun getItem(p: Int) = lyrics.getOrNull(p)
        override fun getItemId(p: Int) = p.toLong()
        override fun getView(p: Int, cv: View?, parent: android.view.ViewGroup?): View {
            val tv = (cv as? KaraokeTextView) ?: KaraokeTextView(this@CompanionActivity).apply {
                gravity = Gravity.CENTER; setPadding(dp(12), dp(6), dp(12), dp(6))
            }
            // 保險：歌詞已被換掉（換歌時）但列表還沒更新，回空白列而不是當機
            val line = lyrics.getOrNull(p) ?: return tv.apply { showPlain("") }
            val isCur = p == curLine
            tv.textSize = if (isCur) lyricSize.toFloat() else lyricSize * 0.72f
            tv.setTextColor(if (isCur) lyricColor else (lyricColor and 0x00FFFFFF) or (if (p < curLine) 0x55000000 else 0x99000000.toInt()))
            tv.typeface = if (isCur) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            when {
                isCur -> showSungLine(p, curPos, tv)
                p == countdownLine && showCountdown(p, curPos, tv) -> {}
                else -> tv.showPlain(line.text)
            }
            return tv
        }
    }

    private fun seekToLine(i: Int) {
        val l = lyrics.getOrNull(i) ?: return
        if (MediaState.safeSeek(MediaState.controller, l.timeMs + lyricOff)) {
            userScrollUntil = 0
            Toast.makeText(this, "跳到：${l.text.take(16)}", Toast.LENGTH_SHORT).show()
        } else {
            Toast.makeText(this, "這個播放器不能調進度（例如 Spotify 免費版）", Toast.LENGTH_SHORT).show()
        }
    }

    private fun applyLyricMode() {
        lyricList.visibility = if (fullLyrics) View.VISIBLE else View.GONE
        twoLineBox.visibility = if (fullLyrics) View.GONE else View.VISIBLE
        curLine = -1
        lyricAdapter.notifyDataSetChanged()
    }

    private fun updateLyrics(pos: Long) {
        if (fullLyrics) return updateFullLyrics(pos)
        val i = Lrc.indexAt(lyrics, pos)
        val cur = lyrics.getOrNull(i)
        if (cur == null) {
            lineText.showPlain("")
            if (!showCountdown(0, pos, nextText)) nextText.showPlain(lyrics.firstOrNull()?.text ?: "")
            return
        }
        showSungLine(i, pos, lineText)
        if (!showCountdown(i + 1, pos, nextText)) nextText.showPlain(lyrics.getOrNull(i + 1)?.text ?: "")
    }

    /** 第 p 句開唱前的倒數：圓點和逐字歌詞用同一套填色；不在倒數時回傳 false */
    private fun showCountdown(p: Int, pos: Long, tv: KaraokeTextView): Boolean {
        val l = Lrc.leadInLine(lyrics, p - 1, pos, withText = true) ?: return false
        tv.glow = if (immersiveLook) Glow.LYRIC else 0f
        tv.showLine(l, 0, pos, hlColor, tv.currentTextColor, wordPop, running = false)
        return true
    }

    /** 目前這句：逐字填色＋唱到的字跳起放大（強度跟懸浮歌詞同一個設定） */
    private fun showSungLine(i: Int, pos: Long, tv: KaraokeTextView) {
        val cur = lyrics.getOrNull(i) ?: return tv.showPlain("")
        val end = lyrics.getOrNull(i + 1)?.timeMs ?: (cur.timeMs + 5000)
        tv.glow = if (immersiveLook) Glow.LYRIC else 0f
        tv.showLine(cur, end, pos, hlColor, lyricColor, wordPop, running = false)   // 這個畫面本來就每一幀更新
    }

    private var wordPop: Int
        get() = Prefs.get(this).getInt(Prefs.WORD_POP, 2)
        set(v) { Prefs.get(this).edit().putInt(Prefs.WORD_POP, v).apply() }

    private fun updateFullLyrics(pos: Long) {
        if (lyricAdapter.count != lyrics.size) { curLine = -1; lyricAdapter.notifyDataSetChanged() }
        val i = Lrc.indexAt(lyrics, pos)
        curPos = pos
        // 間奏倒數
        val cdLine = if (Lrc.leadIn(lyrics, i, pos) == null) -1 else i + 1
        if (cdLine != countdownLine) {
            countdownLine = cdLine
            if (i == curLine) lyricAdapter.notifyDataSetChanged()
        } else if (cdLine >= 0) {
            (lyricList.getChildAt(cdLine - lyricList.firstVisiblePosition) as? KaraokeTextView)?.let { showCountdown(cdLine, pos, it) }
        }
        if (i != curLine) {
            curLine = i
            lyricAdapter.notifyDataSetChanged()
            if (i >= 0 && SystemClock.elapsedRealtime() > userScrollUntil) {
                autoScrolling = true
                val h = lyricList.height
                lyricList.smoothScrollToPositionFromTop(i, (h / 2 - dp(lyricSize + 12)).coerceAtLeast(0), 300)
            }
        } else if (i >= 0) {
            // 同一句：只重畫這一行，不重排整個清單
            (lyricList.getChildAt(i - lyricList.firstVisiblePosition) as? KaraokeTextView)?.let { showSungLine(i, pos, it) }
        }
        // 手動拖完 4 秒後自動回到目前這句
        if (i >= 0 && userScrollUntil != 0L && SystemClock.elapsedRealtime() > userScrollUntil) {
            userScrollUntil = 0
            autoScrolling = true
            lyricList.smoothScrollToPositionFromTop(i, (lyricList.height / 2 - dp(lyricSize + 12)).coerceAtLeast(0), 300)
        }
    }

    private fun updateScore(pos: Long) {
        if (!FloatPitch.micOn(this)) { scoreText.text = ""; return }   // 不收音：只看音準線，不評分
        val sc = scorer ?: return
        val s = song ?: return
        scoreText.text = "%.0f".format(sc.total(pos))
        for (k in gradedPhrase + 1 until s.phrases.size) {
            val ph = s.phrases[k]
            if (ph.endMs > pos) break
            gradedPhrase = k
            if (ph.notes.none { it.scored }) continue
            judgeText.text = Scorer.phraseWord(sc.phraseScore(ph))
            judgeText.visibility = View.VISIBLE
            judgeText.removeCallbacks(hideJudge)
            judgeText.postDelayed(hideJudge, 1200)
        }
        val dur = MediaState.durationMs
        if (dur > 0 && pos > dur - 2500 && resultShownFor != key) showResultIfAny()
    }

    private val hideJudge = Runnable { judgeText.visibility = View.INVISIBLE }

    private fun showResultIfAny() {
        val sc = scorer ?: return
        val e = entry ?: return
        if (resultShownFor == key || Learner.capturing) return
        val total = sc.total(lastPos)
        if (total <= 0.0) return
        resultShownFor = key
        val best = e.bestScore
        if (total > best && !beginner) { e.bestScore = total; e.save() }
        Toast.makeText(
            this, "${e.title}：%.0f 分（%s）%s".format(total, Scorer.grade(total), if (total > best) " 新紀錄！" else ""),
            Toast.LENGTH_LONG
        ).show()
    }

    /** 點資訊列：切換這首歌的歌手男/女聲（影響真/混/頭假的分界），每首歌各自記住 */
    private fun toggleVoice() {
        if (song == null || key.isEmpty()) return
        val female = !pitchView.femaleRange
        getSharedPreferences("voice", MODE_PRIVATE).edit().putBoolean(key, female).apply()
        pitchView.voiceOverride = female
        updateInfo()
    }

    // ───────── 顯示設定 ─────────
    private val prefs get() = getSharedPreferences("settings", MODE_PRIVATE)
    private lateinit var pitchBox: View
    private lateinit var lyricBoxView: View
    @Volatile private var smooth = Double.NaN
    private var pitchRatio: Float
        get() = prefs.getFloat("pitchRatio", if (immersiveLook) 0.80f else 1.2f)
        set(v) { prefs.edit().putFloat("pitchRatio", v).apply() }
    /** 練唱模式：normal 一般、beginner 新手、guide 引導 */
    private var mode: String
        get() = prefs.getString("mode", null) ?: if (prefs.getBoolean("beginner", false)) "beginner" else "normal"
        set(v) { prefs.edit().putString("mode", v).apply() }
    private val beginner: Boolean get() = mode == "beginner"
    private val guide: Boolean get() = mode == "guide"
    /** 擁有者／管理員：學好就自動上傳到共享歌庫 */
    private var autoUpload: Boolean
        get() = prefs.getBoolean("autoUpload", true)
        set(v) { prefs.edit().putBoolean("autoUpload", v).apply() }
    private var uiScale: Float
        get() = prefs.getFloat("uiScale", 1f)
        set(v) { prefs.edit().putFloat("uiScale", v).apply() }

    private fun applyUiScale() {
        val s = uiScale
        titleText.textSize = (if (immersiveLook) 21f else 16f) * s
        artistText.textSize = 13f * s
        scoreText.textSize = 22f * s
        infoText.textSize = 12f * s
        judgeText.textSize = 26f * s
        learnBtn.textSize = 14f * s
    }
    private var lyricSize: Int
        get() = prefs.getInt("lyricSize", if (immersiveLook) 28 else 24)
        set(v) { prefs.edit().putInt("lyricSize", v).apply() }
    private var lyricColor: Int
        get() = prefs.getInt("lyricColor", Color.WHITE)
        set(v) { prefs.edit().putInt("lyricColor", v).apply() }
    private var hlColor: Int
        get() {
            // 跟隨封面時用封面主色；和歌詞顏色太像就分不出唱到哪，改用自己設定的顏色
            if (immersiveLook && followCover && hlFollowCover && CoverColors.distinct(lookTarget.accent, lyricColor)) return look.accent
            return prefs.getInt("hlColor", if (immersiveLook) CoverTheme.DEFAULT.accent else 0xFF00E5FF.toInt())
        }
        set(v) { prefs.edit().putInt("hlColor", v).apply() }

    private fun applyLyricStyle() {
        if (::lyricList.isInitialized) lyricAdapter.notifyDataSetChanged()
        lineText.textSize = lyricSize.toFloat()
        lineText.setTextColor(lyricColor)
        lineText.typeface = if (immersiveLook) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        nextText.textSize = lyricSize * 0.75f
        nextText.setTextColor((lyricColor and 0x00FFFFFF) or 0x88000000.toInt())
    }

    private fun applyMode(sc: Scorer) {
        sc.toleranceSemis = if (beginner) 1.5 else 1.0
        sc.lenient = beginner
        pitchView.guide = guide
    }

    private fun setRatio(r: Float) {
        // 音準區至少留 56dp，再小音準線和提示框的按鈕都看不清楚
        val total = pitchBox.height + lyricBoxView.height
        val least = if (total > 0) (2f * dp(56) / total).coerceIn(0.3f, 1f) else 0.3f
        val v = r.coerceIn(least, 1.7f)
        (pitchBox.layoutParams as LinearLayout.LayoutParams).weight = v
        (lyricBoxView.layoutParams as LinearLayout.LayoutParams).weight = 2f - v
        pitchBox.requestLayout(); lyricBoxView.requestLayout()
    }

    private val dragDivider = View.OnTouchListener { v, ev ->
        val parent = v.parent as View
        when (ev.actionMasked) {
            android.view.MotionEvent.ACTION_DOWN -> true
            android.view.MotionEvent.ACTION_MOVE -> {
                // 依手指位置換算：音準條上緣到歌詞下緣這段，手指在哪就分在哪
                val top = pitchBox.top.toFloat()
                val bottom = lyricBoxView.bottom.toFloat()
                val y = ev.rawY - IntArray(2).also { parent.getLocationOnScreen(it) }[1]
                val frac = ((y - top) / (bottom - top)).coerceIn(0.15f, 0.85f)
                setRatio(frac * 2f)
                true
            }
            android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> {
                pitchRatio = (pitchBox.layoutParams as LinearLayout.LayoutParams).weight
                true
            }
            else -> false
        }
    }

    private var lastTab = 0

    /** 設定：分「顯示／練唱／學旋律」三個頁籤 */
    private fun settingsDialog() {
        val pad = dp(16)
        val palette = intArrayOf(
            Color.WHITE, 0xFFB0BEC5.toInt(), 0xFF00E5FF.toInt(), 0xFFFFEB3B.toInt(),
            0xFFFF4081.toInt(), 0xFF69F0AE.toInt(), 0xFFFFAB40.toInt(), 0xFFB388FF.toInt()
        )
        lateinit var dlg: AlertDialog
        fun page() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, pad / 2, pad, pad) }
        fun label(p: LinearLayout, t: String, small: Boolean = false) = TextView(this).apply {
            text = t; if (small) textSize = 12f; setPadding(0, if (small) 0 else pad, 0, dp(4))
        }.also { p.addView(it) }
        fun slider(p: LinearLayout, title: (Int) -> String, min: Int, max: Int, cur: Int, set: (Int) -> Unit) {
            val l = label(p, title(cur))
            p.addView(android.widget.SeekBar(this).apply {
                this.max = max - min; progress = cur - min
                setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(s: android.widget.SeekBar?, v: Int, u: Boolean) { set(v + min); l.text = title(v + min) }
                    override fun onStartTrackingTouch(s: android.widget.SeekBar?) {}
                    override fun onStopTrackingTouch(s: android.widget.SeekBar?) {}
                })
            })
        }
        fun swatches(p: LinearLayout, title: String, cur: () -> Int, set: (Int) -> Unit) {
            label(p, title)
            val row = LinearLayout(this)
            val views = ArrayList<View>()
            fun refresh() = views.forEachIndexed { i, v ->
                (v.background as android.graphics.drawable.GradientDrawable)
                    .setStroke(dp(3), if (palette[i] == cur()) 0xFF888888.toInt() else 0x00000000)
            }
            for (c in palette) {
                val v = View(this).apply {
                    background = android.graphics.drawable.GradientDrawable().apply {
                        shape = android.graphics.drawable.GradientDrawable.OVAL; setColor(c)
                    }
                    setOnClickListener { set(c); refresh(); applyLyricStyle() }
                }
                views += v
                row.addView(v, LinearLayout.LayoutParams(dp(30), dp(30)).apply { rightMargin = dp(6) })
            }
            refresh()
            p.addView(row)
        }
        fun action(p: LinearLayout, t: String, f: () -> Unit) =
            p.addView(Button(this).apply { text = t; setOnClickListener { dlg.dismiss(); f() } })

        val pg = page()
        pg.addView(android.widget.Switch(this).apply {
            text = "沉浸式介面（關閉切回經典介面）"; isChecked = immersiveLook
            setOnCheckedChangeListener { _, checked -> immersiveLook = checked; applyImmersiveLook() }
        })
        pg.addView(android.widget.Switch(this).apply {
            text = "畫面配色跟隨歌曲封面"; isChecked = followCover
            setPadding(0, pad / 2, 0, 0)
            setOnCheckedChangeListener { _, checked -> followCover = checked; applyTheme() }
        })
        val hlSwitch = android.widget.Switch(this).apply {
            text = "唱到的字也跟隨封面"; isChecked = hlFollowCover
            setPadding(0, pad / 2, 0, 0)
            setOnCheckedChangeListener { _, checked -> hlFollowCover = checked; applyLyricStyle() }
        }
        pg.addView(hlSwitch)
        label(pg, "只用在沉浸式介面。目前封面來源：$coverSource", small = true)
        slider(pg, { "歌詞大小：$it" }, 14, 40, lyricSize) { lyricSize = it; applyLyricStyle() }
        swatches(pg, "歌詞顏色", { lyricColor }) { lyricColor = it }
        swatches(pg, "唱到的字顏色", { hlColor }) { hlColor = it; hlSwitch.isChecked = false }
        slider(pg, { "唱到的字跳動放大：${arrayOf("關", "小", "中", "大")[it]}（逐字歌詞才有，懸浮歌詞共用）" }, 0, 3, wordPop.coerceIn(0, 3)) { wordPop = it }
        slider(pg, { "播放按鈕大小：$it%" }, 60, 200, (ctlScale * 100).toInt()) { ctlScale = it / 100f; applyCtlScale() }

        label(pg, "練唱模式")
        val modes = arrayOf("beginner" to "新手", "normal" to "一般", "guide" to "引導")
        val modeHint = mapOf("beginner" to "比較容易唱準", "normal" to "標準評分", "guide" to "提示你偏高或偏低")
        val hintText = TextView(this).apply { textSize = 12f; alpha = 0.7f }
        val rg = android.widget.RadioGroup(this).apply { orientation = android.widget.RadioGroup.HORIZONTAL }
        modes.forEachIndexed { i, (m, t) ->
            rg.addView(android.widget.RadioButton(this).apply { id = 100 + i; text = t; isChecked = mode == m })
        }
        hintText.text = modeHint[mode] ?: ""
        rg.setOnCheckedChangeListener { _, id ->
            mode = modes[id - 100].first
            hintText.text = modeHint[mode] ?: ""
            scorer?.let { applyMode(it) }
            pitchView.guide = guide
            updateInfo()
        }
        pg.addView(rg); pg.addView(hintText)

        pg.addView(android.widget.Switch(this).apply {
            text = "練唱收音（開麥克風、顯示你的音高並評分）"; isChecked = FloatPitch.micOn(this@CompanionActivity)
            setPadding(0, pad, 0, 0)
            setOnCheckedChangeListener { _, c ->
                setPracticeMic(c)
            }
        })
        label(pg, "關掉就只顯示音準線，不開麥克風、不評分，比較省電", small = true)

        pg.addView(android.widget.Switch(this).apply {
            text = "顯示整首歌詞"; isChecked = fullLyrics
            setPadding(0, pad, 0, 0)
            setOnCheckedChangeListener { _, c -> fullLyrics = c; applyLyricMode() }
        })

        action(pg, "這首歌怪怪的？") { problemMenu() }
        action(pg, "⭐ 願望清單") { startActivity(Intent(this, WishActivity::class.java)) }
        action(pg, "共享歌庫／登入") { startActivity(Intent(this, CloudActivity::class.java)) }

        // ── 進階（預設收起）
        val adv = page().apply { visibility = View.GONE; setPadding(0, 0, 0, 0) }
        pg.addView(Button(this).apply {
            text = "進階 ▸"; alpha = 0.7f
            setOnClickListener { val o = adv.visibility == View.VISIBLE; adv.visibility = if (o) View.GONE else View.VISIBLE; text = if (o) "進階 ▸" else "進階 ▾" }
        })
        pg.addView(adv)
        slider(adv, { "延遲校正：$it ms" }, 0, 600, latencyMs) { latencyMs = it; updateLat() }
        label(adv, "音高線比聲音慢就調大", small = true)
        slider(adv, { "介面文字大小：$it%" }, 80, 150, (uiScale * 100).toInt()) { uiScale = it / 100f; applyUiScale() }
        adv.addView(android.widget.Switch(this).apply {
            text = "顯示真／混／頭假標示"; isChecked = pitchView.showRegister
            setPadding(0, pad, 0, 0)
            setOnCheckedChangeListener { _, c -> pitchView.showRegister = c; prefs.edit().putBoolean("showRegister", c).apply(); updateInfo() }
        })
        action(adv, "切換這首的歌手男／女聲") { toggleVoice() }
        action(adv, "已學歌曲／匯出匯入") { startActivity(Intent(this, LearnedActivity::class.java)) }
        // 內部測試版：不用登入管理帳號也能測排隊錄歌（學好只存本機，沒有上傳權限就不會上傳）
        if (BuildConfig.DEV && Cloud.role != "owner" && Cloud.role != "admin") {
            action(adv, "［測試版］自動學旋律（舊模式）") { autoLearnDialog() }
            action(adv, "［測試版］排隊錄歌") { listDialog() }
            action(adv, "［測試版］歌單連結轉排隊錄歌") { importDialog() }
            action(adv, "［測試版］酷狗自動切人聲") { vocalHelperDialog() }
            action(adv, "［測試版］學旋律比對測試" + if (learnTest) "（開啟中）" else "") { testDialog() }
            adv.addView(android.widget.Switch(this).apply {
                text = "［測試版］學旋律用 v3"; isChecked = learnV3
                setPadding(0, pad / 2, 0, 0)
                setOnCheckedChangeListener { _, c -> learnV3 = c }
            })
        }

        // ── 管理（只有擁有者／管理員看得到）
        if (Cloud.role == "owner" || Cloud.role == "admin") {
            label(pg, "管理（${Cloud.roleName(Cloud.role)}）")
            action(pg, "排隊錄歌（App 自己排歌單，學過的不播）") { listDialog() }
            action(pg, "歌單連結轉排隊錄歌（KKBOX 風雲榜、Spotify、YouTube Music、Apple Music、酷狗）") { importDialog() }
            action(pg, "自動學旋律（跟著酷狗歌單，舊模式）") { autoLearnDialog() }
            action(pg, "酷狗自動切人聲（無障礙，選用）") { vocalHelperDialog() }
            action(pg, "願望清單排程錄製（模擬器）") { wishDialog() }
            action(pg, "學旋律比對測試" + if (learnTest) "（開啟中）" else "") { testDialog() }
            pg.addView(android.widget.Switch(this).apply {
                text = "學旋律用新算法 v2（長音不易斷）"; isChecked = learnV2
                setPadding(0, pad / 2, 0, 0)
                setOnCheckedChangeListener { _, c -> learnV2 = c }
            })
            pg.addView(android.widget.Switch(this).apply {
                text = "［測試］學旋律用 v3（去雜點、修八度；新錄的歌才有）"; isChecked = learnV3
                setPadding(0, pad / 2, 0, 0)
                setOnCheckedChangeListener { _, c -> learnV3 = c }
            })
            action(pg, "問題回報" + if (newReports > 0) "（$newReports 則新的）" else "") {
                newReports = 0
                startActivity(Intent(this, CloudActivity::class.java).putExtra(CloudActivity.EXTRA_REPORTS, true))
            }
            if (Cloud.role == "owner") action(pg, "共享歌庫管理（長按歌曲可刪除）") { startActivity(Intent(this, CloudActivity::class.java)) }
            if (Cloud.role == "owner") action(pg, "清空全部歌曲（重錄用）") { wipeAllDialog() }
            action(pg, "清除本機全部音準線（重錄用）") { wipeLocalDialog() }
            pg.addView(android.widget.Switch(this).apply {
                text = "學好自動上傳到共享歌庫"; isChecked = autoUpload
                setPadding(0, pad / 2, 0, 0)
                setOnCheckedChangeListener { _, c -> autoUpload = c }
            })
        }
        label(pg, "拖曳音準線和歌詞中間的橫條，可以調整比例", small = true).setPadding(0, pad, 0, 0)

        dlg = AlertDialog.Builder(this)
            .setTitle("設定")
            .setView(android.widget.ScrollView(this).apply { addView(pg) })
            .setPositiveButton("完成", null)
            .create()
        dlg.show()
    }

    /** 「這首歌怪怪的？」：換歌詞、對齊、重學、回報 */
    private fun problemMenu() {
        if (key.isEmpty()) return Toast.makeText(this, "先播放一首歌", Toast.LENGTH_SHORT).show()
        val items = arrayOf("歌詞不對 → 換一個歌詞", "歌詞或音準線快／慢 → 對齊", "音準線怪怪的 → 自己重學這首", "都不是 → 回報問題")
        AlertDialog.Builder(this).setTitle("這首歌怪怪的？")
            .setItems(items) { _, w ->
                when (w) {
                    0 -> reloadLyrics()
                    1 -> alignBar.visibility = View.VISIBLE
                    2 -> manualLearn()
                    3 -> reportDialog()
                }
            }.setNegativeButton("取消", null).show()
    }

    private fun select(i: Int, holder: FrameLayout, pages: List<View>, tabs: LinearLayout) {
        lastTab = i
        holder.removeAllViews()
        holder.addView(pages[i])
        for (k in 0 until tabs.childCount) {
            (tabs.getChildAt(k) as Button).alpha = if (k == i) 1f else 0.45f
        }
    }

    // ───────── 學旋律 ─────────
    private var pendingAuto = false
    /** 自動模式：剛存完（或存失敗）的歌，同一首還在播時不要馬上重學 */
    private var autoLastKey = ""
    private var autoSkips = 0

    private fun learnedFile(k: String) = SongEntry(entryDir(k)).notesFile

    private fun toggleLearn() {
        if (Learner.capturing && Learner.auto) {
            stopAuto("你按了停止")
            return
        }
        if (Learner.capturing) {
            Learner.capturing = false          // 先標記，避免服務結束時又自動存一次
            stopService(Intent(this, CaptureService::class.java))
            finishLearning(null)
            return
        }
        AlertDialog.Builder(this)
            .setTitle("學旋律")
            .setItems(arrayOf("學這首（手動）", "排隊錄歌（App 自己排歌單，學過的不播）", "自動學旋律（跟著酷狗歌單，舊模式）",
                "酷狗自動切人聲（無障礙，選用）", "已學歌曲清單／刪除")) { _, which ->
                when (which) {
                    0 -> manualLearn()
                    1 -> listDialog()
                    2 -> autoLearnDialog()
                    3 -> vocalHelperDialog()
                    4 -> startActivity(Intent(this, LearnedActivity::class.java))
                }
            }
            .show()
    }

    private fun manualLearn() {
        if (key.isEmpty()) return Toast.makeText(this, "先在酷狗播放歌曲", Toast.LENGTH_SHORT).show()
        val playback = {
            AlertDialog.Builder(this)
                .setTitle("學這首")
                .setMessage(
                    "1. 從頭播放這首歌（酷狗切到「人聲」最準）\n" +
                    "2. 系統問能不能錄製時按允許（只錄手機的聲音）\n" +
                    "3. 留在這個畫面、不要鎖螢幕，播完會自動存好"
                )
                .setPositiveButton("開始") { _, _ -> pendingAuto = false; askProjection() }
                .setNegativeButton("取消", null)
                .show()
        }
        // 只有手動學一首時，擁有者／管理員可以另外選「用自己的麥克風收音」（沒有人聲版的歌用）；自動清單、模擬器排程不提供
        val go = {
            if (!Cloud.canUpload) playback()
            else AlertDialog.Builder(this)
                .setTitle("收音來源")
                .setItems(arrayOf("錄手機播放的聲音（酷狗切「人聲」，一般用這個）", "用自己的麥克風收音（沒有人聲版時，戴耳機自己唱）")) { _, w ->
                    if (w == 0) playback() else micLearn()
                }
                .show()
        }
        if (learnedFile(key).exists()) {
            AlertDialog.Builder(this).setTitle("這首已經學過")
                .setMessage("重錄會覆蓋原本的音準線。要重錄嗎？")
                .setPositiveButton("重錄") { _, _ -> go() }
                .setNegativeButton("取消", null).show()
        } else go()
    }

    /** 用麥克風學這首：不錄播放的聲音，只錄自己唱（擁有者／管理員） */
    private fun micLearn() {
        if (key.isEmpty()) return Toast.makeText(this, "先在酷狗播放歌曲", Toast.LENGTH_SHORT).show()
        if (!Cloud.canUpload) return Toast.makeText(this, "只有擁有者和管理員可以用麥克風學旋律", Toast.LENGTH_LONG).show()
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 1)
            return Toast.makeText(this, "需要麥克風權限，允許後再按一次", Toast.LENGTH_LONG).show()
        }
        AlertDialog.Builder(this)
                .setTitle("用麥克風學這首")
                .setMessage(
                    "只錄你唱的聲音，不錄手機播放的聲音。\n\n" +
                    "1. 一定要戴耳機（有線最好）：用喇叭的話麥克風會收到伴奏，音準線會亂\n" +
                    "2. 從頭播放，跟著原唱把整首唱完，音要唱準\n" +
                    "3. 留在這個畫面、不要鎖螢幕，播完會自動存好\n\n" +
                    "時間會依「練唱延遲補償」設定往前修正；存好後可以在對齊工具微調音準線。"
                )
                .setPositiveButton("開始") { _, _ -> startMicLearn() }
                .setNegativeButton("取消", null)
                .show()
    }

    private fun startMicLearn() {
        stopRecording()                      // 練唱收音先停，避免兩邊搶麥克風
        FloatPitch.stop(this)
        pitchView.clearPoints()
        Learner.onPoint = { t, m -> pitchView.addPoint(t, m.toDouble(), false) }
        Learner.start(MediaState.songKey.ifEmpty { key }, MediaState.durationMs)
        Learner.micSource = true
        learnBtn.text = "完成"
        Toast.makeText(this, "開始用麥克風學旋律，戴耳機跟著唱", Toast.LENGTH_LONG).show()
        try {
            startForegroundService(Intent(this, CaptureService::class.java).putExtra(CaptureService.EXTRA_MIC, true))
        } catch (e: Exception) {
            Learner.capturing = false
            Toast.makeText(this, "無法開始：${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    /** 舊模式遇到學過的歌：true＝照常播完不錄（不快速切歌），false＝馬上切下一首 */
    private var autoPlayThrough: Boolean
        get() = prefs.getBoolean("autoPlayThrough", false)
        set(v) { prefs.edit().putBoolean("autoPlayThrough", v).apply() }

    private fun autoLearnDialog() {
        val playThrough = android.widget.CheckBox(this).apply {
            text = "學過的歌照常播完、不錄（不快速切歌）"
            isChecked = autoPlayThrough
        }
        val explanation = TextView(this).apply {
            textSize = 16f
            text = "開著這個畫面，酷狗播到還沒學過的歌就自動錄，播完自動存檔；學過的歌會自動切到下一首（可在下方改成照常播完）。\n" +
                "想避免快速切歌，建議改用「排隊錄歌」：App 先挑出沒學過的歌，再一首首叫酷狗播。\n" +
                "有登入共享歌庫的話，會先查雲端：別人學過就直接下載（擁有者版本優先），不用重錄。\n\n" +
                "• 酷狗用「列表循環／順序播放」放歌單，最好切到「人聲」\n" +
                "• 接上充電器，留在這個畫面，螢幕會自動調暗但保持亮著（鎖螢幕系統會中止錄製）\n" +
                "• 歌曲要從頭播到尾才完整；聽不到 30% 的歌不會存\n" +
                "• 結果可以在「已學歌曲清單」看、刪除有問題的歌\n\n" +
                "按「開始」後系統會問能不能錄製，請按允許。"
            setPadding(0, 0, 0, dp(12))
        }
        val content = android.widget.ScrollView(this).apply {
            isFillViewport = false
            addView(LinearLayout(this@CompanionActivity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(24), dp(12), dp(24), dp(16))
                addView(explanation)
                addView(playThrough)
            })
        }
        AlertDialog.Builder(this)
            .setTitle("自動學旋律（舊模式）")
            .setView(content)
            .setPositiveButton("開始") { _, _ -> autoPlayThrough = playThrough.isChecked; wishMode = false; listMode = false; pendingAuto = true; askProjection() }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun askProjection() {
        val mpm = getSystemService(MediaProjectionManager::class.java)
        // Android 14+：直接要求「整個螢幕」，避免選成單一 App 而錄不到酷狗的聲音
        val i = if (android.os.Build.VERSION.SDK_INT >= 34)
            mpm.createScreenCaptureIntent(android.media.projection.MediaProjectionConfig.createConfigForDefaultDisplay())
        else mpm.createScreenCaptureIntent()
        startActivityForResult(i, REQ_PROJECTION)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_PROJECTION) return
        if (resultCode != RESULT_OK || data == null) {
            Toast.makeText(this, "沒有允許錄製，無法學旋律", Toast.LENGTH_SHORT).show()
            return
        }
        pitchView.clearPoints()
        Learner.onPoint = { t, m -> pitchView.addPoint(t, m.toDouble(), false) }
        if (pendingAuto) {
            Learner.startAuto()
            bgHandler.removeCallbacks(bgTick); bgHandler.postDelayed(bgTick, 1000)
            if (wishMode) {
                wishTried.clear(); wishQueueAt = 0; curWish = null; wishBusy = false
                onSaved = { k, ok, msg ->
                    val w = curWish
                    if (w != null && k == wishTarget) {
                        if (ok) Cloud.setWishStatus(w.id, "done", "排程錄製")
                        else Cloud.setWishStatus(w.id, "pending", "上次錄製失敗：$msg")
                        appendLog("願望：${w.title} " + if (ok) "錄好並上傳" else "失敗，$msg")
                        nextWish()
                    }
                }
                appendLog("願望清單排程開始（%02d:00–%02d:00）".format(wishStart, wishEnd))
            }
            if (listMode) {
                listIdx = 0; listCur = null; listTarget = ""; listBusy = false; listPlayedAt = 0
                onSaved = { k, ok, msg ->
                    val c = listCur
                    if (c != null && k == listTarget) {
                        appendLog("排隊：${c.first} " + if (ok) "學好了" else "失敗，$msg")
                        pausePlayer()
                        // 換下一首前稍等幾秒，像人在選歌，不連續快速切換
                        bgHandler.postDelayed({ if (listMode) nextListItem() }, 3000L + (Math.random() * 4000).toLong())
                        listCur = null; listTarget = ""
                    }
                }
                appendLog("排隊錄歌開始：共 ${listItems.size} 首")
            }
            autoLastKey = ""
            autoSkips = 0
            setDim(true)
            learnBtn.text = "停止自動"
            Toast.makeText(this, "自動學旋律開始，學過的歌會跳過", Toast.LENGTH_LONG).show()
            appendLog("自動學旋律開始")
        } else {
            Learner.start(MediaState.songKey.ifEmpty { key }, MediaState.durationMs)
            learnBtn.text = "完成"
            Toast.makeText(this, "開始學旋律，請用「人聲」播放", Toast.LENGTH_LONG).show()
        }
        startForegroundService(Intent(this, CaptureService::class.java).putExtra("code", resultCode).putExtra("data", data))
    }

    /** 自動模式每秒檢查：換歌或播完就存上一首，遇到沒學過的歌就開始錄 */
    // ───────── 願望清單排程錄製（模擬器） ─────────
    private var wishMode = false
    private var onSaved: ((String, Boolean, String) -> Unit)? = null
    private var wishQueue: List<Cloud.Wish> = emptyList()
    private var wishQueueAt = 0L
    private val wishTried = HashSet<String>()
    private var curWish: Cloud.Wish? = null
    private var wishTarget = ""          // 叫酷狗播放後，預期的歌曲識別碼
    private var wishPlayedAt = 0L
    private var wishBusy = false         // 查曲庫／查雲端中
    private var wishStatus = ""
    private var wishStart: Int
        get() = prefs.getInt("wishStart", 1)
        set(v) { prefs.edit().putInt("wishStart", v).apply() }
    private var wishEnd: Int
        get() = prefs.getInt("wishEnd", 7)
        set(v) { prefs.edit().putInt("wishEnd", v).apply() }

    /** 酷狗被叫到前景時，這個畫面暫停（每幀更新停了），用這個每秒繼續跑排程 */
    private val bgHandler = android.os.Handler(android.os.Looper.getMainLooper())
    @Volatile private var resumed = false
    private val bgTick = object : Runnable {
        override fun run() {
            if (!Learner.auto) return
            if (!resumed && Learner.capturing) {
                MediaState.refresh(this@CompanionActivity)
                autoTick()
            }
            bgHandler.postDelayed(this, 1000)
        }
    }

    private fun inWishWindow(): Boolean {
        val h = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)
        val s = wishStart; val e = wishEnd
        return if (s == e) true else if (s < e) h in s until e else h >= s || h < e
    }

    private fun wishDialog() {
        if (!Cloud.canUpload) return Toast.makeText(this, "要用擁有者或管理員帳號在共享歌庫登入", Toast.LENGTH_LONG).show()
        val pad = dp(16)
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, pad / 2, pad, 0) }
        val s = android.widget.EditText(this).apply { hint = "開始（0–23 點）"; setText(wishStart.toString()); inputType = android.text.InputType.TYPE_CLASS_NUMBER }
        val e = android.widget.EditText(this).apply { hint = "結束（0–23 點）"; setText(wishEnd.toString()); inputType = android.text.InputType.TYPE_CLASS_NUMBER }
        col.addView(TextView(this).apply { text = "時段（開始＝結束代表全天）" })
        col.addView(s); col.addView(e)
        col.addView(TextView(this).apply {
            textSize = 12f
            text = "時段內依許願人數，一首一首叫酷狗播放 → 學旋律 → 自動上傳 → 標記已錄好。共享歌庫已有的直接標記；酷狗找不到或對不上的標記「找不到」。\n" +
                "請先在酷狗切到「人聲」模式；開著這個畫面（螢幕會調暗）。" +
                if (!android.provider.Settings.canDrawOverlays(this@CompanionActivity)) "\n⚠ 建議先允許「顯示在其他應用程式上層」（首頁→動態歌詞設定→權限），叫歌後才能自動回到這個畫面。" else ""
        })
        AlertDialog.Builder(this).setTitle("願望清單排程錄製").setView(col)
            .setPositiveButton("開始") { _, _ ->
                wishStart = (s.text.toString().toIntOrNull() ?: 1).coerceIn(0, 23)
                wishEnd = (e.text.toString().toIntOrNull() ?: 7).coerceIn(0, 23)
                wishMode = true; listMode = false; pendingAuto = true; wishIdle = false; startWishWatch()
                askProjection()
            }.setNegativeButton("取消", null).show()
    }

    private fun nextWish() {
        curWish = null; wishTarget = ""; wishPlayedAt = 0
        if (wishBusy) return
        wishBusy = true
        val now = System.currentTimeMillis()
        val go = go@{
            val w = wishQueue.firstOrNull { it.status == "pending" && it.id !in wishTried }
            if (w == null) { wishBusy = false; enterWishIdle("願望清單都錄完了"); return@go }
            wishTried += w.id
            wishStatus = "處理：${w.title}"
            Cloud.lookup(LyricsFetcher.canonicalKey(w.title, w.artist)) { ids -> Cloud.versionsAny(ids) { vs, _ ->
                // 共享歌庫已有 v3 才算錄好；只有 v2 以前的照樣用 v3 重錄
                if (vs?.any { it.isV3 } == true) {
                    Cloud.setWishStatus(w.id, "done", "共享歌庫已有")
                    appendLog("願望：${w.title} 共享歌庫已有 v3，標記完成")
                    wishBusy = false; nextWish(); return@versionsAny
                }
                Cloud.claim(this, "wish_" + w.id, w.title) { ok, other ->
                if (!ok) {
                    appendLog("願望：${w.title} $other 正在錄，換下一個")
                    wishBusy = false; nextWish(); return@claim
                }
                Thread {
                    val h = KugouPlayer.find(w.title, w.artist)
                    runOnUiThread {
                        wishBusy = false
                        if (h == null) {
                            Cloud.setWishStatus(w.id, "notfound", "酷狗曲庫找不到")
                            appendLog("願望：${w.title} 酷狗曲庫找不到")
                            nextWish(); return@runOnUiThread
                        }
                        if (h.needsPurchase) {
                            Cloud.setWishStatus(w.id, "notfound", "酷狗要另外購買數位專輯，無法播放")
                            appendLog("願望：${w.title} 酷狗要另外購買數位專輯，跳過")
                            nextWish(); return@runOnUiThread
                        }
                        curWish = w
                        wishTarget = LyricsFetcher.canonicalKey(h.songName, h.singer)
                        wishPlayedAt = SystemClock.elapsedRealtime()
                        appendLog("願望：叫酷狗播放 ${h.fileName}")
                        if (!callKugou(h, wishTarget, "願望：${w.title}")) { stopAuto("叫不起酷狗"); return@runOnUiThread }
                    }
                }.start()
                }
            } }
        }
        if (now - wishQueueAt > 10 * 60_000 || wishQueue.isEmpty()) {
            Cloud.listWishes { ws, _ -> wishQueue = ws ?: emptyList(); wishQueueAt = now; go() }
        } else go()
    }

    /** 每秒一次：排程模式下取代一般的自動學旋律判斷 */
    private var wishIdle = false
    private var wishIdleCheck = 0L
    private var wishOutOfWindow = false
    private var wishWatch: com.google.firebase.firestore.ListenerRegistration? = null

    private fun pausePlayer() {
        try { if (MediaState.playing) MediaState.controller?.transportControls?.pause() } catch (_: Throwable) { }
    }

    /** 沒有願望可錄：暫停播放、保持錄音權限待命（重新開始錄音要使用者再按允許，所以不真的關掉） */
    private fun enterWishIdle(why: String) {
        if (!wishIdle) appendLog("願望：$why，暫停播放、待命等新的許願")
        wishIdle = true
        wishIdleCheck = SystemClock.elapsedRealtime()
        curWish = null; wishTarget = ""
        pausePlayer()
        wishStatus = "待命中：$why，有新的許願會自動開始"
        startWishWatch()
    }

    private fun startWishWatch() {
        if (wishWatch != null) return
        wishWatch = Cloud.watchPendingWishes { ws -> onWishList(ws) }
    }

    private fun stopWishWatch() { wishWatch?.remove(); wishWatch = null }

    /** 收到最新的待處理願望 */
    private fun onWishList(pending: List<Cloud.Wish>) {
        if (!wishMode) return
        // 合併：用最新的待處理清單取代（已完成的不再需要）
        wishQueue = pending
        wishQueueAt = System.currentTimeMillis()
        if (wishIdle && pending.any { it.id !in wishTried }) {
            wishIdle = false
            appendLog("願望：收到新的許願，繼續錄")
            nextWish()
        }
    }

    private fun wishTick() {
        val now = MediaState.songKey
        val lk = Learner.key
        if (lk.isNotEmpty()) {
            val ending = now == lk && Learner.durationMs > 0 && MediaState.position() >= Learner.durationMs - 1500
            if (now != lk || ending) {
                saveCurrent(quiet = true)   // 存完由 onSaved 標記願望並叫下一首
                Learner.idle()
                pitchView.clearPoints()
            }
            return
        }
        if (!inWishWindow()) {
            if (!wishOutOfWindow) { wishOutOfWindow = true; pausePlayer() }
            wishStatus = "等待時段 %02d:00–%02d:00（已暫停播放）".format(wishStart, wishEnd); return
        }
        wishOutOfWindow = false
        val w = curWish
        if (w == null) {
            if (wishIdle) {
                // 待命：靠即時監看叫醒；保險起見每 10 分鐘再查一次
                if (SystemClock.elapsedRealtime() - wishIdleCheck > 10 * 60_000) {
                    wishIdleCheck = SystemClock.elapsedRealtime()
                    Cloud.listWishes { ws, _ -> if (ws != null) onWishList(ws.filter { it.status == "pending" }) }
                }
                return
            }
            if (!wishBusy) nextWish(); return
        }
        if (calling) return
        if (now == wishTarget && MediaState.playing) {
            if (learnedV3(now)) {
                Cloud.setWishStatus(w.id, "done", "本機已有 v3"); nextWish(); return
            }
            Learner.begin(now, MediaState.durationMs)
            if (MediaState.position() > 3_000) {
                MediaState.safeSeek(MediaState.controller, 0)
            }
            wishStatus = "錄製：${w.title}"
            return
        }
        if (SystemClock.elapsedRealtime() - wishPlayedAt > 50_000) {
            Cloud.setWishStatus(w.id, "notfound", "叫歌後播的是「${MediaState.title} - ${MediaState.artist}」，對不上")
            appendLog("願望：${w.title} 播放後對不上（${MediaState.title}）")
            nextWish()
        }
    }

    // ───────── 叫酷狗播指定歌：播對了才算數 ─────────
    // 實測（2026-12-09 模擬器）：酷狗一定會被叫到前景；已開著時約 1 秒播到，冷啟動要 12～16 秒。
    // 叫完 1.5 秒就切回練歌畫面，酷狗在背景照樣會播；有開「酷狗自動切人聲」時，要等播到目標歌、設好伴唱才切回。
    private var callSeq = 0
    /** 叫歌中（等酷狗播到目標、設定伴唱）：這段期間不開始錄 */
    @Volatile private var calling = false

    private var kgAutoVocal: Boolean
        get() = prefs.getBoolean("kgAutoVocal", true)
        set(v) { prefs.edit().putBoolean("kgAutoVocal", v).apply() }

    private fun vocalHelperOn() = kgAutoVocal && KugouAccessService.inst != null

    private fun backToFront() {
        try {
            startActivity(Intent(this, CompanionActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
        } catch (_: Exception) { }
    }

    /** 叫酷狗播 h，等到媒體資訊變成 target 才算播到；20 秒沒播到重叫一次，45 秒放棄。回傳 false＝叫不起酷狗 */
    private fun callKugou(h: KugouPlayer.Hit, target: String, label: String): Boolean {
        val seq = ++callSeq
        calling = true
        val t0 = SystemClock.elapsedRealtime()
        try { KugouPlayer.play(this, h) } catch (ex: Exception) {
            calling = false
            appendLog("$label：叫不起酷狗 ${ex.message}")
            return false
        }
        val helper = vocalHelperOn()
        if (!helper) bgHandler.postDelayed({ if (seq == callSeq) backToFront() }, 1500)
        var retried = false
        val poll = object : Runnable {
            override fun run() {
                if (seq != callSeq) return
                MediaState.refresh(this@CompanionActivity)
                val el = SystemClock.elapsedRealtime() - t0
                if (MediaState.songKey == target) {
                    appendLog("$label：酷狗 %.1f 秒後播到目標歌".format(el / 1000.0))
                    if (!MediaState.playing) try { MediaState.controller?.transportControls?.play() } catch (_: Throwable) { }
                    val svc = KugouAccessService.inst
                    if (helper && svc != null) {
                        svc.ensureSingAlong(toLeft = true, songAttemptAt = t0) { ok, msg ->
                            if (seq != callSeq) return@ensureSingAlong
                            appendLog("$label：" + (if (ok) "" else "⚠ ") + msg)
                            calling = false
                            if (msg.startsWith(KugouAccessService.NO_ACCOMP) && listMode) skipNoAccomp(h)
                            backToFront()
                        }
                    } else {
                        calling = false
                        // 設定要自動切人聲、但無障礙服務沒連上：至少要切回來，不然會一直停在酷狗畫面
                        if (helper) { appendLog("$label：⚠ 酷狗自動切人聲的無障礙服務沒連上，這首沒切人聲"); backToFront() }
                    }
                    return
                }
                // 酷狗跳出購買畫面（數位專輯、單曲付費）→ 關掉、不再重叫
                if (helper && KugouAccessService.inst?.dismissPurchase() == true) {
                    appendLog("$label：酷狗跳出購買畫面，這首要另外付費，已關掉")
                    calling = false
                    if (listMode) skipPurchase(h)
                    backToFront()
                    return
                }
                if (!retried && el > 20_000) {
                    retried = true
                    appendLog("$label：20 秒還沒播到（目前是「${MediaState.title}」），重叫一次")
                    try { KugouPlayer.play(this@CompanionActivity, h) } catch (_: Exception) { }
                    if (!helper) bgHandler.postDelayed({ if (seq == callSeq) backToFront() }, 1500)
                }
                if (el > 45_000) {
                    appendLog("$label：45 秒還是沒播到目標歌（目前是「${MediaState.title}」）")
                    calling = false
                    backToFront()
                    return
                }
                bgHandler.postDelayed(this, 500)
            }
        }
        bgHandler.postDelayed(poll, 500)
        return true
    }

    private fun vocalHelperDialog() {
        val on = KugouAccessService.enabled(this)
        val cb = android.widget.CheckBox(this).apply { text = "叫酷狗播歌時自動開伴唱、切到人聲"; isChecked = kgAutoVocal }
        AlertDialog.Builder(this)
            .setTitle("酷狗自動切人聲（選用）")
            .setView(LinearLayout(this).apply { setPadding(dp(20), 0, dp(20), 0); addView(cb) })
            .setMessage(
                "酷狗完全重開後，伴唱會變回關閉。打開這個功能後，「排隊錄歌」和「願望清單排程」叫酷狗播歌時，" +
                "會首次點開酷狗的「伴唱」，把聲伴比例拖到最左邊（人声端，藍色完全消失＝純人聲），再切回練歌畫面。同一工作階段且伴唱仍開啟時沿用；重啟或狀態不明時重新確認。\n\n" +
                "需要到系統設定 → 無障礙 → 「練歌：酷狗自動切人聲」打開。只讀取酷狗播放頁上的按鈕，不讀其他 App。\n" +
                "酷狗改版可能失效，結果會寫在事件記錄。伴唱是酷狗超級 VIP 功能。\n\n" +
                "目前：" + if (on) "無障礙已開啟" else "無障礙未開啟"
            )
            .setPositiveButton(if (on) "儲存" else "儲存並去開啟") { _, _ ->
                if (kgAutoVocal != cb.isChecked) KugouAccessService.inst?.clearVocalConfirmation()
                kgAutoVocal = cb.isChecked
                if (!on && cb.isChecked) try {
                    startActivity(Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS))
                } catch (_: Exception) { }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    // ───────── 排隊錄歌（App 自己排歌單） ─────────
    // 不在酷狗歌單裡快速切歌：App 先挑出還沒學過的歌，再一首首叫酷狗播，播完才換下一首。
    private var listMode = false
    private var listItems: List<Pair<String, String>> = emptyList()
    private var listIdx = 0
    private var listCur: Pair<String, String>? = null
    private var listTarget = ""
    private var listPlayedAt = 0L
    private var listBusy = false
    private var listStatus = ""

    /** 「歌名 - 歌手」一行一首；只有歌名也可以 */
    private fun parseList(text: String): List<Pair<String, String>> = text.lines()
        .map { it.trim().trimStart('•', '-', '*', ' ').trim() }
        .filter { it.isNotEmpty() && !it.startsWith("#") }
        .map { line ->
            val i = line.lastIndexOf(" - ")
            if (i > 0) line.substring(0, i).trim() to line.substring(i + 3).trim() else line to ""
        }
        .distinct()

    /** 歌單連結（或 KKBOX 風雲榜）→ 讀出歌名清單 → 帶進排隊錄歌畫面讓你看過再開始 */
    private fun importDialog() {
        val pad = dp(16)
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, pad / 2, pad, 0) }
        var dlg: AlertDialog? = null
        fun load(src: String) {
            dlg?.dismiss()
            Toast.makeText(this, "讀取歌單中…", Toast.LENGTH_SHORT).show()
            Thread {
                val r = PlaylistImport.fetch(src)
                runOnUiThread {
                    if (r.error != null || r.songs.isEmpty()) {
                        appendLog("歌單匯入失敗：${r.error ?: "沒有歌"}（$src）")
                        AlertDialog.Builder(this).setTitle("讀不到歌單").setMessage(r.error ?: "這個歌單沒有歌")
                            .setPositiveButton("好", null).show()
                    } else {
                        appendLog("歌單匯入：${r.name}，${r.songs.size} 首" + (r.note?.let { "（$it）" } ?: ""))
                        listDialog(PlaylistImport.toLines(r.songs), "${r.name}（${minOf(r.songs.size, PlaylistImport.MAX)} 首）" + (r.note?.let { "\n⚠ $it" } ?: ""))
                    }
                }
            }.start()
        }
        col.addView(TextView(this).apply { text = "KKBOX 風雲榜日榜（每天更新，各 50 首）"; setPadding(0, 0, 0, dp(4)) })
        val grid = android.widget.GridLayout(this).apply { columnCount = 3 }
        for ((name, cate) in PlaylistImport.KKBOX_CHARTS) grid.addView(Button(this).apply {
            text = name; setOnClickListener { load("kkbox-chart:$cate") }
        })
        col.addView(grid)
        val edit = android.widget.EditText(this).apply {
            hint = "或貼上歌單連結"
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_URI
        }
        col.addView(edit)
        col.addView(TextView(this).apply {
            textSize = 12f
            text = "支援：Spotify、YouTube Music、Apple Music 的公開歌單，酷狗歌單（整張請用酷狗電腦版的分享連結 t1.kugou.com，手機分享的連結只讀得到前 10 首）。KKBOX 一般歌單網站會擋自動讀取，目前只支援風雲榜。\n讀到後會先帶進排隊錄歌畫面，你看過、可以刪改，再按開始。"
        })
        val d = AlertDialog.Builder(this).setTitle("歌單連結轉排隊錄歌").setView(col)
            .setPositiveButton("讀取連結", null).setNegativeButton("取消", null).show()
        dlg = d
        d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val t = edit.text.toString().trim()
            if (t.isEmpty()) Toast.makeText(this, "先貼上連結", Toast.LENGTH_SHORT).show() else load(t)
        }
    }

    private fun listDialog(prefill: String? = null, source: String? = null) {
        val pad = dp(16)
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, pad / 2, pad, 0) }
        if (source != null) col.addView(TextView(this).apply { text = "來源：$source"; textSize = 13f })
        val edit = android.widget.EditText(this).apply {
            hint = "一行一首：歌名 - 歌手\n例如：晴天 - 周杰倫"
            setText(prefill ?: prefs.getString("queueList", ""))
            minLines = 6; maxLines = 12
            gravity = android.view.Gravity.TOP
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE
        }
        col.addView(edit)
        col.addView(TextView(this).apply {
            textSize = 12f
            text = "App 會先挑出還沒學過的歌（本機有、共享歌庫有的都不播），再一首首叫酷狗播放、錄音、播完才換下一首，不會在酷狗裡快速切歌。\n" +
                "• 開著這個畫面，接上充電器（螢幕會調暗但保持亮著）\n" +
                "• 建議到「酷狗自動切人聲」打開無障礙，酷狗重開後也會自動切到人聲" +
                if (!android.provider.Settings.canDrawOverlays(this@CompanionActivity)) "\n⚠ 建議先允許「顯示在其他應用程式上層」（首頁→動態歌詞設定→權限），叫歌後才能自動回到這個畫面。" else ""
        })
        AlertDialog.Builder(this).setTitle("排隊錄歌").setView(col)
            .setPositiveButton("開始") { _, _ ->
                val t = edit.text.toString()
                prefs.edit().putString("queueList", t).apply()
                val items = parseList(t)
                if (items.isEmpty()) return@setPositiveButton Toast.makeText(this, "清單是空的", Toast.LENGTH_SHORT).show()
                listItems = items
                wishMode = false; listMode = true; pendingAuto = true
                askProjection()
            }.setNegativeButton("取消", null).show()
    }

    /** 錄歌模式（排隊、自動學、願望清單）：只有 v3 錄好的才算學過；v2 以前的要重錄（一般播放照樣用舊的線） */
    private fun learnedV3(k: String) = k.isNotEmpty() && learnedFile(k).exists() && SongEntry(entryDir(k)).isV3
    private fun listLearned(k: String) = learnedV3(k)

    private fun nextListItem() {
        listCur = null; listTarget = ""; listPlayedAt = 0
        if (!listMode || listBusy) return
        // 先在本機就能判斷的直接略過，完全不碰酷狗
        while (listIdx < listItems.size) {
            val (t, a) = listItems[listIdx]
            if (!listLearned(LyricsFetcher.canonicalKey(t, a))) break
            appendLog("排隊：$t 本機已有 v3，不播")
            listIdx++
        }
        if (listIdx >= listItems.size) { stopAuto("排隊清單都處理完了"); return }
        val item = listItems[listIdx++]
        val (title, artist) = item
        listBusy = true
        listStatus = "處理 ${listIdx}/${listItems.size}：$title"
        Thread {
            val h = KugouPlayer.find(title, artist)
            runOnUiThread {
                if (!listMode) { listBusy = false; return@runOnUiThread }
                if (h == null) {
                    appendLog("排隊：$title 略過：${KugouPlayer.lastError}")
                    listBusy = false; nextListItem(); return@runOnUiThread
                }
                val target = LyricsFetcher.canonicalKey(h.songName, h.singer)
                if (listLearned(target)) {
                    appendLog("排隊：$title 本機已有 v3，不播")
                    listBusy = false; nextListItem(); return@runOnUiThread
                }
                val play = play@{
                    listBusy = false
                    if (h.needsPurchase) {
                        // 酷狗會跳出「數位專輯購買」畫面、一直播不了 → 不叫酷狗，記錄後跳下一首
                        noteSkipped(h, "要另外購買數位專輯")
                        nextListItem(); return@play
                    }
                    listCur = item; listTarget = target
                    listPlayedAt = SystemClock.elapsedRealtime()
                    listStatus = "叫酷狗播 ${listIdx}/${listItems.size}：$title"
                    appendLog("排隊：叫酷狗播放 ${h.fileName}")
                    if (!callKugou(h, target, "排隊：$title")) stopAuto("叫不起酷狗")
                }
                if (Cloud.uid == null) { play(); return@runOnUiThread }
                // 共享歌庫已經有 v3 → 直接下載，不播（只有 v2 以前的要重錄）
                val id = entryDir(target).name
                Cloud.lookup(target) { ids -> Cloud.versionsAny(listOf(id) + ids) { vs, _ ->
                    if (!listMode) { listBusy = false; return@versionsAny }
                    val v = vs?.firstOrNull { it.isV3 }
                    if (v != null) {
                        Cloud.saveLocal(this, Cloud.CloudSong(id, h.songName, h.singer), v)
                        appendLog("排隊：$title 共享歌庫已有 v3（${v.uploaderName}），已下載，不播")
                        listBusy = false; nextListItem()
                    } else play()
                } }
            }
        }.start()
    }

    /**
     * 酷狗說這首「暂无伴唱资源」：記到 companion/no_accomp.txt，本輪跳過不錄。
     * 不永久排除（Tim：可能是歌太新，之後會補），下次排隊會再試。
     */
    private fun skipNoAccomp(h: KugouPlayer.Hit) {
        try {
            val f = java.io.File(filesDir, "companion/no_accomp.txt").apply { parentFile?.mkdirs() }
            val day = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date())
            f.appendText("$day\t${h.fileName}\n")
        } catch (_: Exception) { }
        appendLog("排隊：${h.fileName} 酷狗沒有伴唱資源，已記錄，本輪跳過")
        try { MediaState.controller?.transportControls?.pause() } catch (_: Throwable) { }
        Learner.idle(); pitchView.clearPoints()
        listCur = null; listTarget = ""; listPlayedAt = 0
    }

    /** 酷狗播不了的歌（要另外購買等）：記到 companion/skipped.txt，本輪跳過 */
    private fun noteSkipped(h: KugouPlayer.Hit, why: String) {
        try {
            val f = java.io.File(filesDir, "companion/skipped.txt").apply { parentFile?.mkdirs() }
            val day = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date())
            f.appendText("$day\t${h.fileName}\t$why\n")
        } catch (_: Exception) { }
        appendLog("排隊：${h.fileName} $why，已記錄，跳過")
    }

    /** 叫歌後酷狗跳出購買畫面：已由無障礙關掉，暫停、跳下一首 */
    private fun skipPurchase(h: KugouPlayer.Hit) {
        noteSkipped(h, "酷狗跳出購買畫面（這首要另外付費）")
        pausePlayer()
        Learner.idle(); pitchView.clearPoints()
        listCur = null; listTarget = ""; listPlayedAt = 0
    }

    /** 每秒一次：排隊模式下取代一般的自動學旋律判斷 */
    private fun listTick() {
        val now = MediaState.songKey
        val lk = Learner.key
        if (lk.isNotEmpty()) {
            val ending = now == lk && Learner.durationMs > 0 && MediaState.position() >= Learner.durationMs - 1500
            if (now != lk || ending) {
                saveCurrent(quiet = true)   // 存完由 onSaved 叫下一首
                Learner.idle()
                pitchView.clearPoints()
            }
            return
        }
        val c = listCur
        if (c == null) {
            if (!listBusy && listTarget.isEmpty() && listPlayedAt == 0L && !calling) nextListItem()
            return
        }
        if (calling) return
        if (now == listTarget && MediaState.playing) {
            if (MediaState.position() > 3_000) MediaState.safeSeek(MediaState.controller, 0)
            Learner.begin(now, MediaState.durationMs)
            listStatus = "錄製 ${listIdx}/${listItems.size}：${c.first}"
            return
        }
        if (SystemClock.elapsedRealtime() - listPlayedAt > 50_000) {
            appendLog("排隊：${c.first} 叫歌後播的是「${MediaState.title} - ${MediaState.artist}」，對不上，略過")
            pausePlayer()   // 播的不是目標歌：先暫停，免得酷狗一直往下播
            listCur = null; listTarget = ""; listPlayedAt = 0
        }
    }


    private fun autoTick() {
        if (!Learner.auto || !Learner.capturing) return
        if (wishMode) return wishTick()
        if (listMode) return listTick()
        val now = MediaState.songKey
        val lk = Learner.key
        val ending = lk.isNotEmpty() && now == lk && Learner.durationMs > 0 &&
            MediaState.position() >= Learner.durationMs - 1500
        if (lk.isNotEmpty() && (now != lk || ending)) {
            saveCurrent(quiet = true)
            claimedId?.let { c -> pitchView.postDelayed({ Cloud.releaseClaim(this, c) }, 60_000) }   // 等上傳完再放
            claimedId = null
            Learner.idle()
            autoLastKey = lk
            pitchView.clearPoints()
        }
        if (Learner.key.isEmpty() && now.isNotEmpty() && now != autoLastKey && now != cloudChecking && MediaState.playing) {
            // 酷狗媒體資訊和通知列的歌名／歌手對不上 → 先等 8 秒，還是對不上就跳過（不錄，免得存成錯的歌名）
            if (!MediaState.metaConsistent) {
                if (inconsistentKey != now) { inconsistentKey = now; inconsistentAt = SystemClock.elapsedRealtime() }
                if (SystemClock.elapsedRealtime() - inconsistentAt > 8000) {
                    inconsistentKey = ""
                    skipLearned(now, "歌名資訊不一致（媒體：${MediaState.title} - ${MediaState.artist}／通知：${MediaState.notifTitle} - ${MediaState.notifArtist}），跳過")
                }
                return
            }
            inconsistentKey = ""
            if (learnedV3(now)) {
                skipLearned(now, "${MediaState.title}：已有 v3，切下一首")
            } else if (Cloud.uid != null) {
                // 先查共享歌庫：有人學過就直接下載、切下一首；沒有才錄
                cloudChecking = now
                val title = MediaState.title; val artist = MediaState.artist; val dur = MediaState.durationMs
                val id = entryDir(now).name
                val legacy = songIdOf(MediaState.legacyKey)
                Cloud.lookup(now) { ids -> Cloud.versionsAny(listOf(id) + ids + legacy) { vs, _ ->
                    cloudChecking = ""
                    if (!Learner.auto || !Learner.capturing) return@versionsAny
                    val v = vs?.firstOrNull { it.isV3 }
                    if (v != null) {
                        Cloud.saveLocal(this, Cloud.CloudSong(id, title, artist), v)
                        skipLearned(now, "$title：共享歌庫已有 v3（${v.uploaderName}，${Cloud.roleName(v.role)}），已下載，切下一首")
                        if (now == key) { key = ""; lastRefresh = 0 }
                    } else if (MediaState.songKey == now && Learner.key.isEmpty()) {
                        // 認領：別台（模擬器分身）正在錄這首就跳過
                        cloudChecking = now
                        Cloud.claim(this, id, title) { ok, other ->
                            cloudChecking = ""
                            if (!Learner.auto || !Learner.capturing) return@claim
                            if (!ok) skipLearned(now, "$title：$other 正在錄，切下一首")
                            else if (MediaState.songKey == now && Learner.key.isEmpty()) { claimedId = id; beginLearn(now, dur) }
                        }
                    }
                } }
            } else {
                beginLearn(now, MediaState.durationMs)
            }
        }
    }

    private var inconsistentKey = ""
    private var inconsistentAt = 0L

    /** 這台目前認領中的歌（songId） */
    private var claimedId: String? = null

    /** 查雲端中的歌（避免每秒重複查） */
    @Volatile private var cloudChecking = ""

    private fun beginLearn(k: String, dur: Long) {
        autoSkips = 0
        Learner.begin(k, dur)
        if (MediaState.position() > 15_000) appendLog("${MediaState.title}：從中途開始錄，可能不完整")
    }

    private fun skipLearned(k: String, log: String) {
        autoLastKey = k
        autoSkips++
        if (autoSkips > 50) {
            stopAuto("連續 50 首都學過了，歌單應該都學完了")
            return
        }
        if (autoPlayThrough) {
            appendLog(log.replace("切下一首", "照常播完不錄").replace("，跳過", "，照常播完不錄"))
            return
        }
        appendLog(log)
        try { MediaState.controller?.transportControls?.skipToNext() } catch (_: Throwable) { }
    }

    private fun stopAuto(reason: String) {
        wishMode = false; curWish = null; onSaved = null
        listMode = false; listCur = null; listTarget = ""; listPlayedAt = 0; callSeq++; calling = false
        wishIdle = false; stopWishWatch()
        if (Learner.key.isNotEmpty()) saveCurrent(quiet = true)
        Learner.idle()
        Learner.auto = false
        Learner.capturing = false
        stopService(Intent(this, CaptureService::class.java))
        Learner.onPoint = null
        pitchView.clearPoints()
        setDim(false)
        learnBtn.text = "學旋律"
        // 不是你自己按停止（歌單學完、系統中止、出錯）→ 順便暫停播放器，免得錄完了酷狗還一直播
        val paused = reason != "你按了停止" && MediaState.playing
        if (paused) pausePlayer()
        appendLog("自動學旋律停止：$reason（這次學了 ${Learner.autoDone} 首）" + if (paused) "，已暫停播放器" else "")
        Toast.makeText(this, "自動學旋律停止：$reason，這次學了 ${Learner.autoDone} 首", Toast.LENGTH_LONG).show()
    }

    /** 自動模式時把螢幕調暗（仍保持亮著，鎖螢幕會中止錄製） */
    private fun setDim(on: Boolean) {
        val lp = window.attributes
        lp.screenBrightness = if (on) 0.02f else WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
        window.attributes = lp
    }

    private fun finishLearning(reason: String?) {
        learnBtn.text = "學旋律"
        reason?.let { Toast.makeText(this, "錄製已結束：$it", Toast.LENGTH_LONG).show() }
        Learner.onPoint = null
        pitchView.clearPoints()
        saveCurrent(quiet = false)
    }

    /** 把 Learner 目前這首存成音準線（背景執行）。quiet＝自動模式，失敗只記 log 不跳視窗 */
    private fun saveCurrent(quiet: Boolean) {
        val k = Learner.key
        if (k.isEmpty()) return
        // 存到「學的那首歌」，不是目前正在播的（酷狗播完會自動跳下一首）
        val e = SongEntry(entryDir(k))
        val name = e.displayName
        val dur = Learner.durationMs
        val cov = Learner.coverage(dur)
        val loudS = Learner.loudMs / 1000
        if (cov < 0.3) {
            val why = "只錄到 ${(cov * 100).toInt()}%（收到播放聲音 $loudS 秒），至少要 30%" +
                (Learner.stopReason?.let { "；$it" } ?: "")
            appendLog("$name：沒有存檔，$why")
            if (!quiet) AlertDialog.Builder(this).setTitle("學旋律沒有存檔").setMessage(why)
                .setPositiveButton("知道了", null).show()
            onSaved?.invoke(k, false, why)
            return
        }
        val raw = Learner.raw
        val test = learnTest
        // 正式算法：v3（需要這次錄音有存局部谷）＞ v2（長音延續＋八度修正，需要原始數據）＞ v1
        val useV3 = learnV3 && raw.hasValleys
        val useV2 = !useV3 && learnV2 && raw.size > 0
        val v1Track = Learner.track.copyOf()
        Thread {
            var testReport = ""
            val msg = try {
                val track = when { useV3 -> LearnV3.track(raw); useV2 -> NoteGenerator.gateV2(raw); else -> v1Track }
                val lines = if (e.hasLyrics) Lrc.parse(e.lyricsFile.readText()) else
                    (0 until dur step 8000).map { LyricLine(it, "") }
                val phrases = when { useV3 -> LearnV3.generate(track, lines); useV2 -> NoteGenerator.generateV2(track, lines); else -> NoteGenerator.generate(track, lines) }
                val scored = phrases.sumOf { p -> p.notes.count { it.scored } }
                require(scored > 0) { "抓不到旋律（收到的聲音可能太小或是靜音）" }
                // 比對測試：第一次覆蓋前先備份「原本錄的線」（之後重錄不再覆蓋備份）
                val prev = File(e.dir, "notes_prev.txt")
                if (test && e.notesFile.exists() && !prev.exists()) e.notesFile.copyTo(prev)
                e.notesFile.writeText(UltraStar.write(e.title, e.artist, phrases), Charsets.UTF_8)
                try { e.trackFile.writeBytes(NoteGenerator.encodeTrack(track)) } catch (_: Exception) { }
                // 記下這首的音高軌跡是哪個算法的（「整理音準線」重新產生時要用同一個算法）
                val algoFile = File(e.dir, "algo.txt")
                if (useV3) algoFile.writeText("v3") else algoFile.delete()
                if (test) testReport = try { saveTestFiles(e, lines, raw, v1Track) } catch (ex: Exception) { "比對檔存檔失敗：${ex.message}" }
                e.notesSource = if (Learner.micSource) "麥克風學旋律（自己唱）" + (if (e.hasLyrics) "" else "，無歌詞") else "學旋律（${MediaState.packageName.substringAfterLast('.').let { if (it == "android") "酷狗" else it }}）" + if (e.hasLyrics) "" else "，無歌詞"
                e.durationMs = dur
                e.save()
                if (Learner.auto) Learner.autoDone++
                appendLog("$name：學好了 $scored 個音符（錄到 ${(cov * 100).toInt()}%，${if (useV3) "v3" else if (useV2) "v2" else "v1"}）")
                if (test) appendLog("$name：比對測試\n$testReport")
                // 比對測試模式不上傳，避免把實驗中的線傳到共享歌庫
                if (autoUpload && Cloud.canUpload && !test) runOnUiThread {
                    Cloud.upload(e) { err ->
                        appendLog("$name：" + (err?.let { "自動上傳失敗，$it" } ?: "已自動上傳到共享歌庫"))
                        onSaved?.invoke(k, err == null, err ?: "")
                    }
                } else runOnUiThread { onSaved?.invoke(k, true, "") }
                "學好了：$name，$scored 個音符" + if (test) "\n$testReport" else ""
            } catch (ex: Exception) {
                appendLog("$name：失敗，${ex.message}")
                runOnUiThread { onSaved?.invoke(k, false, ex.message ?: "") }
                "學旋律失敗：${ex.message}"
            }
            runOnUiThread {
                Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
                if (k == key) { key = ""; lastRefresh = 0 }   // 目前就是這首 → 重新載入音準線
            }
        }.start()
    }

    // ───────── 學旋律比對測試模式 ─────────
    private var learnTest: Boolean
        get() = prefs.getBoolean("learnTest", false)
        set(v) { prefs.edit().putBoolean("learnTest", v).apply() }
    /** 學旋律正式算法：true＝v2（長音延續＋八度修正，12/06《棠棣賦》實測覆蓋 76%→91%） */
    private var learnV2: Boolean
        get() = prefs.getBoolean("learnV2", true)
        set(v) { prefs.edit().putBoolean("learnV2", v).apply() }
    /** 學旋律 v3（ChatGPT 版 v3.1：去雜點、修八度），預設關；要新錄的歌（有存局部谷）才會用 */
    private var learnV3: Boolean
        get() = prefs.getBoolean("learnV3", true)
        set(v) { prefs.edit().putBoolean("learnV3", v).apply() }
    /** 目前正式算法的名稱 */
    private val formalAlgo get() = if (learnV3) "v3" else if (learnV2) "v2" else "v1"
    /** 比對顯示：0 關、1 原本錄的線（橘框）、2 新算法 v2（青框）、3 兩個都顯示 */
    private var compareMode: Int
        get() = prefs.getInt("compareMode", 3)
        set(v) { prefs.edit().putInt("compareMode", v).apply() }

    /**
     * 同一次錄音另外存：原始數據 raw.bin、新算法 notes_v2.txt、統計 compare.txt，
     * 並複製一份到外部資料夾（Android/data/com.tim.karaoke/files/learn_test/），電腦可以用 adb pull 拿去分析。
     */
    private fun saveTestFiles(e: SongEntry, lines: List<LyricLine>, raw: NoteGenerator.RawTrack, v1Track: FloatArray): String {
        val v1 = NoteGenerator.generate(v1Track, lines)
        val v2Track = NoteGenerator.gateV2(raw)
        val v2 = NoteGenerator.generateV2(v2Track, lines)
        File(e.dir, "notes_v1.txt").writeText(UltraStar.write(e.title, e.artist, v1), Charsets.UTF_8)
        File(e.dir, "notes_v2.txt").writeText(UltraStar.write(e.title, e.artist, v2), Charsets.UTF_8)
        var v3Line = ""
        if (raw.hasValleys) {
            val v3Track = LearnV3.track(raw)
            val v3 = LearnV3.generate(v3Track, lines)
            File(e.dir, "notes_v3.txt").writeText(UltraStar.write(e.title, e.artist, v3), Charsets.UTF_8)
            v3Line = "\nv3 算法：${NoteGenerator.stats(v3Track, v3)}"
        }
        File(e.dir, "raw.bin").writeBytes(NoteGenerator.encodeRaw(raw))
        val prev = File(e.dir, "notes_prev.txt")
        val prevLine = if (prev.exists()) try {
            val ps = UltraStar.parse(UltraStar.decode(prev.readBytes())).phrases
            "\n原本：" + NoteGenerator.stats(FloatArray(0), ps).substringAfter("｜")
        } catch (_: Exception) { "" } else ""
        val report = "v1 舊算法：${NoteGenerator.stats(v1Track, v1)}\nv2 新算法：${NoteGenerator.stats(v2Track, v2)}$v3Line$prevLine" +
            "\n正式存的是 ${if (learnV3 && raw.hasValleys) "v3" else if (learnV2) "v2" else "v1"}"
        File(e.dir, "compare.txt").writeText(report)
        getExternalFilesDir("learn_test")?.let { ext ->
            val stamp = java.text.SimpleDateFormat("MMdd_HHmmss", java.util.Locale.TAIWAN).format(java.util.Date())
            val d = File(ext, "${e.dir.name}_$stamp").apply { mkdirs() }
            for (n in listOf("notes.txt", "notes_prev.txt", "notes_v1.txt", "notes_v2.txt", "notes_v3.txt", "raw.bin", "compare.txt", "lyrics.txt", "meta.properties"))
                File(e.dir, n).takeIf { it.exists() }?.copyTo(File(d, n), true)
        }
        return report
    }

    /** 比對顯示要畫的外框線：原本錄的線、新算法 v2 */
    private fun loadCompare(e: SongEntry?): Pair<List<Note>, List<Note>> {
        if (e == null || !learnTest) return emptyList<Note>() to emptyList()
        fun read(n: String) = File(e.dir, n).takeIf { it.exists() }?.let {
            try { UltraStar.parse(UltraStar.decode(it.readBytes())).notes } catch (_: Exception) { null }
        } ?: emptyList()
        val m = compareMode
        val other = compareOther(e)
        return (if (m == 1 || m == 3) read("notes_prev.txt") else emptyList()) to
            (if (m == 2 || m == 3) read(other) else emptyList())
    }

    /** 比對顯示的另一個算法：正式 v3 → 比 v2；正式 v2 → 有 v3 就比 v3，沒有比 v1；正式 v1 → 比 v2 */
    private fun compareOther(e: SongEntry?): String = when {
        learnV3 && e != null && File(e.dir, "algo.txt").exists() -> "notes_v2.txt"
        learnV2 || learnV3 -> if (e != null && File(e.dir, "notes_v3.txt").exists()) "notes_v3.txt" else "notes_v1.txt"
        else -> "notes_v2.txt"
    }

    // ───────── 清空重錄 ─────────
    /**
     * 本機每首歌的 notes.txt 改名成 notes_old.txt（歌詞、原始數據保留），
     * 自動學旋律看不到音準線就會重錄；要救回把檔名改回去即可。回傳處理幾首。
     */
    private fun wipeLocalNotes(): Int {
        var n = 0
        (File(filesDir, "companion").listFiles() ?: emptyArray()).filter { it.isDirectory }.forEach { d ->
            val f = File(d, "notes.txt")
            if (f.exists()) {
                val old = File(d, "notes_old.txt")
                old.delete()
                if (f.renameTo(old)) n++
            }
        }
        key = ""; lastRefresh = 0
        return n
    }

    private fun wipeLocalDialog() {
        val count = (File(filesDir, "companion").listFiles() ?: emptyArray()).count { File(it, "notes.txt").exists() }
        AlertDialog.Builder(this).setTitle("清除本機全部音準線")
            .setMessage("這台有 $count 首歌的音準線。清除後自動學旋律會重新錄。\n\n" +
                "只影響這台，不會動到共享歌庫。歌詞保留，舊的線改名成 notes_old.txt 留在原資料夾。")
            .setPositiveButton("清除") { _, _ ->
                val n = wipeLocalNotes()
                Toast.makeText(this, "已清除 $n 首", Toast.LENGTH_LONG).show()
            }
            .setNegativeButton("取消", null).show()
    }

    /** 擁有者：先把整個共享歌庫備份成 JSON，再刪雲端全部歌曲，最後清這台本機音準線 */
    private fun wipeAllDialog() {
        val local = (File(filesDir, "companion").listFiles() ?: emptyArray()).count { File(it, "notes.txt").exists() }
        AlertDialog.Builder(this).setTitle("清空全部歌曲（重錄用）")
            .setMessage("會做三件事：\n" +
                "1. 先把共享歌庫全部歌曲（含所有人上傳的版本）備份到這台的 Android/data/com.tim.karaoke/files/backup/\n" +
                "2. 刪除共享歌庫全部歌曲（無法復原，只能靠備份）\n" +
                "3. 清除這台 $local 首的本機音準線（改名 notes_old.txt）\n\n" +
                "其他手機／模擬器的本機音準線要各自按「清除本機全部音準線」，不然那台會當成學過而跳過。\n" +
                "錄歌中的模擬器請先停止自動學旋律，以免刪到一半又上傳。")
            .setPositiveButton("下一步") { _, _ ->
                val input = android.widget.EditText(this).apply { hint = "輸入 刪除" }
                AlertDialog.Builder(this).setTitle("確定清空共享歌庫？").setView(input)
                    .setMessage("請輸入「刪除」兩個字確認")
                    .setPositiveButton("清空") { _, _ ->
                        if (input.text.toString().trim() == "刪除") runWipeAll()
                        else Toast.makeText(this, "沒有輸入「刪除」，已取消", Toast.LENGTH_SHORT).show()
                    }
                    .setNegativeButton("取消", null).show()
            }
            .setNegativeButton("取消", null).show()
    }

    private fun runWipeAll() {
        val msg = TextView(this).apply { setPadding(48, 32, 48, 32); text = "備份中…" }
        val dlg = AlertDialog.Builder(this).setTitle("清空全部歌曲").setView(msg).setCancelable(false)
            .setPositiveButton("關閉", null).show()
        val close = dlg.getButton(AlertDialog.BUTTON_POSITIVE).apply { isEnabled = false }
        fun fail(t: String) { msg.text = t; close.isEnabled = true }
        Cloud.backupAll({ i, n -> msg.text = "備份中… $i / $n 首" }) { json, ids, err ->
            if (json == null) return@backupAll fail("備份失敗，沒有刪任何東西：$err")
            val stamp = java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.TAIWAN).format(java.util.Date())
            val dir = getExternalFilesDir("backup") ?: File(filesDir, "backup")
            val f = File(dir.apply { mkdirs() }, "cloud_songs_$stamp.json")
            try { f.writeText(json, Charsets.UTF_8) } catch (e: Exception) { return@backupAll fail("備份檔寫不進去，沒有刪任何東西：${e.message}") }
            if (f.length() < json.length / 2) return@backupAll fail("備份檔大小不對，沒有刪任何東西")
            Cloud.deleteAllSongs(ids, { i, n -> msg.text = "已備份 ${ids.size} 首到\n${f.absolutePath}\n\n刪除中… $i / $n 首" }) { done, shell, derr ->
                val n = wipeLocalNotes()
                val text = StringBuilder("備份：${f.absolutePath}\n雲端刪除：$done / ${ids.size} 首\n本機清除：$n 首")
                if (shell > 0) text.append("\n\n$shell 首只剩空殼（版本已刪光，不影響重錄）。歌曲本身的刪除規則可能還沒發布到 Firebase。")
                if (derr != null) text.append("\n\n中途出錯：$derr\n可以再按一次清空，會從剩下的繼續。")
                text.append("\n\n其他手機／模擬器記得各按一次「清除本機全部音準線」。")
                fail(text.toString())
                dlg.setTitle(if (derr == null) "清空完成" else "清空未完成")
            }
        }
    }

    private fun testDialog() {
        val alt = if (learnV3) "v2（或 v3）" else if (learnV2) "v3（沒有就 v1）" else "新算法 v2"
        val modes = arrayOf("關閉比對測試", "開啟：比對顯示「原本錄的線」（橘框）", "開啟：比對顯示「$alt」（青框）", "開啟：兩個都顯示")
        val cur = if (!learnTest) 0 else compareMode
        AlertDialog.Builder(this).setTitle("學旋律比對測試")
            .setSingleChoiceItems(modes, cur) { d, which ->
                learnTest = which != 0
                if (which != 0) compareMode = which
                d.dismiss()
                key = ""; lastRefresh = 0     // 重新載入，套用比對顯示
                Toast.makeText(this, if (which == 0) "比對測試已關閉" else
                    "比對測試開啟：錄好的歌會另外存兩種算法的線，不會自動上傳。實心＝正式算法（$formalAlgo）", Toast.LENGTH_LONG).show()
            }
            .setNegativeButton("取消", null).show()
    }

    private fun appendLog(line: String) {
        try {
            val f = File(filesDir, "companion/learn_log.txt")
            f.parentFile?.mkdirs()
            val t = java.text.SimpleDateFormat("MM/dd HH:mm", java.util.Locale.TAIWAN).format(java.util.Date())
            f.appendText("$t  $line\n")
        } catch (_: Exception) {
        }
    }

    // ───────── 麥克風 ─────────
    @SuppressLint("MissingPermission")
    /** 跟唱畫面：只有在播放中才開麥克風；暫停超過 1.5 秒就關（拖進度時的短暫暫停不關），恢復播放再開 */
    private var notPlayingSince = 0L
    private fun syncMic(now: Long) {
        if (MediaState.playing) {
            notPlayingSince = 0L
            if (!recording && resumed && FloatPitch.micOn(this)) startRecording()
        } else if (recording) {
            if (notPlayingSince == 0L) notPlayingSince = now
            else if (now - notPlayingSince > 1500) stopRecording()
        }
    }

    private fun startRecording() {
        if (recording) return
        if (!MediaState.playing) return                      // 沒在播放不開麥克風（播放後由 syncMic 開）
        if (Learner.capturing && Learner.micSource) return   // 麥克風學旋律中，不另外開練唱收音
        if (!FloatPitch.micOn(this)) return
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return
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
            AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, sr, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuf, hop * 4))
        } catch (_: Exception) { recording = false; return }
        if (rec.state != AudioRecord.STATE_INITIALIZED) { rec.release(); recording = false; return }
        val yin = Yin(sr, size)
        val shorts = ShortArray(hop)
        val buf = FloatArray(size)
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
                if (!MediaState.playing) continue
                if (Learner.capturing) continue   // 學旋律時不用麥克風，畫面改顯示收到的播放聲音
                val t = MediaState.position() - windowDelayMs - latencyMs - notesOff
                val rms = PitchUtil.rms(buf, 0, size)
                val midi = if (rms < 0.01) Double.NaN else {
                    val hz = yin.detect(buf)
                    if (hz <= 0 || yin.lastConfidence < 0.5) Double.NaN else PitchUtil.hzToMidi(hz)
                }
                val sc = scorer
                if (sc != null) {
                    val fr = sc.addFrame(t, midi)
                    var d = fr.displayMidi
                    if (beginner && !d.isNaN()) {
                        // 新手模式：先平滑去抖，在容差內就吸到音符正中央
                        smooth = if (smooth.isNaN()) d else smooth + (d - smooth) * 0.35
                        d = smooth
                        val n = sc.noteAtPitch(fr.noteIndex)
                        if (n != null && kotlin.math.abs(d - n) <= sc.toleranceSemis) d = n
                    } else if (d.isNaN()) smooth = Double.NaN
                    if (guide) {
                        val target = sc.noteAtPitch(fr.noteIndex)
                        pitchView.setGuide(if (target == null || d.isNaN()) Double.NaN else d - target, fr.noteIndex)
                    }
                    pitchView.addPoint(t, d, fr.hit)
                } else pitchView.addPoint(t, midi, false)
            }
        } finally {
            rec.stop(); rec.release()
        }
    }

    override fun onDestroy() {
        stopRecording()
        Learner.onPoint = null
        coverArt.close()
        themeAnim?.cancel()
        super.onDestroy()
    }

    companion object {
        const val REQ_PROJECTION = 9
        /** align 設定裡：這台手機的預設音準線偏移（ms）、連動開關 */
        const val NOTES_DEFAULT_PREF = "n_default"
        const val LINKED_PREF = "linked"
    }
}

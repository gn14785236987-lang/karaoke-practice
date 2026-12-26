package com.tim.karaoke

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import kotlin.math.hypot

/**
 * 桌面懸浮歌詞窗：雙行（目前句高亮 + 下一句）。
 * 點一下 → 展開控制列（進度條、上一首/播放/下一首、歌詞偏移、換詞、鎖定）；
 * 控制列開著時再點歌詞 → 開啟播放 App（像點通知列的播放器通知）；
 * 「換詞」→ 控制列換成歌詞版本選單，點一個直接套用；
 * 拖曳 → 移動位置；鎖定 → 觸控穿透（從通知列或 App 解鎖）。
 */
@SuppressLint("ClickableViewAccessibility", "SetTextI18n")
class OverlayController(private val ctx: Context, private val svc: LyricListenerService) {

    private val wm = ctx.getSystemService(WindowManager::class.java)
    private val dp = ctx.resources.displayMetrics.density
    private val main = Handler(Looper.getMainLooper())
    private val slop = ViewConfiguration.get(ctx).scaledTouchSlop

    private val root = LinearLayout(ctx)
    /** 懸浮練唱的迷你音準線（勾選才顯示） */
    private val pitch = PitchView(ctx).apply {
        showRegister = false
        setBackgroundColor(0x33000000)
    }
    private val line1 = KaraokeTextView(ctx)
    private val line2 = TextView(ctx)
    private val controls = LinearLayout(ctx)
    private val seek = SeekBar(ctx)
    private val timeText = TextView(ctx)
    private val btnRow = LinearLayout(ctx)
    private val btnRow2 = LinearLayout(ctx)
    /** 歌詞版本選單（按「換詞」時取代控制列） */
    private val picker = LinearLayout(ctx)
    private val pickerTitle = TextView(ctx)
    private val pickerList = LinearLayout(ctx)
    private var pickerSong = ""
    private lateinit var btnPlay: TextView
    private lateinit var btnLock: TextView

    private var attached = false
    private var userSeeking = false

    private val params = WindowManager.LayoutParams(
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
        PixelFormat.TRANSLUCENT
    ).apply { gravity = Gravity.TOP or Gravity.START }

    private val hideControls = Runnable { setControlsVisible(false) }
    private val hidePicker = Runnable { closePicker() }

    // ───── 獨立的「願」按鈕（跟歌詞窗分開，可以自己拖；歌詞窗鎖定時仍可按） ─────
    private val wishBtn = TextView(ctx).apply {
        text = "願"; textSize = 16f; gravity = Gravity.CENTER; setTextColor(0xFFFFD54F.toInt())
        typeface = Typeface.DEFAULT_BOLD
        background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0xCC1A2233.toInt()); setStroke((1.5f * dp).toInt(), 0xFFFFD54F.toInt()) }
    }
    private val wishParams = WindowManager.LayoutParams(
        (40 * dp).toInt(), (40 * dp).toInt(),
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
        PixelFormat.TRANSLUCENT
    ).apply { gravity = Gravity.TOP or Gravity.START }
    private var wishAttached = false

    /** 拖「願」按鈕時，畫面下方中間出現的 ✕：丟進去就關閉按鈕（可在懸浮歌詞設定再打開） */
    private val trashSize = (64 * dp).toInt()
    private val trash = TextView(ctx).apply {
        text = "✕"; textSize = 26f; gravity = Gravity.CENTER; setTextColor(Color.WHITE)
        background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0xAA000000.toInt()); setStroke((2 * dp).toInt(), Color.WHITE) }
    }
    private val trashParams = WindowManager.LayoutParams(
        trashSize, trashSize,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
        PixelFormat.TRANSLUCENT
    ).apply { gravity = Gravity.TOP or Gravity.START }
    private var trashShown = false

    private fun showTrash(show: Boolean) {
        if (show == trashShown) return
        try {
            if (show) {
                val dm = ctx.resources.displayMetrics
                trashParams.x = (dm.widthPixels - trashSize) / 2
                trashParams.y = dm.heightPixels - trashSize - (96 * dp).toInt()
                wm.addView(trash, trashParams)
            } else wm.removeView(trash)
            trashShown = show
        } catch (_: Exception) { if (!show) trashShown = false }
    }

    /** 「願」按鈕中心是否在 ✕ 範圍內（放寬一點比較好丟） */
    private fun overTrash(): Boolean {
        if (!trashShown) return false
        val cx = wishParams.x + wishParams.width / 2f
        val cy = wishParams.y + wishParams.height / 2f
        val tx = trashParams.x + trashSize / 2f
        val ty = trashParams.y + trashSize / 2f
        return hypot(cx - tx, cy - ty) < trashSize * 0.9f
    }

    private fun setupWishBtn() {
        val sp = Prefs.get(ctx)
        val dm = ctx.resources.displayMetrics
        wishParams.x = sp.getInt(Prefs.WISH_X, dm.widthPixels - (52 * dp).toInt())
        wishParams.y = sp.getInt(Prefs.WISH_Y, (dm.heightPixels * 0.45f).toInt())
        wishBtn.setOnTouchListener(object : View.OnTouchListener {
            var dx = 0f; var dy = 0f; var sx = 0; var sy = 0; var moved = false
            override fun onTouch(v: View, e: MotionEvent): Boolean {
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> { dx = e.rawX; dy = e.rawY; sx = wishParams.x; sy = wishParams.y; moved = false }
                    MotionEvent.ACTION_MOVE -> {
                        val mx = e.rawX - dx; val my = e.rawY - dy
                        if (!moved && hypot(mx, my) > slop) { moved = true; showTrash(true) }
                        if (moved) {
                            wishParams.x = sx + mx.toInt(); wishParams.y = sy + my.toInt()
                            if (wishAttached) try { wm.updateViewLayout(wishBtn, wishParams) } catch (_: Exception) { }
                            val hot = overTrash()
                            trash.scaleX = if (hot) 1.25f else 1f; trash.scaleY = trash.scaleX
                            (trash.background as? GradientDrawable)?.setColor(if (hot) 0xCCE53935.toInt() else 0xAA000000.toInt())
                        }
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        val drop = moved && overTrash()
                        showTrash(false)
                        if (drop) {
                            // 丟進 ✕：關閉按鈕，位置回到拖之前（下次打開還在原處）
                            wishParams.x = sx; wishParams.y = sy
                            Prefs.get(ctx).edit().putBoolean(Prefs.WISH_BTN, false).apply()
                            showWishBtn(false)
                            android.widget.Toast.makeText(ctx, "已關閉「願」按鈕，可在「懸浮歌詞設定」重新打開", android.widget.Toast.LENGTH_LONG).show()
                        } else if (moved) Prefs.get(ctx).edit().putInt(Prefs.WISH_X, wishParams.x).putInt(Prefs.WISH_Y, wishParams.y).apply()
                        else if (e.actionMasked == MotionEvent.ACTION_UP) { v.performClick(); QuickWish.run(ctx, svc.title, svc.artist) }
                    }
                }
                return true
            }
        })
    }

    private fun showWishBtn(show: Boolean) {
        if (show == wishAttached) return
        try {
            if (show) wm.addView(wishBtn, wishParams) else wm.removeView(wishBtn)
            wishAttached = show
        } catch (_: Exception) { if (!show) wishAttached = false }
    }

    init {
        val pad = (12 * dp).toInt()
        root.orientation = LinearLayout.VERTICAL
        root.setPadding(pad, (8 * dp).toInt(), pad, (8 * dp).toInt())
        // 跳起、放大的字會超出自己那一行，不要被裁掉
        root.clipChildren = false
        root.clipToPadding = false

        root.addView(pitch, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, (64 * dp).toInt()).apply {
            bottomMargin = (4 * dp).toInt()
        })
        pitch.visibility = View.GONE
        FloatPitch.sink = { t, m, hit -> pitch.addPoint(t, m, hit) }
        for (tv in listOf(line1, line2)) {
            tv.gravity = Gravity.CENTER
            tv.maxLines = 2
            tv.ellipsize = TextUtils.TruncateAt.END
            root.addView(tv, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        }
        line1.typeface = Typeface.DEFAULT_BOLD
        (line2.layoutParams as LinearLayout.LayoutParams).topMargin = (2 * dp).toInt()

        // ---- 控制列 ----
        controls.orientation = LinearLayout.VERTICAL
        controls.visibility = View.GONE
        val seekRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        seekRow.addView(seek, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        timeText.textSize = 12f
        seekRow.addView(timeText)
        controls.addView(seekRow)
        btnRow.orientation = LinearLayout.HORIZONTAL
        btnRow.addView(btn("") { svc.skipToPrevious() }.apply { setMediaIcon(MediaIcon.PREV) })
        btnPlay = btn("") { svc.playPause() }.apply { setMediaIcon(MediaIcon.PLAY) }
        btnRow.addView(btnPlay)
        btnRow.addView(btn("") { svc.skipToNext() }.apply { setMediaIcon(MediaIcon.NEXT) })
        btnRow.addView(btn("提早") { svc.adjustOffset(+500) })  // 歌詞提早 0.5s
        btnRow.addView(btn("延後") { svc.adjustOffset(-500) })  // 歌詞延後 0.5s
        btnRow2.orientation = LinearLayout.HORIZONTAL
        btnRow2.addView(btn("練唱") { togglePractice() })
        btnRow2.addView(btn("換詞") { openPicker() })
        btnLock = btn("🔒") { Prefs.get(ctx).edit().putBoolean(Prefs.LOCKED, true).apply() }
        btnRow2.addView(btnLock)
        // 隱藏：只收起懸浮窗，不影響播放；從通知列「顯示」或 App 首頁開關恢復
        btnRow2.addView(btn("隱藏") {
            setControlsVisible(false)
            Prefs.get(ctx).edit().putBoolean(Prefs.OVERLAY, false).apply()
            android.widget.Toast.makeText(ctx, "已隱藏歌詞，音樂繼續播放。從通知列按「顯示」恢復", android.widget.Toast.LENGTH_SHORT).show()
        })
        btnRow2.addView(btn("跟唱") {
            setControlsVisible(false)
            try {
                ctx.startActivity(
                    android.content.Intent(ctx, CompanionActivity::class.java)
                        .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP)
                )
            } catch (_: Exception) {
            }
        })
        btnRow2.addView(btn("⚙") {
            setControlsVisible(false)
            try {
                ctx.startActivity(
                    android.content.Intent(ctx, MainActivity::class.java)
                        .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP)
                )
            } catch (_: Exception) {
            }
        })
        controls.addView(btnRow)
        controls.addView(btnRow2)
        root.addView(controls)
        buildPicker()

        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar, p: Int, fromUser: Boolean) {
                if (fromUser) timeText.text = " ${fmt(p * 1000L)} / ${fmt(svc.durationMs)}"
            }

            override fun onStartTrackingTouch(sb: SeekBar) {
                userSeeking = true
                main.removeCallbacks(hideControls)
            }

            override fun onStopTrackingTouch(sb: SeekBar) {
                svc.seekTo(sb.progress * 1000L)
                userSeeking = false
                bump()
            }
        })

        root.setOnTouchListener(object : View.OnTouchListener {
            var downX = 0f
            var downY = 0f
            var startX = 0
            var startY = 0
            var moved = false
            override fun onTouch(v: View, e: MotionEvent): Boolean {
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        downX = e.rawX; downY = e.rawY
                        startX = params.x; startY = params.y
                        moved = false
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = e.rawX - downX
                        val dy = e.rawY - downY
                        if (!moved && hypot(dx, dy) > slop) moved = true
                        if (moved) {
                            params.x = startX + dx.toInt()
                            params.y = startY + dy.toInt()
                            if (attached) wm.updateViewLayout(root, params)
                        }
                    }
                    MotionEvent.ACTION_UP -> {
                        if (moved) {
                            Prefs.get(ctx).edit()
                                .putInt(Prefs.POS_X, params.x)
                                .putInt(Prefs.POS_Y, params.y)
                                .apply()
                        } else {
                            v.performClick()
                            if (micHintShown) restartMic()   // 收音停了：點一下懸浮窗就重開
                            else if (picker.visibility == View.VISIBLE) { if (e.y < picker.top) closePicker() }   // 點歌詞＝收起選單
                            else if (controls.visibility == View.VISIBLE && e.y < controls.top) {
                                // 選單開著時再點歌詞（控制列以上）→ 開啟播放 App，像點通知一樣
                                setControlsVisible(false)
                                if (!svc.openPlayerApp()) android.widget.Toast.makeText(ctx, "開不了播放 App（沒有偵測到播放器）", android.widget.Toast.LENGTH_SHORT).show()
                            }
                            else setControlsVisible(controls.visibility != View.VISIBLE)
                        }
                    }
                }
                return true
            }
        })

        setupWishBtn()
        applySettings()
    }

    private fun btn(label: String, onClick: () -> Unit): TextView = TextView(ctx).apply {
        text = label
        textSize = 14f
        gravity = Gravity.CENTER
        val p = (6 * dp).toInt()
        setPadding(0, p, 0, p)
        isClickable = true
        setOnClickListener { onClick(); bump() }
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
    }

    // ───── 歌詞版本選單 ─────
    private fun buildPicker() {
        picker.orientation = LinearLayout.VERTICAL
        picker.visibility = View.GONE
        val head = LinearLayout(ctx).apply { gravity = Gravity.CENTER_VERTICAL }
        pickerTitle.textSize = 13f
        head.addView(pickerTitle, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        head.addView(TextView(ctx).apply {
            text = "✕"; textSize = 18f; gravity = Gravity.CENTER; contentDescription = "關閉歌詞選單"
            val p = (8 * dp).toInt(); setPadding(p * 2, p, p, p)
            setOnClickListener { closePicker() }
        })
        picker.addView(head)
        pickerList.orientation = LinearLayout.VERTICAL
        // 清單太長時限制高度、可捲動，懸浮窗才不會蓋滿整個畫面；捲動時重新計時收合
        val scroll = object : ScrollView(ctx) {
            override fun onMeasure(w: Int, h: Int) {
                val max = minOf((230 * dp).toInt(), (ctx.resources.displayMetrics.heightPixels * 0.45f).toInt())
                super.onMeasure(w, View.MeasureSpec.makeMeasureSpec(max, View.MeasureSpec.AT_MOST))
            }

            override fun onScrollChanged(l: Int, t: Int, ol: Int, ot: Int) {
                super.onScrollChanged(l, t, ol, ot)
                bumpPicker()
            }
        }
        scroll.addView(pickerList)
        picker.addView(scroll)
        root.addView(picker)
    }

    private fun bumpPicker() {
        main.removeCallbacks(hidePicker)
        if (picker.visibility == View.VISIBLE) main.postDelayed(hidePicker, 20_000)
    }

    private fun openPicker() {
        if (svc.title.isBlank()) return
        setControlsVisible(false)
        pickerSong = svc.songKey
        pickerList.removeAllViews()
        pickerTitle.text = "搜尋歌詞版本中…"
        picker.visibility = View.VISIBLE
        bumpPicker()
        svc.findCandidates { list ->
            if (picker.visibility == View.VISIBLE && pickerSong == svc.songKey) { fillPicker(list); bumpPicker() }
        }
    }

    private fun closePicker() {
        main.removeCallbacks(hidePicker)
        if (picker.visibility == View.GONE) return
        picker.visibility = View.GONE
        pickerList.removeAllViews()
    }

    private fun showPickerTitle() {
        val kind = when {
            svc.lines.isEmpty() -> ""
            svc.lines.any { it.words.isNotEmpty() } -> "　目前：逐字"
            else -> "　目前：逐行（字不會跳動）"
        }
        pickerTitle.text = "選擇歌詞" + (if (svc.durationMs > 0) "　歌曲 ${fmt(svc.durationMs)}" else "") + kind
    }

    private fun fillPicker(list: List<Candidate>) {
        pickerList.removeAllViews()
        if (list.isEmpty()) { pickerTitle.text = "找不到其他歌詞"; return }
        showPickerTitle()
        val c = svc.cfg
        val rows = ArrayList<TextView>()
        fun mark() = list.forEachIndexed { i, cand ->
            val on = svc.isCurrentCandidate(cand)
            rows[i].text = (if (on) "✓ " else "${i + 1}. ") + cand.label + (if (cand.durationMs > 0) "　${fmt(cand.durationMs)}" else "")
            rows[i].setTextColor(Config.opaque(if (on) c.hlColor else c.textColor))
        }
        for (cand in list) {
            val tv = TextView(ctx).apply {
                textSize = 14f
                maxLines = 2; ellipsize = TextUtils.TruncateAt.END
                minHeight = (42 * dp).toInt(); gravity = Gravity.CENTER_VERTICAL
                setPadding((4 * dp).toInt(), (4 * dp).toInt(), (4 * dp).toInt(), (4 * dp).toInt())
                setOnClickListener {
                    bumpPicker()
                    pickerTitle.text = "下載中…"
                    // 套用後選單留著，不合適可以馬上再點別的
                    svc.useCandidate(cand) { ok ->
                        if (picker.visibility != View.VISIBLE || pickerSong != svc.songKey) return@useCandidate
                        if (ok) { mark(); showPickerTitle() } else pickerTitle.text = "這個版本下載失敗，請選別的"
                        bumpPicker()
                    }
                }
            }
            rows += tv
            pickerList.addView(tv)
        }
        mark()
    }

    private fun bump() {
        main.removeCallbacks(hideControls)
        if (controls.visibility == View.VISIBLE) main.postDelayed(hideControls, 6000)
        render()
    }

    private fun setControlsVisible(show: Boolean) {
        if (show && svc.cfg.locked) return
        if (show) closePicker()
        controls.visibility = if (show) View.VISIBLE else View.GONE
        bump()
    }

    fun applySettings() {
        val c = svc.cfg
        val bg = GradientDrawable()
        bg.cornerRadius = 14 * dp
        bg.setColor(Config.argb(c.bgColor, c.bgAlpha))
        root.background = bg

        val size = c.textSize.toFloat()
        line1.textSize = size
        line2.textSize = size * 0.82f
        line2.setTextColor(Config.opaque(c.textColor))
        val shadowColor = 0xAA000000.toInt()
        for (tv in listOf(line1, line2)) {
            if (c.shadow) tv.setShadowLayer(4f, 0f, 1.5f, shadowColor) else tv.setShadowLayer(0f, 0f, 0f, 0)
        }
        val ctl = Config.opaque(c.textColor)
        timeText.setTextColor(ctl)
        pickerTitle.setTextColor(ctl)
        ((picker.getChildAt(0) as LinearLayout).getChildAt(1) as TextView).setTextColor(ctl)
        for (row in listOf(btnRow, btnRow2))
            for (i in 0 until row.childCount) (row.getChildAt(i) as TextView).setTextColor(ctl)

        val dm = ctx.resources.displayMetrics
        params.width = (dm.widthPixels * c.widthPct / 100f).toInt()
        params.x = if (c.posX >= 0) c.posX else (dm.widthPixels - params.width) / 2
        params.y = if (c.posY >= 0) c.posY else (120 * dp).toInt()

        if (c.locked) {
            params.flags = params.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
            // Android 12+：不吃觸控的覆蓋窗，透明度須 ≤ 0.8 觸控才會穿透到下層
            params.alpha = 0.8f
            controls.visibility = View.GONE
            closePicker()
        } else {
            params.flags = params.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
            params.alpha = 1f
        }
        if (attached) {
            try {
                wm.updateViewLayout(root, params)
            } catch (_: Exception) {
            }
        }
    }

    /** 懸浮練唱開著、收音也開著，但麥克風服務不在跑（被系統回收、背景不准重開、讀取出錯）的起始時間 */
    private var micDeadSince = 0L
    private var micHintShown = false

    /** 先試著直接重開；系統不准從背景開麥克風時，打開 App 首頁（它一回到前景就會重開） */
    private fun restartMic() {
        micDeadSince = 0L
        val perm = ctx.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED
        if (perm) try { FloatPitch.start(ctx) } catch (_: Exception) { }
        main.postDelayed({
            if (FloatPitch.enabled(ctx) && FloatPitch.micOn(ctx) && !FloatPitch.micRunning) {
                android.widget.Toast.makeText(ctx,
                    if (perm) "系統不允許從背景重開麥克風，開一下 App 就會恢復，再切回來即可" else "需要麥克風權限，請在 App 裡允許",
                    android.widget.Toast.LENGTH_LONG).show()
                try {
                    ctx.startActivity(android.content.Intent(ctx, MainActivity::class.java).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
                } catch (_: Exception) { }
            }
        }, 1500)
    }

    /** 懸浮窗上切換懸浮練唱；系統不允許從背景開麥克風時，改開 App 首頁讓你打開 */
    private fun togglePractice() {
        val on = !FloatPitch.enabled(ctx)
        Prefs.get(ctx).edit().putBoolean(FloatPitch.PREF, on).apply()
        if (!on) { FloatPitch.stop(ctx); render(); return }
        val ok = !FloatPitch.micOn(ctx) || ctx.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED &&
            try { FloatPitch.start(ctx); true } catch (_: Exception) { false }
        if (!ok) {
            android.widget.Toast.makeText(ctx, "請在 App 首頁打開「懸浮練唱」（需要麥克風權限）", android.widget.Toast.LENGTH_LONG).show()
            try {
                ctx.startActivity(android.content.Intent(ctx, MainActivity::class.java).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (_: Exception) { }
        }
        render()
    }

    fun render() {
        val visible = svc.shouldShowOverlay() && Settings.canDrawOverlays(ctx)
        // 「願」按鈕獨立：懸浮歌詞隱藏時仍保留，只要有偵測到歌、按鈕開關開著就顯示
        showWishBtn(Prefs.get(ctx).getBoolean(Prefs.WISH_BTN, true) && svc.title.isNotBlank() && Settings.canDrawOverlays(ctx))
        if (!visible) {
            closePicker()
            detach(); return
        }
        if (picker.visibility == View.VISIBLE && pickerSong != svc.songKey) closePicker()   // 換歌了，舊選單不能再點
        attach()
        // 懸浮練唱：有勾選、這首有音準線才顯示
        // 勾了懸浮練唱就顯示；這首沒有音準線時只畫你的音高
        val showPitch = FloatPitch.enabled(ctx)
        if (showPitch) {
            if (pitch.notes !== FloatPitch.notes) { pitch.notes = FloatPitch.notes; pitch.scorer = FloatPitch.scorer; pitch.clearPoints() }
            pitch.timeMs = svc.position() - svc.notesOffset()
        }
        // 收音停了超過 3 秒（剛開始的幾百毫秒不算）就在音準線上提示
        val dead = showPitch && svc.isPlaying() && FloatPitch.micOn(ctx) && !FloatPitch.micRunning
        val now = android.os.SystemClock.elapsedRealtime()
        if (!dead) micDeadSince = 0L else if (micDeadSince == 0L) micDeadSince = now
        micHintShown = dead && micDeadSince != 0L && now - micDeadSince > 3000
        pitch.hint = if (!micHintShown) (if (showPitch && FloatPitch.notes.isEmpty() && FloatPitch.status.isNotEmpty()) FloatPitch.status else null)
            else if (svc.cfg.locked) "收音已停止：從通知列解鎖後，點懸浮窗恢復"
            else "收音已停止，點一下懸浮窗恢復"
        val pv = if (showPitch) View.VISIBLE else View.GONE
        if (pitch.visibility != pv) pitch.visibility = pv
        val d = svc.currentDisplay()
        val c = svc.cfg
        val hl = Config.opaque(c.hlColor)
        val base = Config.opaque(c.textColor)
        val cur = d.current
        if (cur != null && cur.words.isNotEmpty() && c.wordMode) {
            line1.setTextColor(base)
            line1.showLine(cur, 0, d.pos, hl, base, c.wordPop, svc.isPlaying())
        } else {
            line1.setTextColor(hl)
            line1.showPlain(d.line1)
        }
        val b = d.line2
        if (line2.text.toString() != b) line2.text = b
        line2.visibility = if (b.isEmpty()) View.GONE else View.VISIBLE

        if (controls.visibility == View.VISIBLE) {
            val dur = svc.durationMs
            val pos = svc.position()
            seek.max = maxOf(1, (dur / 1000).toInt())
            seek.isEnabled = svc.canSeek || dur > 0
            if (!userSeeking) {
                seek.progress = (pos / 1000).toInt()
                val off = svc.offset()
                val offTxt = when {
                    off > 0 -> "  詞提早${"%.1f".format(off / 1000f)}s"
                    off < 0 -> "  詞延後${"%.1f".format(-off / 1000f)}s"
                    else -> ""
                }
                timeText.text = " ${fmt(pos)} / ${fmt(dur)}$offTxt"
            }
            btnPlay.showPlaybackState(svc.isPlaying())
        }
    }

    private fun attach() {
        if (attached) return
        try {
            wm.addView(root, params)
            attached = true
        } catch (_: Exception) {
        }
    }

    private fun detach() {
        if (!attached) return
        try {
            wm.removeView(root)
        } catch (_: Exception) {
        }
        attached = false
    }

    fun destroy() {
        main.removeCallbacks(hideControls)
        main.removeCallbacks(hidePicker)
        showWishBtn(false)
        showTrash(false)
        detach()
    }

    private fun fmt(ms: Long): String {
        val s = (ms / 1000).coerceAtLeast(0)
        return "%d:%02d".format(s / 60, s % 60)
    }
}

package com.tim.karaoke

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast

@SuppressLint("SetTextI18n", "UseSwitchCompatOrMaterialCode")
class FloatActivity : Activity() {

    private lateinit var cfg: Config
    private val h = Handler(Looper.getMainLooper())
    private val dp by lazy { resources.displayMetrics.density }

    private lateinit var stNotif: TextView
    private lateinit var stOverlay: TextView
    private lateinit var stPost: TextView
    private lateinit var stBattery: TextView
    private lateinit var nowPlaying: TextView

    private val bgPalette = intArrayOf(
        0x000000, 0x1C1C1E, 0x263238, 0x1A237E, 0x311B92, 0x004D40, 0x3E2723, 0x880E4F, 0xFFFFFF
    )
    private val textPalette = intArrayOf(
        0xFFFFFF, 0xFFD54F, 0xFFAB40, 0x80DEEA, 0x81C784, 0xF48FB1, 0xB39DDB, 0x90CAF9, 0x000000
    )

    private val refresh = object : Runnable {
        override fun run() {
            updateStatus()
            h.postDelayed(this, 1000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        cfg = Config(Prefs.get(this))
        actionBar?.hide()   // 用自己的標題＋分頁列，不要系統標題列
        val ui = buildUi()
        // Android 15+ 預設內容延伸到狀態列底下 → 依系統列高度留白
        ui.setOnApplyWindowInsetsListener { v, insets ->
            if (Build.VERSION.SDK_INT >= 30) {
                val b = insets.getInsets(android.view.WindowInsets.Type.systemBars() or android.view.WindowInsets.Type.ime())
                v.setPadding(b.left, b.top, b.right, b.bottom)
            } else {
                @Suppress("DEPRECATION")
                v.setPadding(insets.systemWindowInsetLeft, insets.systemWindowInsetTop, insets.systemWindowInsetRight, insets.systemWindowInsetBottom)
            }
            insets
        }
        setContentView(ui)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 7 && grantResults.firstOrNull() == android.content.pm.PackageManager.PERMISSION_GRANTED) FloatPitch.start(this)
    }

    override fun onResume() {
        super.onResume()
        // 勾著懸浮練唱但服務沒在跑（例如重開機後）→ 從這裡重新啟動（背景麥克風只能從前景畫面啟動）
        if (FloatPitch.enabled(this)) FloatPitch.start(this)
        if (notifGranted()) {
            try {
                NotificationListenerService.requestRebind(ComponentName(this, LyricListenerService::class.java))
            } catch (_: Exception) {
            }
        }
        h.post(refresh)
        if (this::appBox.isInitialized) buildAppList()
    }

    override fun onPause() {
        h.removeCallbacks(refresh)
        super.onPause()
    }

    // ================= permissions =================

    private fun notifGranted(): Boolean {
        val nm = getSystemService(NotificationManager::class.java)
        return nm.isNotificationListenerAccessGranted(ComponentName(this, LyricListenerService::class.java))
    }

    private fun postGranted() = Build.VERSION.SDK_INT < 33 ||
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    private fun batteryOk() = getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)

    private fun openNotifAccess() {
        val cn = ComponentName(this, LyricListenerService::class.java)
        val i = if (Build.VERSION.SDK_INT >= 30) {
            Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
                .putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, cn.flattenToString())
        } else Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
        try {
            startActivity(i)
        } catch (_: Exception) {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }
    }

    @SuppressLint("BatteryLife")
    private fun openBattery() {
        try {
            startActivity(
                Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName"))
            )
        } catch (_: Exception) {
            startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        }
    }

    private fun updateStatus() {
        fun mark(ok: Boolean) = if (ok) "✅ 已允許" else "❌ 未允許"
        stNotif.text = "通知存取（讀取播放中歌曲）：${mark(notifGranted())}"
        stOverlay.text = "顯示在其他應用程式上層：${mark(Settings.canDrawOverlays(this))}"
        stPost.text = "通知（鎖定時用來解鎖）：${mark(postGranted())}"
        stBattery.text = "不受電池最佳化限制：${mark(batteryOk())}"
        val missing = buildList {
            if (!notifGranted()) add("通知存取")
            if (!Settings.canDrawOverlays(this@FloatActivity)) add("上層顯示")
            if (!postGranted()) add("通知")
            if (!batteryOk()) add("電池不受限")
        }
        permWarn.visibility = if (missing.isEmpty()) View.GONE else View.VISIBLE
        permWarn.text = "⚠ 尚未允許：${missing.joinToString("、")}　→ 點這裡到「設定」"

        val s = LyricListenerService.instance
        nowPlaying.text = when {
            s == null -> "服務未啟動：請到「設定」分頁開啟「通知存取」。"
            s.title.isBlank() -> "服務運作中，目前沒有偵測到播放中的歌曲。" +
                    (if (s.lastEvent.isNotEmpty()) "\n最近事件：${s.lastEvent}" else "")
            else -> buildString {
                append("🎵 ${s.displayTitle()}\n")
                append("播放器：${s.playerPackage}\n")
                append("歌詞來源：${s.source.ifEmpty { s.statusText.ifEmpty { "—" } }}\n")
                append("播放器支援調進度：${if (s.canSeek) "是" else "否／未知"}")
                if (s.lastEvent.isNotEmpty()) append("\n最近事件：${s.lastEvent}")
            }
        }
    }

    // ================= UI =================

    // ================= 分頁 =================

    private val tabTitles = listOf("首頁", "外觀", "歌詞", "設定")
    private val tabViews = ArrayList<TextView>()
    private val tabLines = ArrayList<View>()
    private val pages = ArrayList<View>()
    private var curTab = 0
    private lateinit var permWarn: TextView
    private lateinit var preview: LinearLayout
    private lateinit var pv1: TextView
    private lateinit var pv2: TextView

    private val prefListener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
        if (this::preview.isInitialized) updatePreview()
    }

    private fun page(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        val p = (16 * dp).toInt()
        setPadding(p, (4 * dp).toInt(), p, p * 3)
    }

    private fun buildUi(): View {
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val headerBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val p = (16 * dp).toInt()
            setPadding(p, p, p, 0)
        }
        headerBox.addView(header("動態歌詞"))
        // 分頁列
        val bar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        tabTitles.forEachIndexed { i, t ->
            val tv = TextView(this).apply {
                text = t
                textSize = 16f
                gravity = Gravity.CENTER
                val p = (10 * dp).toInt()
                setPadding(0, p, 0, p)
                setOnClickListener { selectTab(i) }
            }
            val line = View(this).apply { setBackgroundColor(0xFF2196F3.toInt()) }
            val cell = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            cell.addView(tv)
            cell.addView(line, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (3 * dp).toInt()))
            tabViews += tv
            tabLines += line
            bar.addView(cell, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
        headerBox.addView(bar)
        root.addView(headerBox)

        val frame = android.widget.FrameLayout(this)
        root.addView(frame, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        for (content in listOf(buildHome(), buildLook(), buildLyrics(), buildSettings())) {
            val sv = ScrollView(this)
            sv.addView(content)
            sv.visibility = View.GONE
            frame.addView(sv)
            pages += sv
        }
        selectTab(curTab)
        cfg.sp.registerOnSharedPreferenceChangeListener(prefListener)
        updatePreview()
        return root
    }

    private fun selectTab(i: Int) {
        curTab = i
        pages.forEachIndexed { k, v -> v.visibility = if (k == i) View.VISIBLE else View.GONE }
        tabViews.forEachIndexed { k, tv ->
            val on = k == i
            tv.alpha = if (on) 1f else 0.55f
            tv.setTypeface(null, if (on) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
            tabLines[k].visibility = if (on) View.VISIBLE else View.INVISIBLE
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt("tab", curTab)
    }

    override fun onRestoreInstanceState(state: Bundle) {
        super.onRestoreInstanceState(state)
        selectTab(state.getInt("tab", 0))
    }

    override fun onDestroy() {
        cfg.sp.unregisterOnSharedPreferenceChangeListener(prefListener)
        super.onDestroy()
    }

    // ---- 1. 首頁 ----
    private fun buildHome(): View {
        val col = page()
        nowPlaying = TextView(this).apply { textSize = 15f; setPadding(0, 0, 0, (8 * dp).toInt()) }
        col.addView(card(nowPlaying))
        permWarn = TextView(this).apply {
            textSize = 14f
            setTextColor(0xFFE53935.toInt())
            setPadding(0, (10 * dp).toInt(), 0, (4 * dp).toInt())
            setOnClickListener { selectTab(3) }
            visibility = View.GONE
        }
        col.addView(permWarn)
        col.addView(section("懸浮歌詞"))
        col.addView(switch("顯示懸浮歌詞", Prefs.OVERLAY, false))
        col.addView(switch("鎖定（觸控穿透，從通知列解鎖）", Prefs.LOCKED, false))
        col.addView(switch("「願」按鈕：獨立的小圓鈕，聽到喜歡的歌按一下許願（可拖曳；拖到下方中間的 ✕ 就關閉，在這裡再打開）", Prefs.WISH_BTN, true))
        col.addView(Switch(this).apply {
            text = "懸浮練唱：懸浮窗上方顯示迷你音準線"
            isChecked = FloatPitch.enabled(this@FloatActivity)
            setOnCheckedChangeListener { _, on ->
                cfg.sp.edit().putBoolean(FloatPitch.PREF, on).apply()
                if (on) {
                    if (FloatPitch.micOn(this@FloatActivity) && checkSelfPermission(Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED)
                        requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 7)
                    else FloatPitch.start(this@FloatActivity)
                } else FloatPitch.stop(this@FloatActivity)
            }
        })
        col.addView(Switch(this).apply {
            text = "練唱收音：開麥克風顯示你唱的音高（較耗電）"
            isChecked = FloatPitch.micOn(this@FloatActivity)
            setOnCheckedChangeListener { _, on ->
                if (on && FloatPitch.enabled(this@FloatActivity) &&
                    checkSelfPermission(Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                    Prefs.get(this@FloatActivity).edit().putBoolean(FloatPitch.MIC_PREF, true).apply()
                    requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 7)
                } else FloatPitch.setMic(this@FloatActivity, on)
            }
        })
        col.addView(hint("只有學過旋律（或從共享歌庫下載）的歌才會顯示音準線。關掉「練唱收音」就只看音準線、不開麥克風、不評分（跟唱畫面、伴奏練唱也一樣）。收音開著時通知列會常駐「懸浮練唱中」。"))
        col.addView(section("目前歌曲"))
        col.addView(button("跟唱／整首歌詞（點任一句跳到該處播放）") {
            startActivity(Intent(this, CompanionActivity::class.java))
        })
        col.addView(button("換一個歌詞版本") {
            pickLyrics()
        })
        col.addView(button("重新從網路抓取") {
            val s = LyricListenerService.instance
            if (s == null) toast("服務未啟動") else {
                s.clearCacheForCurrent(); s.loadLyrics(forceNetwork = true)
            }
        })
        col.addView(hint("懸浮窗操作：點一下展開控制列（進度條、⏮上一首、⏯、⏭下一首、歌詞提早/延後、換詞（列出全部版本直接點選）、🔒鎖定、隱藏、跟唱、⚙回到這裡）；按住拖曳可移動位置。懸浮窗上的歌詞不能點跳轉，避免誤觸。\n" +
                "歌詞提早/延後跟跟唱畫面的「對齊工具」是同一個設定。\n" +
                "「隱藏」只收起歌詞、音樂照常播放；要再顯示，從通知列按「顯示」或打開上面的開關。"))
        return col
    }

    /** 列出全部歌詞版本直接點選（跟懸浮窗「換詞」、跟唱畫面「換歌詞」一樣） */
    private fun pickLyrics() {
        val s = LyricListenerService.instance ?: return toast("服務未啟動")
        if (s.title.isBlank()) return toast("目前沒有播放歌曲")
        toast("搜尋歌詞中…")
        s.findCandidates { list ->
            if (isFinishing || isDestroyed) return@findCandidates
            if (list.isEmpty()) return@findCandidates toast("找不到其他歌詞")
            val labels = list.mapIndexed { i, c ->
                val len = if (c.durationMs > 0) "　%d:%02d".format(c.durationMs / 60000, c.durationMs / 1000 % 60) else ""
                (if (s.isCurrentCandidate(c)) "✓ " else "${i + 1}. ") + c.label + len
            }
            val song = s.songKey
            android.app.AlertDialog.Builder(this).setTitle("選擇歌詞")
                .setItems(labels.toTypedArray()) { _, i ->
                    if (s.songKey != song) toast("已經換歌了，請重新選擇")
                    else s.useCandidate(list[i]) { ok -> toast(if (ok) "已換成：${list[i].label}" else "這個版本下載失敗，請選別的") }
                }
                .setNegativeButton("取消", null).show()
        }
    }

    // ---- 2. 外觀 ----
    private fun buildLook(): View {
        val col = page()
        col.addView(label("預覽"))
        preview = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val p = (12 * dp).toInt()
            setPadding(p, (8 * dp).toInt(), p, (8 * dp).toInt())
        }
        // 預覽放在棋盤底色上，才看得出透明度
        val previewBg = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val p = (14 * dp).toInt()
            setPadding(p, p, p, p)
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR, intArrayOf(0xFF8E9EAB.toInt(), 0xFF3A4A5A.toInt(), 0xFFEEF2F3.toInt())
            ).apply { cornerRadius = 12 * dp }
        }
        pv1 = TextView(this).apply { gravity = Gravity.CENTER; setTypeface(typeface, android.graphics.Typeface.BOLD) }
        pv2 = TextView(this).apply { gravity = Gravity.CENTER }
        preview.addView(pv1)
        preview.addView(pv2)
        previewBg.addView(preview)
        col.addView(previewBg)

        col.addView(label("背景顏色"))
        col.addView(colorRow(Prefs.BG_COLOR, bgPalette, 0x000000))
        col.addView(slider("背景不透明度", Prefs.BG_ALPHA, 0, 100, 45, "%"))
        col.addView(label("高亮顏色（已唱的字／目前句）"))
        col.addView(colorRow(Prefs.HL_COLOR, textPalette, 0xFFD54F))
        col.addView(label("基本文字顏色（未唱的字／下一句）"))
        col.addView(colorRow(Prefs.TEXT_COLOR, textPalette, 0xFFFFFF))
        col.addView(slider("字體大小", Prefs.TEXT_SIZE, 12, 36, 18, "sp"))
        col.addView(slider("寬度（螢幕寬 %）", Prefs.WIDTH_PCT, 40, 100, 92, "%"))
        col.addView(switch("文字陰影", Prefs.SHADOW, true))
        col.addView(button("位置重設到上方中央") {
            Prefs.get(this).edit().putInt(Prefs.POS_X, -1).putInt(Prefs.POS_Y, -1).apply()
        })
        return col
    }

    /** 預覽：模擬逐字高亮進行到一半的樣子 */
    private fun updatePreview() {
        val c = cfg
        preview.background = GradientDrawable().apply {
            cornerRadius = 14 * dp
            setColor(Config.argb(c.bgColor, c.bgAlpha))
        }
        val hl = Config.opaque(c.hlColor)
        val base = Config.opaque(c.textColor)
        val l1 = "刮風這天我試過握著你手"
        val ss = android.text.SpannableString(l1)
        if (c.wordMode) {
            ss.setSpan(android.text.style.ForegroundColorSpan(hl), 0, 6, 0)
            pv1.setTextColor(base)
        } else pv1.setTextColor(hl)
        pv1.text = ss
        pv2.text = "但偏偏雨漸漸大到我看你不見"
        pv2.setTextColor(base)
        pv1.textSize = c.textSize.toFloat()
        pv2.textSize = c.textSize * 0.82f
        val sc = 0xAA000000.toInt()
        for (tv in listOf(pv1, pv2)) {
            if (c.shadow) tv.setShadowLayer(4f, 0f, 1.5f, sc) else tv.setShadowLayer(0f, 0f, 0f, 0)
        }
    }

    // ---- 3. 歌詞 ----
    private fun buildLyrics(): View {
        val col = page()
        col.addView(section("顯示"))
        col.addView(switch("逐字高亮（卡拉OK效果）", Prefs.WORD_MODE, true))
        col.addView(slider("唱到的字跳動放大（0 關、1 小、2 中、3 大；跟唱畫面共用）", Prefs.WORD_POP, 0, 3, 2, ""))
        col.addView(hint("只有逐字歌詞（多半是酷狗版本）才會跳動；逐行歌詞沒有每個字的時間。"))
        col.addView(switch("歌詞簡體轉繁體（台灣用語，懸浮和練唱共用）", Prefs.S2T, true))
        col.addView(switch("暫停時隱藏", Prefs.HIDE_PAUSED, false))
        col.addView(section("要抓歌詞的 App"))
        col.addView(hint("只有勾選的 App 播放時才會抓歌詞。YouTube（看影片）預設不勾，避免抓到奇怪的歌詞。"))
        appBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(appBox)
        buildAppList()
        col.addView(section("快取"))
        col.addView(button("清除全部歌詞快取") {
            LyricsCache(this).clear(); toast("已清除")
        })
        col.addView(hint(
            "歌詞來源：酷狗歌詞庫（優先，含逐字）→ LRCLIB（逐行）。會用歌曲長度比對版本，抓錯可在首頁按「換一個歌詞版本」。\n" +
                    "請在酷狗設定中關閉「車載／藍牙歌詞」類功能，否則它會把歌詞塞進歌名。\n" +
                    "簡繁轉換字典：OpenCC（Apache-2.0）。"
        ))
        return col
    }

    // ---- 4. 設定 ----
    private fun buildSettings(): View {
        val col = page()
        col.addView(section("權限"))
        stNotif = TextView(this)
        col.addView(permRow(stNotif, "前往設定") { openNotifAccess() })
        stOverlay = TextView(this)
        col.addView(permRow(stOverlay, "前往設定") {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
        })
        stPost = TextView(this)
        col.addView(permRow(stPost, "允許") {
            if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        })
        stBattery = TextView(this)
        col.addView(permRow(stBattery, "前往設定") { openBattery() })
        col.addView(hint(
            "若「通知存取」開關是灰色：進入應用程式資訊 → 右上角 ⋮ → 「允許受限制的設定」，再回來開啟。"
        ))
        col.addView(button("開啟應用程式資訊") {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
        })

        col.addView(section("更新"))
        updateStatus = TextView(this).apply { textSize = 14f }
        updateStatus.text = "目前版本：v0.1.${Updater.currentBuild(this)}"
        col.addView(updateStatus)
        col.addView(button("檢查更新") { checkUpdate(manual = true) })
        val tokenRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val tokenEdit = EditText(this).apply {
            hint = if (Updater.token(this@FloatActivity).isEmpty()) "私人 repo 才需要：貼上 GitHub 金鑰（github_pat_…）" else "金鑰已設定（重新貼上可更換）"
            textSize = 13f
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        tokenRow.addView(tokenEdit, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        tokenRow.addView(Button(this).apply {
            text = "儲存"; isAllCaps = false
            setOnClickListener {
                val t = tokenEdit.text.toString().trim()
                if (t.isEmpty()) toast("請先貼上金鑰") else {
                    Updater.saveToken(this@FloatActivity, t)
                    tokenEdit.setText("")
                    tokenEdit.hint = "金鑰已設定（重新貼上可更換）"
                    toast("已儲存在本機")
                    checkUpdate(manual = true)
                }
            }
        })
        col.addView(tokenRow)
        col.addView(hint("公開 repo 不用金鑰。私人 repo 才需要：金鑰只存在這支手機，建立：github.com/settings/personal-access-tokens/new，Repository 只選本 App 的 repo，Contents 設 Read-only。"))

        col.addView(section("播放器"))
        col.addView(switch("阻止酷狗被清除後自動播放", Prefs.BLOCK_KUGOU_AUTOPLAY, true))

        col.addView(section("診斷"))
        col.addView(hint("事件記錄：記下所有播放器的狀態變化（最多 300 筆），用來找出問題原因。"))
        col.addView(button("複製事件記錄") {
            val s = LyricListenerService.instance
            if (s == null) toast("服務未啟動") else {
                val cm = getSystemService(android.content.ClipboardManager::class.java)
                cm.setPrimaryClip(android.content.ClipData.newPlainText("LyricFloat log", s.eventLogText()))
                toast("已複製，可直接貼給 Claude")
            }
        })
        col.addView(button("清空事件記錄") {
            LyricListenerService.instance?.clearLog(); toast("已清空")
        })
        return col
    }

    private lateinit var appBox: LinearLayout
    private lateinit var updateStatus: TextView
    @Volatile private var checking = false

    private fun checkUpdate(manual: Boolean) {
        if (checking) return
        if (BuildConfig.UPDATE_REPO.isBlank()) {
            if (manual) toast("這個版本沒有設定更新來源")
            return
        }
        checking = true
        val cur = Updater.currentBuild(this)
        if (manual) updateStatus.text = "目前版本：v0.1.$cur｜檢查中…"
        Thread {
            val result = try {
                Result.success(Updater.latest(this))
            } catch (e: Exception) {
                Result.failure(e)
            }
            h.post {
                checking = false
                if (isFinishing) return@post
                result.onFailure {
                    updateStatus.text = "目前版本：v0.1.$cur｜檢查失敗：${it.message}"
                }.onSuccess { rel ->
                    if (rel == null || rel.build <= cur) {
                        updateStatus.text = "目前版本：v0.1.$cur｜已是最新版"
                        if (manual) toast("已是最新版")
                    } else {
                        updateStatus.text = "目前版本：v0.1.$cur｜有新版 v0.1.${rel.build}"
                        askInstall(rel)
                    }
                }
            }
        }.start()
    }

    private fun askInstall(rel: Updater.Release) {
        android.app.AlertDialog.Builder(this)
            .setTitle("有新版本 v0.1.${rel.build}")
            .setMessage(rel.notes.ifBlank { rel.name })
            .setPositiveButton("下載並安裝") { _, _ -> downloadAndInstall(rel) }
            .setNegativeButton("稍後", null)
            .show()
    }

    private fun downloadAndInstall(rel: Updater.Release) {
        if (!packageManager.canRequestPackageInstalls()) {
            toast("請允許「安裝未知應用程式」後，再按一次檢查更新")
            startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")))
            return
        }
        updateStatus.text = "下載中…"
        Thread {
            try {
                val f = Updater.download(this, rel) { p -> h.post { updateStatus.text = "下載中… $p%" } }
                h.post {
                    updateStatus.text = "下載完成，請在系統畫面按「更新」"
                    try {
                        Updater.install(this, f)
                    } catch (e: Exception) {
                        updateStatus.text = "安裝失敗：${e.message}"
                    }
                }
            } catch (e: Exception) {
                h.post { updateStatus.text = "下載失敗：${e.message}" }
            }
        }.start()
    }

    /** 常見音樂 App ＋ 曾經在手機上出現過播放控制的其他 App */
    private fun buildAppList() {
        appBox.removeAllViews()
        val pm = packageManager
        val rows = LinkedHashMap<String, String>()
        for ((pkg, name) in MusicApps.known) rows[pkg] = name
        for (pkg in cfg.seenPkgs.sorted()) {
            if (MusicApps.known.keys.any { pkg == it || pkg.startsWith("$it.") }) continue
            val label = try {
                pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
            } catch (_: Exception) {
                pkg
            }
            rows[pkg] = "$label（偵測到）"
        }
        for ((pkg, name) in rows) {
            appBox.addView(android.widget.CheckBox(this).apply {
                text = name
                textSize = 15f
                isChecked = cfg.allowedPkgs.contains(pkg)
                setOnCheckedChangeListener { _, on -> cfg.setAllowed(pkg, on) }
            })
        }
    }

    private fun header(t: String) = TextView(this).apply {
        text = t; textSize = 24f; setPadding(0, 0, 0, (12 * dp).toInt())
    }

    private fun section(t: String) = TextView(this).apply {
        text = t; textSize = 18f
        setTypeface(typeface, android.graphics.Typeface.BOLD)
        setPadding(0, (20 * dp).toInt(), 0, (6 * dp).toInt())
    }

    private fun label(t: String) = TextView(this).apply {
        text = t; textSize = 15f; setPadding(0, (10 * dp).toInt(), 0, (4 * dp).toInt())
    }

    private fun hint(t: String) = TextView(this).apply {
        text = t; textSize = 13f; alpha = 0.75f; setPadding(0, (6 * dp).toInt(), 0, (6 * dp).toInt())
    }

    private fun card(v: View) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        val p = (12 * dp).toInt()
        setPadding(p, p, p, p / 2)
        background = GradientDrawable().apply {
            cornerRadius = 12 * dp; setColor(0x22888888)
        }
        addView(v)
    }

    private fun button(t: String, onClick: () -> Unit) = Button(this).apply {
        text = t; isAllCaps = false; setOnClickListener { onClick() }
    }

    private fun permRow(status: TextView, btnText: String, onClick: () -> Unit) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        status.textSize = 14f
        addView(status, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        addView(Button(this@FloatActivity).apply {
            text = btnText; isAllCaps = false; setOnClickListener { onClick() }
        })
    }

    private fun switch(t: String, key: String, def: Boolean) = Switch(this).apply {
        text = t
        textSize = 15f
        isChecked = cfg.sp.getBoolean(key, def)
        setPadding(0, (6 * dp).toInt(), 0, (6 * dp).toInt())
        setOnCheckedChangeListener { _, c -> cfg.sp.edit().putBoolean(key, c).apply() }
    }

    private fun slider(t: String, key: String, min: Int, max: Int, def: Int, unit: String): View {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val lbl = TextView(this).apply { textSize = 15f; setPadding(0, (10 * dp).toInt(), 0, 0) }
        val cur = cfg.sp.getInt(key, def)
        lbl.text = "$t：$cur$unit"
        val sb = SeekBar(this).apply {
            this.max = max - min
            progress = cur - min
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar, p: Int, fromUser: Boolean) {
                    val v = p + min
                    lbl.text = "$t：$v$unit"
                    if (fromUser) cfg.sp.edit().putInt(key, v).apply()
                }

                override fun onStartTrackingTouch(s: SeekBar) {}
                override fun onStopTrackingTouch(s: SeekBar) {}
            })
        }
        box.addView(lbl)
        box.addView(sb)
        return box
    }

    private fun colorRow(key: String, palette: IntArray, def: Int): View {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val hsv = HorizontalScrollView(this)
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val size = (36 * dp).toInt()
        val swatches = ArrayList<Pair<View, Int>>()
        val hex = EditText(this).apply {
            hint = "#RRGGBB"
            textSize = 14f
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS
            setText("#%06X".format(cfg.sp.getInt(key, def) and 0xFFFFFF))
        }

        fun refreshSel() {
            val cur = cfg.sp.getInt(key, def) and 0xFFFFFF
            for ((v, c) in swatches) {
                (v.background as GradientDrawable).setStroke(
                    (if (c == cur) 3 else 1) * dp.toInt(),
                    if (c == cur) 0xFF2196F3.toInt() else 0x66888888
                )
            }
        }

        for (c in palette) {
            val v = View(this)
            v.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Config.opaque(c))
            }
            val lp = LinearLayout.LayoutParams(size, size)
            lp.marginEnd = (10 * dp).toInt()
            row.addView(v, lp)
            swatches += v to c
            v.setOnClickListener {
                cfg.sp.edit().putInt(key, c).apply()
                hex.setText("#%06X".format(c))
                refreshSel()
            }
        }
        hsv.addView(row)
        box.addView(hsv)

        val hexRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        hexRow.addView(hex, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        hexRow.addView(Button(this).apply {
            text = "套用自訂色"; isAllCaps = false
            setOnClickListener {
                val c = parseHex(hex.text.toString())
                if (c == null) toast("格式：#RRGGBB") else {
                    cfg.sp.edit().putInt(key, c).apply(); refreshSel()
                }
            }
        })
        box.addView(hexRow)
        refreshSel()
        return box
    }

    private fun parseHex(s: String): Int? = try {
        val t = s.trim().removePrefix("#")
        if (t.length != 6) null else (Color.parseColor("#$t") and 0xFFFFFF)
    } catch (_: Exception) {
        null
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()
}

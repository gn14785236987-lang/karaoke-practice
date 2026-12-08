package com.tim.karaoke

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast

/** 首頁：只有「練歌」和「動態歌詞」兩個功能（舊的伴奏匯入已移除） */
class MainActivity : Activity() {
    private lateinit var status: TextView
    private lateinit var overlaySw: Switch

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val d = resources.displayMetrics.density
        val pad = (16 * d).toInt()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }
        // 標題列：App 名稱＋？說明＋⚙ 動態歌詞設定
        root.addView(LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(TextView(this@MainActivity).apply { text = getString(R.string.app_name); textSize = 22f },
                LinearLayout.LayoutParams(0, -2, 1f))
            addView(iconBtn("？") { Guide.show(this@MainActivity) })
            addView(iconBtn("⚙") { startActivity(Intent(this@MainActivity, FloatActivity::class.java)) })
        })

        root.addView(Button(this).apply {
            text = "🎤 開始練唱"; textSize = 22f
            minHeight = (120 * d).toInt()
            setOnClickListener { startActivity(Intent(this@MainActivity, CompanionActivity::class.java)) }
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = pad * 2 })

        overlaySw = Switch(this).apply {
            text = "懸浮歌詞"; textSize = 18f
            setPadding(0, pad * 2, 0, 0)
            setOnCheckedChangeListener { _, on ->
                if (on && !Settings.canDrawOverlays(this@MainActivity)) {
                    toast("請先允許「顯示在其他應用程式上層」")
                    startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
                }
                Prefs.get(this@MainActivity).edit().putBoolean(Prefs.OVERLAY, on).apply()
            }
        }
        root.addView(overlaySw)

        status = TextView(this).apply { textSize = 14f; setPadding(0, pad, 0, 0); setTextColor(0xFFFFAB40.toInt()) }
        root.addView(status)
        root.addView(TextView(this).apply {
            text = "v0.1.${Updater.currentBuild(this@MainActivity)}"
            textSize = 11f; alpha = 0.5f; setPadding(0, pad * 3, 0, 0)
            setOnClickListener { updateDialog() }
        })
        root.avoidSystemBars()
        setContentNoTitle(android.widget.ScrollView(this).apply { addView(root) })
        checkUpdate(manual = false)
    }

    override fun onResume() {
        super.onResume()
        overlaySw.isChecked = Prefs.get(this).getBoolean(Prefs.OVERLAY, false)
        if (FloatPitch.enabled(this)) FloatPitch.start(this)
        val okPerm = MediaState.listenerEnabled(this)
        status.text = if (!okPerm) "⚠ 還沒開權限，點這裡開啟" else ""
        status.setOnClickListener { if (!MediaState.listenerEnabled(this)) startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
        if (Guide.firstTime(this)) Guide.show(this) else Guide.resume(this)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 7 && grantResults.firstOrNull() == android.content.pm.PackageManager.PERMISSION_GRANTED) FloatPitch.start(this)
    }

    private fun iconBtn(t: String, f: () -> Unit) = TextView(this).apply {
        text = t; textSize = 22f
        val p = (10 * resources.displayMetrics.density).toInt()
        setPadding(p, p / 2, p, p / 2)
        setOnClickListener { f() }
    }

    private fun section(t: String) = TextView(this).apply {
        text = t; textSize = 18f; setPadding(0, (20 * resources.displayMetrics.density).toInt(), 0, (6 * resources.displayMetrics.density).toInt())
    }

    private fun note(t: String) = TextView(this).apply { text = t; textSize = 12f; alpha = 0.75f }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

    // ───────── App 內更新（GitHub Releases，private repo 需唯讀金鑰） ─────────
    @Volatile private var checking = false

    private fun updateDialog() {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val p = (16 * resources.displayMetrics.density).toInt()
            setPadding(p, p / 2, p, 0)
        }
        val tokenEdit = EditText(this).apply {
            hint = if (Updater.token(this@MainActivity).isEmpty()) "私人 repo 才需要：貼上 GitHub 金鑰（github_pat_…）" else "金鑰已設定（重新貼上可更換）"
            isSingleLine = true
        }
        box.addView(tokenEdit)
        box.addView(TextView(this).apply {
            textSize = 12f
            text = "公開 repo 不用金鑰。私人 repo 才需要：金鑰只存在這支手機，Repository 只選本 App 的 repo，Contents 設 Read-only。\n建立：github.com/settings/personal-access-tokens/new"
        })
        AlertDialog.Builder(this)
            .setTitle("目前版本 v0.1.${Updater.currentBuild(this)}")
            .setView(box)
            .setPositiveButton("檢查更新") { _, _ ->
                val t = tokenEdit.text.toString().trim()
                if (t.isNotEmpty()) getSharedPreferences("settings", MODE_PRIVATE).edit().putString(Updater.PREF_TOKEN, t).apply()
                checkUpdate(manual = true)
            }
            .setNegativeButton("關閉", null)
            .show()
    }

    private fun checkUpdate(manual: Boolean) {
        if (checking) return
        if (BuildConfig.UPDATE_REPO.isBlank()) {
            if (manual) toast("這個版本沒有設定更新來源")
            return
        }
        checking = true
        val cur = Updater.currentBuild(this)
        if (manual) status.text = "檢查更新中…"
        Thread {
            val result = try { Result.success(Updater.latest(this)) } catch (e: Exception) { Result.failure(e) }
            runOnUiThread {
                checking = false
                if (isFinishing) return@runOnUiThread
                result.onFailure { if (manual) status.text = "檢查更新失敗：${it.message}" }
                result.onSuccess { rel ->
                    if (rel == null || rel.build <= cur) {
                        if (manual) status.text = "已是最新版 v0.1.$cur"
                    } else {
                        AlertDialog.Builder(this)
                            .setTitle("有新版本 v0.1.${rel.build}")
                            .setMessage(rel.notes.ifBlank { rel.name })
                            .setPositiveButton("下載並安裝") { _, _ -> downloadAndInstall(rel) }
                            .setNegativeButton("稍後", null)
                            .show()
                    }
                }
            }
        }.start()
    }

    private fun downloadAndInstall(rel: Updater.Release) {
        if (!packageManager.canRequestPackageInstalls()) {
            toast("請允許「安裝未知應用程式」後，再按一次檢查更新")
            startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")))
            return
        }
        status.text = "下載新版…"
        Thread {
            try {
                val f = Updater.download(this, rel) { p -> runOnUiThread { status.text = "下載新版… $p%" } }
                runOnUiThread {
                    status.text = "下載完成，請在系統畫面按「更新」"
                    try { Updater.install(this, f) } catch (e: Exception) { status.text = "安裝失敗：${e.message}" }
                }
            } catch (e: Exception) {
                runOnUiThread { status.text = "下載失敗：${e.message}" }
            }
        }.start()
    }
}

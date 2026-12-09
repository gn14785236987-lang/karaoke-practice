package com.tim.karaoke

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import android.widget.Toast
import org.json.JSONArray
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * App 內更新：從 GitHub Releases 抓最新 APK，用系統 PackageInstaller 安裝（會跳出系統確認畫面）。
 * 來源 repo 在編譯時決定（BuildConfig.UPDATE_REPO，CI 自動帶 GITHUB_REPOSITORY），不寫死在程式碼。
 * 公開 repo 不需要金鑰；私人 repo 需要使用者自己的唯讀 token，只存在本機 SharedPreferences。
 */
object Updater {
    private val REPO = BuildConfig.UPDATE_REPO
    private val TAG_PREFIX = BuildConfig.UPDATE_TAG_PREFIX   // 正式版 karaoke-build-、內部測試版 karaoke-dev-
    const val PREF_TOKEN = "gh_token"

    class Release(val build: Int, val name: String, val notes: String, val assetApiUrl: String, val size: Long)

    /** 金鑰存在獨立的 secrets.xml（備份規則排除這個檔），舊版存在 settings.xml 的會自動搬過來 */
    private fun secrets(ctx: Context) = ctx.getSharedPreferences("secrets", Context.MODE_PRIVATE)

    fun token(ctx: Context): String {
        val sp = secrets(ctx)
        val old = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE)
        old.getString(PREF_TOKEN, null)?.let { t ->
            if (sp.getString(PREF_TOKEN, null).isNullOrEmpty()) sp.edit().putString(PREF_TOKEN, t).apply()
            old.edit().remove(PREF_TOKEN).apply()
        }
        return sp.getString(PREF_TOKEN, "").orEmpty().trim()
    }

    fun saveToken(ctx: Context, t: String) = secrets(ctx).edit().putString(PREF_TOKEN, t).apply()

    fun currentBuild(ctx: Context): Long = try {
        val pi = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
        // Release tags use the final component of versionName (e.g. 0.1.18).
        pi.versionName.orEmpty().removeSuffix("-dev").substringAfterLast('.').toLongOrNull() ?: 0L   // 測試版是 0.1.N-dev
    } catch (_: Exception) {
        0L
    }

    private fun open(url: String, token: String?, accept: String): HttpURLConnection {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 10000
        c.readTimeout = 30000
        c.instanceFollowRedirects = false
        c.setRequestProperty("Accept", accept)
        c.setRequestProperty("User-Agent", "KaraokePractice-Updater")
        c.setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
        if (!token.isNullOrEmpty()) c.setRequestProperty("Authorization", "Bearer $token")
        return c
    }

    /** 背景執行緒呼叫。回傳最新版本；失敗丟出帶中文訊息的例外 */
    fun latest(ctx: Context): Release? {
        if (REPO.isBlank()) throw IllegalStateException("這個版本沒有設定更新來源")
        val tk = token(ctx)
        val c = open("https://api.github.com/repos/$REPO/releases?per_page=20", tk, "application/vnd.github+json")
        try {
            when (c.responseCode) {
                200 -> {}
                401 -> throw IllegalStateException("金鑰無效或已過期（401）")
                403, 404 -> throw IllegalStateException(
                    if (tk.isEmpty()) "讀不到更新來源（${c.responseCode}）；若是私人 repo 請先貼上 GitHub 金鑰"
                    else "金鑰沒有讀取 $REPO 的權限（${c.responseCode}）"
                )
                else -> throw IllegalStateException("GitHub 回應 ${c.responseCode}")
            }
            val arr = JSONArray(c.inputStream.bufferedReader().use { it.readText() })
            var best: Release? = null
            for (i in 0 until arr.length()) {
                val r = arr.getJSONObject(i)
                val tag = r.optString("tag_name")
                if (!tag.startsWith(TAG_PREFIX) || r.optBoolean("draft")) continue
                val build = tag.removePrefix(TAG_PREFIX).toIntOrNull() ?: continue
                val assets = r.optJSONArray("assets") ?: continue
                for (j in 0 until assets.length()) {
                    val a = assets.getJSONObject(j)
                    if (!a.optString("name").endsWith(".apk")) continue
                    if (best == null || build > best.build) {
                        best = Release(build, r.optString("name"), r.optString("body"), a.optString("url"), a.optLong("size"))
                    }
                }
            }
            return best
        } finally {
            c.disconnect()
        }
    }

    /** 背景執行緒呼叫。下載到 cache，回傳檔案 */
    fun download(ctx: Context, rel: Release, progress: (Int) -> Unit): File {
        val tk = token(ctx)
        // 第一步：GitHub API 回 302 → 已簽名的下載網址（不可再帶 Authorization）
        var c = open(rel.assetApiUrl, tk, "application/octet-stream")
        var code = c.responseCode
        if (code in 300..399) {
            val loc = c.getHeaderField("Location") ?: throw IllegalStateException("下載網址取得失敗")
            c.disconnect()
            c = open(loc, null, "application/octet-stream")
            c.instanceFollowRedirects = true
            code = c.responseCode
        }
        if (code != 200) {
            c.disconnect(); throw IllegalStateException("下載失敗（$code）")
        }
        val dir = File(ctx.cacheDir, "updates").apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() }
        val f = File(dir, "Karaoke-${rel.build}.apk")
        val total = if (c.contentLengthLong > 0) c.contentLengthLong else rel.size
        c.inputStream.use { input ->
            f.outputStream().use { out ->
                val buf = ByteArray(64 * 1024)
                var done = 0L
                var last = -1
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    done += n
                    if (total > 0) {
                        val p = (done * 100 / total).toInt()
                        if (p != last) { last = p; progress(p) }
                    }
                }
            }
        }
        c.disconnect()
        return f
    }

    /** 主執行緒呼叫。交給系統安裝程式（會跳確認畫面） */
    fun install(ctx: Context, apk: File) {
        val pi = ctx.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setAppPackageName(ctx.packageName)
        val id = pi.createSession(params)
        pi.openSession(id).use { s ->
            s.openWrite("update.apk", 0, apk.length()).use { out ->
                apk.inputStream().use { it.copyTo(out) }
                s.fsync(out)
            }
            val intent = Intent(ctx, InstallReceiver::class.java)
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                    (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
            s.commit(PendingIntent.getBroadcast(ctx, 77, intent, flags).intentSender)
        }
    }
}

/** 接收安裝結果：需要使用者確認時，打開系統安裝確認畫面 */
class InstallReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, -999)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return
                confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                try {
                    ctx.startActivity(confirm)
                } catch (_: Exception) {
                }
            }
            PackageInstaller.STATUS_SUCCESS -> {}
            else -> {
                val msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "未知錯誤"
                Toast.makeText(ctx, "更新失敗：$msg", Toast.LENGTH_LONG).show()
            }
        }
    }
}

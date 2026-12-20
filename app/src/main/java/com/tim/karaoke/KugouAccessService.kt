package com.tim.karaoke

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.graphics.Path
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

/**
 * 選用的無障礙服務：只看酷狗（com.kugou.android）的畫面，幫忙打開「伴唱」並把「声伴比例」拉到人聲端。
 * 不讀其他 App、不收集任何資料；使用者要自己到系統「無障礙」設定打開才會生效。
 *
 * 實測（2026-12-09，酷狗 20.8.8，模擬器）：
 * - 播放頁有「伴唱」標籤（content-desc「伴唱」）或按鈕（「关闭伴唱」），點了會開啟伴唱並跳出面板
 * - 面板裡有開關（content-desc「伴唱」，可勾選）和 SeekBar（content-desc「声伴比例」，標示左「人声」、右「伴奏」）
 * - Tim 確認（2026-12-09）：純人聲＝滑桿拖到最左邊（人声端）、藍色那條完全消失；只差一點、還看得到藍色就會收到伴奏聲
 * resource-id 是混淆過的、每版會變，所以只靠文字描述找。酷狗改版可能失效，失效時會在事件記錄寫原因。
 */
class KugouAccessService : AccessibilityService() {

    companion object {
        const val KUGOU = "com.kugou.android"
        /** ensureSingAlong 的訊息以這個開頭＝酷狗跳出「暂无伴唱资源」 */
        const val NO_ACCOMP = "酷狗沒有這首的伴唱資源"
        @Volatile var inst: KugouAccessService? = null

        fun enabled(ctx: Context): Boolean {
            val s = Settings.Secure.getString(ctx.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return false
            return s.split(':').any { it.startsWith(ctx.packageName + "/") && it.endsWith("KugouAccessService") }
        }
    }

    private val h = Handler(Looper.getMainLooper())

    override fun onServiceConnected() { inst = this }
    override fun onDestroy() { if (inst === this) inst = null; super.onDestroy() }
    override fun onUnbind(intent: android.content.Intent?): Boolean { if (inst === this) inst = null; return super.onUnbind(intent) }
    @Volatile private var noAccompAt = 0L

    /** 酷狗的提示（Toast）會以通知事件送來：看到「暂无伴唱资源」就記下時間 */
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event?.eventType != AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED) return
        val t = event.text.joinToString("")
        if (t.contains("暂无伴唱") || t.contains("暫無伴唱") || t.contains("无伴唱资源")) noAccompAt = android.os.SystemClock.elapsedRealtime()
    }
    override fun onInterrupt() { }

    private fun kugouRoot(): AccessibilityNodeInfo? {
        val r = rootInActiveWindow ?: return null
        return if (r.packageName?.toString() == KUGOU) r else null
    }

    private fun all(root: AccessibilityNodeInfo): List<AccessibilityNodeInfo> {
        val out = ArrayList<AccessibilityNodeInfo>()
        val stack = ArrayDeque<AccessibilityNodeInfo>()
        stack.add(root)
        while (stack.isNotEmpty() && out.size < 3000) {
            val n = stack.removeLast()
            out += n
            for (i in 0 until n.childCount) n.getChild(i)?.let { stack.add(it) }
        }
        return out
    }

    private fun desc(n: AccessibilityNodeInfo) = n.contentDescription?.toString() ?: ""

    private fun clickNode(n: AccessibilityNodeInfo): Boolean {
        var p: AccessibilityNodeInfo? = n
        var depth = 0
        while (p != null && depth < 4) {
            if (p.isClickable) return p.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            p = p.parent; depth++
        }
        return false
    }


    /**
     * 酷狗播放頁在前景時呼叫：開伴唱、聲伴比例拖到最左邊（toLeft=true，學旋律用：純人聲）或最右邊，最後關掉面板。
     * 結果（給事件記錄看的一句話）用 done 回傳；一定會回傳一次。
     */
    private val vocalCache = VocalSessionCache<android.media.session.MediaSession.Token>()

    fun clearVocalConfirmation() = vocalCache.clear()

    fun ensureSingAlong(toLeft: Boolean, songAttemptAt: Long, done: (ok: Boolean, msg: String) -> Unit) {
        val token = MediaState.controller?.takeIf { it.packageName == KUGOU }?.sessionToken
        var finished = false
        val finish = { ok: Boolean, msg: String ->
            if (!finished) {
                finished = true
                // 只把讀得到滑桿端點並確實到最左的結果列入快取；舊版無讀值的成功只維持原有流程。
                if (!ok) vocalCache.clear()
                h.post { done(ok, msg) }
            }
            Unit
        }
        startedAt = songAttemptAt
        h.postDelayed({ if (!finished) finish(false, "酷狗伴唱設定逾時") }, 25_000)
        if (noAccompAt > startedAt) {
            finish(false, "$NO_ACCOMP（酷狗提示「暂无伴唱资源」）")
            return
        }
        // 同一 MediaSession 且伴唱仍開著才沿用；重啟或看不到按鈕都重新走面板確認。
        val root = kugouRoot()
        val active = root?.let { all(it).any { n ->
            n.isVisibleToUser && desc(n) == "关闭伴唱"
        } } == true
        if (toLeft && vocalCache.canReuse(token, active)) {
            // 等候無伴唱提示送達；再次確認仍為目標 App 工作階段。
            h.postDelayed({
                if (finished) return@postDelayed
                val same = MediaState.controller?.sessionToken == token
                val stillOn = kugouRoot()?.let { all(it).any { n ->
                    n.isVisibleToUser && desc(n) == "关闭伴唱"
                } } == true
                if (noAccompAt > startedAt) {
                    finish(false, "$NO_ACCOMP（酷狗提示「暂无伴唱资源」）")
                } else if (same && vocalCache.canReuse(token, stillOn)) {
                    finish(true, "沿用本次酷狗工作階段已確認的純人聲（伴唱仍開啟）")
                } else {
                    vocalCache.clear()
                    openPanel(0, toLeft, finish)
                }
            }, 700)
            return
        }
        vocalCache.clear()
        openPanel(0, toLeft, finish)
    }

    private var startedAt = 0L

    /**
     * 酷狗跳出購買畫面（實測 2026-12-09：數位專輯歌曲會跳出「数字专辑歌曲购买后可无限畅享」＋「立即购买」）→ 按返回關掉。
     * 只按返回、絕不點購買。回傳 true＝看到並關掉了。
     */
    fun dismissPurchase(): Boolean {
        // 購買畫面可能是另一個視窗（對話框），所以所有酷狗視窗都看
        val roots = ArrayList<AccessibilityNodeInfo>()
        try { windows?.forEach { w -> w.root?.let { if (it.packageName?.toString() == KUGOU) roots += it } } } catch (_: Exception) { }
        kugouRoot()?.let { roots += it }
        if (roots.isEmpty()) return false
        val texts = roots.flatMap { all(it) }.map { (it.text?.toString() ?: "") + "|" + desc(it) }
        // 只看購買畫面特有的字，避免把一般頁面的「購買 VIP」橫幅當成購買畫面
        val hit = texts.any { it.contains("购买后可无限畅享") || it.contains("購買後可無限暢享") } ||
            (texts.any { it.contains("立即购买") } && texts.any { it.contains("正在购买") })
        if (hit) performGlobalAction(GLOBAL_ACTION_BACK)
        return hit
    }

    private fun panelSeek(root: AccessibilityNodeInfo) = all(root).firstOrNull { desc(it) == "声伴比例" || desc(it) == "聲伴比例" }

    /**
     * 打開伴唱面板。實測（2026-12-09）：「伴唱」標籤／歌詞頁的「打开伴唱／关闭伴唱」按鈕有時是開關、有時會跳出面板，
     * 所以點完一律檢查面板有沒有出來，沒出來就再點（最多 4 次）；面板出來後以面板裡的開關為準。
     */
    private fun openPanel(tries: Int, toLeft: Boolean, finish: (Boolean, String) -> Unit, clicks: Int = 0) {
        val root = kugouRoot()
        if (root == null) {
            if (tries < 8) h.postDelayed({ openPanel(tries + 1, toLeft, finish, clicks) }, 700)
            else finish(false, "酷狗不在前景，沒辦法設定伴唱")
            return
        }
        if (noAccompAt > startedAt) { finish(false, "$NO_ACCOMP（酷狗提示「暂无伴唱资源」）"); return }
        if (panelSeek(root) != null) { h.postDelayed({ setPanel(toLeft, finish, clicks) }, 300); return }
        val nodes = all(root)
        // 優先用歌詞頁的按鈕（描述會寫「打开伴唱／关闭伴唱」），其次是封面頁的「伴唱」標籤
        val btn = nodes.firstOrNull { (desc(it) == "关闭伴唱" || desc(it) == "打开伴唱" || desc(it) == "开启伴唱") && it.isVisibleToUser }
            ?: nodes.firstOrNull { desc(it) == "伴唱" && it.isClickable && it.isVisibleToUser }
        if (btn == null) {
            if (tries < 8) h.postDelayed({ openPanel(tries + 1, toLeft, finish, clicks) }, 700)
            else finish(false, "酷狗播放頁找不到「伴唱」按鈕（可能不是播放頁、這首沒有伴唱資源，或酷狗改版）")
            return
        }
        if (clicks >= 4) { finish(false, "點了 4 次「伴唱」都沒出現聲伴比例面板（最後狀態：${desc(btn)}）"); return }
        clickNode(btn)
        h.postDelayed({ openPanel(tries, toLeft, finish, clicks + 1) }, 1500)
    }

    private fun setPanel(toLeft: Boolean, finish: (Boolean, String) -> Unit, clicks: Int) {
        val root = kugouRoot()
        val seek = root?.let { panelSeek(it) }
        if (root == null || seek == null) { openPanel(0, toLeft, finish, clicks); return }
        val sw = all(root).firstOrNull { it.isCheckable && desc(it).contains("伴唱") }
        var swMsg = "伴唱開關找不到"
        if (sw != null) {
            swMsg = if (sw.isChecked) "伴唱已開" else { clickNode(sw); "已打開伴唱" }
        }
        val tokenBefore = MediaState.controller?.takeIf { it.packageName == KUGOU }?.sessionToken
        val ri = seek.rangeInfo
        val before = ri?.current
        // 實測：這個滑桿不接受無障礙的「設定數值」，用點的又會點到右下角浮著的廣告紅包 →
        // 改用拖曳：從滑桿中間按下，一路拖過目標端（拖到最左邊時藍色會完全消失）
        dragTo(seek, toLeft)
        h.postDelayed({
            val currentRoot = kugouRoot()
            val after = currentRoot?.let { panelSeek(it) }?.rangeInfo
            val confirmedOn = currentRoot?.let { all(it).any { n -> n.isCheckable && n.isChecked && desc(n).contains("伴唱") } } == true
            val range = if (ri != null) "（範圍 ${ri.min}～${ri.max}）" else "（讀不到滑桿數值）"
            val ok = after != null && after.current == (if (toLeft) after.min else after.max)
            val msg = "$swMsg，声伴比例 ${before ?: "?"}→${after?.current ?: "?"}$range" + if (toLeft) "，目標最左邊（純人聲）" else "，目標最右邊"
            performGlobalAction(GLOBAL_ACTION_BACK)      // 關掉面板
            if (noAccompAt > startedAt) {
                vocalCache.clear()
                finish(false, "$NO_ACCOMP（酷狗提示「暂无伴唱资源」）")
                return@postDelayed
            }
            val tokenAfter = MediaState.controller?.takeIf { it.packageName == KUGOU }?.sessionToken
            if (toLeft && ok && confirmedOn && tokenBefore != null && tokenBefore == tokenAfter)
                vocalCache.remember(tokenAfter)
            else vocalCache.clear()
            finish(ok || ri == null, msg)
        }, 1500)
    }

    private fun dragTo(seek: AccessibilityNodeInfo, toLeft: Boolean) {
        val b = Rect(); seek.getBoundsInScreen(b)
        val y = b.exactCenterY()
        // 往左：從中間拖到超過左端一點（確保到底）；往右：從左端拖到右端（避開右下角的廣告紅包）
        val (x0, x1) = if (toLeft) b.exactCenterX() to maxOf(0f, b.left - 20f) else (b.left + 6f) to (b.right - 2f)
        val path = Path().apply { moveTo(x0, y); lineTo(x1, y) }
        dispatchGesture(GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 600)).build(), null, null)
    }
}

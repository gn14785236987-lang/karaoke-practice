package com.tim.karaoke

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.graphics.Path
import android.graphics.Rect
import android.os.Bundle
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
 * - Tim 實測（2026-12-09）：要只剩人聲、收不到伴奏，滑桿要拉到「最右邊」；拉在左邊還是會收到伴奏聲
 * resource-id 是混淆過的、每版會變，所以只靠文字描述找。酷狗改版可能失效，失效時會在事件記錄寫原因。
 */
class KugouAccessService : AccessibilityService() {

    companion object {
        const val KUGOU = "com.kugou.android"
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
    override fun onAccessibilityEvent(event: AccessibilityEvent?) { }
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

    private fun tap(x: Float, y: Float) {
        val path = Path().apply { moveTo(x, y) }
        dispatchGesture(GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 60)).build(), null, null)
    }

    /**
     * 酷狗播放頁在前景時呼叫：開伴唱、聲伴比例拉到最右邊（toRight=true，學旋律用：只剩人聲）或最左邊，最後關掉面板。
     * 結果（給事件記錄看的一句話）用 done 回傳；一定會回傳一次。
     */
    fun ensureSingAlong(toRight: Boolean, done: (ok: Boolean, msg: String) -> Unit) {
        var finished = false
        val finish = { ok: Boolean, msg: String -> if (!finished) { finished = true; h.post { done(ok, msg) } } }
        h.postDelayed({ if (!finished) finish(false, "酷狗伴唱設定逾時") }, 15_000)
        openPanel(0, toRight, finish)
    }

    private fun panelSeek(root: AccessibilityNodeInfo) = all(root).firstOrNull { desc(it) == "声伴比例" || desc(it) == "聲伴比例" }

    private fun openPanel(tries: Int, toRight: Boolean, finish: (Boolean, String) -> Unit) {
        val root = kugouRoot()
        if (root == null) {
            if (tries < 8) h.postDelayed({ openPanel(tries + 1, toRight, finish) }, 700)
            else finish(false, "酷狗不在前景，沒辦法設定伴唱")
            return
        }
        if (panelSeek(root) != null) { h.postDelayed({ setPanel(0, toRight, finish) }, 300); return }
        val nodes = all(root)
        val btn = nodes.firstOrNull { desc(it) == "伴唱" && it.isClickable }
            ?: nodes.firstOrNull { desc(it).contains("伴唱") && !desc(it).contains("AI") && it.isVisibleToUser }
        if (btn == null) {
            if (tries < 8) h.postDelayed({ openPanel(tries + 1, toRight, finish) }, 700)
            else finish(false, "酷狗播放頁找不到「伴唱」按鈕（可能不是播放頁或酷狗改版）")
            return
        }
        clickNode(btn)
        h.postDelayed({ setPanel(0, toRight, finish) }, 1200)
    }

    private fun setPanel(tries: Int, toRight: Boolean, finish: (Boolean, String) -> Unit) {
        val root = kugouRoot()
        val seek = root?.let { panelSeek(it) }
        if (root == null || seek == null) {
            if (tries < 5) h.postDelayed({ setPanel(tries + 1, toRight, finish) }, 600)
            else finish(false, "點了「伴唱」但沒出現聲伴比例面板（可能需要酷狗超級 VIP）")
            return
        }
        val sw = all(root).firstOrNull { it.isCheckable && desc(it).contains("伴唱") }
        var swMsg = "伴唱開關找不到"
        if (sw != null) {
            swMsg = if (sw.isChecked) "伴唱已開" else { clickNode(sw); "已打開伴唱" }
        }
        val ri = seek.rangeInfo
        val before = ri?.current
        if (ri != null) {
            val want = if (toRight) ri.max else ri.min
            if (ri.current != want) {
                val args = Bundle().apply { putFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE, want) }
                if (!seek.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.id, args)) tapEnd(seek, toRight)
            }
        } else tapEnd(seek, toRight)
        h.postDelayed({
            val after = kugouRoot()?.let { panelSeek(it) }?.rangeInfo
            val range = if (ri != null) "（範圍 ${ri.min.toInt()}～${ri.max.toInt()}）" else "（讀不到滑桿數值，改用點擊）"
            val ok = after != null && after.current == (if (toRight) after.max else after.min)
            val msg = "$swMsg，声伴比例 ${before?.toInt() ?: "?"}→${after?.current?.toInt() ?: "?"}$range" + if (toRight) "，目標最右邊（只留人聲）" else "，目標最左邊"
            performGlobalAction(GLOBAL_ACTION_BACK)      // 關掉面板
            finish(ok || ri == null, msg)
        }, 800)
    }

    private fun tapEnd(seek: AccessibilityNodeInfo, toRight: Boolean) {
        val b = Rect(); seek.getBoundsInScreen(b)
        tap(if (toRight) b.right - 10f else b.left + 10f, b.exactCenterY())
    }
}

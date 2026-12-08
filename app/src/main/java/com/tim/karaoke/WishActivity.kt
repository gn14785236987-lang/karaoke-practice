package com.tim.karaoke

import android.app.Activity
import android.app.AlertDialog
import android.os.Bundle
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast

/** 願望清單：大家許願想練的歌；擁有者／管理員用模擬器排程錄製 */
class WishActivity : Activity() {
    private lateinit var list: ListView
    private lateinit var head: TextView
    private var wishes: List<Cloud.Wish> = emptyList()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ChineseConverter.ensureLoaded(this)
        val pad = (16 * resources.displayMetrics.density).toInt()
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, pad, pad, pad) }
        root.addView(TextView(this).apply { text = "願望清單"; textSize = 20f })
        head = TextView(this).apply { textSize = 12f; setPadding(0, pad / 2, 0, pad / 2) }
        root.addView(head)
        root.addView(Button(this).apply { text = "許願：想練哪首歌"; setOnClickListener { wishDialog() } })
        list = ListView(this)
        root.addView(list, LinearLayout.LayoutParams(-1, 0, 1f))
        root.avoidSystemBars()
        setContentNoTitle(root)
        list.setOnItemClickListener { _, _, pos, _ -> itemMenu(wishes[pos]) }
        if (Cloud.uid == null) head.text = "要先在「共享歌庫」用 Google 登入才能許願"
        Cloud.refresh { load() }
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()

    private fun load() {
        if (Cloud.uid == null) return
        Cloud.listWishes { ws, err ->
            if (ws == null) return@listWishes toast("讀取失敗：$err（如果是權限錯誤，安全規則可能還沒更新）")
            wishes = ws
            val pending = ws.count { it.status == "pending" }
            head.text = "等待錄製 $pending 首｜共 ${ws.size} 首。同一首歌重複許願只會累加人數；共享歌庫已有的歌不用許願，直接播就會自動下載。"
            list.adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, ws.map {
                val st = when (it.status) { "done" -> "✅ 已錄好"; "notfound" -> "⚠ 找不到"; else -> "⏳ 等待中" }
                "$st｜${it.title}${if (it.artist.isNotBlank()) " - " + it.artist else ""}｜${it.count} 人" +
                    (if (it.note.isNotBlank()) "\n${it.note}" else "")
            })
        }
    }

    private fun wishDialog() {
        if (Cloud.uid == null) return toast("要先在「共享歌庫」用 Google 登入")
        val pad = (16 * resources.displayMetrics.density).toInt()
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, pad / 2, pad, 0) }
        val t = EditText(this).apply { hint = "歌名"; setText(MediaState.title) }
        val a = EditText(this).apply { hint = "歌手（建議填，比較不會找錯）"; setText(MediaState.artist) }
        col.addView(t); col.addView(a)
        col.addView(TextView(this).apply { textSize = 12f; text = "預設帶入正在播的歌，可以改。" })
        AlertDialog.Builder(this).setTitle("許願").setView(col)
            .setPositiveButton("送出") { _, _ ->
                Cloud.addWish(t.text.toString().trim(), a.text.toString().trim()) { r ->
                    toast(when (r) {
                        null -> "已許願！"
                        "exists" -> "共享歌庫已經有這首，直接播放就會自動下載音準線"
                        "dup" -> "你已經許過這首了"
                        else -> "失敗：$r"
                    })
                    load()
                }
            }.setNegativeButton("取消", null).show()
    }

    private fun itemMenu(w: Cloud.Wish) {
        if (!Cloud.canUpload) return
        AlertDialog.Builder(this).setTitle("${w.title} - ${w.artist}")
            .setItems(arrayOf("在酷狗播放這首（測試能不能找到）", "標記已錄好", "標記找不到", "重新排入等待", "刪除")) { _, i ->
                when (i) {
                    0 -> Thread {
                        val h = KugouPlayer.find(w.title, w.artist)
                        runOnUiThread {
                            if (h == null) toast("酷狗曲庫找不到這首") else {
                                toast("找到：${h.fileName}（${h.durationSec / 60}:${"%02d".format(h.durationSec % 60)}）")
                                try { KugouPlayer.play(this, h) } catch (e: Exception) { toast("叫不起酷狗：${e.message}") }
                            }
                        }
                    }.start()
                    1 -> Cloud.setWishStatus(w.id, "done", "手動標記") { load() }
                    2 -> Cloud.setWishStatus(w.id, "notfound", "手動標記") { load() }
                    3 -> Cloud.setWishStatus(w.id, "pending", "") { load() }
                    4 -> Cloud.deleteWish(w.id) { load() }
                }
            }.show()
    }
}

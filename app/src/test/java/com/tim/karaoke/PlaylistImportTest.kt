package com.tim.karaoke

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaylistImportTest {
    @Test fun kugouSignature() {
        // 期望值用 Python 依同一演算法算出，且 2026-12-20 用這組參數實際打酷狗介面回傳 318 首
        val p = linkedMapOf<String, Any>(
            "dfid" to "-", "mid" to "0", "uuid" to "-", "appid" to 1005, "clientver" to 20489,
            "clienttime" to 1766217600L, "area_code" to 1, "begin_idx" to 0, "plat" to 1, "type" to 1, "mode" to 1,
            "personal_switch" to 1, "pagesize" to 300, "global_collection_id" to "collection_3_2445317276_2_0")
        val q = PlaylistImport.kugouSignedQuery(p)
        assertTrue(q, q.endsWith("&signature=341385ea83e453a038921e375c598c47"))
        assertTrue(q.contains("global_collection_id=collection_3_2445317276_2_0"))
    }

    private fun page(count: Int, n: Int): String {
        val songs = (1..n).joinToString(",") { """{"name":"\u738b\u83f2 - \u6b4c$it","hash":"X"}""" }
        return """<script>window.${'$'}output = {"encode_gic":"gcid_x","info":{"listinfo":{"name":"\u83ef\u8a9e\u5408\u8f2f","count":$count},"songs":[$songs]}};window.${'$'}output=window.${'$'}output||{}</script>"""
    }

    @Test fun kugouGcidPageFirstTen() {
        val r = PlaylistImport.kugouGcidPage(page(107, 10))
        assertNull(r.error)
        assertEquals("酷狗：華語合輯", r.name)
        assertEquals(10, r.songs.size)
        assertEquals("歌1" to "王菲", r.songs[0])
        assertNotNull(r.note)
        assertTrue(r.note!!.contains("107"))
    }

    @Test fun kugouGcidPageComplete() {
        val r = PlaylistImport.kugouGcidPage(page(3, 3))
        assertEquals(3, r.songs.size)
        assertNull(r.note)
    }
}

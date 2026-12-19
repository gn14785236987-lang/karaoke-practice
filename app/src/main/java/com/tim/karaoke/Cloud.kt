package com.tim.karaoke

import android.app.Activity
import android.content.Context
import android.os.CancellationSignal
import androidx.credentials.CredentialManager
import androidx.credentials.CredentialManagerCallback
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.GetCredentialResponse
import androidx.credentials.exceptions.GetCredentialException
import com.google.android.libraries.identity.googleid.GetGoogleIdOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.GoogleAuthProvider
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.SetOptions
import java.io.File
import java.util.concurrent.Executors

/**
 * 共享歌庫（Firebase）。權限由伺服器端安全規則把關（見 docs/Firebase建立流程.md）：
 *   users/{uid}                       登入者基本資料
 *   roles/{uid}  role=owner|admin     沒有文件＝一般使用者
 *   songs/{songId}                    songId＝「歌名|歌手」MD5（＝App 內資料夾名）
 *   songs/{songId}/versions/{uid}     每個上傳者一版：notes、lyrics、role…
 */
object Cloud {
    private val auth get() = FirebaseAuth.getInstance()
    private val db get() = FirebaseFirestore.getInstance()

    val uid: String? get() = auth.currentUser?.uid
    val email: String get() = auth.currentUser?.email ?: ""
    val name: String get() = auth.currentUser?.displayName ?: email.substringBefore('@')
    @Volatile var role = "user"
        private set

    fun roleName(r: String) = when (r) { "owner" -> "擁有者"; "admin" -> "管理員"; else -> "使用者" }
    val canUpload get() = role == "owner" || role == "admin"

    /** Google 登入 → Firebase 登入 → 寫 users 資料 → 讀角色 */
    fun signIn(act: Activity, done: (String?) -> Unit) {
        val option = GetGoogleIdOption.Builder()
            .setFilterByAuthorizedAccounts(false)
            .setServerClientId(act.getString(R.string.default_web_client_id))
            .setAutoSelectEnabled(false)
            .build()
        val req = GetCredentialRequest.Builder().addCredentialOption(option).build()
        CredentialManager.create(act).getCredentialAsync(
            act, req, CancellationSignal(), Executors.newSingleThreadExecutor(),
            object : CredentialManagerCallback<GetCredentialResponse, GetCredentialException> {
                override fun onResult(result: GetCredentialResponse) {
                    val c = result.credential
                    if (c !is CustomCredential || c.type != GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL) {
                        act.runOnUiThread { done("登入失敗：不是 Google 帳號憑證") }; return
                    }
                    val token = GoogleIdTokenCredential.createFrom(c.data).idToken
                    auth.signInWithCredential(GoogleAuthProvider.getCredential(token, null))
                        .addOnSuccessListener { afterSignIn(done) }
                        .addOnFailureListener { done("登入失敗：${it.message}") }
                }
                override fun onError(e: GetCredentialException) {
                    act.runOnUiThread { done("登入取消或失敗：${e.message ?: e.type}") }
                }
            })
    }

    /** 已登入時（App 重開）更新角色 */
    fun refresh(done: (String?) -> Unit) {
        if (uid == null) return done(null)
        afterSignIn(done)
    }

    private fun afterSignIn(done: (String?) -> Unit) {
        val u = uid ?: return done("登入失敗")
        db.collection("users").document(u)
            .set(mapOf("email" to email, "name" to name, "lastLogin" to FieldValue.serverTimestamp()))
        db.collection("roles").document(u).get()
            .addOnSuccessListener { role = it.getString("role") ?: "user"; done(null) }
            .addOnFailureListener { role = "user"; done("讀取權限失敗：${it.message}") }
    }

    fun signOut(ctx: Context) {
        auth.signOut()
        role = "user"
        try {
            CredentialManager.create(ctx).clearCredentialStateAsync(
                androidx.credentials.ClearCredentialStateRequest(), CancellationSignal(),
                Executors.newSingleThreadExecutor(),
                object : CredentialManagerCallback<Void?, androidx.credentials.exceptions.ClearCredentialException> {
                    override fun onResult(result: Void?) {}
                    override fun onError(e: androidx.credentials.exceptions.ClearCredentialException) {}
                })
        } catch (_: Exception) {
        }
    }

    // ───────── 歌曲 ─────────
    class CloudSong(val id: String, val title: String, val artist: String) {
        val display get() = if (artist.isBlank()) title else "$title - $artist"
    }

    class Version(
        val uploaderUid: String, val uploaderName: String, val role: String,
        val noteCount: Int, val updatedMs: Long, val notes: String, val lyrics: String?,
        val track: String? = null, val durMs: Long = 0,
        /** 學旋律算法：「v3」或空白（v2 以前） */
        val algo: String = "",
    ) {
        val isV3 get() = algo == "v3"
    }

    fun listSongs(done: (List<CloudSong>?, String?) -> Unit) {
        db.collection("songs").get()
            .addOnSuccessListener { q ->
                done(q.documents.map { CloudSong(it.id, it.getString("title") ?: "", it.getString("artist") ?: "") }
                    .sortedBy { it.display }, null)
            }
            .addOnFailureListener { done(null, it.message) }
    }

    /**
     * 雲端歌曲索引：正規化識別碼 → songId 列表（每次開 App 讀一次歌單，之後查本機快取）。
     * 舊版上傳的歌 ID 是用當時的格式算的，靠標題／歌手重新算識別碼就能對到。
     */
    @Volatile private var index: Map<String, List<String>>? = null
    @Volatile private var indexAt = 0L

    fun lookup(key: String, done: (List<String>) -> Unit) {
        // 一般使用者不能列出整個歌庫（規則擋住），只用這首歌自己的識別碼直接查
        if (!canUpload) return done(emptyList())
        val idx = index
        val fresh = System.currentTimeMillis() - indexAt < 10 * 60_000
        if (idx != null && (fresh || idx.containsKey(key))) return done(idx[key] ?: emptyList())
        listSongs { l, _ ->
            if (l != null) {
                index = l.groupBy({ LyricsFetcher.canonicalKey(it.title, it.artist) }, { it.id })
                indexAt = System.currentTimeMillis()
            }
            done(index?.get(key) ?: emptyList())
        }
    }

    /** 上傳後把新歌加進索引 */
    private fun addIndex(key: String, id: String) {
        val m = index?.toMutableMap() ?: return
        m[key] = ((m[key] ?: emptyList()) + id).distinct()
        index = m
    }

    /** 依序試幾個 songId（新識別碼、舊識別碼），回傳第一個有版本的 */
    fun versionsAny(ids: List<String>, done: (List<Version>?, String?) -> Unit) {
        val list = ids.distinct()
        fun go(i: Int) {
            if (i >= list.size) return done(emptyList(), null)
            versions(list[i]) { vs, err -> if (!vs.isNullOrEmpty()) done(vs, null) else if (i + 1 < list.size) go(i + 1) else done(vs, err) }
        }
        go(0)
    }

    /** 擁有者的版本排最前面，其次管理員，同角色新的在前 */
    fun versions(songId: String, done: (List<Version>?, String?) -> Unit) {
        // 一般使用者規則只允許一次查最多 5 筆（防止整包抓走），所以這裡固定加 limit
        db.collection("songs").document(songId).collection("versions").limit(5).get()
            .addOnSuccessListener { q ->
                done(q.documents.map {
                    Version(
                        it.id, it.getString("uploaderName") ?: "", it.getString("role") ?: "",
                        (it.getLong("noteCount") ?: 0L).toInt(),
                        it.getTimestamp("updatedAt")?.toDate()?.time ?: 0L,
                        it.getString("notes") ?: "", it.getString("lyrics"), it.getString("track"),
                        it.getLong("durMs") ?: 0L, it.getString("algo") ?: "",
                    )
                }.sortedWith(compareBy<Version> { if (it.role == "owner") 0 else 1 }.thenByDescending { it.updatedMs }), null)
            }
            .addOnFailureListener { done(null, it.message) }
    }

    fun upload(e: SongEntry, done: (String?) -> Unit) {
        val u = uid ?: return done("還沒登入")
        if (!canUpload) return done("只有擁有者和管理員可以上傳")
        val notes = try { e.notesFile.readText() } catch (ex: Exception) { return done("讀不到音準線") }
        val lyrics = if (e.hasLyrics) e.lyricsFile.readText() else null
        val count = notes.lines().count { it.startsWith(":") || it.startsWith("*") }
        val song = db.collection("songs").document(e.dir.name)
        val ver = mutableMapOf<String, Any>(
            "uploaderUid" to u, "uploaderName" to name, "role" to role,
            "notes" to notes, "noteCount" to count, "updatedAt" to FieldValue.serverTimestamp(),
            "durMs" to e.durationMs,
        )
        if (lyrics != null) ver["lyrics"] = lyrics
        // 記下是哪個學旋律算法錄的（重錄全部歌時，只有 v3 才算錄好）
        if (e.isV3) ver["algo"] = "v3"
        // 原始音高軌跡（約 10–30 KB），下載的人之後也能用新演算法重新產生
        if (e.trackFile.exists()) ver["track"] = android.util.Base64.encodeToString(e.trackFile.readBytes(), android.util.Base64.NO_WRAP)
        song.set(mapOf("title" to e.title, "artist" to e.artist, "updatedAt" to FieldValue.serverTimestamp()), SetOptions.merge())
            .continueWithTask { song.collection("versions").document(u).set(ver) }
            .addOnSuccessListener { addIndex(LyricsFetcher.canonicalKey(e.title, e.artist), e.dir.name); done(null) }
            .addOnFailureListener { done(it.message) }
    }

    /** 下載某個版本寫進本機（跟學旋律存的是同一個資料夾） */
    fun saveLocal(ctx: Context, s: CloudSong, v: Version) {
        // 存到正規化識別碼的資料夾（舊格式上傳的歌也會對到新識別碼）
        val k = LyricsFetcher.canonicalKey(s.title, s.artist)
        val e = SongEntry(File(ctx.filesDir, "companion/${if (k.isEmpty()) s.id else songIdOf(k)}"))
        e.dir.mkdirs()
        e.notesFile.writeText(v.notes, Charsets.UTF_8)
        v.lyrics?.let { e.lyricsFile.writeText(it, Charsets.UTF_8) }
        v.track?.let { try { e.trackFile.writeBytes(android.util.Base64.decode(it, android.util.Base64.NO_WRAP)) } catch (_: Exception) { } }
        if (e.title.isEmpty()) { e.title = s.title; e.artist = s.artist }
        if (v.durMs > 0) e.durationMs = v.durMs
        e.notesSource = "共享歌庫：${v.uploaderName}（${roleName(v.role)}）"
        val algo = File(e.dir, "algo.txt")
        if (v.isV3) algo.writeText("v3") else algo.delete()
        e.save()
    }

    // ───────── 願望清單 ─────────
    // wishes/{songId}：同一首歌（正規化識別碼）只有一筆，許願的人加進 requesters、count +1
    class Wish(val id: String, val title: String, val artist: String, val count: Int, val status: String,
               val note: String, val requesters: List<String>, val atMs: Long)

    fun listWishes(done: (List<Wish>?, String?) -> Unit) {
        db.collection("wishes").get().addOnSuccessListener { q ->
            done(q.documents.map {
                @Suppress("UNCHECKED_CAST")
                Wish(it.id, it.getString("title") ?: "", it.getString("artist") ?: "", (it.getLong("count") ?: 0L).toInt(),
                    it.getString("status") ?: "pending", it.getString("note") ?: "",
                    (it.get("requesters") as? List<String>) ?: emptyList(),
                    it.getTimestamp("createdAt")?.toDate()?.time ?: 0L)
            }.sortedWith(compareBy<Wish> { if (it.status == "pending") 0 else 1 }.thenByDescending { it.count }.thenBy { it.atMs }), null)
        }.addOnFailureListener { done(null, it.message) }
    }

    /** 即時監看待處理的願望（有人許願就馬上通知）；回傳的 registration 用來取消 */
    fun watchPendingWishes(cb: (List<Wish>) -> Unit): com.google.firebase.firestore.ListenerRegistration =
        db.collection("wishes").whereEqualTo("status", "pending").addSnapshotListener { q, _ ->
            q ?: return@addSnapshotListener
            @Suppress("UNCHECKED_CAST")
            cb(q.documents.map {
                Wish(it.id, it.getString("title") ?: "", it.getString("artist") ?: "", (it.getLong("count") ?: 0L).toInt(),
                    it.getString("status") ?: "pending", it.getString("note") ?: "",
                    (it.get("requesters") as? List<String>) ?: emptyList(),
                    it.getTimestamp("createdAt")?.toDate()?.time ?: 0L)
            }.sortedWith(compareByDescending<Wish> { it.count }.thenBy { it.atMs }))
        }

    /** 許願：雲端已有這首就回報 "exists"；已許過回報 "dup"；成功回報 null */
    fun addWish(title: String, artist: String, done: (String?) -> Unit) {
        val u = uid ?: return done("還沒登入")
        val k = LyricsFetcher.canonicalKey(title, artist)
        if (k.isEmpty()) return done("歌名不能空白")
        val id = songIdOf(k)
        lookup(k) { ids ->
            if (ids.isNotEmpty()) return@lookup done("exists")
            val ref = db.collection("wishes").document(id)
            db.runTransaction { tx ->
                val snap = tx.get(ref)
                if (!snap.exists()) {
                    tx.set(ref, mapOf(
                        "title" to title, "artist" to artist, "count" to 1, "requesters" to listOf(u),
                        "status" to "pending", "note" to "",
                        "createdAt" to FieldValue.serverTimestamp(), "updatedAt" to FieldValue.serverTimestamp(),
                    ))
                    "ok"
                } else {
                    @Suppress("UNCHECKED_CAST")
                    val rs = (snap.get("requesters") as? List<String>) ?: emptyList()
                    if (u in rs) "dup" else {
                        tx.update(ref, mapOf(
                            "requesters" to rs + u, "count" to rs.size + 1, "updatedAt" to FieldValue.serverTimestamp(),
                        ))
                        "ok"
                    }
                }
            }.addOnSuccessListener { r -> done(if (r == "ok") null else r) }
             .addOnFailureListener { done(it.message) }
        }
    }

    /** 擁有者／管理員：改狀態（done 錄好了、notfound 找不到、pending 重新排入） */
    fun setWishStatus(id: String, status: String, note: String, done: (String?) -> Unit = {}) {
        db.collection("wishes").document(id)
            .update(mapOf("status" to status, "note" to note, "updatedAt" to FieldValue.serverTimestamp()))
            .addOnSuccessListener { done(null) }.addOnFailureListener { done(it.message) }
    }

    fun deleteWish(id: String, done: (String?) -> Unit) {
        db.collection("wishes").document(id).delete()
            .addOnSuccessListener { done(null) }.addOnFailureListener { done(it.message) }
    }

    /** 這首歌我現在還在不在雲端願望清單裡（被擁有者刪掉就回 false）；沒登入或查詢失敗回 null */
    fun myWish(title: String, artist: String, done: (Boolean?) -> Unit) {
        val u = uid ?: return done(null)
        val k = LyricsFetcher.canonicalKey(title, artist)
        if (k.isEmpty()) return done(null)
        db.collection("wishes").document(songIdOf(k)).get()
            .addOnSuccessListener { snap ->
                @Suppress("UNCHECKED_CAST")
                val rs = (snap.get("requesters") as? List<String>) ?: emptyList()
                done(snap.exists() && u in rs)
            }
            .addOnFailureListener { done(null) }
    }

    // ───────── 認領：多台（模擬器多開）同時錄時，避免撞同一首 ─────────
    private const val CLAIM_MS = 15 * 60_000L

    /** 這台裝置的代號：ANDROID_ID（每台模擬器分身都不同）＋機型 */
    fun deviceId(ctx: Context): String =
        android.provider.Settings.Secure.getString(ctx.contentResolver, android.provider.Settings.Secure.ANDROID_ID) ?: "unknown"
    fun deviceName(ctx: Context): String = "${android.os.Build.MODEL}-${deviceId(ctx).takeLast(4)}"

    /**
     * 認領 claims/{id}：15 分鐘內別台認領過就回傳 (false, 那台名稱)；
     * 自己認領過、過期或沒人認領 → 寫入自己，回傳 (true, null)。
     * 規則沒開放或網路失敗 → 當作成功（不擋錄製，只是失去防撞）。
     */
    fun claim(ctx: Context, id: String, title: String, done: (Boolean, String?) -> Unit) {
        val u = uid ?: return done(true, null)
        val me = deviceId(ctx); val myName = deviceName(ctx)
        val ref = db.collection("claims").document(id)
        db.runTransaction { tx ->
            val snap = tx.get(ref)
            val by = snap.getString("by")
            val at = snap.getLong("atMs") ?: 0L
            val now = System.currentTimeMillis()
            if (snap.exists() && by != null && by != me && now - at < CLAIM_MS) {
                snap.getString("name") ?: "別台"
            } else {
                tx.set(ref, mapOf("by" to me, "name" to myName, "uid" to u, "title" to title, "atMs" to now,
                    "at" to FieldValue.serverTimestamp()))
                null
            }
        }.addOnSuccessListener { other -> done(other == null, other) }
            .addOnFailureListener { done(true, null) }
    }

    /** 錄完或放棄時釋放（失敗也沒關係，15 分鐘後自動失效） */
    fun releaseClaim(ctx: Context, id: String) {
        if (uid == null) return
        val ref = db.collection("claims").document(id)
        val me = deviceId(ctx)
        ref.get().addOnSuccessListener { if (it.getString("by") == me) ref.delete() }
    }

    // ───────── 問題回報 ─────────
    fun report(
        songId: String, title: String, artist: String, type: String, note: String,
        player: String, durMs: Long, notesSource: String, lyricOff: Long, notesOff: Long,
        done: (String?) -> Unit,
    ) {
        val u = uid ?: return done("還沒登入")
        db.collection("reports").add(
            mapOf(
                "songId" to songId, "title" to title, "artist" to artist, "type" to type, "note" to note,
                "player" to player, "durMs" to durMs, "notesSource" to notesSource,
                "lyricOff" to lyricOff, "notesOff" to notesOff,
                "reporterUid" to u, "reporterName" to name, "createdAt" to FieldValue.serverTimestamp(),
            )
        ).addOnSuccessListener { done(null) }.addOnFailureListener { done(it.message) }
    }

    class Report(val id: String, val title: String, val artist: String, val type: String, val note: String,
                 val player: String, val reporter: String, val atMs: Long, val notesSource: String, val lyricOff: Long,
                 val songId: String = "")

    fun listReports(done: (List<Report>?, String?) -> Unit) {
        db.collection("reports").get().addOnSuccessListener { q ->
            done(q.documents.map {
                Report(it.id, it.getString("title") ?: "", it.getString("artist") ?: "", it.getString("type") ?: "",
                    it.getString("note") ?: "", it.getString("player") ?: "", it.getString("reporterName") ?: "",
                    it.getTimestamp("createdAt")?.toDate()?.time ?: 0L, it.getString("notesSource") ?: "",
                    it.getLong("lyricOff") ?: 0L, it.getString("songId") ?: "")
            }.sortedByDescending { it.atMs }, null)
        }.addOnFailureListener { done(null, it.message) }
    }

    /**
     * 擁有者：刪除整首歌（所有版本＋歌曲本身）。子集合不會跟著上層文件刪掉，所以先列出全部版本一起刪。
     * 需要安全規則 songs/{songId} 有 allow delete（只有擁有者）。
     */
    fun deleteSong(songId: String, done: (String?) -> Unit) {
        if (role != "owner") return done("只有擁有者可以刪除整首歌")
        val song = db.collection("songs").document(songId)
        song.collection("versions").get().addOnSuccessListener { q ->
            val b = db.batch()
            q.documents.forEach { b.delete(it.reference) }
            b.delete(song)
            b.commit()
                .addOnSuccessListener { index = null; indexAt = 0; done(null) }
                .addOnFailureListener { done(it.message) }
        }.addOnFailureListener { done(it.message) }
    }

    /**
     * 擁有者：備份整個共享歌庫（所有歌、所有版本）成 JSON 字串，給「清空全部歌曲」刪除前用。
     * 進度回報 (已讀歌數, 總數)。
     */
    fun backupAll(progress: (Int, Int) -> Unit, done: (json: String?, songIds: List<String>, err: String?) -> Unit) {
        if (role != "owner") return done(null, emptyList(), "只有擁有者可以清空歌庫")
        db.collection("songs").get().addOnSuccessListener { q ->
            val docs = q.documents
            val arr = org.json.JSONArray()
            fun next(i: Int) {
                progress(i, docs.size)
                if (i >= docs.size) return done(arr.toString(), docs.map { it.id }, null)
                val d = docs[i]
                d.reference.collection("versions").get().addOnSuccessListener { vq ->
                    val vs = org.json.JSONArray()
                    vq.documents.forEach { v ->
                        val o = org.json.JSONObject().put("uploaderUid", v.id)
                        v.data?.forEach { (k, x) ->
                            o.put(k, if (x is com.google.firebase.Timestamp) x.toDate().time else x)
                        }
                        vs.put(o)
                    }
                    arr.put(org.json.JSONObject().put("id", d.id).put("title", d.getString("title") ?: "")
                        .put("artist", d.getString("artist") ?: "").put("versions", vs))
                    next(i + 1)
                }.addOnFailureListener { done(null, emptyList(), "讀 ${d.getString("title")} 的版本失敗：${it.message}") }
            }
            next(0)
        }.addOnFailureListener { done(null, emptyList(), it.message) }
    }

    /**
     * 擁有者：逐首刪掉所有版本，再刪歌曲文件。
     * 歌曲文件的 delete 規則若還沒發布會被擋，但版本已刪光，學旋律查不到版本就會重錄，所以只記數量不中斷。
     * done(刪掉版本的歌數, 歌曲文件刪不掉的數量, 錯誤)
     */
    fun deleteAllSongs(ids: List<String>, progress: (Int, Int) -> Unit, done: (Int, Int, String?) -> Unit) {
        if (role != "owner") return done(0, 0, "只有擁有者可以清空歌庫")
        var shellLeft = 0
        fun next(i: Int) {
            progress(i, ids.size)
            if (i >= ids.size) { index = null; indexAt = 0; return done(ids.size, shellLeft, null) }
            val song = db.collection("songs").document(ids[i])
            song.collection("versions").get().addOnSuccessListener { q ->
                val b = db.batch()
                q.documents.forEach { b.delete(it.reference) }
                b.commit().addOnSuccessListener {
                    song.delete().addOnCompleteListener { t -> if (!t.isSuccessful) shellLeft++; next(i + 1) }
                }.addOnFailureListener { done(i, shellLeft, it.message) }
            }.addOnFailureListener { done(i, shellLeft, it.message) }
        }
        next(0)
    }

    fun deleteReport(id: String, done: (String?) -> Unit) {
        db.collection("reports").document(id).delete()
            .addOnSuccessListener { done(null) }.addOnFailureListener { done(it.message) }
    }

    // ───────── 角色管理（擁有者） ─────────
    class User(val uid: String, val email: String, val name: String, var role: String)

    fun listUsers(done: (List<User>?, String?) -> Unit) {
        db.collection("users").get().addOnSuccessListener { q ->
            val users = q.documents.map { User(it.id, it.getString("email") ?: "", it.getString("name") ?: "", "user") }
            db.collection("roles").get().addOnSuccessListener { r ->
                val m = r.documents.associate { it.id to (it.getString("role") ?: "user") }
                users.forEach { it.role = m[it.uid] ?: "user" }
                done(users.sortedBy { it.email }, null)
            }.addOnFailureListener { done(null, it.message) }
        }.addOnFailureListener { done(null, it.message) }
    }

    fun setAdmin(target: String, admin: Boolean, done: (String?) -> Unit) {
        val d = db.collection("roles").document(target)
        (if (admin) d.set(mapOf("role" to "admin")) else d.delete())
            .addOnSuccessListener { done(null) }
            .addOnFailureListener { done(it.message) }
    }
}

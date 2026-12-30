package id.raihanevermore.musefarm

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID

// Penghubung Firebase lewat REST. Harus sejalan dengan cloud/src/lib.rs.
// Pengenal di bawah ini publik; akses data dijaga login dan aturan Firestore.
private const val PROJECT = "musefarmapp"
private const val API_KEY = "AIzaSyBMZGEm9CPmtCiHfBmSd5XSC5AxEA4azpU"
internal const val WEB_CLIENT_ID = "911153353477-m2mt4lh2n9hn1prlbgoqn6o0d1q6v86v.apps.googleusercontent.com"

class Reply(val status: Int, val body: String)

/** Dipisah agar bisa diganti server tiruan saat diuji. */
fun interface Http {
    fun send(method: String, url: String, body: String?, token: String?): Reply
}

val realHttp = Http { method, url, body, token ->
    val connection = URL(url).openConnection() as HttpURLConnection
    try {
        connection.requestMethod = method
        connection.connectTimeout = 15000
        connection.readTimeout = 30000
        connection.instanceFollowRedirects = false
        token?.let { connection.setRequestProperty("Authorization", "Bearer $it") }
        if (body != null) {
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json")
            connection.outputStream.use { it.write(body.toByteArray()) }
        }
        val status = connection.responseCode
        val stream = if (status in 200..299) connection.inputStream else connection.errorStream
        Reply(status, stream?.use { it.readBytes().decodeToString() }.orEmpty())
    } finally {
        connection.disconnect()
    }
}

class Rejected(val status: Int) : Exception("Cloud menolak permintaan (HTTP $status)")
class Conflict : Exception("Data baru saja diubah device lain")

data class CloudSession(val uid: String, val idToken: String, val refreshToken: String)
data class Login(val email: String, val refreshToken: String)
class Head(val rev: String, val salt: ByteArray, val check: ByteArray)

class Cloud(private val http: Http = realHttp) {
    private val documents = "https://firestore.googleapis.com/v1/"
    private val database = "projects/$PROJECT/databases/(default)/documents"

    /** `null` berarti dokumennya tidak ada. */
    private fun call(method: String, url: String, body: JSONObject? = null, token: String? = null): JSONObject? {
        val reply = http.send(method, url, body?.toString(), token)
        if (reply.status in 200..299) return JSONObject(reply.body)
        if (reply.status == 404) return null
        val reason = runCatching { JSONObject(reply.body).getJSONObject("error").getString("status") }.getOrNull()
        if (reason in listOf("FAILED_PRECONDITION", "ALREADY_EXISTS", "ABORTED")) throw Conflict()
        throw Rejected(reply.status)
    }

    /** Menukar ID token Google dengan login Firebase. */
    fun signIn(googleIdToken: String): Login {
        val form = "id_token=${URLEncoder.encode(googleIdToken, "UTF-8")}&providerId=google.com"
        val body = JSONObject().put("postBody", form).put("requestUri", "http://localhost").put("returnSecureToken", true)
        val json = call("POST", "https://identitytoolkit.googleapis.com/v1/accounts:signInWithIdp?key=$API_KEY", body)
            ?: throw Rejected(404)
        return Login(json.optString("email"), json.getString("refreshToken"))
    }

    class Slot(val public: String?, val box: String?)

    fun pairRead(id: String): Slot {
        val fields = call("GET", "$documents$database/pairings/$id?key=$API_KEY")?.optJSONObject("fields")
        fun text(name: String) = fields?.optJSONObject(name)?.optString("stringValue")?.ifEmpty { null }
        return Slot(text("pub"), text("box"))
    }

    /** `s` kosong untuk perangkat yang belum masuk; `existing` bila dokumennya sudah ada. */
    fun pairWrite(s: CloudSession?, id: String, field: String, value: String, existing: Boolean) {
        val write = JSONObject()
            .put("update", JSONObject().put("name", "$database/pairings/$id")
                .put("fields", JSONObject().put(field, JSONObject().put("stringValue", value))))
            .put("currentDocument", JSONObject().put("exists", existing))
        if (existing) write.put("updateMask", JSONObject().put("fieldPaths", JSONArray().put(field)))
        else write.put("updateTransforms", JSONArray().put(
            JSONObject().put("fieldPath", "at").put("setToServerValue", "REQUEST_TIME")))
        checkNotNull(call("POST", "$documents$database:commit?key=$API_KEY",
            JSONObject().put("writes", JSONArray().put(write)), s?.idToken))
    }

    fun pairDelete(id: String) {
        runCatching { call("DELETE", "$documents$database/pairings/$id?key=$API_KEY") }
    }

    fun isAdmin(s: CloudSession): Boolean = try {
        call("GET", "$documents$database/admins/${s.uid}", token = s.idToken) != null
    } catch (_: Rejected) {
        false
    }

    /**
     * Membuka produk untuk pesanan bernominal `amount`. `false` bila tidak ada pesanan yang cocok,
     * termasuk pesanan yang dibuat setelah uangnya masuk.
     */
    fun approvePayment(s: CloudSession, amount: Int, paidAt: Long): Boolean {
        val order = call("GET", "$documents$database/orders/$amount", token = s.idToken) ?: return false
        val fields = order.getJSONObject("fields")
        fun text(name: String) = fields.getJSONObject(name).getString("stringValue")
        val created = java.time.Instant.parse(fields.getJSONObject("createdAt").getString("timestampValue")).toEpochMilli()
        // Kelonggaran dua menit untuk jam HP yang meleset.
        if (created > paidAt + 120_000 || paidAt - created > 3 * 60 * 60 * 1000L) return false
        val uid = text("uid")
        val product = text("productId")
        require(listOf(uid, product).all { it.matches(Regex("[A-Za-z0-9_-]{1,128}")) })
        val money = JSONObject().put("integerValue", amount.toString())
        val now = JSONObject().put("timestampValue", java.time.Instant.ofEpochMilli(paidAt).toString())
        fun write(path: String, values: JSONObject) =
            JSONObject().put("update", JSONObject().put("name", "$database/$path").put("fields", values))
        val writes = JSONArray()
            .put(write("entitlements/$uid/items/$product", JSONObject().put("amount", money).put("at", now)))
            .put(write("sales/$amount-$paidAt", JSONObject().put("amount", money).put("at", now)
                .put("productId", fields.getJSONObject("productId")).put("email", fields.getJSONObject("email"))))
            .put(JSONObject().put("delete", "$database/orders/$amount")
                .put("currentDocument", JSONObject().put("updateTime", order.getString("updateTime"))))
        call("POST", "$documents$database:commit", JSONObject().put("writes", writes), s.idToken)
        return true
    }

    fun refresh(refreshToken: String): CloudSession {
        val body = JSONObject().put("grant_type", "refresh_token").put("refresh_token", refreshToken)
        val json = call("POST", "https://securetoken.googleapis.com/v1/token?key=$API_KEY", body) ?: throw Rejected(404)
        return CloudSession(json.getString("user_id"), json.getString("id_token"), json.getString("refresh_token"))
    }

    // Stok konten punya koleksi sendiri supaya versi lama tidak ikut membacanya.
    private fun name(s: CloudSession, item: String? = null) =
        "$database/users/${s.uid}" + (item?.let { "/${if (it.startsWith("board-")) "board" else "items"}/$it" } ?: "")

    private fun bytes(doc: JSONObject, field: String): ByteArray =
        Base64.getDecoder().decode(doc.getJSONObject("fields").getJSONObject(field).getString("bytesValue"))

    private fun binary(value: ByteArray) = JSONObject().put("bytesValue", Base64.getEncoder().encodeToString(value))
    private fun text(value: String) = JSONObject().put("stringValue", value)

    fun head(s: CloudSession): Head? {
        val doc = call("GET", documents + name(s), token = s.idToken) ?: return null
        val rev = doc.getJSONObject("fields").getJSONObject("rev").getString("stringValue")
        return Head(rev, bytes(doc, "salt"), bytes(doc, "check"))
    }

    /** Membuka kunci sinkronisasi; membuat dokumen induk bila belum ada. */
    fun unlock(s: CloudSession, passphrase: String): SyncKey {
        head(s)?.let { head -> return SyncKey(passphrase, head.salt).also { it.open("check", head.check) } }
        val salt = ByteArray(16).also(SecureRandom()::nextBytes)
        val key = SyncKey(passphrase, salt)
        val fields = JSONObject().put("rev", text(UUID.randomUUID().toString())).put("salt", binary(salt))
            .put("check", binary(key.seal(SyncRecord("check", 0, null))))
        commit(s, listOf(JSONObject().put("update", JSONObject().put("name", name(s)).put("fields", fields))
            .put("currentDocument", JSONObject().put("exists", false))))
        return key
    }

    /** Semua record beserta `updateTime` dokumennya. */
    private fun list(s: CloudSession, key: SyncKey, collection: String): List<Pair<SyncRecord, String>> {
        val out = mutableListOf<Pair<SyncRecord, String>>()
        var page = ""
        while (true) {
            val next = if (page.isEmpty()) "" else "&pageToken=" + URLEncoder.encode(page, "UTF-8")
            val body = call("GET", documents + name(s) + "/$collection?pageSize=300$next", token = s.idToken) ?: return out
            val found = body.optJSONArray("documents") ?: JSONArray()
            for (i in 0 until found.length()) {
                val doc = found.getJSONObject(i)
                val id = doc.getString("name").substringAfterLast('/')
                out += key.open(id, bytes(doc, "data")) to doc.getString("updateTime")
            }
            page = body.optString("nextPageToken")
            if (page.isEmpty()) return out
        }
    }

    /** Satu putaran. Hasilnya record yang harus diterapkan di HP ini. */
    fun sync(s: CloudSession, key: SyncKey, local: List<SyncRecord>): List<SyncRecord> {
        repeat(2) {
            try { return trySync(s, key, local) } catch (_: Conflict) {}
        }
        return trySync(s, key, local)
    }

    private fun trySync(s: CloudSession, key: SyncKey, local: List<SyncRecord>): List<SyncRecord> {
        val remote = list(s, key, "items") + list(s, key, "board")
        val times = remote.associate { it.first.id to it.second }
        val merged = mergeRecords(local, remote.map { it.first })
        for (batch in merged.push.chunked(400)) {
            val writes = batch.map { record ->
                // Gagal bila device lain menulis lebih dulu, lalu digabung ulang.
                val expect = times[record.id]?.let { JSONObject().put("updateTime", it) }
                    ?: JSONObject().put("exists", false)
                JSONObject().put("update", JSONObject().put("name", name(s, record.id))
                    .put("fields", JSONObject().put("data", binary(key.seal(record))))).put("currentDocument", expect)
            }
            val bump = JSONObject().put("update", JSONObject().put("name", name(s))
                .put("fields", JSONObject().put("rev", text(UUID.randomUUID().toString()))))
                .put("updateMask", JSONObject().put("fieldPaths", JSONArray().put("rev")))
            commit(s, writes + bump)
        }
        return merged.apply
    }

    private fun commit(s: CloudSession, writes: List<JSONObject>) {
        call("POST", "$documents$database:commit", JSONObject().put("writes", JSONArray(writes)), s.idToken)
            ?: throw Conflict()
    }
}

package id.raihanevermore.musefarm

import org.bouncycastle.crypto.generators.Argon2BytesGenerator
import org.bouncycastle.crypto.params.Argon2Parameters
import org.json.JSONArray
import org.json.JSONObject
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

// Format sinkronisasi antar-device. Harus sama persis dengan core/src/sync.rs.

/** `item` null berarti sudah dihapus. Isinya JSON dengan bidang `kind`. */
data class SyncRecord(val id: String, val updatedAtMs: Long, val item: JSONObject?) {
    fun toJson(): String = JSONObject().put("id", id).put("updated_at_ms", updatedAtMs)
        .put("item", item ?: JSONObject.NULL).toString()

    // JSONObject tidak membandingkan isinya sendiri.
    override fun equals(other: Any?) = other is SyncRecord && id == other.id &&
        updatedAtMs == other.updatedAtMs && plain(item) == plain(other.item)

    override fun hashCode() = id.hashCode() * 31 + updatedAtMs.hashCode()
}

/** Bentuk biasa dari JSON, agar urutan kunci dan `null` tidak dianggap perbedaan. */
internal fun plain(value: Any?): Any? = when (value) {
    null, JSONObject.NULL -> null
    is JSONObject -> value.keys().asSequence().associateWith { plain(value.get(it)) }.filterValues { it != null }
    is JSONArray -> (0 until value.length()).map { plain(value.get(it)) }
    is Number -> value.toLong()
    else -> value
}

class SyncKey(passphrase: String, salt: ByteArray) {
    private val key: SecretKeySpec

    init {
        require(passphrase.codePointCount(0, passphrase.length) >= 12)
        require(salt.size == 16)
        val params = Argon2Parameters.Builder(Argon2Parameters.ARGON2_id)
            .withVersion(Argon2Parameters.ARGON2_VERSION_13)
            .withMemoryAsKB(64 * 1024).withIterations(3).withParallelism(1).withSalt(salt).build()
        val out = ByteArray(32)
        val password = passphrase.toByteArray()
        Argon2BytesGenerator().apply { init(params) }.generateBytes(password, out)
        password.fill(0)
        key = SecretKeySpec(out, "AES")
        out.fill(0)
    }

    private fun cipher(mode: Int, id: String, nonce: ByteArray) = Cipher.getInstance("AES/GCM/NoPadding").apply {
        init(mode, key, GCMParameterSpec(128, nonce))
        updateAAD(id.toByteArray())
    }

    fun seal(record: SyncRecord): ByteArray {
        val nonce = ByteArray(12).also(SecureRandom()::nextBytes)
        return nonce + cipher(Cipher.ENCRYPT_MODE, record.id, nonce).doFinal(record.toJson().toByteArray())
    }

    /** Melempar galat bila sandi, ID, atau isinya tidak cocok. */
    fun open(id: String, bytes: ByteArray): SyncRecord {
        require(bytes.size > 12)
        val nonce = bytes.copyOfRange(0, 12)
        val plain = cipher(Cipher.DECRYPT_MODE, id, nonce).doFinal(bytes, 12, bytes.size - 12)
        val json = JSONObject(plain.decodeToString())
        require(json.getString("id") == id)
        return SyncRecord(id, json.getLong("updated_at_ms"), json.optJSONObject("item"))
    }
}

data class SyncMerge(val apply: List<SyncRecord>, val push: List<SyncRecord>)

/** Terbaru menang; bila waktunya sama, penghapusan menang, lalu isi cloud. */
fun mergeRecords(local: List<SyncRecord>, remote: List<SyncRecord>): SyncMerge {
    val mine = local.associateBy { it.id }.toSortedMap()
    val theirs = remote.associateBy { it.id }.toSortedMap()
    val apply = mutableListOf<SyncRecord>()
    val push = mutableListOf<SyncRecord>()
    theirs.forEach { (id, r) ->
        val l = mine[id]
        when {
            l == null -> apply += r
            l == r -> {}
            l.updatedAtMs > r.updatedAtMs || (l.updatedAtMs == r.updatedAtMs && l.item == null && r.item != null) -> push += l
            else -> apply += r
        }
    }
    push += mine.filterKeys { it !in theirs }.values
    return SyncMerge(apply, push)
}

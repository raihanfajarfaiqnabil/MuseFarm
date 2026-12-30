package id.raihanevermore.musefarm

import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.selection.toggleable
import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.text.format.DateUtils
import android.webkit.CookieManager
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.webkit.CookieManagerCompat
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewFeature
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.security.KeyStore
import java.util.Base64
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlin.coroutines.resume

private const val HOME = "https://muse.ai/"
/** Sama dengan Windows, agar cookie yang sering berganti tidak diunggah terus. */
private const val COOKIES_FOR = 15 * 60_000L
/** Token Firebase berlaku satu jam. */
private const val SESSION_FOR = 45 * 60_000L

/** Menyegel rahasia dengan kunci yang tidak bisa keluar dari HP ini. */
internal object SyncVault {
    private const val ALIAS = "musefarm-sync"

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(ALIAS, null) as SecretKey?)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        }.generateKey()
    }

    fun seal(text: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()) }
        return Base64.getEncoder().encodeToString(cipher.iv + cipher.doFinal(text.toByteArray()))
    }

    fun open(sealed: String): String? = runCatching {
        val bytes = Base64.getDecoder().decode(sealed)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes, 0, 12))
        cipher.doFinal(bytes, 12, bytes.size - 12).decodeToString()
    }.getOrNull()
}

private class Live(var session: CloudSession, var since: Long, val key: SyncKey) {
    var rev = ""
    var pending = true
}

/** Hanya disentuh dari thread utama; jaringan dan enkripsi berjalan di IO. */
internal object Sync {
    var email by mutableStateOf<String?>(null)
        private set
    var lastOk by mutableLongStateOf(0L)
        private set
    var error by mutableStateOf("")
        private set
    /** Bertambah tiap ada perubahan dari device lain, agar tampilan dimuat ulang. */
    var applied by mutableIntStateOf(0)
        private set
    /** Akun yang sesinya berganti; halamannya perlu dibuat ulang. */
    var renewed by mutableStateOf(emptySet<String>())

    private val mutex = Mutex()
    private val cloud = Cloud()
    private var ledger = SyncLedger()
    private var live: Live? = null
    private val cookieCache = HashMap<String, Pair<Long, JSONArray>>()

    /** Jumlah akun tersinkron dan yang sesi loginnya sudah tersimpan. */
    var counts by mutableStateOf(0 to 0)
        private set

    private fun count() {
        val accounts = ledger.records().mapNotNull { it.item }.filter { it.optString("kind") == "account" }
        counts = accounts.size to accounts.count { (it.optJSONArray("cookies")?.length() ?: 0) > 0 }
    }

    /** Baca ulang cookie sekarang, tanpa menunggu jeda 15 menit. */
    suspend fun now(context: Context, prefs: SharedPreferences, drafts: Drafts) {
        mutex.withLock {
            cookieCache.clear()
            live?.pending = true
        }
        cycle(context, prefs, drafts)
    }

    private fun store(context: Context) = context.getSharedPreferences("sync", Context.MODE_PRIVATE)

    /** Data untuk perangkat baru yang sudah disetujui lewat QR. */
    suspend fun handover(context: Context): Pair<CloudSession, JSONObject> = mutex.withLock {
        val saved = store(context)
        val refresh = checkNotNull(saved.getString("refresh", null)?.let(SyncVault::open)) { "Masuk lagi untuk sinkronisasi." }
        val passphrase = checkNotNull(saved.getString("passphrase", null)?.let(SyncVault::open)) { "Masuk lagi untuk sinkronisasi." }
        val session = withContext(Dispatchers.IO) { cloud.refresh(refresh) }
        session to JSONObject().put("email", saved.getString("email", "")).put("refresh", session.refreshToken)
            .put("passphrase", passphrase)
    }

    /** Masuk memakai data dari perangkat lain, tanpa login Google. */
    suspend fun adopt(context: Context, address: String, refresh: String, passphrase: String) {
        check(profilesAvailable()) { "Perbarui Android System WebView sebelum menyalakan sinkronisasi." }
        val session = withContext(Dispatchers.IO) { cloud.refresh(refresh) }
        pending = Pending(address, session, false)
        connect(context, passphrase)
    }

    /** Untuk fitur toko, yang juga berjalan saat aplikasi tidak dibuka. */
    fun refreshToken(context: Context): String? =
        store(context).getString("refresh", null)?.let(SyncVault::open)

    fun load(context: Context) {
        if (email != null) return
        val saved = store(context)
        email = saved.getString("email", null) ?: return
        ledger = saved.getString("ledger", null)?.let(SyncVault::open)
            ?.let { runCatching { SyncLedger.fromJson(it) }.getOrNull() } ?: SyncLedger()
        count()
    }

    private fun persist(context: Context) {
        check(store(context).edit().putString("ledger", SyncVault.seal(ledger.toJson())).commit())
    }

    /** `context` harus Activity, karena Google menampilkan pilihan akun. */
    /** Sudah masuk Google, tinggal kata sandi. `fresh` berarti belum pernah daftar. */
    class Pending(val email: String, val session: CloudSession, val fresh: Boolean)

    var pending by mutableStateOf<Pending?>(null)

    /** Token login Google lewat pemilih akun bawaan HP. `context` harus Activity. */
    suspend fun googleIdToken(context: Context): String {
        val option = GetSignInWithGoogleOption.Builder(WEB_CLIENT_ID).build()
        val result = CredentialManager.create(context)
            .getCredential(context, GetCredentialRequest.Builder().addCredentialOption(option).build())
        val credential = result.credential
        check(credential is CustomCredential && credential.type == GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL)
        return GoogleIdTokenCredential.createFrom(credential.data).idToken
    }

    /** Langkah 1: akun Google. Sekaligus memeriksa apakah sudah terdaftar. */
    suspend fun signIn(context: Context) = mutex.withLock {
        check(profilesAvailable()) { "Perbarui Android System WebView sebelum menyalakan sinkronisasi." }
        val idToken = googleIdToken(context)
        pending = withContext(Dispatchers.IO) {
            val login = cloud.signIn(idToken)
            val session = cloud.refresh(login.refreshToken)
            Pending(login.email, session, cloud.head(session) == null)
        }
    }

    /** Langkah 2: membuat atau memasukkan kata sandi sinkronisasi. */
    suspend fun connect(context: Context, passphrase: String) = mutex.withLock {
        val login = checkNotNull(pending) { "Masuk dengan Google dulu." }
        val session = login.session
        val key = withContext(Dispatchers.IO) { cloud.unlock(session, passphrase) }
        ledger = SyncLedger()
        cookieCache.clear()
        live = Live(session, System.currentTimeMillis(), key)
        check(store(context).edit().clear().putString("email", login.email)
            .putString("refresh", SyncVault.seal(session.refreshToken))
            .putString("passphrase", SyncVault.seal(passphrase)).commit())
        persist(context)
        lastOk = 0
        error = ""
        email = login.email
        pending = null
    }

    /** Data di HP ini dan di cloud dibiarkan. */
    suspend fun disconnect(context: Context) = mutex.withLock {
        store(context).edit().clear().commit()
        ledger = SyncLedger()
        live = null
        cookieCache.clear()
        count()
        email = null
        lastOk = 0
        error = ""
    }

    suspend fun cycle(context: Context, prefs: SharedPreferences, drafts: Drafts) = mutex.withLock {
        if (email == null || !profilesAvailable()) return@withLock
        try {
            val now = session(context)
            val changed = ledger.collect(gather(prefs), System.currentTimeMillis())
            val records = ledger.records()
            now.pending = now.pending || changed
            val rev = withContext(Dispatchers.IO) { cloud.head(now.session)?.rev.orEmpty() }
            if (now.pending || rev != now.rev) {
                val incoming = withContext(Dispatchers.IO) { cloud.sync(now.session, now.key, records) }
                var failed = false
                // Anggota grup harus sudah ada sebelum grupnya diterapkan.
                for (record in incoming.sortedBy { it.id.startsWith("group-") }) {
                    try {
                        apply(prefs, drafts, record)
                        applied++
                    } catch (e: CancellationException) { throw e }
                    catch (_: Exception) { failed = true }
                }
                ledger.markSynced()
                // Yang gagal diterapkan dicoba lagi pada putaran berikutnya.
                now.pending = failed
                now.rev = rev
                persist(context)
                count()
            }
            lastOk = System.currentTimeMillis()
            error = ""
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { error = message(e) }
    }

    fun message(e: Exception) = when {
        e is GetCredentialCancellationException -> ""
        e is AEADBadTagException -> "Kata sandi sinkronisasi salah. Samakan dengan device lain."
        e is Rejected && e.status in listOf(400, 401, 403) -> "Login cloud ditolak. Putuskan lalu masuk lagi."
        e is IllegalStateException -> e.message ?: "Sinkronisasi gagal."
        else -> "Belum bisa sinkron (${e.javaClass.simpleName}). Periksa internet."
    }

    private suspend fun session(context: Context): Live {
        val current = live
        val time = System.currentTimeMillis()
        if (current != null && time - current.since < SESSION_FOR) return current
        val saved = store(context)
        val refresh = checkNotNull(saved.getString("refresh", null)?.let(SyncVault::open)) { "Masuk lagi untuk sinkronisasi." }
        val passphrase = checkNotNull(saved.getString("passphrase", null)?.let(SyncVault::open)) { "Masuk lagi untuk sinkronisasi." }
        val next = withContext(Dispatchers.IO) {
            val session = cloud.refresh(refresh)
            if (current != null) current.also { it.session = session; it.since = time }
            else Live(session, time, cloud.unlock(session, passphrase))
        }
        saved.edit().putString("refresh", SyncVault.seal(next.session.refreshToken)).apply()
        live = next
        return next
    }

    /** Untuk Sampah: cookie sesi dibaca sebelum profilnya dihapus. */
    internal fun sessionOf(id: String) = cookies(id)

    internal fun restoreSession(id: String, cookies: JSONArray) {
        cookieCache.remove(id)
        if (cookies.length() == 0 || !profilesAvailable()) return
        val jar = jar(id)
        jar.setAcceptCookie(true)
        for (i in 0 until cookies.length()) {
            setCookieLine(cookies.getJSONObject(i))?.let { jar.setCookie(HOME, it, null) }
        }
        jar.flush()
        renewed = renewed + id
    }

    private fun jar(id: String): CookieManager =
        if (id == "default") CookieManager.getInstance()
        else ProfileStore.getInstance().getOrCreateProfile(id).cookieManager

    private fun cookies(id: String): JSONArray {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.GET_COOKIE_INFO)) return JSONArray()
        val found = CookieManagerCompat.getCookieInfo(jar(id), HOME).mapNotNull(::parseCookie)
            .sortedBy { it.getString("domain") + " " + it.getString("path") + " " + it.getString("name") }
        return JSONArray(found)
    }

    private fun gather(prefs: SharedPreferences): List<Pair<String, JSONObject>> {
        val out = mutableListOf<Pair<String, JSONObject>>()
        val time = System.currentTimeMillis()
        for (id in prefs.getStringSet("ids", emptySet()).orEmpty()) {
            // Profil bawaan HP lama tidak ikut disinkronkan.
            if (id == "default") continue
            val account = prefs.account(id)
            var cookies = JSONArray()
            // Hanya akun yang terbukti sudah masuk, agar cookie tamu tidak menimpa sesi asli.
            if (account.percent != null) {
                val cached = cookieCache[id]
                cookies = if (cached != null && time - cached.first < COOKIES_FOR) cached.second
                    else cookies(id).also { cookieCache[id] = time to it }
            }
            val tags = JSONArray(account.tags.split(',').map { it.trim() }.filter { it.isNotEmpty() })
            out += id to JSONObject().put("kind", "account").put("alias", account.name)
                .put("tags", tags).put("pinned", account.pinned).put("cookies", cookies)
        }
        for ((key, value) in prefs.all) {
            if (!key.startsWith("group-") || value !is String) continue
            val row = JSONArray(value)
            val members = (1 until row.length()).map { row.getString(it) }
            // Profil bawaan tidak ada di device lain.
            if (members.size < 2 || "default" in members) continue
            out += key to JSONObject().put("kind", "group").put("name", row.getString(0))
                .put("members", JSONArray(members))
        }
        for (card in prefs.cards()) {
            out += "board-" + card.getString("id") to card.put("kind", "card")
        }
        for (entry in prefs.entries()) {
            out += entry.id to JSONObject().put("kind", if (entry.skill) "skill" else "prompt")
                .put("id", entry.id).put("name", entry.name).apply {
                    if (entry.skill) put("description", entry.description).put("content", entry.body)
                    else put("text", entry.body)
                }
        }
        return out
    }

    private suspend fun apply(prefs: SharedPreferences, drafts: Drafts, record: SyncRecord) {
        val id = record.id
        val item = record.item
        var readBack: JSONArray? = null
        when (item?.getString("kind")) {
            null -> {
                if (id in prefs.getStringSet("ids", emptySet()).orEmpty()) {
                    prefs.removeAccount(id, drafts)
                    cookieCache.remove(id)
                    renewed = renewed + id
                } else if (id.startsWith("group-")) prefs.edit().removeGroup(id).apply()
                else if (id.startsWith("board-")) prefs.removeCard(id.removePrefix("board-"))
                else prefs.edit().remove("entry-$id").apply()
            }
            "account" -> {
                if (id == "default") return
                val ids = prefs.getStringSet("ids", emptySet()).orEmpty()
                val cookies = item.getJSONArray("cookies")
                val before = ledger.get(id)?.item?.optJSONArray("cookies")
                val newSession = cookies.length() > 0 && plain(before) != plain(cookies)
                val tags = item.getJSONArray("tags")
                val editor = prefs.edit().putStringSet("ids", ids + id)
                    .putString(id, item.getString("alias"))
                    .putString("tags-$id", (0 until tags.length()).joinToString(", ") { tags.getString(it) })
                    .putBoolean("pin-$id", item.getBoolean("pinned"))
                    // Jangan dihapus lagi oleh pembersih profil.
                    .putStringSet("removed-profiles", prefs.getStringSet("removed-profiles", emptySet()).orEmpty() - id)
                if (newSession) editor.putString("quota-$id", "Belum diperiksa").remove("stale-$id")
                else if (id !in ids) editor.putString("quota-$id", "Perlu masuk")
                check(editor.commit())
                if (newSession) {
                    val jar = jar(id)
                    jar.setAcceptCookie(true)
                    for (i in 0 until cookies.length()) {
                        val line = setCookieLine(cookies.getJSONObject(i)) ?: continue
                        suspendCancellableCoroutine { done -> jar.setCookie(HOME, line) { done.resume(Unit) } }
                    }
                    jar.flush()
                    readBack = cookies(id)
                    cookieCache.remove(id)
                    renewed = renewed + id
                }
            }
            "card" -> prefs.saveCard(item)
            "skill" -> prefs.saveEntry(Entry(true, item.getString("name"), item.getString("content"),
                item.getString("description"), id))
            "prompt" -> prefs.saveEntry(Entry(false, item.getString("name"), item.getString("text"), "", id))
            "group" -> {
                val members = item.getJSONArray("members")
                val row = JSONArray().put(item.getString("name"))
                for (i in 0 until members.length()) row.put(members.getString(i))
                prefs.edit().putString(id, row.toString()).apply()
            }
        }
        ledger.applied(record, readBack)
    }
}

@Composable
internal fun SyncSettings() {
    if (!profilesAvailable()) {
        WebViewHelp()
        return
    }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var passphrase by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf("") }
    val type = MaterialTheme.typography
    fun run(work: suspend () -> Unit) {
        busy = true
        failure = ""
        scope.launch {
            try { work() }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { failure = Sync.message(e) }
            finally { busy = false }
        }
    }
    val email = Sync.email
    val pending = Sync.pending
    if (email == null && pending == null) {
        Text("Akun, sesi login, grup, skill, dan prompt dienkripsi di HP ini lalu disamakan dengan device lain.",
            style = type.bodyMedium)
        Button({ run { Sync.signIn(context) } }, Modifier.fillMaxWidth(), enabled = !busy) { Text("Masuk dengan Google") }
        OutlinedButton({ run { Sync.signIn(context) } }, Modifier.fillMaxWidth(), enabled = !busy) {
            Text("Daftar dengan Google")
        }
    } else if (email == null && pending != null) {
        var again by remember { mutableStateOf("") }
        val fresh = pending.fresh
        Text(pending.email, style = type.bodyLarge)
        Text(if (fresh) "Akun baru. Buat kata sandi sinkronisasi untuk melindungi datamu."
            else "Akun sudah terdaftar. Masukkan kata sandi sinkronisasimu.", style = type.bodyMedium)
        var keep by remember { mutableStateOf(true) }
        var missing by remember { mutableStateOf(false) }
        // Akun lama: tawarkan kata sandi yang sudah disimpan.
        if (!fresh) LaunchedEffect(pending) { savedPassword(context, pending.email)?.let { passphrase = it } }
        PasswordField(passphrase, { passphrase = it }, "Kata sandi sinkronisasi",
            hint = if (fresh) "Minimal 12 karakter. Tidak bisa dipulihkan bila lupa." else null)
        if (fresh) PasswordField(again, { again = it }, "Ulangi kata sandi",
            isError = again.isNotEmpty() && again != passphrase)
        if (!fresh) TextButton({
            run {
                val found = savedPassword(context, pending.email)
                missing = found == null
                if (found != null) passphrase = found
            }
        }, enabled = !busy) { Text("Ambil dari Google Password Manager") }
        if (missing) Text("Belum ada kata sandi tersimpan untuk akun ini.", style = type.bodySmall)
        Row(Modifier.fillMaxWidth().toggleable(keep, role = Role.Checkbox) { keep = it },
            verticalAlignment = Alignment.CenterVertically) {
            Checkbox(keep, null)
            Text("Simpan di Google Password Manager", Modifier.padding(start = 10.dp), style = type.bodyMedium)
        }
        Button({
            run {
                val secret = passphrase
                Sync.connect(context, secret)
                passphrase = ""; again = ""
                if (keep) savePassword(context, pending.email, secret)
            }
        }, Modifier.fillMaxWidth(),
            enabled = !busy && passphrase.codePointCount(0, passphrase.length) >= 12 && (!fresh || again == passphrase)) {
            Text(if (fresh) "Buat akun" else "Masuk")
        }
        TextButton({ Sync.pending = null; passphrase = ""; again = "" }, enabled = !busy) { Text("Ganti akun Google") }
    } else if (email != null) {
        Text(email, style = type.bodyLarge)
        Text(if (Sync.lastOk == 0L) "Menunggu sinkron pertama…"
            else "Terakhir sinkron " + DateUtils.getRelativeTimeSpanString(Sync.lastOk), style = type.bodySmall)
        Text("${Sync.counts.first} akun tersinkron · ${Sync.counts.second} sesi login tersimpan", style = type.bodySmall)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val activity = context as MainActivity
            val prefs = context.getSharedPreferences("workspace", Context.MODE_PRIVATE)
            Button({ run { Sync.now(context.applicationContext, prefs, activity.drafts) } }, enabled = !busy) {
                Text("Sinkronkan sekarang")
            }
            TextButton({ run { Sync.disconnect(context) } }, enabled = !busy) { Text("Putuskan") }
        }
    }
    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    val problem = failure.ifEmpty { Sync.error }
    if (problem.isNotEmpty()) Text(problem, color = MaterialTheme.colorScheme.error, style = type.bodySmall)
}

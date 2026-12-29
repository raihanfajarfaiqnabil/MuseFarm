package id.raihanevermore.musefarm

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import kotlinx.coroutines.*
import org.json.JSONObject
import java.security.KeyPair

private const val WAIT_MS = 2 * 60 * 1000L

/** Data yang dipindahkan ke perangkat baru. */
private class Handover(val email: String, val refresh: String, val passphrase: String)

private sealed interface Step {
    /** QR tampil di HP ini. `keys` terisi bila HP ini perangkat baru. */
    class Show(val id: String, val keys: KeyPair?) : Step
    /** Menunggu pemilik mencocokkan angka sebelum akses diberikan. */
    class Approve(val id: String, val public: String, val existing: Boolean) : Step
    /** Perangkat baru menunggu jawaban. */
    class Wait(val id: String, val keys: KeyPair) : Step
    class Confirm(val data: Handover) : Step
}

private fun link(id: String, public: String?) =
    "musefarm://pair?id=$id" + (public?.let { "&k=$it" } ?: "")

private fun qr(text: String): android.graphics.Bitmap {
    val bits = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 600, 600)
    val pixels = IntArray(600 * 600) { if (bits[it % 600, it / 600]) android.graphics.Color.BLACK else android.graphics.Color.WHITE }
    return android.graphics.Bitmap.createBitmap(pixels, 600, 600, android.graphics.Bitmap.Config.ARGB_8888)
}

private fun scan(context: Context, done: (String) -> Unit, failed: (String) -> Unit) {
    val options = GmsBarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_QR_CODE).build()
    GmsBarcodeScanning.getClient(context, options).startScan()
        .addOnSuccessListener { done(it.rawValue.orEmpty()) }
        .addOnFailureListener { failed("Pemindai belum siap. Pastikan internet tersambung, lalu coba lagi.") }
}

/** Tombol login dan berbagi lewat QR, untuk HP yang sudah maupun belum masuk. */
@Composable
internal fun PairSection() {
    val context = LocalContext.current.applicationContext
    val activity = LocalContext.current
    val scope = rememberCoroutineScope()
    val linked = Sync.email != null
    var step by remember { mutableStateOf<Step?>(null) }
    var note by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }

    fun fail(text: String) {
        step = null
        note = text
    }

    fun run(block: suspend () -> Unit) {
        busy = true
        scope.launch {
            try { block() }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { fail(Sync.message(e)) }
            finally { busy = false }
        }
    }

    fun read(text: String) {
        val uri = Uri.parse(text)
        // QR "Hubungkan perangkat" dari laptop dibuka di browser HP.
        if (uri.scheme == "https" && uri.host?.endsWith(".ts.net") == true) {
            try {
                activity.startActivity(Intent(Intent.ACTION_VIEW, uri))
                note = ""
            } catch (_: ActivityNotFoundException) {
                fail("Tidak ada browser untuk membuka alamat laptop.")
            }
            return
        }
        val id = uri.getQueryParameter("id").orEmpty()
        val public = uri.getQueryParameter("k")
        if (uri.scheme != "musefarm" || uri.host != "pair" || !id.matches(Regex("[0-9a-f]{32}"))) {
            return fail("Itu bukan kode QR MuseFarm.")
        }
        if (public != null) {
            // Perangkat baru menampilkan kuncinya; HP ini yang memberi akses.
            if (!linked) return fail("Masuk dulu di HP ini sebelum memberi akses ke perangkat lain.")
            step = Step.Approve(id, public, existing = false)
        } else {
            if (linked) return fail("HP ini sudah masuk. Kode itu untuk perangkat yang belum masuk.")
            run {
                val keys = PairCrypto.newKeys()
                withContext(Dispatchers.IO) {
                    Cloud().pairWrite(null, id, "pub", PairCrypto.publicText(keys.public), existing = false)
                }
                step = Step.Wait(id, keys)
            }
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        // HP tanpa pemisah sesi hanya bisa membuka MuseFarm milik laptop.
        if (!profilesAvailable()) {
            Text("HP ini belum bisa menerima akun. Pindai QR \"Hubungkan perangkat\" di laptop untuk memakainya dari sini.",
                style = MaterialTheme.typography.bodySmall)
        } else if (!linked) Button({
            note = ""
            val keys = PairCrypto.newKeys()
            step = Step.Show(PairCrypto.newId(), keys)
        }, Modifier.fillMaxWidth(), enabled = !busy) { Text("Masuk dengan QR") }
        else Button({
            note = ""
            step = Step.Show(PairCrypto.newId(), null)
        }, Modifier.fillMaxWidth(), enabled = !busy) { Text("Bagikan akun lewat QR") }
        OutlinedButton({
            note = ""
            scan(activity, ::read, ::fail)
        }, Modifier.fillMaxWidth(), enabled = !busy) { Text(if (linked) "Pindai QR perangkat baru atau laptop" else "Pindai QR") }
        if (note.isNotEmpty()) Text(note, style = MaterialTheme.typography.bodySmall)
    }

    // Menunggu perangkat lain, paling lama dua menit.
    val current = step
    LaunchedEffect(current) {
        val id = when (current) {
            is Step.Show -> current.id
            is Step.Wait -> current.id
            else -> return@LaunchedEffect
        }
        val keys = (current as? Step.Wait)?.keys ?: (current as? Step.Show)?.keys
        val until = System.currentTimeMillis() + WAIT_MS
        while (System.currentTimeMillis() < until) {
            delay(2000)
            val slot = withContext(Dispatchers.IO) { runCatching { Cloud().pairRead(id) }.getOrNull() } ?: continue
            if (keys == null) {
                val public = slot.public ?: continue
                step = Step.Approve(id, public, existing = true)
                return@LaunchedEffect
            }
            val box = slot.box ?: continue
            val data = PairCrypto.open(id, keys.private, box)?.let { JSONObject(it.decodeToString()) }
            withContext(Dispatchers.IO) { Cloud().pairDelete(id) }
            if (data == null) fail("Data pairing tidak bisa dibuka. Ulangi.")
            else step = Step.Confirm(Handover(data.getString("email"), data.getString("refresh"), data.getString("passphrase")))
            return@LaunchedEffect
        }
        fail("Kode sudah kedaluwarsa. Ulangi.")
    }

    val cancel = { step = null }
    when (val s = step) {
        is Step.Show -> AlertDialog(cancel, title = { Text(if (s.keys != null) "Masuk dengan QR" else "Bagikan akun") },
            text = {
                val public = s.keys?.let { PairCrypto.publicText(it.public) }
                val image = remember(s) { qr(link(s.id, public)).asImageBitmap() }
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Image(image, "Kode QR", Modifier.size(240.dp).background(Color.White).padding(6.dp))
                    Text(if (s.keys != null) "Di HP yang sudah masuk: Setelan, lalu \"Pindai QR perangkat baru\"."
                        else "Di HP baru: tekan \"Pindai QR\". Jangan kirim gambar kode ini ke siapa pun.")
                    if (public != null) Text("Angka: " + PairCrypto.code(s.id, public), style = MaterialTheme.typography.titleLarge)
                }
            }, confirmButton = { TextButton(cancel) { Text("Batal") } })
        is Step.Wait -> AlertDialog(cancel, title = { Text("Menunggu persetujuan") },
            text = {
                Column {
                    Text("Cocokkan angka ini, lalu izinkan di perangkat yang sudah masuk.")
                    Text(PairCrypto.code(s.id, PairCrypto.publicText(s.keys.public)), style = MaterialTheme.typography.headlineSmall)
                }
            }, confirmButton = { TextButton(cancel) { Text("Batal") } })
        is Step.Approve -> AlertDialog(cancel, title = { Text("Izinkan perangkat baru?") },
            text = {
                Column {
                    Text("Perangkat itu akan mendapat semua akun dan sesi login. Pastikan angkanya sama dan itu perangkatmu.")
                    Text(PairCrypto.code(s.id, s.public), style = MaterialTheme.typography.headlineSmall)
                }
            },
            dismissButton = { TextButton(cancel) { Text("Tolak") } },
            confirmButton = {
                TextButton({
                    step = null
                    run {
                        val (session, data) = Sync.handover(context)
                        val box = PairCrypto.seal(s.id, s.public, data.toString().toByteArray())
                        withContext(Dispatchers.IO) { Cloud().pairWrite(session, s.id, "box", box, s.existing) }
                        note = "Akses dikirim ke perangkat baru."
                    }
                }) { Text("Izinkan") }
            })
        is Step.Confirm -> AlertDialog(cancel, title = { Text("Masuk sebagai ${s.data.email}?") },
            text = { Text("Lanjutkan hanya bila ini akunmu.") },
            dismissButton = { TextButton(cancel) { Text("Batal") } },
            confirmButton = {
                TextButton({
                    step = null
                    run {
                        Sync.adopt(context, s.data.email, s.data.refresh, s.data.passphrase)
                        note = "Berhasil masuk."
                    }
                }) { Text("Masuk") }
            })
        null -> Unit
    }
}

package id.raihanevermore.musefarm

import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.*
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private const val DANA = "id.dana"

private fun book(context: Context) = context.getSharedPreferences("payments", Context.MODE_PRIVATE)

private fun log(context: Context, line: String) {
    val time = SimpleDateFormat("dd/MM HH:mm", Locale.US).format(Date())
    val lines = listOf("$time  $line") + book(context).getString("log", "").orEmpty().lines().filter { it.isNotBlank() }
    book(context).edit().putString("log", lines.take(15).joinToString("\n")).apply()
}

/**
 * Hanya aktif bila pemilik toko memberi akses notifikasi. Yang dibaca cuma notifikasi DANA,
 * dan yang dipakai cuma nominalnya.
 */
class PaymentListener : NotificationListenerService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        if (sbn.packageName != DANA) return
        val extras = sbn.notification.extras
        val text = listOf(Notification.EXTRA_TITLE, Notification.EXTRA_TEXT, Notification.EXTRA_BIG_TEXT)
            .mapNotNull { extras.getCharSequence(it)?.toString() }.distinct().joinToString(" ")
        val amount = incomingAmount(text) ?: return
        // Notifikasi yang dimunculkan ulang tidak diproses dua kali.
        val seen = "${sbn.key}:$amount:${sbn.notification.`when`}"
        if (book(this).getString("seen", null) == seen) return
        book(this).edit().putString("seen", seen).apply()
        val app = applicationContext
        val posted = sbn.postTime
        scope.launch {
            repeat(3) { attempt ->
                try {
                    val session = Cloud().refresh(checkNotNull(Sync.refreshToken(app)))
                    val done = Cloud().approvePayment(session, amount, posted)
                    log(app, "Rp$amount: " + if (done) "pesanan disetujui" else "tidak ada pesanan yang cocok")
                    return@launch
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    if (attempt == 2) log(app, "Rp$amount: gagal, setujui manual di halaman admin")
                    else delay(20_000)
                }
            }
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}

/** Hanya muncul untuk akun admin toko. */
@Composable
internal fun PaymentSetting() {
    val context = LocalContext.current
    var admin by remember { mutableStateOf(false) }
    LaunchedEffect(Sync.email) {
        admin = Sync.email != null && withContext(Dispatchers.IO) {
            runCatching {
                Cloud().isAdmin(Cloud().refresh(checkNotNull(Sync.refreshToken(context))))
            }.getOrDefault(false)
        }
    }
    if (!admin) return
    val me = ComponentName(context, PaymentListener::class.java).flattenToString()
    val on = Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners")
        .orEmpty().split(':').contains(me)
    Text("Admin toko", style = MaterialTheme.typography.titleMedium)
    Text(if (on) "Deteksi pembayaran DANA aktif. Biarkan HP ini tersambung internet."
        else "Izinkan akses notifikasi agar pembayaran QRIS disetujui otomatis. Bila tombolnya abu-abu, " +
            "buka Info aplikasi MuseFarm, menu titik tiga, lalu \"Izinkan setelan terbatas\".")
    OutlinedButton({ context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }) {
        Text(if (on) "Atur akses notifikasi" else "Aktifkan deteksi pembayaran")
    }
    val history = book(context).getString("log", "").orEmpty()
    if (history.isNotEmpty()) Text(history, style = MaterialTheme.typography.bodySmall)
}

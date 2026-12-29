package id.raihanevermore.musefarm

import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.content.SharedPreferences
import android.os.SystemClock
import android.view.Window
import android.view.WindowManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp

/** Jeda agar pindah sebentar, misalnya memilih berkas, tidak mengunci. */
private const val GRACE = 60_000L

internal fun shouldLock(enabled: Boolean, leftAt: Long?, now: Long) =
    enabled && leftAt != null && now - leftAt >= GRACE

/** Hidup selama proses; aplikasi yang baru dibuka selalu terkunci bila kuncinya menyala. */
internal object AppLock {
    var locked by mutableStateOf(false)
    private var started = false
    private var leftAt: Long? = null

    private fun enabled(prefs: SharedPreferences) = prefs.getBoolean("app-lock", false)

    fun start(prefs: SharedPreferences) {
        if (!started) locked = enabled(prefs)
        started = true
    }

    fun left() { if (!locked) leftAt = SystemClock.elapsedRealtime() }

    fun returned(prefs: SharedPreferences) {
        if (shouldLock(enabled(prefs), leftAt, SystemClock.elapsedRealtime())) locked = true
        leftAt = null
    }
}

/** Saat kunci menyala, isi aplikasi tidak tampil di daftar aplikasi terbaru atau tangkapan layar. */
internal fun shield(window: Window, on: Boolean) {
    if (on) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
    else window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
}

private fun keyguard(context: Context) = context.getSystemService(KeyguardManager::class.java)

/** Meminta sidik jari, pola, atau PIN milik HP. */
@Composable
private fun rememberUnlock(done: () -> Unit): () -> Unit {
    val context = LocalContext.current
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (it.resultCode == android.app.Activity.RESULT_OK) done()
    }
    return {
        @Suppress("DEPRECATION")
        val intent = keyguard(context).createConfirmDeviceCredentialIntent("MuseFarm", "Buka kunci untuk melanjutkan")
        // Tanpa kunci layar tidak ada yang bisa diperiksa.
        if (intent == null) done() else ask.launch(intent)
    }
}

@Composable
internal fun LockScreen() {
    val unlock = rememberUnlock { AppLock.locked = false }
    LaunchedEffect(Unit) { unlock() }
    Column(Modifier.fillMaxSize().padding(32.dp), Arrangement.Center, Alignment.CenterHorizontally) {
        Image(painterResource(R.drawable.logo), null, Modifier.size(112.dp).clip(corners.large))
        Text("MuseFarm terkunci", Modifier.padding(vertical = 20.dp), style = MaterialTheme.typography.titleLarge)
        Button(unlock) { Text("Buka kunci") }
    }
}

@Composable
internal fun AppLockSetting(prefs: SharedPreferences) {
    val context = LocalContext.current
    var on by remember { mutableStateOf(prefs.getBoolean("app-lock", false)) }
    var note by remember { mutableStateOf("") }
    // Menyalakan dan mematikan sama-sama harus lolos kunci HP.
    val confirm = rememberUnlock {
        on = !on
        prefs.edit().putBoolean("app-lock", on).apply()
        (context as? Activity)?.let { shield(it.window, on) }
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("Kunci aplikasi")
            Text("Minta sidik jari atau PIN HP saat dibuka, dan blokir tangkapan layar.", style = MaterialTheme.typography.bodySmall)
        }
        Switch(on, {
            if (keyguard(context).isDeviceSecure) { note = ""; confirm() }
            else note = "Pasang dulu kunci layar di pengaturan HP."
        })
    }
    if (note.isNotEmpty()) Text(note, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
}

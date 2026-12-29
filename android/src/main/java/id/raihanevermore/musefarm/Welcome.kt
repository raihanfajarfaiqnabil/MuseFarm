package id.raihanevermore.musefarm

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

/** Layar pertama: masuk supaya data ikut ke device lain, atau dilewati. */
@Composable
internal fun Welcome(done: () -> Unit) {
    val t = MaterialTheme.typography
    Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Spacer(Modifier.height(24.dp))
        Image(painterResource(R.drawable.logo), null, Modifier.size(120.dp).clip(corners.extraLarge))
        Text("Selamat datang di MuseFarm", style = t.headlineSmall, textAlign = TextAlign.Center)
        Text("Masuk agar akun dan sesi Muse ikut ke HP dan laptop lain.", textAlign = TextAlign.Center,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        Section("Masuk atau daftar", 0) { SyncSettings() }
        Section("Pakai QR", 1) { PairSection() }
        if (Sync.email != null) Button(done, Modifier.fillMaxWidth()) { Text("Mulai") }
        else TextButton(done) { Text("Lewati, pakai tanpa akun") }
    }
}

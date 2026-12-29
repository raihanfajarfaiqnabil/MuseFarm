package id.raihanevermore.musefarm

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.webkit.WebViewCompat

/** Tampil bila WebView HP terlalu lama untuk memisahkan sesi tiap akun. */
@Composable
internal fun WebViewHelp() {
    val context = LocalContext.current
    val engine = remember { WebViewCompat.getCurrentWebViewPackage(context) }
    val name = engine?.packageName ?: "com.google.android.webview"
    var note by remember { mutableStateOf("") }
    Text("Komponen web di HP ini perlu diperbarui sebelum bisa masuk. " +
        "Perbarui, tutup MuseFarm sepenuhnya, lalu buka lagi.", style = MaterialTheme.typography.bodyMedium)
    Text("Terpasang: $name ${engine?.versionName.orEmpty()}", style = MaterialTheme.typography.bodySmall)
    Button({
        try {
            context.startActivity(Intent(Intent.ACTION_VIEW,
                Uri.parse("https://play.google.com/store/apps/details?id=$name")))
        } catch (_: ActivityNotFoundException) {
            note = "Buka Play Store lalu cari \"Android System WebView\"."
        }
    }, Modifier.fillMaxWidth()) { Text("Perbarui di Play Store") }
    if (note.isNotEmpty()) Text(note, style = MaterialTheme.typography.bodySmall)
}

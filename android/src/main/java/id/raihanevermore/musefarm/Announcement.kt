package id.raihanevermore.musefarm

import android.content.Context
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import java.net.URL
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONObject

private const val SOURCE = "https://firestore.googleapis.com/v1/projects/musefarmapp/databases/(default)/documents/announcements/current"

private class News(val id: String, val text: String)

private fun latestNews(): News? {
    val connection = URL(SOURCE).openConnection() as HttpsURLConnection
    return try {
        connection.connectTimeout = 6_000
        connection.readTimeout = 6_000
        if (connection.responseCode != 200) return null
        val document = JSONObject(connection.inputStream.bufferedReader().use { it.readText() })
        val fields = document.getJSONObject("fields")
        val text = fields.optJSONObject("text")?.optString("stringValue").orEmpty()
        val active = fields.optJSONObject("active")?.optBoolean("booleanValue") == true
        if (active && text.isNotBlank()) News(document.getString("updateTime"), text.take(1000)) else null
    } finally {
        connection.disconnect()
    }
}

/** Kabar dari admin, muncul sekali untuk tiap pengumuman baru. */
@Composable
internal fun Announcement() {
    val context = LocalContext.current
    val seen = remember { context.getSharedPreferences("pengumuman", Context.MODE_PRIVATE) }
    var news by remember { mutableStateOf<News?>(null) }
    LaunchedEffect(Unit) {
        while (true) {
            val found = withContext(Dispatchers.IO) { runCatching { latestNews() }.getOrNull() }
            news = found?.takeIf { it.id != seen.getString("dibaca", null) }
            delay(10 * 60 * 1000L)
        }
    }
    val current = news ?: return
    fun close() {
        seen.edit().putString("dibaca", current.id).apply()
        news = null
    }
    AlertDialog({ close() }, title = { Text("Pengumuman") }, text = { Text(current.text) },
        confirmButton = { TextButton({ close() }) { Text("Mengerti") } })
}

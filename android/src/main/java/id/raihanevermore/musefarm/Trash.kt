package id.raihanevermore.musefarm

import android.content.SharedPreferences
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import org.json.JSONArray
import org.json.JSONObject
import java.text.DateFormat
import java.util.Date

/** Akun yang dihapus, masih bisa dipulihkan selama 30 hari. Sesinya disegel. */
internal const val TRASH_MS = 30L * 24 * 60 * 60 * 1000

internal fun expired(deletedAt: Long, now: Long) = now - deletedAt >= TRASH_MS

internal data class Trashed(val id: String, val data: JSONObject)

internal object Trash {
    fun keep(prefs: SharedPreferences, id: String) {
        // Profil bawaan HP lama tidak bisa dibuat ulang.
        if (id == "default") return
        val account = prefs.account(id)
        val session = runCatching { Sync.sessionOf(id) }.getOrDefault(JSONArray())
        val sealed = if (session.length() == 0) ""
            else runCatching { SyncVault.seal(session.toString()) }.getOrDefault("")
        val data = JSONObject().put("name", account.name).put("tags", account.tags)
            .put("pinned", account.pinned).put("time", System.currentTimeMillis()).put("session", sealed)
        prefs.edit().putString("trash-$id", data.toString()).apply()
    }

    fun list(prefs: SharedPreferences): List<Trashed> {
        val now = System.currentTimeMillis()
        val all = prefs.all.mapNotNull { (key, value) ->
            if (!key.startsWith("trash-") || value !is String) null
            else Trashed(key.removePrefix("trash-"), JSONObject(value))
        }
        val (old, kept) = all.partition { expired(it.data.getLong("time"), now) }
        old.forEach { drop(prefs, it.id) }
        return kept.sortedByDescending { it.data.getLong("time") }
    }

    fun drop(prefs: SharedPreferences, id: String) = prefs.edit().remove("trash-$id").apply()

    fun restore(prefs: SharedPreferences, item: Trashed) {
        val id = item.id
        val ids = prefs.getStringSet("ids", emptySet()).orEmpty()
        if (id !in ids) {
            val sealed = item.data.getString("session")
            val session = JSONArray(if (sealed.isEmpty()) "[]" else SyncVault.open(sealed) ?: "[]")
            prefs.edit().putStringSet("ids", ids + id)
                .putString(id, item.data.getString("name"))
                .putString("tags-$id", item.data.getString("tags"))
                .putBoolean("pin-$id", item.data.getBoolean("pinned"))
                .putString("quota-$id", if (session.length() > 0) "Belum diperiksa" else "Perlu masuk")
                // Jangan dihapus oleh pembersih profil.
                .putStringSet("removed-profiles", prefs.getStringSet("removed-profiles", emptySet()).orEmpty() - id)
                .apply()
            Sync.restoreSession(id, session)
        }
        drop(prefs, id)
    }
}

@Composable
internal fun TrashList(prefs: SharedPreferences, refreshed: () -> Unit) {
    var items by remember { mutableStateOf(Trash.list(prefs)) }
    var removing by remember { mutableStateOf<Trashed?>(null) }
    val small = MaterialTheme.typography.bodySmall
    Text("Akun yang dihapus bisa dipulihkan selama 30 hari.", style = small)
    if (items.isEmpty()) Text("Kosong.", style = small)
    for (item in items) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(item.data.getString("name"))
                Text("Dihapus " + DateFormat.getDateInstance().format(Date(item.data.getLong("time"))), style = small)
            }
            TextButton({ Trash.restore(prefs, item); items = Trash.list(prefs); refreshed() }) { Text("Pulihkan") }
            TextButton({ removing = item }) { Text("Buang") }
        }
    }
    removing?.let { item ->
        AlertDialog({ removing = null }, title = { Text("Buang selamanya?") },
            text = { Text("“${item.data.getString("name")}” tidak bisa dipulihkan lagi.") },
            dismissButton = { TextButton({ removing = null }) { Text("Batal") } },
            confirmButton = {
                TextButton({ Trash.drop(prefs, item.id); removing = null; items = Trash.list(prefs) }) { Text("Buang") }
            })
    }
}

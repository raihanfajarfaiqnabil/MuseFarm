package id.raihanevermore.musefarm

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

@Composable
fun VpnSettings() {
    val scope = rememberCoroutineScope()
    val permit = rememberVpnPermission()
    var editing by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf("") }
    var guide by rememberSaveable { mutableStateOf(false) }
    val route = Routes.effective(Routes.GLOBAL)
    val ready = Routes.allowed(Routes.GLOBAL)
    fun connect() = permit(Routes.effective(Routes.GLOBAL)) {
        busy = true
        problem = ""
        scope.launch { try { problem = Routes.use(Routes.GLOBAL).orEmpty() } finally { busy = false } }
    }
    val small = MaterialTheme.typography.bodySmall
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(when {
            busy -> "Menyambungkan…"
            route == null -> "Belum bisa dipakai. Atur ulang jalurnya."
            route.kind == Kind.Direct -> Routes.name(route)
            else -> Routes.name(route) + if (ready) " · tersambung" else " · belum tersambung"
        })
        Text("Dipakai semua akun yang tidak punya jalur sendiri. Jalur per akun diatur lewat ⋮ di kartu akun.", style = small)
        if (problem.isNotEmpty()) Text(problem, color = MaterialTheme.colorScheme.error, style = small)
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        else Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton({ editing = true }) { Text("Atur jalur umum") }
            if (route != null && route.kind != Kind.Direct) {
                if (ready) TextButton({ Routes.close() }) { Text("Putuskan") }
                else TextButton({ connect() }) { Text("Sambungkan") }
            }
        }
        TextButton({ guide = !guide }) { Text(if (guide) "Tutup panduan WireGuard" else "Cara pakai WireGuard") }
        if (guide) {
            Text("1. Siapkan berkas .conf khusus HP dari penyedia VPN. Gunakan satu peer, Endpoint, DNS, dan rute penuh IPv4. Jika memakai IPv6, sertakan rute penuh IPv6.", style = small)
            Text("2. Ketuk Atur jalur umum, pilih WireGuard, pilih berkasnya, lalu simpan dan setujui permintaan Android.", style = small)
            Text("3. Jalur tersambung sendiri saat akun dibuka, juga setelah aplikasi ditutup. Jika gagal, Muse tidak dibuka.", style = small)
        }
    }
    if (editing) RouteDialog(Routes.GLOBAL, "Umum") { saved ->
        editing = false
        problem = ""
        if (saved && Routes.effective(Routes.GLOBAL)?.kind != Kind.Direct) connect()
    }
}

package id.raihanevermore.musefarm

import android.app.Activity
import android.net.VpnService
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*

/** Meminta izin VPN Android bila jalurnya WireGuard, lalu memanggil balik dengan hasilnya. */
@Composable
internal fun rememberVpnPermission(): (RouteConfig?, (Boolean) -> Unit) -> Unit {
    val context = LocalContext.current
    var answer by remember { mutableStateOf<((Boolean) -> Unit)?>(null) }
    val ask = rememberLauncherForActivityResult(StartActivityForResult()) {
        answer?.invoke(it.resultCode == Activity.RESULT_OK)
        answer = null
    }
    return { route, then ->
        if (!Routes.needsPermission(route)) then(true)
        else try {
            val intent = VpnService.prepare(context)
            if (intent == null) then(true) else {
                answer = then
                ask.launch(intent)
            }
        } catch (_: Exception) { then(false) }
    }
}

/** Menampilkan [content] hanya setelah jalur akun ini aktif. */
@Composable
internal fun ColumnScope.RouteGate(id: String, name: String, close: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    if (Routes.allowed(id)) {
        content()
        return
    }
    var attempt by remember(id) { mutableIntStateOf(0) }
    var problem by remember(id) { mutableStateOf<String?>(null) }
    var editing by remember(id) { mutableStateOf(false) }
    val permit = rememberVpnPermission()
    LaunchedEffect(id, attempt) {
        problem = null
        problem = Routes.use(id)
    }
    BackHandler(onBack = close)
    Column(Modifier.weight(1f).fillMaxWidth().padding(24.dp), verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally) {
        val message = problem
        if (message == null) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            Text("Berpindah ke jalur $name…", Modifier.padding(vertical = 16.dp), style = MaterialTheme.typography.titleMedium)
        } else {
            Text(message, Modifier.padding(bottom = 16.dp), style = MaterialTheme.typography.titleMedium)
            Button({ permit(Routes.effective(id)) { attempt++ } }) { Text("Coba lagi") }
            OutlinedButton({ editing = true }) { Text("Atur jalur") }
        }
        TextButton(close) { Text("Batal") }
    }
    // Akun yang mengikuti jalur umum diperbaiki lewat jalur umumnya.
    val shared = Routes.config(id)?.kind == Kind.Inherit
    if (editing) RouteDialog(if (shared) Routes.GLOBAL else id, if (shared) "Umum" else name) { saved ->
        editing = false
        if (saved) attempt++
    }
}

@Composable
internal fun RouteDialog(id: String, name: String, close: (saved: Boolean) -> Unit) {
    var loaded by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { Routes.load(); loaded = true }
    if (!loaded) return
    val old = remember { Routes.config(id) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val permit = rememberVpnPermission()
    val global = id == Routes.GLOBAL
    var kind by remember { mutableStateOf(old?.kind ?: Kind.Inherit) }
    var address by remember { mutableStateOf(old?.takeIf { it.kind == Kind.Proxy }?.value.orEmpty()) }
    var file by remember { mutableStateOf<String?>(null) }
    var exposing by remember { mutableStateOf(false) }
    var user by remember { mutableStateOf(old?.user.orEmpty()) }
    var password by remember { mutableStateOf("") }
    var country by remember { mutableStateOf(old?.country.orEmpty()) }
    var busy by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf("") }
    val route = when (kind) {
        Kind.Proxy -> proxyRoute(address, user, password, country, old)
        Kind.WireGuard -> tunnelRoute(file, country, old)
        else -> RouteConfig(kind)
    }
    val small = MaterialTheme.typography.bodySmall
    val pick = rememberLauncherForActivityResult(OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            busy = true
            result = ""
            try {
                file = withContext(Dispatchers.IO) {
                    require(uri.scheme == "content")
                    requireNotNull(context.contentResolver.openInputStream(uri)).use(::readTunnel)
                        .also { parseTunnel(it, context.packageName) }
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) {
                result = "Periksa konfigurasi WireGuard. Gunakan satu peer, DNS, Endpoint dan rute penuh tanpa daftar aplikasi."
            } finally { busy = false }
        }
    }
    fun save() {
        busy = true
        permit(route) { granted ->
            if (!granted) {
                busy = false
                result = "Android tidak mengizinkan VPN, jadi jalur belum disimpan."
            } else scope.launch {
                try {
                    val problem = Routes.save(id, route!!)
                    if (problem == null) close(true) else result = problem
                } finally { busy = false }
            }
        }
    }
    if (exposing) AlertDialog({ exposing = false }, title = { Text("Pakai internet biasa?") },
        text = { Text(if (global) "Semua akun yang mengikuti jalur umum terhubung tanpa VPN atau proxy. Muse melihat IP asli HP ini."
            else "Akun ini terhubung tanpa VPN atau proxy. Muse melihat IP asli HP ini.") },
        dismissButton = { TextButton({ exposing = false }) { Text("Batal") } },
        confirmButton = { Button({ exposing = false; save() }) { Text("Lanjutkan") } })
    AlertDialog({ if (!busy) close(false) }, title = { Text("Jalur “$name”") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            // Jalur umum tanpa pengaturan berarti internet biasa.
            val choices = if (global) listOf(Kind.Inherit to "Internet biasa", Kind.WireGuard to "WireGuard", Kind.Proxy to "Proxy")
                else listOf(Kind.Inherit to "Ikut jalur umum", Kind.WireGuard to "WireGuard khusus", Kind.Proxy to "Proxy khusus",
                    Kind.Direct to "Internet biasa")
            choices.forEach { (value, label) ->
                val usable = Routes.supported || value == Kind.Inherit || (global && value == Kind.WireGuard)
                Row(Modifier.fillMaxWidth().clickable(enabled = !busy && usable) { kind = value; result = "" },
                    verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(kind == value, null, Modifier.padding(12.dp), enabled = usable)
                    Text(label)
                }
            }
            if (!Routes.supported) Text("Perbarui Android System WebView untuk semua pilihan jalur.", style = small)
            if (kind == Kind.WireGuard) {
                OutlinedButton({ pick.launch(arrayOf("*/*")) }, enabled = !busy) { Text("Pilih berkas .conf") }
                Text(when {
                    file != null -> "Berkas baru siap disimpan."
                    route != null || old?.kind == Kind.WireGuard -> "Berkas sudah tersimpan di HP ini."
                    else -> "Belum ada berkas."
                }, style = small)
                Text("Berkas disimpan terenkripsi. VPN lain di HP bisa terputus saat jalur ini dipakai.", style = small)
            }
            if (kind == Kind.Proxy) {
                OutlinedTextField(address, { address = it; result = "" }, singleLine = true, enabled = !busy,
                    label = { Text("Alamat proxy") }, placeholder = { Text("socks5://host:port") },
                    supportingText = { Text("socks5:// atau http://") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
                OutlinedTextField(user, { user = it; result = "" }, singleLine = true, enabled = !busy,
                    label = { Text("Username (opsional)") },
                    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false))
                OutlinedTextField(password, { password = it; result = "" }, singleLine = true, enabled = !busy,
                    label = { Text("Password (opsional)") }, visualTransformation = PasswordVisualTransformation(),
                    supportingText = { if (old?.password?.isNotEmpty() == true) Text("Kosongkan untuk memakai yang lama.") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
            }
            if (kind == Kind.Proxy || kind == Kind.WireGuard) OutlinedTextField(country, { country = it.take(2); result = "" },
                singleLine = true, enabled = !busy, label = { Text("Negara (opsional)") }, placeholder = { Text("SG") },
                supportingText = { Text("Muse tidak dibuka bila negaranya berbeda.") },
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters))
            if (kind == Kind.Proxy) {
                TextButton({
                    busy = true
                    result = "Menguji jalur…"
                    scope.launch {
                        try {
                            val exit = parseProxy(route!!.value, route.user, route.password)?.let { Routes.exit(it) }
                            result = exit?.let { "IP ${it.ip} · ${it.country}" } ?: "Jalur tidak tersambung. Periksa alamat, username, dan password."
                        } finally { busy = false }
                    }
                }, enabled = route != null && !busy) { Text("Uji jalur") }
                Text("Panggilan suara dan video Muse tidak berfungsi lewat proxy.", style = small)
            }
            if (result.isNotEmpty()) Text(result, style = MaterialTheme.typography.bodyMedium)
        }
    }, dismissButton = { TextButton({ close(false) }, enabled = !busy) { Text("Batal") } },
        confirmButton = { Button({
            val bare = kind == Kind.Direct || (global && kind == Kind.Inherit)
            if (bare && Routes.effective(id)?.kind != Kind.Direct) exposing = true else save()
        }, enabled = route != null && !busy) { Text("Simpan") } })
}

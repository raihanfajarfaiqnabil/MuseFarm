package id.raihanevermore.musefarm

import android.content.Context
import android.content.SharedPreferences
import android.net.VpnService
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.*
import androidx.webkit.Profile
import androidx.webkit.ProfileStore
import androidx.webkit.ProxyConfig
import androidx.webkit.ProxyController
import androidx.webkit.WebViewFeature
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URL
import java.util.Collections
import java.util.WeakHashMap
import java.util.concurrent.Executor
import javax.net.ssl.HttpsURLConnection
import kotlin.coroutines.resume

internal data class Exit(val ip: String, val country: String)

internal fun readTrace(text: String): Exit? {
    fun field(name: String) = text.lineSequence().firstOrNull { it.startsWith("$name=") }
        ?.substringAfter('=')?.trim()?.ifEmpty { null }
    return Exit(field("ip") ?: return null, field("loc") ?: return null)
}

/** `null` berarti jalur boleh dibuka. */
internal fun exitProblem(exit: Exit?, country: String): String? = when {
    exit == null -> "Jalur tidak tersambung, jadi Muse tidak dibuka."
    country.isNotEmpty() && exit.country != country ->
        "Jalur keluar dari ${exit.country}, bukan $country, jadi Muse tidak dibuka."
    else -> null
}

private fun countryCode(text: String) = text.trim().uppercase().takeIf { it.isEmpty() || Regex("[A-Z]{2}").matches(it) }

/** [file] `null` berarti memakai berkas yang sudah tersimpan. */
internal fun tunnelRoute(file: String?, country: String, old: RouteConfig?): RouteConfig? {
    val value = file ?: old?.takeIf { it.kind == Kind.WireGuard }?.value ?: return null
    return RouteConfig(Kind.WireGuard, value, country = countryCode(country) ?: return null)
}

/** Jalur yang benar-benar dipakai akun. `null` berarti ada yang rusak, jadi jalurnya tetap tertutup. */
internal fun effectiveRoute(own: RouteConfig?, global: RouteConfig?) = if (own?.kind == Kind.Inherit) global else own

/** Mengelompokkan antrean per jalur, mulai dari yang aktif, supaya jalurnya tidak berganti bolak-balik. */
internal fun <T, K> byRoute(items: List<T>, active: K, route: (T) -> K): List<T> =
    items.groupBy(route).entries.sortedBy { it.key != active }.flatMap { it.value }

/** Isian dialog menjadi jalur. Password kosong memakai yang lama, hanya untuk proxy dan username yang sama. */
internal fun proxyRoute(address: String, user: String, password: String, country: String, old: RouteConfig?): RouteConfig? {
    val value = address.trim()
    val name = user.trim()
    val code = countryCode(country) ?: return null
    val same = name.isNotEmpty() && old != null && old.kind == Kind.Proxy && old.value == value && old.user == name
    val secret = password.ifEmpty { if (same) old!!.password else "" }
    if (parseProxy(value, name, secret) == null) return null
    return RouteConfig(Kind.Proxy, value, name, secret, code)
}

/**
 * Jalur internet tiap akun, satu yang aktif pada satu waktu. WebView hanya mengenal satu proxy untuk seluruh
 * aplikasi, jadi berpindah jalur berarti menutup halaman akun lain lebih dulu.
 * Selama semua akun memakai internet biasa, perantara tidak pernah dinyalakan. Hanya dipakai dari utas utama, kecuali [allowed].
 */
internal object Routes {
    // Halaman yang ditutup masih mengirim sinyal perpisahan. Selama jeda ini perantara menolaknya.
    private const val SETTLE = 4000L
    /** Id jalur umum, yang diikuti akun tanpa jalur sendiri. */
    const val GLOBAL = "global"
    private val direct = RouteConfig(Kind.Direct)

    private lateinit var prefs: SharedPreferences
    private lateinit var app: Context
    private val lock = Mutex()
    private val main = Executor { Handler(Looper.getMainLooper()).post(it) }
    private val configs = mutableStateMapOf<String, RouteConfig>()
    private val sessions: MutableSet<Session> = Collections.newSetFromMap(WeakHashMap())
    private val profiles = mutableSetOf<String>()
    private var overridden = false
    private var dirty = false
    /** Versi lama mewajibkan VPN tetapi tidak menyimpan berkasnya, jadi berkas perlu dipilih sekali lagi. */
    private var fileMissing by mutableStateOf(false)
    @Volatile private var relay: Relay? = null

    /** `null` berarti semua jalur tertutup. */
    var active by mutableStateOf<RouteConfig?>(null)
        private set
    /** Berubah setelah ada halaman yang ditutup, supaya pemiliknya membuangnya. */
    var revision by mutableIntStateOf(0)
        private set

    val supported get() = listOf(WebViewFeature.MULTI_PROFILE, WebViewFeature.PROXY_OVERRIDE,
        WebViewFeature.DOCUMENT_START_SCRIPT).all { WebViewFeature.isFeatureSupported(it) }

    fun init(context: Context, store: SharedPreferences) {
        if (::prefs.isInitialized) return
        prefs = store
        app = context
        fileMissing = prefs.getBoolean("vpn-required", false)
        if (!fileMissing && prefs.all.keys.none { it.startsWith("route-") }) active = direct
    }

    private fun custom(id: String) = prefs.contains("route-$id")

    /** `null` berarti rusak atau belum dibaca. */
    fun config(id: String): RouteConfig? = if (custom(id)) configs[id] else RouteConfig()

    fun effective(id: String): RouteConfig? = effectiveRoute(config(id), when {
        custom(GLOBAL) -> configs[GLOBAL]
        fileMissing -> null
        else -> direct
    })

    fun name(route: RouteConfig?) = when (route?.kind) {
        null -> "Belum tersambung"
        Kind.Inherit -> ""
        Kind.Direct -> "Internet biasa"
        else -> "${route.kind} ${route.country}".trim()
    }

    fun label(id: String) = if (custom(id)) configs[id]?.let(::name) ?: "Jalur khusus" else ""

    fun allowed(id: String): Boolean = active.let {
        it != null && it == effective(id) && (it.kind != Kind.WireGuard || MuseVpn.allowed())
    }

    /** Katalog dan pembaruan tidak memuat data akun, jadi hanya menunggu bila jalur umumnya WireGuard. */
    val general: Boolean get() = effective(GLOBAL).let {
        it != null && (it.kind != Kind.WireGuard || (active?.kind == Kind.WireGuard && MuseVpn.allowed()))
    }

    /** `true` bila jalur ini perlu izin VPN yang belum diberikan atau sudah diambil aplikasi lain. */
    fun needsPermission(route: RouteConfig?) = route?.kind == Kind.WireGuard &&
        runCatching { VpnService.prepare(app) != null }.getOrDefault(true)

    /** Untuk unduhan di luar WebView. `null` berarti tidak ada perantara. */
    fun proxy(): Proxy? = relay?.let { Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", it.port)) }

    fun register(session: Session) {
        sessions += session
        profiles += session.profile
        dirty = true
    }

    suspend fun load() {
        val missing = prefs.all.keys.filter { it.startsWith("route-") }.map { it.removePrefix("route-") } - configs.keys
        if (missing.isEmpty()) return
        val found = withContext(Dispatchers.IO) { missing.associateWith { prefs.route(it) } }
        found.forEach { (id, route) -> if (route != null) configs[id] = route }
    }

    /** Memastikan jalur akun ini yang aktif. Menghasilkan pesan bila gagal; jalur lalu tetap tertutup. */
    suspend fun use(id: String): String? {
        if (allowed(id)) return null
        return lock.withLock {
            load()
            val target = effective(id) ?: return if (fileMissing && config(id)?.kind == Kind.Inherit)
                "Pilih berkas WireGuard sekali lagi. Setelah itu berkasnya tersimpan terenkripsi di HP ini."
                else "Pengaturan jalur ini tidak terbaca. Atur ulang jalurnya."
            if (allowed(id)) return null
            if (sessions.any { it.sending }) return "Tunggu pesan selesai dikirim."
            if (relay == null && target.kind == Kind.Direct && MuseVpn.network == null) {
                active = target
                return null
            }
            // Tanpa fitur WebView ini, hanya satu jalur WireGuard atau internet biasa untuk semua akun yang aman.
            if (!supported && (target.kind == Kind.Proxy || configs.keys.any { it != GLOBAL }))
                return "Perbarui Android System WebView untuk memakai jalur ini."
            if (needsPermission(target)) return "Izin VPN belum diberikan atau sedang dipakai aplikasi VPN lain."
            try { switch(target) } finally {
                revision++
                if (active == null) withContext(NonCancellable) { MuseVpn.down() }
            }
        }
    }

    private suspend fun switch(target: RouteConfig): String? {
        active = null
        val relay = if (supported) relay ?: withContext(Dispatchers.IO) { Relay() }.also { relay = it } else null
        relay?.block()
        if (relay != null && !overridden) {
            suspendCancellableCoroutine<Unit> { c ->
                ProxyController.getInstance().setProxyOverride(
                    ProxyConfig.Builder().addProxyRule("127.0.0.1:${relay.port}").build(), main) { if (c.isActive) c.resume(Unit) }
            }
            overridden = true
        }
        workers(null)
        sessions.filter { effective(it.profile) != target }.forEach { it.retire() }
        if (dirty) {
            delay(SETTLE)
            dirty = false
        }
        if (!MuseVpn.down() || !MuseVpn.release()) return "VPN gagal dihentikan. Tutup aplikasi dan periksa VPN di Android."
        val upstream = when (target.kind) {
            Kind.Direct -> Upstream.Direct()
            Kind.Proxy -> parseProxy(target.value, target.user, target.password)
            // Soket terikat ke jaringan VPN, jadi tidak bisa beralih ke internet biasa saat tunnel mati.
            Kind.WireGuard -> MuseVpn.up(target.value)?.let { Upstream.Direct(it.socketFactory, it::getAllByName) }
            Kind.Inherit -> null
        } ?: return exitProblem(null, "")
        if (target.kind != Kind.Direct) exitProblem(exit(upstream), target.country)?.let { return it }
        if (target.kind == Kind.WireGuard && !MuseVpn.allowed()) return exitProblem(null, "")
        relay?.open(upstream)
        dirty = true
        workers(target)
        active = target
        return null
    }

    /** Service worker bisa hidup lebih lama daripada halamannya, jadi jaringannya diblokir per profil. */
    private fun workers(open: RouteConfig?) {
        if (!supported) return
        for (id in profiles) {
            val name = if (id == "default") Profile.DEFAULT_PROFILE_NAME else id
            ProfileStore.getInstance().getProfile(name)?.serviceWorkerController?.serviceWorkerWebSettings
                ?.blockNetworkLoads = open == null || effective(id) != open
        }
    }

    /** IP dan negara yang terlihat dari ujung jalur. Memakai perantara sendiri, jadi halaman Muse tetap tertutup. */
    suspend fun exit(upstream: Upstream): Exit? = coroutineScope {
        val relay = withContext(Dispatchers.IO) { Relay() }
        try {
            relay.open(upstream)
            val answer = async(Dispatchers.IO) {
                runCatching {
                    val connection = URL("https://www.cloudflare.com/cdn-cgi/trace").openConnection(
                        Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", relay.port))) as HttpsURLConnection
                    connection.connectTimeout = 15000
                    connection.readTimeout = 15000
                    try {
                        connection.inputStream.use { readTrace(it.reader().readText()) }
                    } finally { connection.disconnect() }
                }.getOrNull()
            }
            withTimeoutOrNull(20000) { answer.await() }
        } finally {
            relay.close()
        }
    }

    /** Menyimpan jalur. Halaman yang memakainya ditutup lebih dulu, selagi jalur lamanya masih terbuka. */
    suspend fun save(id: String, route: RouteConfig): String? = lock.withLock {
        load()
        val asked = id == GLOBAL && fileMissing
        if (config(id) == route && !asked) return null
        val mine = sessions.filter { it.profile == id || (id == GLOBAL && config(it.profile)?.kind == Kind.Inherit) }
        if (mine.any { it.sending }) return "Tunggu pesan selesai dikirim."
        mine.forEach { it.retire() }
        revision++
        if (!withContext(Dispatchers.IO) { prefs.saveRoute(id, route) }) return "Jalur belum tersimpan. Coba lagi."
        if (route.kind == Kind.Inherit) configs.remove(id) else configs[id] = route
        if (asked) {
            prefs.edit().remove("vpn-required").apply()
            fileMissing = false
        }
        workers(active)
        null
    }

    /** Menutup semua jalur dan halamannya, misalnya saat VPN putus. */
    fun close() {
        active = null
        relay?.block()
        sessions.forEach { it.retire() }
        revision++
        MuseVpn.drop()
    }

    /** Dipanggil sebelum akun dihapus. */
    fun forget(id: String) {
        if (custom(id) && active == config(id) && active != direct) close()
        configs.remove(id)
    }
}

package id.raihanevermore.musefarm

import android.content.Context
import android.net.*
import com.wireguard.android.backend.GoBackend
import com.wireguard.android.backend.Tunnel
import com.wireguard.android.backend.Tunnel.State
import com.wireguard.config.Config
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.ByteArrayOutputStream
import java.io.InputStream

/** Isi berkas WireGuard, paling besar 64 KB. */
internal fun readTunnel(input: InputStream): String {
    val bytes = ByteArrayOutputStream()
    val buffer = ByteArray(4096)
    while (true) {
        val n = input.read(buffer)
        if (n < 0) break
        require(n > 0 && bytes.size() + n <= 65536)
        bytes.write(buffer, 0, n)
    }
    return bytes.toByteArray().decodeToString(throwOnInvalidSequence = true)
}

internal fun parseTunnel(source: String, app: String): Config {
    val lines = source.lineSequence().map { it.substringBefore('#').trim() }
        .filter { it.isNotEmpty() }.toList()
    require(lines.count { it.equals("[Interface]", true) } == 1)
    require(lines.none { it.substringBefore('=').trim().lowercase() in
        setOf("includedapplications", "excludedapplications") })
    val scoped = lines.joinToString("\n") {
        if (it.equals("[Interface]", true)) "[Interface]\nIncludedApplications = $app" else it
    }
    val config = Config.parse(scoped.byteInputStream())
    val local = config.`interface`
    require(local.includedApplications == setOf(app) && local.excludedApplications.isEmpty())
    require(local.dnsServers.isNotEmpty() && local.addresses.isNotEmpty())
    val peer = config.peers.single()
    require(peer.endpoint.isPresent)
    // Semua keluarga alamat yang disetel harus punya rute penuh.
    val families = peer.allowedIps.filter { it.mask == 0 }.map { it.address.address.size }
    require(4 in families && local.addresses.all { it.address.address.size in families } &&
        local.dnsServers.all { it.address.size in families })
    return config
}

/** Tunnel WireGuard untuk aplikasi ini saja. Hanya dinyalakan dan dimatikan oleh [Routes]. */
internal object MuseVpn : Tunnel {
    private lateinit var cm: ConnectivityManager
    private lateinit var app: Context
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val backend by lazy { GoBackend(app) }
    private val lock = Mutex()
    private var monitor: Job? = null
    private var used = false
    @Volatile private var up = false
    /** Jaringan yang mengikat aplikasi. Tetap terikat setelah putus, sampai [release]. */
    @Volatile var network: Network? = null
        private set

    fun init(context: Context) {
        if (::app.isInitialized) return
        app = context
        cm = app.getSystemService(ConnectivityManager::class.java)
        cm.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                scope.launch { if (up && !allowed()) lost() }
            }
            override fun onLost(network: Network) {
                scope.launch { if (up && network == this@MuseVpn.network) lost() }
            }
        })
    }

    override fun getName() = "Muse"
    override fun onStateChange(newState: State) {
        if (newState == State.DOWN) scope.launch { if (up) lost() }
    }

    private fun vpn(): Network? = cm.activeNetwork?.takeIf {
        cm.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
    }

    fun allowed(): Boolean = up && network.let { it != null && it == vpn() && cm.boundNetworkForProcess == it }

    private fun lost() {
        up = false
        Routes.close()
    }

    /** Menyalakan tunnel dan mengikat aplikasi ke jaringannya. `null` berarti gagal dan sudah dimatikan lagi. */
    suspend fun up(source: String): Network? = lock.withLock {
        try {
            val config = parseTunnel(source, app.packageName)
            val previous = vpn()
            used = true
            check(withContext(Dispatchers.IO) { backend.setState(this@MuseVpn, State.UP, config) } == State.UP)
            val found = withTimeout(10000) {
                while (vpn()?.takeUnless { it == previous } == null) delay(150)
                checkNotNull(vpn()).also { check(it != previous) }
            }
            check(cm.bindProcessToNetwork(found))
            network = found
            val peer = config.peers.single().publicKey
            fun handshake() = backend.getStatistics(this@MuseVpn).peer(peer)?.latestHandshakeEpochMillis() ?: 0L
            withTimeout(20000) {
                withContext(Dispatchers.IO) {
                    found.getAllByName("muse.ai")
                    while (handshake() <= 0) delay(300)
                }
            }
            check(found == vpn() && backend.getState(this@MuseVpn) == State.UP)
            up = true
            monitor = scope.launch {
                while (up) {
                    delay(2000)
                    val last = runCatching { withContext(Dispatchers.IO) { handshake() } }.getOrDefault(0L)
                    if (up && (!allowed() || last <= 0 || System.currentTimeMillis() - last > 180000)) lost()
                }
            }
            found
        } catch (e: Exception) {
            stop()
            if (e is CancellationException && e !is TimeoutCancellationException) throw e
            null
        } catch (_: LinkageError) {
            stop()
            null
        }
    }

    suspend fun down(): Boolean = lock.withLock { stop() }

    private suspend fun stop(): Boolean = withContext(NonCancellable) {
        up = false
        monitor?.cancel()
        !used || runCatching {
            withContext(Dispatchers.IO) { backend.setState(this@MuseVpn, State.DOWN, null) }
        }.getOrNull() == State.DOWN
    }

    fun drop() { scope.launch { down() } }

    /** Melepas ikatan ke jaringan lama. Panggil hanya setelah semua halaman ditutup. */
    fun release(): Boolean {
        if (network != null && !cm.bindProcessToNetwork(null)) return false
        network = null
        return true
    }
}

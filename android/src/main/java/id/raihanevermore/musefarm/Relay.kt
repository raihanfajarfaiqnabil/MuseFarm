package id.raihanevermore.musefarm

import java.io.Closeable
import java.io.DataInputStream
import java.io.IOException
import java.io.InputStream
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.util.Base64
import javax.net.SocketFactory
import kotlin.concurrent.thread

private const val WAIT = 15_000

/** Tujuan perantara. Nama situs dicari oleh proxy, kecuali pada [Direct]. */
sealed interface Upstream {
    /** Internet biasa, atau WireGuard bila [sockets] dan [lookup] milik jaringan VPN. */
    data class Direct(
        val sockets: SocketFactory = SocketFactory.getDefault(),
        val lookup: (String) -> Array<InetAddress> = InetAddress::getAllByName,
    ) : Upstream
    data class Socks5(val host: String, val port: Int, val user: String, val password: String) : Upstream
    data class Http(val host: String, val port: Int, val user: String, val password: String) : Upstream
}

/** `socks5://` atau `http://` dengan host dan port. Username dan password diisi terpisah. `null` bila tidak sah. */
fun parseProxy(url: String, user: String = "", password: String = ""): Upstream? {
    val u = runCatching { URI(url.trim()) }.getOrNull() ?: return null
    val host = u.host?.trim('[', ']') ?: return null
    if (u.port !in 1..65535 || u.rawUserInfo != null || u.rawPath !in listOf("", "/") ||
        u.rawQuery != null || u.rawFragment != null || (user.isEmpty() && password.isNotEmpty())) return null
    return when (u.scheme) {
        "socks5" -> if (listOf(user, password).any { it.toByteArray().size > 255 }) null
            else Upstream.Socks5(host, u.port, user, password)
        "http" -> if (':' in user) null else Upstream.Http(host, u.port, user, password)
        else -> null
    }
}

/**
 * Perantara HTTP CONNECT lokal untuk WebView, padanan `host/src/relay.rs`. Mulai dalam keadaan tertutup.
 * Jalur yang gagal menghasilkan 502, tidak pernah kembali ke internet biasa.
 */
class Relay : Closeable {
    /** Satu masa jalur beserta soketnya, supaya sambungan yang masih dibuat ikut putus saat jalur berganti. */
    private class Route(val upstream: Upstream?) {
        private val sockets = mutableSetOf<Socket>()
        private var cut = false

        fun <T : Socket> track(socket: T): T {
            val late = synchronized(this) { if (!cut) sockets += socket; cut }
            if (late) { socket.close(); throw IOException("jalur sudah berganti") }
            return socket
        }

        fun release(socket: Socket) {
            runCatching { socket.close() }
            synchronized(this) { sockets -= socket }
        }

        fun cut() = synchronized(this) { cut = true; sockets.toList() }.forEach { runCatching { it.close() } }
    }

    private val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    @Volatile private var route = Route(null)
    val port: Int = server.localPort

    init {
        thread(isDaemon = true, name = "relay") {
            while (!server.isClosed) {
                try {
                    val client = server.accept()
                    thread(isDaemon = true) { serve(client) }
                } catch (_: IOException) {
                    // Misalnya saat kehabisan soket; jangan berputar tanpa jeda.
                    Thread.sleep(100)
                }
            }
        }
    }

    /** Membuka jalur dan memutus sambungan jalur sebelumnya. Jalur yang sama dibiarkan. */
    fun open(upstream: Upstream) = switch(upstream)

    /** Memutus semua sambungan dan menolak yang baru sampai [open] berikutnya. */
    fun block() = switch(null)

    @Synchronized private fun switch(upstream: Upstream?) {
        if (route.upstream == upstream) return
        val old = route
        route = Route(upstream)
        old.cut()
    }

    override fun close() {
        block()
        server.close()
    }

    private fun serve(client: Socket) {
        val route = route
        var far: Socket? = null
        try {
            route.track(client).soTimeout = WAIT
            try {
                val (host, port) = target(readHead(client.getInputStream()))
                far = connect(route, host, port)
            } catch (e: Exception) {
                client.getOutputStream().write("HTTP/1.1 502 Bad Gateway\r\nContent-Length: 0\r\n\r\n".toByteArray())
                return
            }
            client.getOutputStream().write("HTTP/1.1 200 OK\r\n\r\n".toByteArray())
            client.soTimeout = 0
            far.soTimeout = 0
            val back = thread(isDaemon = true) { pipe(far, client) }
            pipe(client, far)
            back.join()
        } catch (_: Exception) {
            // Sambungan putus. WebView yang memutuskan untuk mengulang atau menampilkan galat.
        } finally {
            far?.let(route::release)
            route.release(client)
        }
    }

    private fun pipe(from: Socket, to: Socket) {
        try {
            from.getInputStream().copyTo(to.getOutputStream())
            to.shutdownOutput()
        } catch (_: Exception) {
            runCatching { from.close() }
            runCatching { to.close() }
        }
    }

    private fun connect(route: Route, host: String, port: Int): Socket = when (val up = route.upstream) {
        null -> throw IOException("jalur tertutup")
        // IPv6 yang rusak membuat tiap sambungan menunggu lama, jadi IPv4 dicoba dulu.
        is Upstream.Direct -> dial(route, up.sockets, up.lookup(host).sortedBy { it is Inet6Address }, port) {}
        is Upstream.Socks5 -> dial(route, SocketFactory.getDefault(), InetAddress.getAllByName(up.host).asList(), up.port) {
            socks5(it, up, host, port)
        }
        is Upstream.Http -> dial(route, SocketFactory.getDefault(), InetAddress.getAllByName(up.host).asList(), up.port) {
            httpConnect(it, up, host, port)
        }
    }

    private fun dial(route: Route, sockets: SocketFactory, addresses: List<InetAddress>, port: Int, greet: (Socket) -> Unit): Socket {
        var failure: Exception = IOException("alamat tidak ditemukan")
        for (address in addresses) {
            val socket = route.track(sockets.createSocket())
            try {
                socket.connect(InetSocketAddress(address, port), WAIT)
                socket.soTimeout = WAIT
                greet(socket)
                return socket
            } catch (e: Exception) {
                route.release(socket)
                failure = e
            }
        }
        throw failure
    }

    private fun socks5(socket: Socket, proxy: Upstream.Socks5, host: String, port: Int) {
        val input = DataInputStream(socket.getInputStream())
        val out = socket.getOutputStream()
        fun sized(text: String) = text.toByteArray().let { byteArrayOf(it.size.toByte()) + it }
        val method = if (proxy.user.isEmpty()) 0 else 2
        out.write(byteArrayOf(5, 1, method.toByte()))
        check(input.readUnsignedByte() == 5 && input.readUnsignedByte() == method)
        if (method == 2) {
            out.write(byteArrayOf(1) + sized(proxy.user) + sized(proxy.password))
            input.readUnsignedByte()
            check(input.readUnsignedByte() == 0)
        }
        check(host.length <= 255)
        out.write(byteArrayOf(5, 1, 0, 3) + sized(host) + byteArrayOf((port shr 8).toByte(), port.toByte()))
        val reply = ByteArray(4).also(input::readFully)
        check(reply[0].toInt() == 5 && reply[1].toInt() == 0)
        val address = when (reply[3].toInt()) { 1 -> 4; 3 -> input.readUnsignedByte(); 4 -> 16; else -> error("jawaban SOCKS5") }
        input.readFully(ByteArray(address + 2))
    }

    private fun httpConnect(socket: Socket, proxy: Upstream.Http, host: String, port: Int) {
        val target = if (':' in host) "[$host]:$port" else "$host:$port"
        val login = if (proxy.user.isEmpty()) "" else "Proxy-Authorization: Basic " +
            Base64.getEncoder().encodeToString("${proxy.user}:${proxy.password}".toByteArray()) + "\r\n"
        socket.getOutputStream().write("CONNECT $target HTTP/1.1\r\nHost: $target\r\n$login\r\n".toByteArray())
        check(Regex("HTTP/1\\.\\d 200\\b").matchesAt(readHead(socket.getInputStream()), 0))
    }

    /** Tujuan dari `CONNECT host:443 HTTP/1.1`. Nama ini ikut ditulis ke proxy, jadi karakternya dibatasi. */
    private fun target(head: String): Pair<String, Int> {
        val (host) = requireNotNull(Regex("CONNECT ([A-Za-z0-9._-]+|\\[[0-9A-Fa-f:.]+]):443 HTTP/1\\.\\d\r\n").matchAt(head, 0)).destructured
        return host.trim('[', ']') to 443
    }

    private fun readHead(input: InputStream): String {
        val head = StringBuilder()
        while (!head.endsWith("\r\n\r\n")) {
            val byte = input.read()
            if (byte < 0 || head.length >= 8192) throw IOException("kepala permintaan tidak lengkap")
            head.append(byte.toChar())
        }
        return head.toString()
    }
}

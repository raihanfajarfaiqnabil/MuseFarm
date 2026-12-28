package id.raihanevermore.musefarm

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout
import java.io.DataInputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketAddress
import java.util.Base64
import java.util.concurrent.CompletableFuture
import javax.net.SocketFactory

class RelayTest {
    @get:Rule val limit: Timeout = Timeout.seconds(20)

    private val loopback = InetAddress.getByName("127.0.0.1")
    private fun listen() = ServerSocket(0, 50, loopback)

    /** Perantara hanya menerima port 443, jadi soketnya dibelokkan ke situs uji. */
    private fun direct(site: ServerSocket) = Upstream.Direct(object : SocketFactory() {
        override fun createSocket() = object : Socket() {
            override fun connect(to: SocketAddress, timeout: Int) =
                super.connect(InetSocketAddress(loopback, site.localPort), timeout)
        }
        override fun createSocket(h: String, p: Int) = throw UnsupportedOperationException()
        override fun createSocket(h: String, p: Int, l: InetAddress, lp: Int) = throw UnsupportedOperationException()
        override fun createSocket(h: InetAddress, p: Int) = throw UnsupportedOperationException()
        override fun createSocket(h: InetAddress, p: Int, l: InetAddress, lp: Int) = throw UnsupportedOperationException()
    }, { arrayOf(loopback) })

    /** Meminta sambungan seperti WebView dan mengembalikan kode jawabannya. */
    private fun browse(relay: Relay, target: String = "contoh.test:443", method: String = "CONNECT"): Pair<Socket, Int> {
        val browser = Socket(loopback, relay.port)
        browser.soTimeout = 5000
        browser.getOutputStream().write("$method $target HTTP/1.1\r\nHost: $target\r\n\r\n".toByteArray())
        return browser to head(browser).split(' ')[1].toInt()
    }

    private fun head(socket: Socket): String {
        val text = StringBuilder()
        while (!text.endsWith("\r\n\r\n")) text.append(socket.getInputStream().read().also { check(it >= 0) }.toChar())
        return text.toString()
    }

    private fun Socket.say(text: String) = getOutputStream().write(text.toByteArray())
    private fun Socket.hear(count: Int) = String(ByteArray(count).also { DataInputStream(getInputStream()).readFully(it) })
    private fun Socket.closed() = runCatching { getInputStream().read() < 0 }
        .getOrElse { it !is java.net.SocketTimeoutException }

    private fun talk(browser: Socket, far: Socket) {
        browser.say("halo"); assertEquals("halo", far.hear(4))
        far.say("juga"); assertEquals("juga", browser.hear(4))
    }

    @Test fun tertutupSampaiDibukaDanMemutusSambunganLama() = listen().use { site ->
        Relay().use { relay ->
            assertEquals(502, browse(relay).second)

            relay.open(direct(site))
            val (browser, code) = browse(relay)
            assertEquals(200, code)
            val page = site.accept()
            talk(browser, page)

            relay.block()
            assertTrue("sisi WebView harus putus", browser.closed())
            page.soTimeout = 5000
            assertTrue("sisi situs harus putus", page.closed())
            assertEquals(502, browse(relay).second)
        }
    }

    @Test fun jalurSamaTidakMemutusSambungan() = listen().use { site ->
        Relay().use { relay ->
            val route = direct(site)
            relay.open(route)
            val (browser, _) = browse(relay)
            val page = site.accept()
            relay.open(route)
            talk(browser, page)
        }
    }

    @Test fun hanyaConnectKePort443() = listen().use { site ->
        Relay().use { relay ->
            relay.open(direct(site))
            assertEquals(502, browse(relay, "contoh.test:80").second)
            assertEquals(502, browse(relay, "contoh.test").second)
            assertEquals(502, browse(relay, ":443").second)
            assertEquals(502, browse(relay, "http://contoh.test:443", "GET").second)
        }
    }

    @Test fun ujungYangSelesaiMengirimMasihBisaMenerima() = listen().use { site ->
        Relay().use { relay ->
            relay.open(direct(site))
            val (browser, _) = browse(relay)
            val page = site.accept()
            browser.shutdownOutput()
            assertTrue(page.closed())
            page.say("sisa"); page.close()
            assertEquals("sisa", browser.hear(4))
            assertTrue(browser.closed())
        }
    }

    /** Proxy SOCKS5 tiruan. Mengembalikan nama tujuan yang diterimanya. */
    private fun socks(proxy: ServerSocket, login: String?, accept: Boolean = true) = CompletableFuture.supplyAsync {
        val s = proxy.accept()
        val input = DataInputStream(s.getInputStream())
        fun text() = String(ByteArray(input.readUnsignedByte()).also(input::readFully))
        assertEquals(5, input.readUnsignedByte())
        val methods = ByteArray(input.readUnsignedByte()).also(input::readFully)
        val method = if (login == null) 0 else 2
        assertTrue(method.toByte() in methods)
        s.getOutputStream().write(byteArrayOf(5, method.toByte()))
        if (login != null) {
            assertEquals(1, input.readUnsignedByte())
            val ok = "${text()}|${text()}" == login
            s.getOutputStream().write(byteArrayOf(1, if (ok) 0 else 1))
            if (!ok) return@supplyAsync s to ""
        }
        assertEquals(listOf(5, 1, 0, 3), List(4) { input.readUnsignedByte() })
        val target = "${text()}:${input.readUnsignedShort()}"
        // Jawaban memakai nama supaya panjang alamat yang berubah-ubah ikut teruji.
        s.getOutputStream().write(byteArrayOf(5, if (accept) 0 else 5, 0, 3, 2, 'o'.code.toByte(), 'k'.code.toByte(), 0, 0))
        s to target
    }

    private fun socksAt(proxy: ServerSocket, user: String = "", password: String = "") =
        Upstream.Socks5("127.0.0.1", proxy.localPort, user, password)

    @Test fun socks5MeneruskanNamaSitusDanPassword() = listen().use { proxy ->
        Relay().use { relay ->
            for ((user, password) in listOf("" to "", "saya" to "a:b@c é")) {
                val far = socks(proxy, if (user.isEmpty()) null else "$user|$password")
                relay.open(socksAt(proxy, user, password))
                val (browser, code) = browse(relay)
                assertEquals(200, code)
                val (tunnel, target) = far.get()
                assertEquals("contoh.test:443", target)
                talk(browser, tunnel)
            }
        }
    }

    @Test fun socks5YangMenolakTidakPernahJadiSambunganLangsung() = listen().use { proxy ->
        Relay().use { relay ->
            val wrong = socks(proxy, "saya|benar")
            relay.open(socksAt(proxy, "saya", "salah"))
            assertEquals(502, browse(relay).second)
            wrong.get()

            // Proxy meminta password, tetapi tidak ada yang diatur.
            val asks = CompletableFuture.runAsync {
                proxy.accept().getOutputStream().write(byteArrayOf(5, 0xFF.toByte()))
            }
            relay.open(socksAt(proxy))
            assertEquals(502, browse(relay).second)
            asks.get()

            val refuses = socks(proxy, null, accept = false)
            assertEquals(502, browse(relay).second)
            assertEquals("contoh.test:443", refuses.get().second)
        }
    }

    @Test fun httpConnectDenganDanTanpaPassword() = listen().use { proxy ->
        Relay().use { relay ->
            for ((status, expected) in listOf("200 OK" to 200, "407 Proxy Authentication Required" to 502)) {
                for ((user, password) in listOf("" to "", "saya" to "a:b@c é")) {
                    val far = CompletableFuture.supplyAsync {
                        proxy.accept().let { it to head(it).also { _ -> it.say("HTTP/1.1 $status\r\nX: y\r\n\r\n") } }
                    }
                    relay.open(Upstream.Http("127.0.0.1", proxy.localPort, user, password))
                    val (browser, code) = browse(relay)
                    val (tunnel, asked) = far.get()
                    assertTrue(asked, asked.startsWith("CONNECT contoh.test:443 HTTP/1.1\r\nHost: contoh.test:443\r\n"))
                    val sent = Regex("Proxy-Authorization: Basic (\\S+)").find(asked)?.groupValues?.get(1)
                    assertEquals(if (user.isEmpty()) null else "$user:$password", sent?.let { String(Base64.getDecoder().decode(it)) })
                    assertEquals(status, expected, code)
                    if (code == 200) talk(browser, tunnel)
                }
            }
        }
    }

    @Test fun proxyMatiDitolak() {
        val dead = listen().use { it.localPort }
        Relay().use { relay ->
            for (up in listOf(Upstream.Socks5("127.0.0.1", dead, "", ""), Upstream.Http("127.0.0.1", dead, "", ""))) {
                relay.open(up)
                assertEquals(502, browse(relay).second)
            }
        }
    }

    @Test fun menutupJalurMemutusProxyYangBelumMenjawab() = listen().use { proxy ->
        Relay().use { relay ->
            relay.open(socksAt(proxy))
            val asked = CompletableFuture.supplyAsync { runCatching { browse(relay).second }.getOrDefault(-1) }
            val stuck = proxy.accept()
            stuck.soTimeout = 5000
            stuck.hear(3)
            relay.block()
            assertTrue(stuck.closed())
            assertNotEquals(200, asked.get())
        }
    }

    @Test fun alamatProxy() {
        assertEquals(Upstream.Socks5("127.0.0.1", 1080, "", ""), parseProxy("socks5://127.0.0.1:1080"))
        assertEquals(Upstream.Http("proxy.contoh", 8080, "u", "a:b@"), parseProxy(" http://proxy.contoh:8080/ ", "u", "a:b@"))
        assertEquals(Upstream.Socks5("::1", 1080, "", ""), parseProxy("socks5://[::1]:1080"))
        for (bad in listOf("", "https://h:1", "socks5://h", "socks5://h:0", "socks5://h:70000", "socks5://:1", "h:1",
            "socks5://user:pass@h:1", "socks5://h:1/jalur", "socks5://h:1?x", "socks5://h:1#x", "socks5://h:1 --no-proxy"))
            assertNull(bad, parseProxy(bad))
        assertNull("password tanpa username", parseProxy("socks5://h:1", "", "p"))
        assertNull("batas SOCKS5 255 byte", parseProxy("socks5://h:1", "u", "é".repeat(128)))
        assertNull("titik dua memotong username di HTTP Basic", parseProxy("http://h:1", "a:b", "p"))
    }
}

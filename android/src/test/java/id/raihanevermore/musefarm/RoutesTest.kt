package id.raihanevermore.musefarm

import org.junit.Assert.*
import org.junit.Test

class RoutesTest {
    @Test fun bacaIpDanNegaraKeluar() {
        assertEquals(Exit("203.0.113.9", "SG"), readTrace("fl=1\nip=203.0.113.9\nts=1\nloc=SG\n"))
        assertNull("halaman lain", readTrace("<html>ip</html>"))
        assertNull("tanpa IP", readTrace("ip=\nloc=SG\n"))
        assertNull("tanpa negara", readTrace("ip=203.0.113.9\n"))
    }

    @Test fun negaraYangSalahMenutupJalur() {
        val exit = Exit("203.0.113.9", "SG")
        assertNull(exitProblem(exit, ""))
        assertNull(exitProblem(exit, "SG"))
        assertNotNull(exitProblem(exit, "US"))
        assertNotNull(exitProblem(null, ""))
    }

    @Test fun isianProxy() {
        val route = proxyRoute(" socks5://h:1080 ", " saya ", "a:b@", " sg ", null)
        assertEquals(RouteConfig(Kind.Proxy, "socks5://h:1080", "saya", "a:b@", "SG"), route)
        assertNull("alamat", proxyRoute("h:1080", "", "", "", null))
        assertNull("negara", proxyRoute("socks5://h:1", "", "", "Singapura", null))
        assertNull("password tanpa username", proxyRoute("socks5://h:1", "", "p", "", null))
    }

    @Test fun passwordLamaHanyaUntukProxyDanUsernameYangSama() {
        val old = proxyRoute("socks5://h:1080", "saya", "lama", "", null)
        assertEquals("lama", proxyRoute("socks5://h:1080", "saya", "", "SG", old)?.password)
        assertEquals("baru", proxyRoute("socks5://h:1080", "saya", "baru", "", old)?.password)
        assertEquals("proxy lain tidak boleh menerimanya", "", proxyRoute("socks5://lain:1080", "saya", "", "", old)?.password)
        assertEquals("", proxyRoute("socks5://h:1080", "lain", "", "", old)?.password)
        assertEquals("", proxyRoute("socks5://h:1080", "", "", "", old)?.password)
    }

    private val key = "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="
    private fun file(extra: String = "", allowed: String = "0.0.0.0/0") = "[Interface]\r\n# kunci\r\nPrivateKey = $key\r\n" +
        "Address = 10.2.0.2/32\r\nDNS = 10.2.0.1\r\n$extra\r\n[Peer]\r\nPublicKey = $key\r\nAllowedIPs = $allowed\r\n" +
        "Endpoint = 203.0.113.5:51820\r\n"

    @Test fun berkasWireGuardBisaDisimpanLaluDipakaiLagi() {
        val text = readTunnel(file().byteInputStream())
        repeat(2) {
            assertEquals(setOf("app.uji"), parseTunnel(text, "app.uji").`interface`.includedApplications)
        }
        for (bad in listOf("", file("ExcludedApplications = lain"), file("IncludedApplications = lain"),
            file(allowed = "10.0.0.0/8"), file("Address = fd00::2/128"), file() + "[Peer]\nPublicKey = $key\n"))
            assertTrue(bad, runCatching { parseTunnel(bad, "app.uji") }.isFailure)
        assertTrue(runCatching { readTunnel("x".repeat(65537).byteInputStream()) }.isFailure)
    }

    @Test fun isianWireGuard() {
        val old = tunnelRoute("isi", "sg", null)
        assertEquals(RouteConfig(Kind.WireGuard, "isi", country = "SG"), old)
        assertEquals("berkas lama dipertahankan", RouteConfig(Kind.WireGuard, "isi"), tunnelRoute(null, "", old))
        assertNull("belum ada berkas", tunnelRoute(null, "", RouteConfig(Kind.Proxy, "socks5://h:1")))
        assertNull("negara", tunnelRoute("isi", "Singapura", null))
    }

    @Test fun jalurAkunMendahuluiJalurUmum() {
        val global = RouteConfig(Kind.WireGuard, "isi")
        assertEquals(global, effectiveRoute(RouteConfig(), global))
        assertEquals(RouteConfig(Kind.Direct), effectiveRoute(RouteConfig(Kind.Direct), global))
        assertNull("jalur umum rusak menutup akun yang mengikutinya", effectiveRoute(RouteConfig(), null))
        assertNull("jalur akun rusak tidak beralih ke jalur umum", effectiveRoute(null, global))
        assertEquals("jalur akun tidak terganggu jalur umum yang rusak", global, effectiveRoute(global, null))
    }

    @Test fun antreanPerJalurDimulaiDariYangAktif() {
        val routes = mapOf("a" to "umum", "b" to "proxy", "c" to "umum", "d" to null, "e" to "proxy", "f" to null)
        val ids = routes.keys.toList()
        assertEquals("akun sejalur berurutan", listOf("a", "c", "b", "e", "d", "f"), byRoute(ids, "umum", routes::get))
        assertEquals("jalur aktif lebih dulu", listOf("b", "e", "a", "c", "d", "f"), byRoute(ids, "proxy", routes::get))
        assertEquals("jalur aktif tidak dipakai siapa pun", listOf("a", "c", "b", "e", "d", "f"), byRoute(ids, "lain", routes::get))
        assertEquals(emptyList<String>(), byRoute(emptyList<String>(), "umum", routes::get))
    }
}

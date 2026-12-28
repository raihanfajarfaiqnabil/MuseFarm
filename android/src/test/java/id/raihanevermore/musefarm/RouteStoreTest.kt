package id.raihanevermore.musefarm

import android.content.SharedPreferences
import org.junit.Assert.*
import org.junit.Test
import java.lang.reflect.Proxy
import java.util.Base64

class RouteStoreTest {
    private val saved = mutableMapOf<String, Any?>()
    private var diskFull = false

    /** Penyimpanan di memori. Perubahan baru berlaku saat `apply` atau `commit`, seperti aslinya. */
    private val prefs = fake<SharedPreferences> { name, args ->
        when (name) {
            "contains" -> args[0] in saved
            "getString", "getStringSet" -> saved[args[0]] ?: args[1]
            "getAll" -> saved.toMap()
            "edit" -> editor()
            else -> error(name)
        }
    }

    private fun editor(): SharedPreferences.Editor {
        val changes = mutableListOf<() -> Unit>()
        lateinit var self: SharedPreferences.Editor
        self = fake { name, args ->
            when (name) {
                "putString", "putStringSet" -> { changes += { saved[args[0] as String] = args[1] }; self }
                "remove" -> { changes += { saved.remove(args[0]) }; self }
                "apply" -> changes.forEach { it() }
                "commit" -> !diskFull.also { full -> if (!full) changes.forEach { it() } }
                else -> error(name)
            }
        }
        return self
    }

    private inline fun <reified T> fake(crossinline answer: (String, Array<Any?>) -> Any?): T =
        Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, args ->
            answer(method.name, args ?: emptyArray()).takeUnless { it === Unit }
        } as T

    private val vault = object : Vault {
        override fun seal(text: String) = "x" + Base64.getEncoder().encodeToString(text.toByteArray())
        override fun open(sealed: String) = sealed.takeIf { it.startsWith("x") }
            ?.let { String(Base64.getDecoder().decode(it.drop(1))) }
    }

    private val proxy = RouteConfig(Kind.Proxy, "socks5://h:1080", "saya", "a:b@c.é\n", "SG")

    @Test fun simpanLaluBaca() {
        val tunnel = RouteConfig(Kind.WireGuard, "[Interface]\n" + "x".repeat(65536))
        for (route in listOf(proxy, tunnel, RouteConfig(Kind.Direct))) {
            assertTrue(prefs.saveRoute("a", route, vault))
            assertEquals(route, prefs.route("a", vault))
        }
        assertEquals("akun lain tidak ikut berubah", RouteConfig(), prefs.route("b", vault))
    }

    @Test fun belumDiaturAtauDikembalikanMengikutiJalurUmum() {
        assertEquals(Kind.Inherit, prefs.route("a", vault)?.kind)
        prefs.saveRoute("a", proxy, vault)
        assertTrue(prefs.saveRoute("a", RouteConfig(), vault))
        assertFalse("route-a" in saved)
    }

    @Test fun dataRusakMenutupJalur() {
        for (bad in listOf("rusak", "", vault.seal(""), vault.seal("Proxy"), vault.seal("a.b.c.d.e"), 1)) {
            saved["route-a"] = bad
            assertNull("$bad", prefs.route("a", vault))
        }
        prefs.saveRoute("a", proxy, vault)
        val broken = object : Vault {
            override fun seal(text: String) = error("kunci hilang")
            override fun open(sealed: String) = error("kunci hilang")
        }
        assertNull(prefs.route("a", broken))
    }

    @Test fun gagalMenyimpanMempertahankanJalurLama() {
        prefs.saveRoute("a", proxy, vault)
        val broken = object : Vault {
            override fun seal(text: String) = error("kunci hilang")
            override fun open(sealed: String): String? = null
        }
        assertFalse(prefs.saveRoute("a", RouteConfig(Kind.Direct), broken))
        diskFull = true
        assertFalse(prefs.saveRoute("a", RouteConfig(Kind.Direct), vault))
        assertEquals(proxy, prefs.route("a", vault))
    }

    @Test fun rahasiaTidakIkutTercetak() {
        assertFalse("saya" in proxy.toString() || "a:b" in proxy.toString() || "h:1080" in proxy.toString())
    }

    @Test fun hapusAkunMenghapusJalurnya() {
        saved["ids"] = setOf("a", "b")
        prefs.saveRoute("a", proxy, vault)
        prefs.saveRoute("b", proxy, vault)
        prefs.edit().forgetAccount("a").apply()
        assertFalse("route-a" in saved)
        assertTrue("route-b" in saved)
    }
}

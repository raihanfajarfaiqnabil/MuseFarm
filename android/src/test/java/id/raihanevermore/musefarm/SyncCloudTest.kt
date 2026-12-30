package id.raihanevermore.musefarm

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** Firestore tiruan: menyimpan dokumen dan menegakkan prasyarat tulis. */
private class FakeStore : Http {
    val docs = sortedMapOf<String, Pair<JSONObject, Int>>()
    private var clock = 0

    private fun body(name: String, doc: Pair<JSONObject, Int>) =
        JSONObject().put("name", name).put("fields", doc.first).put("updateTime", doc.second.toString())

    override fun send(method: String, url: String, body: String?, token: String?): Reply {
        assertEquals("id-token", token)
        val path = url.substringAfter("/v1/").substringBefore('?')
        if (path.endsWith(":commit")) {
            val writes = JSONObject(body!!).getJSONArray("writes")
            val list = (0 until writes.length()).map { writes.getJSONObject(it) }
            for (write in list) {
                val expect = write.optJSONObject("currentDocument") ?: continue
                val now = docs[write.getJSONObject("update").getString("name")]
                val ok = if (expect.has("exists")) !expect.getBoolean("exists") && now == null
                    else now?.second.toString() == expect.getString("updateTime")
                if (!ok) return Reply(400, """{"error":{"status":"FAILED_PRECONDITION"}}""")
            }
            for (write in list) {
                val update = write.getJSONObject("update")
                val fields = update.getJSONObject("fields")
                val name = update.getString("name")
                val merged = if (write.has("updateMask")) docs.getValue(name).first.also { old ->
                    fields.keys().forEach { old.put(it, fields.get(it)) }
                } else fields
                docs[name] = merged to ++clock
            }
            return Reply(200, "{}")
        }
        if (path.endsWith("/items") || path.endsWith("/board")) {
            val found = docs.filterKeys { it.startsWith("$path/") }.map { body(it.key, it.value) }
            return Reply(200, JSONObject().put("documents", JSONArray(found)).toString())
        }
        return docs[path]?.let { Reply(200, body(path, it).toString()) } ?: Reply(404, "{}")
    }
}

class SyncCloudTest {
    private val session = CloudSession("u1", "id-token", "r")
    private val pass = "kata sandi sinkron uji"
    private fun skill(text: String) = JSONObject().put("kind", "skill").put("id", "s1").put("name", "A")
        .put("description", "").put("content", text)

    @Test fun duaDeviceSalingSinkron() {
        val store = FakeStore()
        val cloud = Cloud(store)
        val key = cloud.unlock(session, pass)
        val first = SyncRecord("s1", 10, skill("satu"))
        assertTrue(cloud.sync(session, key, listOf(first)).isEmpty())
        val other = cloud.unlock(session, pass)
        assertEquals(listOf(first), cloud.sync(session, other, emptyList()))
        val newer = SyncRecord("s1", 20, skill("dua"))
        cloud.sync(session, other, listOf(newer))
        assertEquals(listOf(newer), cloud.sync(session, key, listOf(first)))
        assertFalse(store.docs.values.any { "dua" in it.first.toString() })
        assertThrows(Exception::class.java) { cloud.unlock(session, "kata sandi yang salah") }
    }

    @Test fun stokDisimpanDiKoleksiSendiri() {
        val store = FakeStore()
        val cloud = Cloud(store)
        val key = cloud.unlock(session, pass)
        val card = SyncRecord("board-c1", 10, JSONObject().put("kind", "card").put("id", "c1").put("title", "Video"))
        cloud.sync(session, key, listOf(card))
        assertTrue(store.docs.keys.any { it.endsWith("/board/board-c1") })
        assertFalse(store.docs.keys.any { "/items/" in it })
        assertEquals(listOf(card), cloud.sync(session, key, emptyList()))
    }

    @Test fun catatanTidakMenimpaSesiDanMenandaiHapus() {
        fun account(cookies: JSONArray) = JSONObject().put("kind", "account").put("alias", "A")
            .put("tags", JSONArray()).put("pinned", false).put("cookies", cookies)
        val cookie = parseCookie("sid=abc; domain=.muse.ai; path=/; secure; httponly")!!
        val ledger = SyncLedger()
        ledger.collect(listOf("a1" to account(JSONArray().put(cookie))), 100)
        ledger.markSynced()
        // Cookie tidak terbaca: sesi lama dipertahankan dan tidak ada perubahan.
        assertFalse(ledger.collect(listOf("a1" to account(JSONArray())), 200))
        assertEquals(1, ledger.get("a1")!!.item!!.getJSONArray("cookies").length())
        val restored = SyncLedger.fromJson(ledger.toJson())
        assertTrue(restored.collect(emptyList(), 300))
        assertNull(restored.get("a1")!!.item)
    }

    @Test fun cookieBolakBalik() {
        val cookie = parseCookie("__Host-s=a=b; path=/; expires=Tue, 01 Jan 2030 00:00:00 GMT; secure")!!
        assertEquals("a=b", cookie.getString("value"))
        assertEquals(1893456000L, cookie.getLong("expires"))
        val line = setCookieLine(cookie)!!
        assertFalse("Domain" in line)
        assertEquals(plain(cookie), plain(parseCookie(line)))
        assertNull(setCookieLine(JSONObject(cookie.toString()).put("domain", ".contoh.com")))
        assertNull(setCookieLine(JSONObject(cookie.toString()).put("value", "x; Domain=.muse.ai")))
    }
}

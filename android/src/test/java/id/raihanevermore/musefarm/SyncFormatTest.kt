package id.raihanevermore.musefarm

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class SyncFormatTest {
    private val key = SyncKey("kata sandi panjang", ByteArray(16) { 7 })

    @Test fun membukaDataBuatanWindows() {
        val bytes = "36940bfa74a708cfdc20d6230e150f615e0cbaeae134325784d11ba19aca0668bf82912c3aad11efb1fe00cc735a3eeed11929b68a350cd9385a5be947daa1e947f2633b4e72a54e5b21d1c1236b15f77a7880c82d50053674f2b05ad82b0d87d5fadf96e91c0c8dadd233a86c58009251d709efab53771310e7ecf2887d85d8060ba88ff8fe6d2d9cbf163e0c86c501cf2b471ff20f49f03eb12dbc2c339d8fb8b2154ec7d3eb5e1339991964f4c8229a68ac194ba25bba249b46b2da7fe0509a75aba46baef76feb27b870ebc7a5e27b47074dc86aaaa604bbbaed72047e7649207e438fb321aca08248ee151476188ad92a1ce675cbbbfee06389350964b3225e38288b16bcf6cb98560626643d".chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        val record = key.open("abc", bytes)
        val item = record.item!!
        assertEquals(1798500000000, record.updatedAtMs)
        assertEquals("account", item.getString("kind"))
        assertEquals("Kerja é", item.getString("alias"))
        assertEquals("abc123", item.getJSONArray("cookies").getJSONObject(0).getString("value"))
    }

    @Test fun bolakBalikDanDitolakBilaBerbeda() {
        val record = SyncRecord("a", 5, JSONObject().put("kind", "prompt").put("id", "a").put("name", "n").put("text", "t"))
        val bytes = key.seal(record)
        assertEquals(record, key.open("a", bytes))
        assertThrows(Exception::class.java) { key.open("b", bytes) }
    }

    @Test fun gabungSamaDenganWindows() {
        fun record(id: String, at: Long, text: String?) = SyncRecord(id, at, text?.let { JSONObject().put("t", it) })
        val merged = mergeRecords(
            listOf(record("a", 5, "lokal"), record("b", 1, "lama"), record("c", 3, null)),
            listOf(record("a", 2, "cloud"), record("b", 9, "cloud"), record("c", 3, "masih ada")),
        )
        assertEquals(listOf("b"), merged.apply.map { it.id })
        assertEquals(listOf("a", "c"), merged.push.map { it.id })
    }
}

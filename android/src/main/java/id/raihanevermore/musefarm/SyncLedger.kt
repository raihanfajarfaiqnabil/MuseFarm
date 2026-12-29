package id.raihanevermore.musefarm

import org.json.JSONArray
import org.json.JSONObject

// Catatan isi yang terakhir disinkronkan. Harus sejalan dengan cloud/src/ledger.rs.

/** Pasangan nama dan nilai cookie. */
internal fun seenCookies(cookies: JSONArray?): Set<Pair<String, String>>? {
    if (cookies == null || cookies.length() == 0) return null
    return (0 until cookies.length()).map { cookies.getJSONObject(it) }
        .map { it.getString("name") to it.getString("value") }.toSet()
}

class SyncLedger {
    private class Entry(var record: SyncRecord, var seen: Set<Pair<String, String>>?)

    private val entries = sortedMapOf<String, Entry>()
    private var synced = false

    /** `current` adalah isi HP sekarang. Hasilnya `true` bila ada yang berubah. */
    fun collect(current: List<Pair<String, JSONObject>>, nowMs: Long): Boolean {
        var changed = false
        for ((id, source) in current) {
            val item = JSONObject(source.toString())
            val old = entries[id]
            var known = old?.seen
            if (item.getString("kind") == "account") {
                val fresh = seenCookies(item.optJSONArray("cookies"))
                // Cookie yang tidak terbaca atau tidak berubah tidak menimpa sesi tersimpan.
                if (fresh == null || fresh == known) {
                    old?.record?.item?.optJSONArray("cookies")?.let { item.put("cookies", it) }
                } else known = fresh
            }
            if (old != null && plain(old.record.item) == plain(item)) {
                old.seen = known
                continue
            }
            // Sebelum sinkron pertama, isi cloud yang menang atas isi lama di HP.
            val stamp = if (synced) maxOf(nowMs, (old?.record?.updatedAtMs ?: 0) + 1) else 1
            entries[id] = Entry(SyncRecord(id, stamp, item), known)
            changed = true
        }
        val present = current.map { it.first }.toSet()
        for ((id, entry) in entries) {
            if (entry.record.item != null && id !in present) {
                entry.record = SyncRecord(id, maxOf(nowMs, entry.record.updatedAtMs + 1), null)
                changed = true
            }
        }
        return changed
    }

    fun records() = entries.values.map { it.record }
    fun get(id: String) = entries[id]?.record

    /** `readBack` adalah cookie yang terbaca setelah record diterapkan. */
    fun applied(record: SyncRecord, readBack: JSONArray?) {
        entries[record.id] = Entry(record, seenCookies(readBack) ?: entries[record.id]?.seen)
    }

    fun markSynced() { synced = true }

    fun toJson(): String {
        val all = JSONObject()
        entries.forEach { (id, entry) ->
            val seen = entry.seen?.let { set -> JSONArray(set.map { JSONArray().put(it.first).put(it.second) }) }
            all.put(id, JSONObject().put("record", JSONObject(entry.record.toJson())).put("seen", seen ?: JSONObject.NULL))
        }
        return JSONObject().put("synced", synced).put("entries", all).toString()
    }

    companion object {
        fun fromJson(text: String) = SyncLedger().apply {
            val json = JSONObject(text)
            synced = json.getBoolean("synced")
            val all = json.getJSONObject("entries")
            all.keys().forEach { id ->
                val entry = all.getJSONObject(id)
                val record = entry.getJSONObject("record")
                val seen = entry.optJSONArray("seen")?.let { rows ->
                    (0 until rows.length()).map { rows.getJSONArray(it) }.map { it.getString(0) to it.getString(1) }.toSet()
                }
                entries[id] = Entry(SyncRecord(id, record.getLong("updated_at_ms"), record.optJSONObject("item")), seen)
            }
        }
    }
}

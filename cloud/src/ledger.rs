//! Catatan isi yang terakhir disinkronkan, untuk mengetahui apa yang berubah di device ini.

use muse_core::{
    backup::SavedCookie,
    sync::{Item, Record},
};
use serde::{Deserialize, Serialize};
use std::collections::{BTreeMap, BTreeSet};

type Seen = BTreeSet<(String, String)>;

#[derive(Debug, Clone, Serialize, Deserialize)]
struct Entry {
    record: Record,
    /// Cookie terakhir yang terbaca di device ini.
    seen: Option<Seen>,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
pub struct Ledger {
    entries: BTreeMap<String, Entry>,
    /// Sudah pernah berhasil sinkron.
    synced: bool,
}

fn seen(cookies: &[SavedCookie]) -> Option<Seen> {
    (!cookies.is_empty()).then(|| cookies.iter().map(|c| (c.name.clone(), c.value.clone())).collect())
}

impl Ledger {
    /// `current` adalah isi device sekarang. Akun tanpa cookie yang terbaca diberi
    /// daftar kosong, dan sesi yang sudah tersimpan dipertahankan. Hasilnya `true`
    /// bila ada yang berubah.
    pub fn collect(&mut self, current: Vec<(String, Item)>, now_ms: i64) -> bool {
        let mut changed = false;
        let present: BTreeSet<String> = current.iter().map(|(id, _)| id.clone()).collect();
        // Sebelum sinkron pertama, isi cloud yang menang atas isi lama di device.
        let synced = self.synced;
        let stamp = |old: i64| if synced { now_ms.max(old + 1) } else { 1 };
        for (id, mut item) in current {
            let old = self.entries.get(&id);
            let mut known = old.and_then(|e| e.seen.clone());
            if let Item::Account { cookies, .. } = &mut item {
                let fresh = seen(cookies);
                if fresh.is_none() || fresh == known {
                    if let Some(Item::Account { cookies: kept, .. }) =
                        old.and_then(|e| e.record.item.as_ref())
                    {
                        cookies.clone_from(kept);
                    }
                } else {
                    known = fresh;
                }
            }
            if old.is_some_and(|e| e.record.item.as_ref() == Some(&item)) {
                if let Some(entry) = self.entries.get_mut(&id) {
                    entry.seen = known;
                }
                continue;
            }
            let updated_at_ms = stamp(old.map_or(0, |e| e.record.updated_at_ms));
            let record = Record { id: id.clone(), updated_at_ms, item: Some(item) };
            self.entries.insert(id, Entry { record, seen: known });
            changed = true;
        }
        for (id, entry) in &mut self.entries {
            if entry.record.item.is_some() && !present.contains(id) {
                entry.record.item = None;
                entry.record.updated_at_ms = now_ms.max(entry.record.updated_at_ms + 1);
                changed = true;
            }
        }
        changed
    }

    pub fn records(&self) -> Vec<Record> {
        self.entries.values().map(|e| e.record.clone()).collect()
    }

    pub fn get(&self, id: &str) -> Option<&Record> {
        self.entries.get(id).map(|e| &e.record)
    }

    /// Dipanggil setelah record dari cloud diterapkan. `read_back` adalah cookie
    /// yang terbaca sesudahnya, agar bentuk yang berbeda tidak dianggap perubahan.
    pub fn applied(&mut self, record: Record, read_back: &[SavedCookie]) {
        let previous = self.entries.get(&record.id).and_then(|e| e.seen.clone());
        let known = seen(read_back).or(previous);
        self.entries.insert(record.id.clone(), Entry { record, seen: known });
    }

    pub fn mark_synced(&mut self) {
        self.synced = true;
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn account(alias: &str, sid: Option<&str>) -> Vec<(String, Item)> {
        let cookies = sid
            .map(|v| SavedCookie { name: "sid".into(), value: v.into(), ..Default::default() })
            .into_iter()
            .collect();
        vec![("a".into(), Item::Account { alias: alias.into(), tags: vec![], pinned: false, cookies })]
    }

    fn sid(ledger: &Ledger) -> String {
        match &ledger.get("a").unwrap().item {
            Some(Item::Account { cookies, .. }) => {
                cookies.first().map(|c| c.value.clone()).unwrap_or_default()
            }
            _ => String::new(),
        }
    }

    #[test]
    fn hanya_perubahan_yang_diberi_waktu_baru() {
        let mut ledger = Ledger::default();
        assert!(ledger.collect(account("x", Some("1")), 100));
        assert_eq!(ledger.get("a").unwrap().updated_at_ms, 1, "isi awal kalah dari cloud");
        ledger.mark_synced();
        assert!(!ledger.collect(account("x", Some("1")), 200));
        assert!(ledger.collect(account("y", Some("1")), 300));
        assert_eq!(ledger.get("a").unwrap().updated_at_ms, 300);
    }

    #[test]
    fn sesi_tidak_hilang_saat_tidak_terbaca() {
        let mut ledger = Ledger::default();
        ledger.collect(account("x", Some("1")), 100);
        ledger.mark_synced();
        assert!(!ledger.collect(account("x", None), 200));
        assert_eq!(sid(&ledger), "1");
    }

    #[test]
    fn sesi_dari_cloud_tidak_dipantulkan_balik() {
        let mut ledger = Ledger::default();
        ledger.mark_synced();
        let item = account("x", Some("dari-cloud")).remove(0).1;
        let read = [SavedCookie { name: "sid".into(), value: "bentuk-lokal".into(), ..Default::default() }];
        ledger.applied(Record { id: "a".into(), updated_at_ms: 50, item: Some(item) }, &read);
        assert!(!ledger.collect(account("x", Some("bentuk-lokal")), 100));
        assert_eq!(sid(&ledger), "dari-cloud");
        assert!(ledger.collect(account("x", Some("login-ulang")), 200));
        assert_eq!(sid(&ledger), "login-ulang");
    }

    #[test]
    fn penghapusan_dicatat_sekali() {
        let mut ledger = Ledger::default();
        ledger.collect(account("x", None), 100);
        ledger.mark_synced();
        assert!(ledger.collect(Vec::new(), 200));
        assert_eq!(ledger.get("a").unwrap().item, None);
        assert!(!ledger.collect(Vec::new(), 300));
    }
}

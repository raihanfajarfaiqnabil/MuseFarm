//! Sinkronisasi antar-device: tiap item dienkripsi di device sebelum diunggah.
//! Server hanya melihat ID acak dan ciphertext.

use crate::{
    backup::{derive_key, SavedCookie, MIN_PASSPHRASE},
    model::{Card, Prompt, Skill},
    random,
};
use aes_gcm::{
    aead::{Aead, Payload},
    Aes256Gcm, KeyInit, Nonce,
};
use serde::{Deserialize, Serialize};
use std::collections::BTreeMap;

pub const SALT_LEN: usize = 16;
const NONCE_LEN: usize = 12;

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(tag = "kind", rename_all = "snake_case")]
pub enum Item {
    Account { alias: String, tags: Vec<String>, pinned: bool, cookies: Vec<SavedCookie> },
    Skill(Skill),
    Prompt(Prompt),
    Group { name: String, members: Vec<String> },
    Card(Card),
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct Record {
    pub id: String,
    pub updated_at_ms: i64,
    /// `None` berarti sudah dihapus.
    pub item: Option<Item>,
}

#[derive(Debug, PartialEq, thiserror::Error)]
pub enum SyncError {
    #[error("kata sandi minimal {MIN_PASSPHRASE} karakter")]
    ShortPassphrase,
    #[error("kata sandi sinkronisasi salah atau data rusak")]
    Unreadable,
}

pub struct Key(Aes256Gcm);

impl Key {
    /// Salt tidak rahasia; satu per pengguna, disimpan di samping datanya.
    pub fn derive(pass: &str, salt: &[u8; SALT_LEN]) -> Result<Self, SyncError> {
        if pass.chars().count() < MIN_PASSPHRASE {
            return Err(SyncError::ShortPassphrase);
        }
        Ok(Self(Aes256Gcm::new(&derive_key(pass, salt).into())))
    }

    /// Hasil: nonce 12 byte lalu ciphertext. ID ikut diautentikasi, jadi
    /// isi satu dokumen tidak bisa dipindahkan ke dokumen lain.
    pub fn seal(&self, record: &Record) -> Vec<u8> {
        let nonce = random::<NONCE_LEN>();
        let plain = serde_json::to_vec(record).expect("record selalu bisa ditulis sebagai JSON");
        let sealed = self
            .0
            .encrypt(Nonce::from_slice(&nonce), Payload { msg: &plain, aad: record.id.as_bytes() })
            .expect("record jauh di bawah batas AES-GCM");
        [nonce.as_slice(), &sealed].concat()
    }

    pub fn open(&self, id: &str, bytes: &[u8]) -> Result<Record, SyncError> {
        if bytes.len() < NONCE_LEN {
            return Err(SyncError::Unreadable);
        }
        let (nonce, sealed) = bytes.split_at(NONCE_LEN);
        let plain = self
            .0
            .decrypt(Nonce::from_slice(nonce), Payload { msg: sealed, aad: id.as_bytes() })
            .map_err(|_| SyncError::Unreadable)?;
        let record: Record = serde_json::from_slice(&plain).map_err(|_| SyncError::Unreadable)?;
        if record.id != id {
            return Err(SyncError::Unreadable);
        }
        Ok(record)
    }
}

pub fn new_salt() -> [u8; SALT_LEN] {
    random()
}

#[derive(Debug, Default, PartialEq)]
pub struct Merge {
    /// Harus diterapkan di device ini.
    pub apply: Vec<Record>,
    /// Harus diunggah ke cloud.
    pub push: Vec<Record>,
}

/// Perubahan terbaru menang. Bila waktunya sama, penghapusan menang, lalu isi
/// cloud, supaya semua device berakhir sama.
pub fn merge(local: &[Record], remote: &[Record]) -> Merge {
    let mine: BTreeMap<&str, &Record> = local.iter().map(|r| (r.id.as_str(), r)).collect();
    let theirs: BTreeMap<&str, &Record> = remote.iter().map(|r| (r.id.as_str(), r)).collect();
    let mut out = Merge::default();
    for (id, r) in &theirs {
        match mine.get(id) {
            None => out.apply.push((*r).clone()),
            Some(l) if l == r => {}
            Some(l) if wins(l, r) => out.push.push((*l).clone()),
            Some(_) => out.apply.push((*r).clone()),
        }
    }
    out.push.extend(mine.iter().filter(|(id, _)| !theirs.contains_key(*id)).map(|(_, l)| (*l).clone()));
    out
}

fn wins(local: &Record, remote: &Record) -> bool {
    local.updated_at_ms > remote.updated_at_ms
        || (local.updated_at_ms == remote.updated_at_ms && local.item.is_none() && remote.item.is_some())
}

#[cfg(test)]
mod tests {
    use super::*;

    const PASS: &str = "kata sandi panjang";

    fn account(id: &str, at: i64, alias: &str) -> Record {
        let cookie = SavedCookie { name: "sid".into(), value: "rahasia-sekali".into(), ..Default::default() };
        let item = Item::Account { alias: alias.into(), tags: vec![], pinned: false, cookies: vec![cookie] };
        Record { id: id.into(), updated_at_ms: at, item: Some(item) }
    }

    #[test]
    fn terenkripsi_bolak_balik() {
        let salt = new_salt();
        let key = Key::derive(PASS, &salt).unwrap();
        let record = account("a", 1, "Utama");
        let bytes = key.seal(&record);
        assert!(!bytes.windows(14).any(|w| w == b"rahasia-sekali"));
        assert_eq!(Key::derive(PASS, &salt).unwrap().open("a", &bytes), Ok(record));
    }

    #[test]
    fn ditolak_bila_sandi_id_atau_isi_berbeda() {
        let salt = new_salt();
        let key = Key::derive(PASS, &salt).unwrap();
        let mut bytes = key.seal(&account("a", 1, "Utama"));
        let other = Key::derive("kata sandi lainnya", &salt).unwrap();
        assert_eq!(other.open("a", &bytes), Err(SyncError::Unreadable));
        assert_eq!(key.open("b", &bytes), Err(SyncError::Unreadable));
        *bytes.last_mut().unwrap() ^= 1;
        assert_eq!(key.open("a", &bytes), Err(SyncError::Unreadable));
        assert_eq!(key.open("a", b"pendek"), Err(SyncError::Unreadable));
        assert_eq!(Key::derive("pendek", &salt).err(), Some(SyncError::ShortPassphrase));
    }

    #[test]
    fn gabung_terbaru_menang() {
        let local = [account("baru-lokal", 1, "x"), account("a", 5, "lokal"), account("b", 1, "lama")];
        let remote = [account("baru-cloud", 1, "y"), account("a", 2, "cloud"), account("b", 9, "cloud")];
        let merged = merge(&local, &remote);
        assert_eq!(merged.apply, vec![remote[2].clone(), remote[0].clone()]);
        assert_eq!(merged.push, vec![local[1].clone(), local[0].clone()]);
    }

    /// Contoh yang sama dibuka oleh tes Android; format tidak boleh berubah diam-diam.
    #[test]
    fn contoh_bersama_android() {
        let hex = "36940bfa74a708cfdc20d6230e150f615e0cbaeae134325784d11ba19aca0668bf82912c3aad11efb1fe00cc735a3eeed11929b68a350cd9385a5be947daa1e947f2633b4e72a54e5b21d1c1236b15f77a7880c82d50053674f2b05ad82b0d87d5fadf96e91c0c8dadd233a86c58009251d709efab53771310e7ecf2887d85d8060ba88ff8fe6d2d9cbf163e0c86c501cf2b471ff20f49f03eb12dbc2c339d8fb8b2154ec7d3eb5e1339991964f4c8229a68ac194ba25bba249b46b2da7fe0509a75aba46baef76feb27b870ebc7a5e27b47074dc86aaaa604bbbaed72047e7649207e438fb321aca08248ee151476188ad92a1ce675cbbbfee06389350964b3225e38288b16bcf6cb98560626643d";
        let bytes: Vec<u8> =
            (0..hex.len()).step_by(2).map(|i| u8::from_str_radix(&hex[i..i + 2], 16).unwrap()).collect();
        let record = Key::derive(PASS, &[7; SALT_LEN]).unwrap().open("abc", &bytes).unwrap();
        assert!(matches!(record.item, Some(Item::Account { ref alias, .. }) if alias == "Kerja é"));
    }

    #[test]
    fn hapus_tidak_hidup_lagi() {
        let gone = Record { id: "a".into(), updated_at_ms: 3, item: None };
        let old = account("a", 3, "Utama");
        assert_eq!(merge(std::slice::from_ref(&gone), std::slice::from_ref(&old)).push, vec![gone.clone()]);
        assert_eq!(merge(std::slice::from_ref(&old), std::slice::from_ref(&gone)).apply, vec![gone]);
    }
}

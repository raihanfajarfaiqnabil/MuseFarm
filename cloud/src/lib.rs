//! Penghubung sinkronisasi ke Firebase (Auth dan Firestore lewat REST).
//! Yang dikirim hanya ID acak dan ciphertext dari `muse_core::sync`.

pub mod ledger;
pub mod pair;

use base64::{engine::general_purpose::STANDARD, Engine as _};
use muse_core::sync::{merge, new_salt, Key, Record, SyncError, SALT_LEN};
use reqwest::{RequestBuilder, StatusCode};
use serde::Deserialize;
use serde_json::{json, Value};
use std::collections::BTreeMap;

/// Konfigurasi klien Firebase. Ini pengenal publik, bukan rahasia; akses data
/// dijaga oleh login dan aturan Firestore.
pub const PROJECT: &str = "musefarmapp";
pub const API_KEY: &str = "AIzaSyBMZGEm9CPmtCiHfBmSd5XSC5AxEA4azpU";

/// Stok konten disimpan di koleksi sendiri, sehingga versi lama yang belum
/// mengenalnya tidak ikut membacanya. ID record-nya diawali `board-`.
const COLLECTIONS: [&str; 2] = ["items", "board"];

fn collection(id: &str) -> &'static str {
    COLLECTIONS[usize::from(id.starts_with("board-"))]
}

/// Batas Firestore 500 tulisan per commit; satu dipakai dokumen induk.
const BATCH: usize = 400;

#[derive(Debug, thiserror::Error)]
pub enum CloudError {
    #[error("tidak bisa menghubungi cloud")]
    Network(#[from] reqwest::Error),
    #[error("cloud menolak permintaan (HTTP {0})")]
    Rejected(u16),
    #[error("jawaban cloud tidak dikenali")]
    BadResponse,
    #[error("data baru saja diubah device lain")]
    Conflict,
    #[error(transparent)]
    Sync(#[from] SyncError),
}

#[derive(Debug, Clone, Deserialize)]
pub struct Session {
    #[serde(rename = "user_id")]
    pub uid: String,
    pub id_token: String,
    pub refresh_token: String,
}

/// Dokumen induk pengguna. `rev` berubah tiap ada unggahan, jadi cukup dokumen
/// ini yang diperiksa berkala.
#[derive(Debug, Clone, PartialEq)]
pub struct Head {
    pub rev: String,
    salt: [u8; SALT_LEN],
    check: Vec<u8>,
}

pub struct Cloud {
    http: reqwest::Client,
    auth: String,
    store: String,
}

impl Default for Cloud {
    fn default() -> Self {
        Self::new("https://securetoken.googleapis.com", "https://firestore.googleapis.com")
    }
}

impl Cloud {
    pub fn new(auth: &str, store: &str) -> Self {
        Self { http: reqwest::Client::new(), auth: auth.into(), store: store.into() }
    }

    /// Menukar refresh token dari login Google dengan sesi baru.
    pub async fn refresh(&self, refresh_token: &str) -> Result<Session, CloudError> {
        let url = format!("{}/v1/token?key={API_KEY}", self.auth);
        let body = json!({ "grant_type": "refresh_token", "refresh_token": refresh_token });
        let response = send(self.http.post(url).json(&body)).await?;
        Ok(response.ok_or(CloudError::Rejected(404))?.json().await?)
    }

    /// Membuka kunci sinkronisasi; membuat dokumen induk bila belum ada.
    pub async fn unlock(&self, s: &Session, passphrase: &str) -> Result<Key, CloudError> {
        if let Some(head) = self.head(s).await? {
            let key = Key::derive(passphrase, &head.salt)?;
            key.open("check", &head.check)?;
            return Ok(key);
        }
        let salt = new_salt();
        let key = Key::derive(passphrase, &salt)?;
        let check = key.seal(&Record { id: "check".into(), updated_at_ms: 0, item: None });
        let write = json!({
            "update": { "name": name(s, None), "fields": {
                "rev": { "stringValue": muse_core::new_id() },
                "salt": { "bytesValue": STANDARD.encode(salt) },
                "check": { "bytesValue": STANDARD.encode(check) },
            }},
            "currentDocument": { "exists": false },
        });
        self.commit(s, vec![write]).await?;
        Ok(key)
    }

    pub async fn head(&self, s: &Session) -> Result<Option<Head>, CloudError> {
        let url = format!("{}/v1/{}", self.store, name(s, None));
        let Some(response) = send(self.http.get(url).bearer_auth(&s.id_token)).await? else {
            return Ok(None);
        };
        let doc: Value = response.json().await?;
        let rev = doc["fields"]["rev"]["stringValue"].as_str().ok_or(CloudError::BadResponse)?;
        Ok(Some(Head {
            rev: rev.into(),
            salt: bytes(&doc, "salt")?.try_into().map_err(|_| CloudError::BadResponse)?,
            check: bytes(&doc, "check")?,
        }))
    }

    /// Semua record beserta `updateTime` dokumennya.
    async fn list(&self, s: &Session, key: &Key) -> Result<Vec<(Record, String)>, CloudError> {
        let mut out = Vec::new();
        for kind in COLLECTIONS {
            self.list_into(s, key, kind, &mut out).await?;
        }
        Ok(out)
    }

    async fn list_into(
        &self,
        s: &Session,
        key: &Key,
        kind: &str,
        out: &mut Vec<(Record, String)>,
    ) -> Result<(), CloudError> {
        let url = format!("{}/v1/{}/{kind}", self.store, name(s, None));
        let mut page = String::new();
        loop {
            let mut request = self.http.get(&url).bearer_auth(&s.id_token).query(&[("pageSize", "300")]);
            if !page.is_empty() {
                request = request.query(&[("pageToken", &page)]);
            }
            let Some(response) = send(request).await? else { return Ok(()) };
            let body: Value = response.json().await?;
            for doc in body["documents"].as_array().into_iter().flatten() {
                let id =
                    doc["name"].as_str().and_then(|n| n.rsplit('/').next()).ok_or(CloudError::BadResponse)?;
                let time = doc["updateTime"].as_str().ok_or(CloudError::BadResponse)?;
                out.push((key.open(id, &bytes(doc, "data")?)?, time.into()));
            }
            match body["nextPageToken"].as_str() {
                Some(next) if !next.is_empty() => page = next.into(),
                _ => return Ok(()),
            }
        }
    }

    /// Satu putaran sinkronisasi. Hasilnya record yang harus diterapkan di
    /// device ini; perubahan lokal yang lebih baru sudah terunggah.
    pub async fn sync(&self, s: &Session, key: &Key, local: &[Record]) -> Result<Vec<Record>, CloudError> {
        for _ in 0..2 {
            match self.try_sync(s, key, local).await {
                Err(CloudError::Conflict) => continue,
                done => return done,
            }
        }
        self.try_sync(s, key, local).await
    }

    async fn try_sync(&self, s: &Session, key: &Key, local: &[Record]) -> Result<Vec<Record>, CloudError> {
        let remote = self.list(s, key).await?;
        let times: BTreeMap<&str, &str> = remote.iter().map(|(r, t)| (r.id.as_str(), t.as_str())).collect();
        let records: Vec<Record> = remote.iter().map(|(r, _)| r.clone()).collect();
        let merged = merge(local, &records);
        for batch in merged.push.chunks(BATCH) {
            let mut writes: Vec<Value> = batch
                .iter()
                .map(|r| {
                    // Gagal bila device lain menulis lebih dulu, lalu digabung ulang.
                    let expect = match times.get(r.id.as_str()) {
                        Some(time) => json!({ "updateTime": time }),
                        None => json!({ "exists": false }),
                    };
                    json!({
                        "update": { "name": name(s, Some(&r.id)), "fields": {
                            "data": { "bytesValue": STANDARD.encode(key.seal(r)) },
                        }},
                        "currentDocument": expect,
                    })
                })
                .collect();
            writes.push(json!({
                "update": { "name": name(s, None), "fields": { "rev": { "stringValue": muse_core::new_id() } } },
                "updateMask": { "fieldPaths": ["rev"] },
            }));
            self.commit(s, writes).await?;
        }
        Ok(merged.apply)
    }

    async fn commit(&self, s: &Session, writes: Vec<Value>) -> Result<(), CloudError> {
        let url = format!("{}/v1/projects/{PROJECT}/databases/(default)/documents:commit", self.store);
        let request = self.http.post(url).bearer_auth(&s.id_token).json(&json!({ "writes": writes }));
        send(request).await?.ok_or(CloudError::Conflict)?;
        Ok(())
    }
}

fn name(s: &Session, item: Option<&str>) -> String {
    let user = format!("projects/{PROJECT}/databases/(default)/documents/users/{}", s.uid);
    match item {
        Some(id) => format!("{user}/{}/{id}", collection(id)),
        None => user,
    }
}

fn bytes(doc: &Value, field: &str) -> Result<Vec<u8>, CloudError> {
    let text = doc["fields"][field]["bytesValue"].as_str().ok_or(CloudError::BadResponse)?;
    STANDARD.decode(text).map_err(|_| CloudError::BadResponse)
}

/// `None` berarti dokumennya tidak ada.
async fn send(request: RequestBuilder) -> Result<Option<reqwest::Response>, CloudError> {
    let response = request.send().await?;
    let status = response.status();
    if status.is_success() {
        return Ok(Some(response));
    }
    if status == StatusCode::NOT_FOUND {
        return Ok(None);
    }
    let body: Value = response.json().await.unwrap_or_default();
    match body["error"]["status"].as_str() {
        Some("FAILED_PRECONDITION" | "ALREADY_EXISTS" | "ABORTED") => Err(CloudError::Conflict),
        _ => Err(CloudError::Rejected(status.as_u16())),
    }
}

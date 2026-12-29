//! Login lewat QR. Perangkat baru membuat pasangan kunci; perangkat yang sudah
//! masuk mengenkripsi datanya untuk kunci itu dan menitipkannya sebentar di
//! Firestore. Harus sejalan dengan `Pair.kt`.

use crate::{send, Cloud, CloudError, Session, API_KEY, PROJECT};
use aes_gcm::{
    aead::{Aead, KeyInit, Payload},
    Aes256Gcm, Nonce,
};
use base64::{engine::general_purpose::URL_SAFE_NO_PAD, Engine as _};
use hkdf::Hkdf;
use p256::{ecdh::diffie_hellman, elliptic_curve::sec1::ToEncodedPoint, PublicKey, SecretKey};
use serde_json::{json, Value};
use sha2::{Digest, Sha256};

const INFO: &[u8] = b"musefarm-pair-v1";

fn random<const N: usize>() -> [u8; N] {
    let mut bytes = [0; N];
    getrandom::fill(&mut bytes).expect("pengacak sistem");
    bytes
}

/// 32 huruf heksa acak.
pub fn new_id() -> String {
    random::<16>().iter().map(|b| format!("{b:02x}")).collect()
}

pub fn valid_id(id: &str) -> bool {
    id.len() == 32 && id.bytes().all(|b| b.is_ascii_hexdigit())
}

pub struct Keypair(SecretKey);

impl Keypair {
    pub fn new() -> Self {
        loop {
            if let Ok(key) = SecretKey::from_slice(&random::<32>()) {
                return Self(key);
            }
        }
    }

    pub fn public(&self) -> String {
        URL_SAFE_NO_PAD.encode(self.0.public_key().to_encoded_point(false).as_bytes())
    }
}

impl Default for Keypair {
    fn default() -> Self {
        Self::new()
    }
}

/// Enam angka yang harus sama di kedua layar.
pub fn code(id: &str, public: &str) -> String {
    let hash = Sha256::digest(format!("{id}.{public}"));
    let number = u32::from_be_bytes([hash[0], hash[1], hash[2], hash[3]]);
    format!("{:06}", number % 1_000_000)
}

fn cipher(secret: &SecretKey, public: &[u8], id: &str) -> Option<Aes256Gcm> {
    let public = PublicKey::from_sec1_bytes(public).ok()?;
    let shared = diffie_hellman(secret.to_nonzero_scalar(), public.as_affine());
    let mut key = [0; 32];
    Hkdf::<Sha256>::new(Some(id.as_bytes()), shared.raw_secret_bytes()).expand(INFO, &mut key).ok()?;
    Aes256Gcm::new_from_slice(&key).ok()
}

/// Isi kotak: kunci publik pengirim (65), nonce (12), lalu ciphertext.
pub fn seal(id: &str, recipient: &str, text: &[u8]) -> Option<String> {
    let sender = Keypair::new();
    let recipient = URL_SAFE_NO_PAD.decode(recipient).ok()?;
    let nonce = random::<12>();
    let data = cipher(&sender.0, &recipient, id)?
        .encrypt(Nonce::from_slice(&nonce), Payload { msg: text, aad: id.as_bytes() })
        .ok()?;
    let mut out = sender.0.public_key().to_encoded_point(false).as_bytes().to_vec();
    out.extend(nonce);
    out.extend(data);
    Some(URL_SAFE_NO_PAD.encode(out))
}

pub fn open(id: &str, keys: &Keypair, sealed: &str) -> Option<Vec<u8>> {
    let bytes = URL_SAFE_NO_PAD.decode(sealed).ok()?;
    if bytes.len() < 65 + 12 + 16 {
        return None;
    }
    let (sender, rest) = bytes.split_at(65);
    let (nonce, data) = rest.split_at(12);
    cipher(&keys.0, sender, id)?
        .decrypt(Nonce::from_slice(nonce), Payload { msg: data, aad: id.as_bytes() })
        .ok()
}

#[derive(Debug, Default, PartialEq)]
pub struct Slot {
    pub public: Option<String>,
    pub sealed: Option<String>,
}

fn document(id: &str) -> String {
    format!("projects/{PROJECT}/databases/(default)/documents/pairings/{id}")
}

impl Cloud {
    pub async fn pair_read(&self, id: &str) -> Result<Slot, CloudError> {
        let url = format!("{}/v1/{}?key={API_KEY}", self.store, document(id));
        let Some(response) = send(self.http.get(url)).await? else { return Ok(Slot::default()) };
        let doc: Value = response.json().await?;
        let field = |name: &str| doc["fields"][name]["stringValue"].as_str().map(str::to_string);
        Ok(Slot { public: field("pub"), sealed: field("box") })
    }

    /// `session` kosong untuk perangkat yang belum masuk. `existing` bila
    /// dokumennya sudah dibuat perangkat baru.
    pub async fn pair_write(
        &self,
        session: Option<&Session>,
        id: &str,
        field: &str,
        value: &str,
        existing: bool,
    ) -> Result<(), CloudError> {
        let mut fields = serde_json::Map::new();
        fields.insert(field.to_string(), json!({ "stringValue": value }));
        let mut write = json!({
            "update": { "name": document(id), "fields": fields },
            "currentDocument": { "exists": existing },
        });
        if existing {
            write["updateMask"] = json!({ "fieldPaths": [field] });
        } else {
            write["updateTransforms"] = json!([{ "fieldPath": "at", "setToServerValue": "REQUEST_TIME" }]);
        }
        let url = format!(
            "{}/v1/projects/{PROJECT}/databases/(default)/documents:commit?key={API_KEY}",
            self.store
        );
        let mut request = self.http.post(url).json(&json!({ "writes": [write] }));
        if let Some(s) = session {
            request = request.bearer_auth(&s.id_token);
        }
        send(request).await?.ok_or(CloudError::Rejected(404))?;
        Ok(())
    }

    pub async fn pair_delete(&self, id: &str) {
        let url = format!("{}/v1/{}?key={API_KEY}", self.store, document(id));
        let _ = send(self.http.delete(url)).await;
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn hanya_penerima_yang_bisa_membuka() {
        let (id, keys) = (new_id(), Keypair::new());
        let sealed = seal(&id, &keys.public(), b"rahasia").unwrap();
        assert!(valid_id(&id));
        assert_eq!(open(&id, &keys, &sealed).unwrap(), b"rahasia");
        assert_eq!(open(&id, &Keypair::new(), &sealed), None);
        assert_eq!(open(&new_id(), &keys, &sealed), None);
    }

    /// Contoh tetap yang juga dibuka oleh uji Kotlin.
    #[test]
    #[ignore]
    fn cetak_contoh() {
        let id = "00112233445566778899aabbccddeeff";
        let keys = Keypair(SecretKey::from_slice(&[7; 32]).unwrap());
        println!("public={}", keys.public());
        println!("code={}", code(id, &keys.public()));
        println!("box={}", seal(id, &keys.public(), b"halo dari rust").unwrap());
    }
}

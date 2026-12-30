//! Dua device lawan Firestore tiruan di memori.

use axum::{
    extract::{Request, State},
    http::{Method, StatusCode},
    response::{IntoResponse, Response},
    Json, Router,
};
use muse_cloud::{Cloud, CloudError, Session};
use muse_core::{
    backup::SavedCookie,
    sync::{Item, Record},
};
use serde_json::{json, Value};
use std::{
    collections::BTreeMap,
    sync::{Arc, Mutex},
};

#[derive(Default)]
struct Fake {
    docs: BTreeMap<String, Value>,
    writes: u64,
}

type Shared = Arc<Mutex<Fake>>;

async fn handle(State(fake): State<Shared>, request: Request) -> Response {
    let method = request.method().clone();
    let path = request.uri().path().trim_start_matches("/v1/").to_string();
    let body = axum::body::to_bytes(request.into_body(), usize::MAX).await.unwrap();
    let mut fake = fake.lock().unwrap();
    if method == Method::POST && path.ends_with(":commit") {
        let body: Value = serde_json::from_slice(&body).unwrap();
        let writes = body["writes"].as_array().unwrap();
        for w in writes {
            let old = fake.docs.get(w["update"]["name"].as_str().unwrap());
            let expect = &w["currentDocument"];
            let bad = (expect["exists"] == false && old.is_some())
                || expect["updateTime"]
                    .as_str()
                    .is_some_and(|t| old.map(|d| &d["updateTime"]) != Some(&json!(t)));
            if bad {
                let error = json!({ "error": { "status": "FAILED_PRECONDITION" } });
                return (StatusCode::BAD_REQUEST, Json(error)).into_response();
            }
        }
        for w in writes {
            fake.writes += 1;
            let time = fake.writes.to_string();
            let name = w["update"]["name"].as_str().unwrap().to_string();
            let doc = fake.docs.entry(name.clone()).or_insert_with(|| json!({ "name": name, "fields": {} }));
            for (k, v) in w["update"]["fields"].as_object().unwrap() {
                doc["fields"][k] = v.clone();
            }
            doc["updateTime"] = json!(time);
        }
        return Json(json!({})).into_response();
    }
    if path.ends_with("/items") || path.ends_with("/board") {
        let prefix = format!("{path}/");
        let docs: Vec<&Value> =
            fake.docs.iter().filter(|(k, _)| k.starts_with(&prefix)).map(|(_, v)| v).collect();
        return Json(json!({ "documents": docs })).into_response();
    }
    match fake.docs.get(&path) {
        Some(doc) => Json(doc.clone()).into_response(),
        None => StatusCode::NOT_FOUND.into_response(),
    }
}

async fn start() -> (Cloud, Shared) {
    let fake = Shared::default();
    let router = Router::new().fallback(handle).with_state(fake.clone());
    let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
    let base = format!("http://{}", listener.local_addr().unwrap());
    tokio::spawn(async move { axum::serve(listener, router).await.unwrap() });
    (Cloud::new(&base, &base), fake)
}

fn session() -> Session {
    Session { uid: "u".into(), id_token: "t".into(), refresh_token: "r".into() }
}

fn account(at: i64, alias: &str) -> Record {
    let cookie = SavedCookie { name: "sid".into(), value: "rahasia-sekali".into(), ..Default::default() };
    let item = Item::Account { alias: alias.into(), tags: vec![], pinned: false, cookies: vec![cookie] };
    Record { id: "a".into(), updated_at_ms: at, item: Some(item) }
}

#[tokio::test]
async fn device_kedua_menerima_dan_mengubah() {
    let (cloud, fake) = start().await;
    let s = session();
    let key = cloud.unlock(&s, "kata sandi panjang").await.unwrap();
    let rev0 = cloud.head(&s).await.unwrap().unwrap().rev;

    let first = account(1, "Utama");
    assert!(cloud.sync(&s, &key, std::slice::from_ref(&first)).await.unwrap().is_empty());
    assert_ne!(cloud.head(&s).await.unwrap().unwrap().rev, rev0);
    let stored = serde_json::to_string(&fake.lock().unwrap().docs).unwrap();
    assert!(!stored.contains("Utama") && !stored.contains("rahasia-sekali"));

    let key2 = cloud.unlock(&s, "kata sandi panjang").await.unwrap();
    assert_eq!(cloud.sync(&s, &key2, &[]).await.unwrap(), vec![first.clone()]);

    let renamed = account(2, "Cadangan");
    cloud.sync(&s, &key2, std::slice::from_ref(&renamed)).await.unwrap();
    assert_eq!(cloud.sync(&s, &key, &[first]).await.unwrap(), vec![renamed.clone()]);

    let before = fake.lock().unwrap().writes;
    assert!(cloud.sync(&s, &key, &[renamed]).await.unwrap().is_empty());
    assert_eq!(fake.lock().unwrap().writes, before, "tanpa perubahan tidak boleh menulis");
}

#[tokio::test]
async fn kata_sandi_salah_ditolak() {
    let (cloud, _) = start().await;
    let s = session();
    cloud.unlock(&s, "kata sandi panjang").await.unwrap();
    assert!(matches!(cloud.unlock(&s, "kata sandi lainnya").await, Err(CloudError::Sync(_))));
}

#[tokio::test]
async fn stok_disimpan_di_koleksi_sendiri() {
    let (cloud, fake) = start().await;
    let s = session();
    let key = cloud.unlock(&s, "kata sandi panjang").await.unwrap();
    let card = muse_core::model::Card { id: "c1".into(), title: "Video".into(), ..Default::default() };
    let record = Record { id: "board-c1".into(), updated_at_ms: 1, item: Some(Item::Card(card)) };
    cloud.sync(&s, &key, std::slice::from_ref(&record)).await.unwrap();
    {
        let docs = &fake.lock().unwrap().docs;
        assert!(docs.keys().any(|k| k.ends_with("/board/board-c1")));
        assert!(!docs.keys().any(|k| k.contains("/items/")));
    }
    assert_eq!(cloud.sync(&s, &key, &[]).await.unwrap(), vec![record]);
}

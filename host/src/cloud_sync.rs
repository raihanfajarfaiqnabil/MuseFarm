//! Sinkronisasi akun, sesi, skill, dan prompt antar-device lewat Firebase.
//! Token, kata sandi sinkronisasi, dan catatan sinkron disegel dengan DPAPI.

use crate::{
    api::{now_ms, App},
    dpapi,
    engine::Engine,
};
use muse_cloud::{ledger::Ledger, Cloud, CloudError, Session};
use muse_core::{
    backup::SavedCookie,
    model::{Account, Data, Group},
    sync::{Item, Key, Record, SyncError},
};
use serde::{Deserialize, Serialize};
use std::{
    collections::HashMap,
    fs,
    path::PathBuf,
    sync::{Arc, Mutex},
    time::{Duration, Instant},
};

const EVERY: Duration = Duration::from_secs(10);
/// Membaca cookie bisa membuka jendela akun, jadi tidak tiap putaran.
const COOKIES_FOR: Duration = Duration::from_secs(15 * 60);
/// Token Firebase berlaku satu jam.
const SESSION_FOR: Duration = Duration::from_secs(45 * 60);

#[derive(Serialize, Deserialize, Clone)]
struct Saved {
    email: String,
    refresh: String,
    passphrase: String,
    /// JSON `Ledger`, disegel karena berisi cookie.
    ledger: String,
}

#[derive(Clone, Default, Serialize)]
pub struct Status {
    pub linked: bool,
    pub email: String,
    pub last_ok_ms: i64,
    pub error: Option<&'static str>,
    /// Bertambah tiap ada perubahan dari device lain, agar tampilan dimuat ulang.
    pub applied: u64,
    /// Akun yang ikut tersinkron dan yang sesi loginnya sudah tersimpan.
    pub accounts: usize,
    pub sessions: usize,
}

fn count(ledger: &Ledger) -> (usize, usize) {
    let (mut accounts, mut sessions) = (0, 0);
    for record in ledger.records() {
        if let Some(Item::Account { cookies, .. }) = record.item {
            accounts += 1;
            sessions += usize::from(!cookies.is_empty());
        }
    }
    (accounts, sessions)
}

struct Live {
    session: Session,
    since: Instant,
    key: Key,
    rev: String,
    pending: bool,
}

#[derive(Default)]
struct Link {
    saved: Option<Saved>,
    ledger: Ledger,
    live: Option<Live>,
    cookies: HashMap<String, (Instant, Vec<SavedCookie>)>,
}

pub struct Syncer {
    path: PathBuf,
    cloud: Cloud,
    link: tokio::sync::Mutex<Link>,
    status: Mutex<Status>,
}

pub fn code(error: &CloudError) -> &'static str {
    match error {
        CloudError::Sync(SyncError::ShortPassphrase) => "kata_sandi_pendek",
        CloudError::Sync(SyncError::Unreadable) => "kata_sandi_salah",
        CloudError::Rejected(400 | 401 | 403) => "login_cloud_berakhir",
        _ => "cloud_gagal",
    }
}

impl Syncer {
    pub fn load(path: PathBuf) -> Self {
        let saved: Option<Saved> = fs::read(&path).ok().and_then(|b| serde_json::from_slice(&b).ok());
        let ledger: Ledger = saved
            .as_ref()
            .and_then(|s| dpapi::open(&s.ledger))
            .and_then(|json| serde_json::from_str(&json).ok())
            .unwrap_or_default();
        let (accounts, sessions) = count(&ledger);
        let status = Status {
            accounts,
            sessions,
            linked: saved.is_some(),
            email: saved.as_ref().map(|s| s.email.clone()).unwrap_or_default(),
            ..Default::default()
        };
        Self {
            path,
            cloud: Cloud::default(),
            link: tokio::sync::Mutex::new(Link { saved, ledger, ..Default::default() }),
            status: Mutex::new(status),
        }
    }

    pub fn status(&self) -> Status {
        self.status.lock().unwrap().clone()
    }

    /// Cookie dibaca ulang pada putaran berikutnya, tanpa menunggu 15 menit.
    pub async fn refresh_now(&self) {
        let mut link = self.link.lock().await;
        link.cookies.clear();
        if let Some(live) = link.live.as_mut() {
            live.pending = true;
        }
    }

    /// Apakah akun Google ini sudah pernah membuat kata sandi sinkronisasi.
    pub async fn registered(&self, refresh_token: &str) -> Result<bool, &'static str> {
        let session = self.cloud.refresh(refresh_token).await.map_err(|e| code(&e))?;
        Ok(self.cloud.head(&session).await.map_err(|e| code(&e))?.is_some())
    }

    pub async fn connect(
        &self,
        email: String,
        refresh_token: &str,
        passphrase: &str,
    ) -> Result<(), &'static str> {
        let mut link = self.link.lock().await;
        let session = self.cloud.refresh(refresh_token).await.map_err(|e| code(&e))?;
        let key = self.cloud.unlock(&session, passphrase).await.map_err(|e| code(&e))?;
        let seal = |text: &str| dpapi::seal(text).ok_or("gagal_menyimpan");
        let saved = Saved {
            email: email.clone(),
            refresh: seal(&session.refresh_token)?,
            passphrase: seal(passphrase)?,
            ledger: String::new(),
        };
        *link = Link {
            saved: Some(saved),
            live: Some(Live { session, since: Instant::now(), key, rev: String::new(), pending: true }),
            ..Default::default()
        };
        self.persist(&mut link)?;
        *self.status.lock().unwrap() = Status { linked: true, email, ..Default::default() };
        Ok(())
    }

    /// Data di device ini dan di cloud dibiarkan.
    pub async fn disconnect(&self) -> Result<(), &'static str> {
        let mut link = self.link.lock().await;
        match fs::remove_file(&self.path) {
            Err(e) if e.kind() != std::io::ErrorKind::NotFound => return Err("gagal_menyimpan"),
            _ => {}
        }
        *link = Link::default();
        *self.status.lock().unwrap() = Status::default();
        Ok(())
    }

    fn persist(&self, link: &mut Link) -> Result<(), &'static str> {
        let Some(saved) = link.saved.as_mut() else { return Ok(()) };
        let json = serde_json::to_string(&link.ledger).map_err(|_| "gagal_menyimpan")?;
        saved.ledger = dpapi::seal(&json).ok_or("gagal_menyimpan")?;
        let bytes = serde_json::to_vec(saved).map_err(|_| "gagal_menyimpan")?;
        let tmp = self.path.with_extension("json.tmp");
        fs::write(&tmp, bytes).and_then(|()| fs::rename(&tmp, &self.path)).map_err(|_| "gagal_menyimpan")
    }

    async fn session(&self, link: &mut Link) -> Result<(), &'static str> {
        let Some(saved) = link.saved.as_mut() else { return Ok(()) };
        if link.live.as_ref().is_some_and(|l| l.since.elapsed() < SESSION_FOR) {
            return Ok(());
        }
        let refresh = dpapi::open(&saved.refresh).ok_or("login_cloud_berakhir")?;
        let session = self.cloud.refresh(&refresh).await.map_err(|e| code(&e))?;
        saved.refresh = dpapi::seal(&session.refresh_token).ok_or("gagal_menyimpan")?;
        match link.live.as_mut() {
            Some(live) => (live.session, live.since) = (session, Instant::now()),
            None => {
                let passphrase = dpapi::open(&saved.passphrase).ok_or("kata_sandi_salah")?;
                let key = self.cloud.unlock(&session, &passphrase).await.map_err(|e| code(&e))?;
                let live = Live { session, since: Instant::now(), key, rev: String::new(), pending: true };
                link.live = Some(live);
            }
        }
        self.persist(link)
    }

    async fn cycle<E: Engine>(&self, app: &App<E>) -> Result<bool, &'static str> {
        let mut link = self.link.lock().await;
        if link.saved.is_none() {
            return Ok(false);
        }
        self.session(&mut link).await?;
        let current = gather(app, &mut link.cookies).await;
        let changed = link.ledger.collect(current, now_ms());
        let records = link.ledger.records();
        let Some(live) = link.live.as_mut() else { return Ok(false) };
        live.pending |= changed;
        let head = self.cloud.head(&live.session).await.map_err(|e| code(&e))?;
        let rev = head.map(|h| h.rev).unwrap_or_default();
        if !live.pending && rev == live.rev {
            return Ok(true);
        }
        let mut incoming = self.cloud.sync(&live.session, &live.key, &records).await.map_err(|e| code(&e))?;
        // Anggota grup harus sudah ada sebelum grupnya diterapkan.
        incoming.sort_by_key(|r| r.id.starts_with("group-"));
        let (mut applied, mut failed) = (0, false);
        for record in incoming {
            match apply(app, &mut link, record).await {
                Ok(()) => applied += 1,
                Err(()) => failed = true,
            }
        }
        link.ledger.mark_synced();
        if let Some(live) = link.live.as_mut() {
            // Yang gagal diterapkan dicoba lagi pada putaran berikutnya.
            live.pending = failed;
            live.rev = rev;
        }
        {
            let mut status = self.status.lock().unwrap();
            status.applied += applied;
            (status.accounts, status.sessions) = count(&link.ledger);
        }
        self.persist(&mut link)?;
        Ok(true)
    }
}

/// Grup dari HP sudah berawalan `group-`; grup buatan laptop diberi awalan itu
/// agar HP mengenalinya.
fn group_record(id: &str) -> String {
    if id.starts_with("group-") {
        id.into()
    } else {
        format!("group-{id}")
    }
}

/// Agen hanya ada di laptop, jadi tidak ikut dikirim. Grup perlu dua akun Muse.
fn shared_group(data: &Data, group: &Group) -> Option<(String, Item)> {
    let members: Vec<String> =
        group.members.iter().filter(|m| !data.agents.iter().any(|a| a.id == **m)).cloned().collect();
    (members.len() >= 2).then(|| (group_record(&group.id), Item::Group { name: group.name.clone(), members }))
}

async fn gather<E: Engine>(
    app: &App<E>,
    cache: &mut HashMap<String, (Instant, Vec<SavedCookie>)>,
) -> Vec<(String, Item)> {
    let data: Data = app.snapshot();
    let mut out: Vec<(String, Item)> = data.groups.iter().filter_map(|g| shared_group(&data, g)).collect();
    for account in data.accounts {
        let mut cookies = Vec::new();
        if account.logged_in == Some(true) {
            let stale = cache.get(&account.id).is_none_or(|(at, _)| at.elapsed() > COOKIES_FOR);
            if stale {
                let lock = app.lock(&account.id);
                // Akun yang sedang dipakai dibaca pada putaran lain.
                let turn = lock.try_lock();
                if turn.is_ok() {
                    let mut found = app.engine.cookies(&account.id).await.unwrap_or_default();
                    found.sort_by(|a, b| (&a.domain, &a.path, &a.name).cmp(&(&b.domain, &b.path, &b.name)));
                    cache.insert(account.id.clone(), (Instant::now(), found));
                }
            }
            cookies = cache.get(&account.id).map(|(_, c)| c.clone()).unwrap_or_default();
        }
        let Account { id, alias, tags, pinned, .. } = account;
        out.push((id, Item::Account { alias, tags, pinned, cookies }));
    }
    out.extend(data.skills.into_iter().map(|s| (s.id.clone(), Item::Skill(s))));
    out.extend(data.prompts.into_iter().map(|p| (p.id.clone(), Item::Prompt(p))));
    out
}

async fn apply<E: Engine>(app: &App<E>, link: &mut Link, record: Record) -> Result<(), ()> {
    let id = record.id.clone();
    let mut read_back = Vec::new();
    match &record.item {
        None => {
            if app.snapshot().accounts.iter().any(|a| a.id == id) {
                app.delete_account(&id).await.map_err(drop)?;
                link.cookies.remove(&id);
            } else {
                if busy(app, &id) {
                    return Err(());
                }
                app.update(|d| {
                    d.groups.retain(|g| group_record(&g.id) != id);
                    d.skills.retain(|s| s.id != id);
                    d.prompts.retain(|p| p.id != id);
                    Ok(())
                })
                .map_err(drop)?;
            }
        }
        Some(Item::Account { alias, tags, pinned, cookies }) => {
            let before = match link.ledger.get(&id).and_then(|r| r.item.as_ref()) {
                Some(Item::Account { cookies, .. }) => Some(cookies.clone()),
                _ => None,
            };
            let new_session = !cookies.is_empty() && before.as_ref() != Some(cookies);
            app.update(|d| {
                if !d.accounts.iter().any(|a| a.id == id) {
                    d.accounts.push(Account { id: id.clone(), ..Default::default() });
                }
                for a in d.accounts.iter_mut().filter(|a| a.id == id) {
                    a.alias.clone_from(alias);
                    a.tags.clone_from(tags);
                    a.pinned = *pinned;
                    if new_session {
                        a.logged_in = None;
                    }
                }
                Ok(())
            })
            .map_err(drop)?;
            if new_session {
                let lock = app.lock(&id);
                let _turn = lock.lock().await;
                app.engine.set_cookies(&id, cookies.clone()).await.map_err(drop)?;
                read_back = app.engine.cookies(&id).await.unwrap_or_default();
                link.cookies.remove(&id);
            }
        }
        Some(Item::Skill(skill)) => {
            app.update(|d| {
                d.skills.retain(|s| s.id != id);
                d.skills.push(skill.clone());
                Ok(())
            })
            .map_err(drop)?;
        }
        Some(Item::Prompt(prompt)) => {
            app.update(|d| {
                d.prompts.retain(|p| p.id != id);
                d.prompts.push(prompt.clone());
                Ok(())
            })
            .map_err(drop)?;
        }
        Some(Item::Group { name, members }) => {
            if busy(app, &id) {
                return Err(());
            }
            app.update(|d| {
                if !d.groups.iter().any(|g| group_record(&g.id) == id) {
                    d.groups.push(Group { id: id.clone(), ..Default::default() });
                }
                let agents: Vec<String> = d.agents.iter().map(|a| a.id.clone()).collect();
                for g in d.groups.iter_mut().filter(|g| group_record(&g.id) == id) {
                    let local = g.members.iter().filter(|m| agents.contains(m)).cloned();
                    g.members = members.iter().cloned().chain(local).collect();
                    g.name.clone_from(name);
                }
                Ok(())
            })
            .map_err(drop)?;
        }
    }
    link.ledger.applied(record, &read_back);
    Ok(())
}

/// Grup yang sedang menjawab diubah pada putaran berikutnya.
fn busy<E: Engine>(app: &App<E>, record: &str) -> bool {
    let running = app.running.lock().unwrap();
    running.iter().any(|(id, task)| group_record(id) == record && !task.is_finished())
}

/// Satu putaran sekarang juga, hasilnya dicatat di status.
pub async fn once<E: Engine>(app: &App<E>) {
    let result = app.sync.cycle(app).await;
    let mut status = app.sync.status.lock().unwrap();
    match result {
        Ok(true) => (status.last_ok_ms, status.error) = (now_ms(), None),
        Ok(false) => {}
        Err(code) => status.error = Some(code),
    }
}

/// Berjalan selama aplikasi hidup.
pub async fn run<E: Engine>(app: Arc<App<E>>) {
    loop {
        tokio::time::sleep(EVERY).await;
        once(&app).await;
    }
}

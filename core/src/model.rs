use serde::{Deserialize, Serialize};
use std::collections::BTreeMap;

#[derive(Debug, Clone, Default, PartialEq, Serialize, Deserialize)]
#[serde(default)]
pub struct Account {
    pub id: String,
    pub alias: String,
    pub tags: Vec<String>,
    pub pinned: bool,
    /// `None` berarti belum pernah diperiksa.
    pub logged_in: Option<bool>,
    pub quota: Option<Quota>,
    /// `None` berarti belum pernah dibaca.
    pub tasks: Option<TaskList>,
    /// Tetap memakai internet biasa walaupun VPN dinyalakan.
    pub direct: bool,
    /// Avatar Muse sebagai data URL, disalin dari halaman akun.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub avatar: Option<String>,
}

#[derive(Debug, Clone, Default, PartialEq, Serialize, Deserialize)]
#[serde(default)]
pub struct TaskList {
    pub items: Vec<Task>,
    pub updated_at_ms: i64,
}

/// Tugas terjadwal, dengan teks seperti yang ditampilkan Muse.
#[derive(Debug, Clone, Default, PartialEq, Serialize, Deserialize)]
#[serde(default)]
pub struct Task {
    pub title: String,
    /// Jadwal berikutnya, misalnya `in 15 min`.
    pub next: String,
    /// Pengulangan, misalnya `Every 30 minutes`.
    pub repeat: String,
    pub paused: bool,
}

/// Pesan siap pakai.
#[derive(Debug, Clone, Default, PartialEq, Serialize, Deserialize)]
#[serde(default)]
pub struct Prompt {
    pub id: String,
    pub name: String,
    pub text: String,
}

#[derive(Debug, Clone, Default, PartialEq, Serialize, Deserialize)]
#[serde(default)]
pub struct Quota {
    pub plan_label: String,
    pub plan_value: String,
    pub plan_used_percent: Option<u8>,
    pub reset_text: Option<String>,
    pub extra_value: Option<String>,
    pub extra_used_percent: Option<u8>,
    pub updated_at_ms: i64,
}

#[derive(Debug, Clone, Default, PartialEq, Serialize, Deserialize)]
#[serde(default)]
pub struct Skill {
    pub id: String,
    pub name: String,
    pub description: String,
    pub content: String,
}

#[derive(Debug, Clone, Default, PartialEq, Serialize, Deserialize)]
#[serde(default)]
pub struct Device {
    pub id: String,
    pub name: String,
    pub token_hash: String,
    pub created_at_ms: i64,
}

#[derive(Debug, Clone, Default, PartialEq, Serialize, Deserialize)]
#[serde(default)]
pub struct Data {
    pub accounts: Vec<Account>,
    pub skills: Vec<Skill>,
    pub devices: Vec<Device>,
    pub groups: Vec<Group>,
    pub prompts: Vec<Prompt>,
    pub agents: Vec<Agent>,
    /// VPN global.
    pub network: Network,
    /// VPN khusus per akun, dengan ID akun sebagai kunci. Dipakai walaupun VPN global mati.
    pub account_networks: BTreeMap<String, Network>,
    /// Notifikasi Windows dimatikan.
    pub mute: bool,
    /// Persetujuan di Muse ditekan otomatis. Mati kecuali pemilik menyalakannya sendiri.
    pub auto_approve: bool,
    /// Akun yang dihapus, masih bisa dipulihkan selama `TRASH_MS`.
    pub trash: Vec<Trashed>,
    /// Stok konten beserta status ACC dan jadwalnya.
    pub board: Vec<Card>,
}

/// Satu konten di antrean.
#[derive(Debug, Clone, Default, PartialEq, Serialize, Deserialize)]
#[serde(default)]
pub struct Card {
    pub id: String,
    pub title: String,
    /// ID akun; kosong berarti tanpa akun.
    pub account: String,
    /// Waktu setempat "2027-01-02T19:30"; kosong berarti belum dijadwalkan.
    pub at: String,
    pub status: String,
    pub note: String,
}

impl Card {
    pub fn valid(&self) -> bool {
        let id_ok = !self.id.is_empty()
            && self.id.len() <= 40
            && self.id.bytes().all(|b| b.is_ascii_alphanumeric() || b == b'-');
        id_ok
            && !self.title.trim().is_empty()
            && self.title.chars().count() <= 200
            && self.note.chars().count() <= 2000
            && self.account.len() <= 64
            && self.at.len() <= 16
            && ["menunggu", "disetujui", "ditolak", "tayang"].contains(&self.status.as_str())
    }
}

pub const TRASH_MS: i64 = 30 * 24 * 60 * 60 * 1000;

#[derive(Debug, Clone, Default, PartialEq, Serialize, Deserialize)]
#[serde(default)]
pub struct Trashed {
    pub id: String,
    pub alias: String,
    pub tags: Vec<String>,
    pub pinned: bool,
    pub deleted_ms: i64,
    /// Cookie sesi yang sudah disegel; kosong bila tidak terbaca.
    pub sealed_cookies: String,
}

impl Data {
    pub fn purge_trash(&mut self, now_ms: i64) {
        self.trash.retain(|t| now_ms - t.deleted_ms < TRASH_MS);
    }
}

#[derive(Debug, Clone, Copy, Default, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum NetworkKind {
    #[default]
    WireGuard,
    Proxy,
}

/// Jalur jaringan untuk jendela Muse.
#[derive(Debug, Clone, Default, PartialEq, Serialize, Deserialize)]
#[serde(default)]
pub struct Network {
    pub enabled: bool,
    pub kind: NetworkKind,
    /// Kode negara dua huruf; kosong berarti tidak diperiksa.
    pub country: String,
    /// Alamat proxy atau isi file WireGuard, disegel dengan akun Windows.
    pub sealed_config: String,
}

#[derive(Debug, Clone, Copy, Default, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum AgentKind {
    /// API yang kompatibel dengan OpenAI.
    #[default]
    Api,
    Claude,
    Codex,
}

/// Anggota grup selain akun Muse.
#[derive(Debug, Clone, Default, PartialEq, Serialize, Deserialize)]
#[serde(default)]
pub struct Agent {
    pub id: String,
    pub name: String,
    pub kind: AgentKind,
    pub base_url: String,
    /// Kosong berarti model bawaan alatnya.
    pub model: String,
    /// Kunci API yang disegel dengan akun Windows.
    pub sealed_key: String,
}

#[derive(Debug, Clone, Copy, Default, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum GroupMode {
    /// Semua anggota menjawab bersamaan.
    #[default]
    Parallel,
    /// Semua menjawab, lalu anggota pertama menyimpulkan.
    Review,
    /// Bergiliran, masing-masing melanjutkan jawaban sebelumnya.
    Relay,
    Leader,
    Network,
    Hybrid,
}

#[derive(Debug, Clone, Copy, Default, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum ReplyStatus {
    #[default]
    Waiting,
    Answering,
    Done,
    Failed,
}

#[derive(Debug, Clone, Default, PartialEq, Serialize, Deserialize)]
#[serde(default)]
pub struct GroupMessage {
    pub id: String,
    /// `None` untuk pesan pemilik.
    pub account_id: Option<String>,
    pub name: String,
    pub text: String,
    /// Kesimpulan pada mode tinjau.
    pub summary: bool,
    pub status: ReplyStatus,
    pub error: Option<String>,
    pub created_at_ms: i64,
    /// ID anggota yang diminta menjawab. Kosong berarti semua.
    pub to: Vec<String>,
    /// ID anggota yang sudah menerima pesan ini.
    pub seen_by: Vec<String>,
}

#[derive(Debug, Clone, Default, PartialEq, Serialize, Deserialize)]
#[serde(default)]
pub struct Group {
    pub id: String,
    pub name: String,
    pub mode: GroupMode,
    /// ID akun Muse atau `Agent`, menurut urutan giliran.
    pub members: Vec<String>,
    pub roles: BTreeMap<String, String>,
    pub messages: Vec<GroupMessage>,
}

#[cfg(test)]
mod trash_tests {
    use super::*;

    #[test]
    fn sampah_dibuang_setelah_30_hari() {
        let old = Trashed { id: "lama".into(), deleted_ms: 0, ..Default::default() };
        let new = Trashed { id: "baru".into(), deleted_ms: 1, ..Default::default() };
        let mut data = Data { trash: vec![old, new], ..Default::default() };
        data.purge_trash(TRASH_MS);
        assert_eq!(data.trash.len(), 1);
        assert_eq!(data.trash[0].id, "baru");
    }
}

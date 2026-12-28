<p align="center"><img src=".github/assets/logo.png" width="160" alt="Logo MuseFarm"></p>
<h1 align="center">MuseFarm</h1>
<p align="center">Kelola banyak akun Muse dari satu papan: pindah akun tanpa login ulang, pantau kuota, dan bagi tugas dalam satu tim.</p>

## Unduh

Installer Windows dan APK Android tersedia di [Releases](https://github.com/raihanfajarfaiqnabil/MuseFarm/releases) setelah rilis pertama diterbitkan.

| Perangkat | Persyaratan |
| --- | --- |
| Windows | Windows 10 atau 11 x64, WebView2 |
| Android | Android 9 ke atas, Android System WebView |

## Fitur

- Beberapa akun dengan sesi terpisah, sisa kuota, dan balasan terakhir
- Smart Group: obrolan antar-Muse lewat Muse Network (2–50 anggota)
- Skills, prompt cepat, dan jadwal tugas
- WireGuard atau proxy per akun
- Cadangan terenkripsi
- Akses dari HP lewat Tailscale (`tailscale serve --bg 7878`; jangan pakai Funnel)

## Bangun dari kode sumber

Windows (PowerShell, perlu Rust):

```powershell
cargo build --locked
.\mulai.cmd
```

Android (JDK 17 atau 21, Android SDK 35):

```powershell
.\android\gradlew.bat -p android assembleBeta testBetaUnitTest
```

## Menerbitkan rilis

GitHub Actions membuat rilis sendiri saat tag di-push.

| Tag | Hasil | Sebelum membuat tag |
| --- | --- | --- |
| `v0.7.0` | Installer Windows | Samakan dengan `version` di `Cargo.toml` |
| `android-v0.1.0-beta12` | APK Android | Samakan dengan `versionName` di `android/build.gradle`, dan naikkan `versionCode` |

Aplikasi yang terpasang akan memberi tahu pengguna bila ada rilis yang lebih baru. Pemasangannya tetap manual.

### Kunci tanda tangan APK

Android menolak update bila tanda tangannya berbeda. Buat satu keystore, lalu simpan sebagai secret repo bernama `ANDROID_KEYSTORE_BASE64`. Jangan commit berkasnya dan jangan sampai hilang.

```bash
keytool -genkeypair -keystore debug.keystore -storepass android -keypass android \
  -alias androiddebugkey -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=MuseFarm"
base64 -w0 debug.keystore
```

## Lisensi dan asal

[MIT](LICENSE). MuseFarm dikembangkan dari [Muse Workspace](https://github.com/ncholis/muse-workspace) karya ncholis.

MuseFarm adalah proyek independen dan tidak berafiliasi dengan Meta. Gunakan setiap akun sesuai ketentuan layanan Muse.

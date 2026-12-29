import { initializeApp } from 'https://www.gstatic.com/firebasejs/13.4.0/firebase-app.js';
import {
  browserPopupRedirectResolver, GoogleAuthProvider, initializeAuth, inMemoryPersistence, signInWithPopup, signOut,
} from 'https://www.gstatic.com/firebasejs/13.4.0/firebase-auth.js';

// Pengenal publik Firebase, bukan rahasia.
const app = initializeApp({
  apiKey: 'AIzaSyBMZGEm9CPmtCiHfBmSd5XSC5AxEA4azpU',
  authDomain: 'musefarmapp.firebaseapp.com',
  projectId: 'musefarmapp',
  appId: '1:911153353477:web:e4ba8178b03d132fd5dd6c',
});
const auth = initializeAuth(app, { persistence: inMemoryPersistence, popupRedirectResolver: browserPopupRedirectResolver });

const ERRORS = {
  kata_sandi_salah: 'Kata sandi sinkronisasi salah.',
  kata_sandi_pendek: 'Kata sandi minimal 12 karakter.',
  belum_terhubung: 'Browser ini belum terhubung ke MuseFarm. Buka MuseFarm dulu.',
  hanya_di_laptop: 'Ini hanya bisa dilakukan dari browser di laptop.',
  cloud_gagal: 'Cloud tidak terjangkau. Periksa internet, lalu coba lagi.',
};
const $ = (id) => document.getElementById(id);

// Langkah 1: akun Google. Langkah 2: buat atau masukkan kata sandi.
let account = null;

async function call(path, body) {
  const res = await fetch(path, { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body) });
  const data = await res.json().catch(() => ({}));
  if (!res.ok) throw new Error(ERRORS[data.error] ?? data.error ?? `HTTP ${res.status}`);
  return data;
}

function show(registered) {
  $('step-google').hidden = Boolean(account);
  $('form').hidden = !account;
  if (!account) return;
  $('form').reset();
  $('user').value = account.email;
  $('pass').autocomplete = registered ? 'current-password' : 'new-password';
  $('again-row').hidden = registered;
  $('again').required = !registered;
  $('go').textContent = registered ? 'Masuk' : 'Buat akun';
  $('who').textContent = `${account.email}. ${registered
    ? 'Akun sudah terdaftar. Masukkan kata sandi sinkronisasimu.'
    : 'Akun baru. Buat kata sandi minimal 12 karakter; bila lupa tidak bisa dipulihkan.'}`;
}

async function google() {
  $('note').textContent = 'Menunggu login Google…';
  try {
    const { user } = await signInWithPopup(auth, new GoogleAuthProvider());
    const found = { email: user.email, refresh_token: user.refreshToken };
    await signOut(auth);
    const { registered } = await call('/api/sync/check', { refresh_token: found.refresh_token });
    account = found;
    show(registered);
    $('note').textContent = '';
  } catch (e) {
    $('note').textContent = `Gagal: ${e.message}`;
  }
}
for (const button of document.querySelectorAll('.eye')) {
  button.onclick = () => {
    const input = $(button.dataset.for);
    input.type = input.type === 'password' ? 'text' : 'password';
    button.setAttribute('aria-pressed', String(input.type === 'text'));
  };
}
$('login').onclick = google;
$('register').onclick = google;
$('other').onclick = () => { account = null; show(); $('note').textContent = ''; };

$('form').onsubmit = async (event) => {
  event.preventDefault();
  const passphrase = $('pass').value;
  if (!$('again-row').hidden && passphrase !== $('again').value) {
    $('note').textContent = 'Kedua kata sandi tidak sama.';
    return;
  }
  $('go').disabled = true;
  $('note').textContent = 'Menyambungkan…';
  try {
    await call('/api/sync', { ...account, passphrase });
    // Tawarkan penyimpanan di pengelola kata sandi browser.
    if (window.PasswordCredential) {
      await navigator.credentials.store(new PasswordCredential({ id: account.email, password: passphrase })).catch(() => {});
    }
    $('form').reset();
    $('form').hidden = true;
    $('note').textContent = `Tersambung sebagai ${account.email}. Sinkron berjalan otomatis.`;
    account = null;
  } catch (e) {
    $('note').textContent = `Gagal: ${e.message}`;
  } finally {
    $('go').disabled = false;
  }
};

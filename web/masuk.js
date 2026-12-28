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

$('form').onsubmit = async (event) => {
  event.preventDefault();
  const passphrase = $('pass').value;
  if (passphrase !== $('again').value) {
    $('note').textContent = 'Kedua kata sandi tidak sama.';
    return;
  }
  $('go').disabled = true;
  $('note').textContent = 'Menunggu login Google…';
  try {
    const { user } = await signInWithPopup(auth, new GoogleAuthProvider());
    $('note').textContent = 'Menyambungkan…';
    const res = await fetch('/api/sync', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ email: user.email, refresh_token: user.refreshToken, passphrase }),
    });
    await signOut(auth);
    if (!res.ok) {
      const { error } = await res.json();
      throw new Error(ERRORS[error] ?? error);
    }
    $('form').reset();
    $('note').textContent = `Tersambung sebagai ${user.email}. Sinkron berjalan otomatis.`;
  } catch (e) {
    $('note').textContent = `Gagal: ${e.message}`;
  } finally {
    $('go').disabled = false;
  }
};

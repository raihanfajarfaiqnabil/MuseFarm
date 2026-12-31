import { initializeApp } from 'https://www.gstatic.com/firebasejs/13.4.0/firebase-app.js';
import { getAuth, GoogleAuthProvider, onAuthStateChanged, signInWithCredential, signInWithPopup, signOut }
  from 'https://www.gstatic.com/firebasejs/13.4.0/firebase-auth.js';
import { getFirestore } from 'https://www.gstatic.com/firebasejs/13.4.0/firebase-firestore.js';

export * from 'https://www.gstatic.com/firebasejs/13.4.0/firebase-firestore.js';
export { onAuthStateChanged, signOut };

// Pengenal publik; akses dijaga login dan aturan Firestore.
const app = initializeApp({
  apiKey: 'AIzaSyBMZGEm9CPmtCiHfBmSd5XSC5AxEA4azpU',
  authDomain: 'musefarmapp.firebaseapp.com',
  projectId: 'musefarmapp',
});
export const auth = getAuth(app);
export const db = getFirestore(app);
// Di dalam aplikasi Android, Google menolak login lewat web; akunnya dipilih
// lewat HP lalu tokennya diteruskan ke sini.
export function askApp(request) {
  return new Promise((resolve, reject) => {
    window.MuseFarmApp.onmessage = ({ data }) => {
      const at = data.indexOf(':');
      const [kind, value] = [data.slice(0, at), data.slice(at + 1)];
      if (kind === 'error') reject(new Error(value));
      else resolve(value);
    };
    window.MuseFarmApp.postMessage(request);
  });
}
export const signIn = async () => (window.MuseFarmApp
  ? signInWithCredential(auth, GoogleAuthProvider.credential(await askApp('login')))
  : signInWithPopup(auth, new GoogleAuthProvider()));
export const rupiah = (n) => 'Rp' + Number(n).toLocaleString('id-ID');
export const $ = (id) => document.getElementById(id);

/** Elemen dengan teks biasa; isi dari database tidak pernah dibaca sebagai HTML. */
export function el(tag, props = {}, ...children) {
  const node = Object.assign(document.createElement(tag), props);
  node.append(...children);
  return node;
}

// Cloud name dan preset unsigned memang terlihat publik; batasi preset-nya di Cloudinary.
const CLOUD = 'nwtv2889';
const PRESET = 'evermore_upload';
const HOSTED = `https://res.cloudinary.com/${CLOUD}/image/upload/`;

/** Hanya gambar dari akun Cloudinary toko yang ditampilkan. */
export const pictures = (p) => (Array.isArray(p.images) ? p.images : []).filter((u) => String(u).startsWith(HOSTED));
export const sized = (url, width) => url.replace('/upload/', `/upload/f_auto,q_auto,c_limit,w_${width}/`);

export async function upload(file) {
  if (!file.type.startsWith('image/')) throw new Error(`${file.name} bukan gambar.`);
  if (file.size > 5 * 1024 * 1024) throw new Error(`${file.name} lebih dari 5 MB.`);
  const body = new FormData();
  body.append('file', file);
  body.append('upload_preset', PRESET);
  const res = await fetch(`https://api.cloudinary.com/v1_1/${CLOUD}/image/upload`, { method: 'POST', body });
  const data = await res.json().catch(() => ({}));
  if (!res.ok || !String(data.secure_url).startsWith(HOSTED)) {
    throw new Error(`Gagal mengunggah: ${data.error?.message ?? res.status}`);
  }
  return data.secure_url;
}

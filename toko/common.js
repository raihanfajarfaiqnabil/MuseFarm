import { initializeApp } from 'https://www.gstatic.com/firebasejs/13.4.0/firebase-app.js';
import { getAuth, GoogleAuthProvider, onAuthStateChanged, signInWithPopup, signOut }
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
export const signIn = () => signInWithPopup(auth, new GoogleAuthProvider());
export const rupiah = (n) => 'Rp' + Number(n).toLocaleString('id-ID');
export const $ = (id) => document.getElementById(id);

/** Elemen dengan teks biasa; isi dari database tidak pernah dibaca sebagai HTML. */
export function el(tag, props = {}, ...children) {
  const node = Object.assign(document.createElement(tag), props);
  node.append(...children);
  return node;
}

import { $, auth, collection, db, doc, el, getDoc, onAuthStateChanged, onSnapshot, rupiah,
  serverTimestamp, setDoc, signIn, signOut } from './common.js';

// Google menolak login di dalam WebView, jadi pembelian dibuka di browser HP.
const inApp = /; wv\)/.test(navigator.userAgent);
let products = [];
let owned = new Set();
let stopOwned = () => {};

const note = (text) => { $('note').textContent = text; };

function render() {
  $('login').textContent = auth.currentUser ? 'Keluar' : 'Masuk';
  $('login').hidden = inApp;
  $('list').replaceChildren(...(products.length ? products.map(card) : [el('p', { className: 'soft', textContent: 'Belum ada produk.' })]));
}

function card(p) {
  const have = owned.has(p.id);
  const button = el('button', { className: 'primary', textContent: have ? 'Buka' : 'Beli' });
  const box = el('article', { className: 'card' },
    el('span', { className: 'tag', textContent: 'Premium' }),
    el('h3', { textContent: p.title }),
    el('p', { className: 'soft', textContent: p.summary || '' }),
    el('div', { className: 'row' }, el('b', { textContent: have ? 'Sudah dibeli' : rupiah(p.price) }), button));
  button.onclick = () => (have ? open(p, box, button) : buy(p)).catch(fail);
  return box;
}

async function open(p, box, button) {
  const content = (await getDoc(doc(db, 'productContent', p.id))).data()?.text ?? '';
  const copy = el('button', { textContent: 'Salin' });
  copy.onclick = () => navigator.clipboard.writeText(content).then(() => note('Tersalin. Tempel di menu Skills.'), fail);
  box.append(el('pre', { textContent: content }), copy);
  button.disabled = true;
}

async function buy(p) {
  if (inApp) { location.href = `/?browser=1&beli=${encodeURIComponent(p.id)}`; return; }
  if (!auth.currentUser) await signIn();
  const { uid, email } = auth.currentUser;
  const key = `pesanan-${uid}-${p.id}`;
  let amount = 0;
  // Pakai lagi pesanan yang masih berlaku supaya nominalnya tidak berubah.
  try {
    const saved = JSON.parse(localStorage.getItem(key));
    if (saved && Date.now() - saved.at < 30 * 60 * 1000) {
      const found = await getDoc(doc(db, 'orders', String(saved.amount)));
      if (found.data()?.uid === uid) amount = saved.amount;
    }
  } catch (_) { /* buat pesanan baru */ }
  for (let i = 0; !amount && i < 8; i++) {
    const candidate = p.price + 1 + Math.floor(Math.random() * 999);
    try {
      await setDoc(doc(db, 'orders', String(candidate)),
        { uid, email, productId: p.id, amount: candidate, createdAt: serverTimestamp() });
      amount = candidate;
    } catch (e) {
      if (e.code !== 'permission-denied') throw e;
    }
  }
  if (!amount) throw new Error('Pesanan belum bisa dibuat. Coba lagi.');
  try { localStorage.setItem(key, JSON.stringify({ amount, at: Date.now() })); } catch (_) { /* opsional */ }
  $('pay').dataset.product = p.id;
  $('pay-title').textContent = p.title;
  $('pay-amount').textContent = rupiah(amount);
  $('copy-amount').onclick = () => navigator.clipboard.writeText(String(amount));
  $('pay').showModal();
}

function fail(e) {
  if (e.code !== 'auth/popup-closed-by-user') note(e.message || 'Gagal. Coba lagi.');
}

$('login').onclick = () => (auth.currentUser ? signOut(auth) : signIn()).catch(fail);
$('pay-close').onclick = () => $('pay').close();
onSnapshot(collection(db, 'products'), (snap) => {
  products = snap.docs.map((d) => ({ id: d.id, ...d.data() })).filter((p) => p.active !== false);
  render();
}, fail);
onAuthStateChanged(auth, (user) => {
  stopOwned();
  owned = new Set();
  if (user) {
    stopOwned = onSnapshot(collection(db, 'entitlements', user.uid, 'items'), (snap) => {
      owned = new Set(snap.docs.map((d) => d.id));
      if ($('pay').open && owned.has($('pay').dataset.product)) {
        $('pay').close();
        note('Pembayaran diterima. Produk sudah terbuka.');
      }
      render();
    }, fail);
  }
  render();
});

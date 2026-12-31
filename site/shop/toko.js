import { $, askApp, auth, collection, db, doc, el, getDoc, onAuthStateChanged, onSnapshot, pictures, rupiah,
  serverTimestamp, setDoc, signIn, signOut, sized } from './common.js';
import { STATIC_QRIS, withAmount } from './qris.js';

// Aplikasi versi lama belum punya jembatan login, jadi pembeliannya lewat browser.
const oldApp = /; wv\)/.test(navigator.userAgent) && !window.MuseFarmApp;
let products = [];
let owned = new Set();
let stopOwned = () => {};

const note = (text) => { $('note').textContent = text; };

function render() {
  const term = $('search').value.trim().toLowerCase();
  const shown = products.filter((p) => `${p.title} ${p.summary || ''}`.toLowerCase().includes(term));
  $('login').textContent = auth.currentUser ? 'Keluar' : 'Masuk';
  $('login').hidden = oldApp;
  $('list').replaceChildren(...(shown.length ? shown.map(card)
    : [el('p', { className: 'soft', textContent: products.length ? 'Tidak ada yang cocok.' : 'Belum ada produk.' })]));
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
  const images = pictures(p);
  if (images.length) {
    const cover = el('img', { className: 'cover', src: sized(images[0], 800), alt: p.title, loading: 'lazy' });
    cover.onclick = () => detail(p);
    box.prepend(cover);
  }
  const look = el('button', { textContent: 'Lihat detail' });
  look.onclick = () => detail(p);
  button.before(look);
  return box;
}

function detail(p) {
  const images = pictures(p);
  const show = (url) => { $('detail-image').src = sized(url, 1200); };
  $('detail-image').hidden = !images.length;
  if (images.length) show(images[0]);
  $('detail-image').alt = p.title;
  $('detail-thumbs').replaceChildren(...(images.length > 1 ? images.map((url, i) => {
    const thumb = el('img', { src: sized(url, 160), alt: `Gambar ${i + 1}` });
    thumb.onclick = () => show(url);
    return thumb;
  }) : []));
  $('detail-title').textContent = p.title;
  $('detail-summary').textContent = p.summary || '';
  $('detail-preview-box').hidden = !p.preview;
  $('detail-preview').textContent = p.preview || '';
  const have = owned.has(p.id);
  $('detail-price').textContent = have ? 'Sudah dibeli' : rupiah(p.price);
  $('detail-buy').hidden = have;
  $('detail-buy').onclick = () => { $('detail').close(); buy(p).catch(fail); };
  $('detail').showModal();
}

async function open(p, box, button) {
  const content = (await getDoc(doc(db, 'productContent', p.id))).data()?.text ?? '';
  const copy = el('button', { textContent: 'Salin' });
  copy.onclick = () => navigator.clipboard.writeText(content).then(() => note('Tersalin. Tempel di menu Skills.'), fail);
  box.append(el('pre', { textContent: content }), copy);
  button.disabled = true;
}

async function buy(p) {
  if (oldApp) { location.href = `${location.pathname}?browser=1&beli=${encodeURIComponent(p.id)}`; return; }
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
  $('pay-qr').src = drawQris(amount);
  $('qris-note').textContent = '';
  $('copy-amount').onclick = () => navigator.clipboard.writeText(String(amount));
  $('pay').showModal();
}

// Gambar QR dengan tepi putih supaya mudah dipindai, juga dari galeri.
function drawQris(amount) {
  const qr = window.qrcode(0, 'M');
  qr.addData(withAmount(STATIC_QRIS, amount));
  qr.make();
  const count = qr.getModuleCount();
  const size = 8;
  const canvas = el('canvas', { width: (count + 8) * size, height: (count + 8) * size });
  const g = canvas.getContext('2d');
  g.fillStyle = '#fff';
  g.fillRect(0, 0, canvas.width, canvas.height);
  g.fillStyle = '#000';
  for (let y = 0; y < count; y++) {
    for (let x = 0; x < count; x++) if (qr.isDark(y, x)) g.fillRect((x + 4) * size, (y + 4) * size, size, size);
  }
  return canvas.toDataURL('image/png');
}

function fail(e) {
  if (e.code !== 'auth/popup-closed-by-user') note(e.message || 'Gagal. Coba lagi.');
}

$('search').oninput = render;
onSnapshot(doc(db, 'announcements', 'current'), (snap) => {
  const news = snap.data();
  $('announce').textContent = news?.text ?? '';
  $('announce').hidden = !(news?.active && news.text);
}, () => {});
$('login').onclick = () => (auth.currentUser ? signOut(auth) : signIn()).catch(fail);
$('detail-close').onclick = () => $('detail').close();
$('save-qris').onclick = () => {
  if (!window.MuseFarmApp) {
    el('a', { href: $('pay-qr').src, download: 'QRIS-MuseFarm.png' }).click();
    return;
  }
  askApp(`qris:${$('pay-qr').src.split(',')[1]}`).then(() => { $('qris-note').textContent = 'Tersimpan di galeri. Di aplikasi pembayaran, pilih pindai dari galeri.'; },
    (e) => { $('qris-note').textContent = e.message; });
};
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

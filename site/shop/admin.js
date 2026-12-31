import { $, auth, collection, db, doc, el, getDoc, limit, onAuthStateChanged, onSnapshot, orderBy, query,
  pictures, rupiah, serverTimestamp, setDoc, signIn, signOut, sized, upload,
  writeBatch } from './common.js';

const note = (text) => { $('note').textContent = text; };
const fail = (e) => note(e.message || 'Gagal.');
const empty = (text) => el('p', { className: 'soft', textContent: text });
let editing = null;
let images = [];

function renderImages() {
  $('thumbs').replaceChildren(...images.map((url, i) => {
    const drop = el('button', { type: 'button', textContent: '×', title: 'Hapus gambar' });
    drop.onclick = () => { images.splice(i, 1); renderImages(); };
    return el('span', { className: 'thumb' }, el('img', { src: sized(url, 160), alt: `Gambar ${i + 1}` }), drop);
  }));
}

$('files').onchange = async () => {
  const files = [...$('files').files];
  if (images.length + files.length > 5) { note('Maksimal 5 gambar.'); $('files').value = ''; return; }
  $('save').disabled = true;
  note('Mengunggah gambar…');
  try {
    for (const file of files) { images.push(await upload(file)); renderImages(); }
    note('Gambar terunggah. Tekan Simpan.');
  } catch (e) { fail(e); }
  $('files').value = '';
  $('save').disabled = false;
};
let stops = [];

function button(text, action, primary) {
  const node = el('button', { type: 'button', textContent: text, className: primary ? 'primary' : '' });
  node.onclick = () => action().catch(fail);
  return node;
}
const item = (title, detail, ...actions) => el('div', { className: 'card' },
  el('h3', { textContent: title }), el('p', { className: 'soft', textContent: detail }),
  el('div', { className: 'row' }, ...actions));
const watch = (source, box, make, none) => onSnapshot(source, (snap) => {
  $(box).replaceChildren(...(snap.empty ? [empty(none)] : snap.docs.map((d) => make(d.id, d.data()))));
}, fail);

async function approve(id, order) {
  if (!confirm(`Uang ${rupiah(order.amount)} sudah masuk? Produk akan dibuka untuk ${order.email}.`)) return;
  const batch = writeBatch(db);
  batch.set(doc(db, 'entitlements', order.uid, 'items', order.productId), { amount: order.amount, at: serverTimestamp() });
  batch.set(doc(db, 'sales', `${id}-${Date.now()}`),
    { email: order.email, productId: order.productId, amount: order.amount, at: serverTimestamp() });
  batch.delete(doc(db, 'orders', id));
  await batch.commit();
}

async function edit(id, p) {
  editing = id;
  $('title').value = p.title;
  $('summary').value = p.summary || '';
  $('preview').value = p.preview || '';
  images = pictures(p);
  renderImages();
  $('price').value = p.price;
  $('content').value = (await getDoc(doc(db, 'productContent', id))).data()?.text ?? '';
  $('form-title').textContent = 'Ubah produk';
  $('title').focus();
}

async function remove(id, p) {
  if (!confirm(`Hapus "${p.title}"? Pembeli lama tidak bisa membukanya lagi.`)) return;
  const batch = writeBatch(db);
  batch.delete(doc(db, 'products', id));
  batch.delete(doc(db, 'productContent', id));
  await batch.commit();
}

$('form').onsubmit = (event) => {
  event.preventDefault();
  const id = editing || doc(collection(db, 'products')).id;
  const batch = writeBatch(db);
  batch.set(doc(db, 'products', id), { title: $('title').value.trim(), summary: $('summary').value.trim(),
    price: Math.round(Number($('price').value)), active: true, images, preview: $('preview').value.trim() });
  batch.set(doc(db, 'productContent', id), { text: $('content').value });
  batch.commit().then(() => { $('form').reset(); note('Tersimpan.'); }, fail);
};
$('form').onreset = () => { editing = null; images = []; renderImages(); $('form-title').textContent = 'Tambah produk'; };
const publish = (active) => setDoc(doc(db, 'announcements', 'current'),
  { text: $('announce-text').value.trim(), active, at: serverTimestamp() });
$('announce-form').onsubmit = (event) => {
  event.preventDefault();
  if (!$('announce-text').value.trim()) { note('Tulis pengumumannya dulu.'); return; }
  publish(true).then(() => note('Pengumuman tayang.'), fail);
};
$('announce-off').onclick = () => publish(false).then(() => note('Pengumuman disembunyikan.'), fail);
$('login').onclick = () => (auth.currentUser ? signOut(auth) : signIn()).catch(fail);

onAuthStateChanged(auth, async (user) => {
  stops.forEach((stop) => stop());
  stops = [];
  $('panel').hidden = true;
  $('login').textContent = user ? 'Keluar' : 'Masuk';
  note('');
  if (!user) return;
  try {
    const admin = doc(db, 'admins', user.uid);
    if (!(await getDoc(admin)).exists()) {
      // Aturan database hanya mengizinkan akun pemilik toko.
      try {
        await setDoc(admin, {});
      } catch (_) {
        note(`Akun ${user.email} bukan admin toko.`);
        return;
      }
    }
  } catch (e) { fail(e); return; }
  $('panel').hidden = false;
  getDoc(doc(db, 'announcements', 'current')).then((snap) => { $('announce-text').value = snap.data()?.text ?? ''; }, fail);
  stops = [
    watch(collection(db, 'orders'), 'orders', (id, o) => item(rupiah(o.amount), o.email,
      button('Setujui', () => approve(id, o), true)), 'Tidak ada pesanan.'),
    watch(collection(db, 'products'), 'products', (id, p) => item(p.title, rupiah(p.price),
      button('Ubah', () => edit(id, p)), button('Hapus', () => remove(id, p))), 'Belum ada produk.'),
    watch(query(collection(db, 'sales'), orderBy('at', 'desc'), limit(20)), 'sales',
      (_, s) => item(rupiah(s.amount), `${s.email} · ${s.at?.toDate().toLocaleString('id-ID') ?? ''}`), 'Belum ada penjualan.'),
  ];
});

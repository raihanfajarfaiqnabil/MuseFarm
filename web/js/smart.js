// --- Saran, cari cepat, dan bantuan ---

const DAY_MS = 24 * 60 * 60 * 1000;

function renderTips(all) {
  const tips = [];
  const login = all.filter((a) => a.logged_in === false);
  if (login.length) tips.push([`${login.length} akun perlu masuk ulang.`, () => { select(login[0].id); go('chat'); }]);
  const low = all.filter((a) => a.logged_in && (fuel(a.quota)?.left ?? 100) <= 20)
    .sort((a, b) => fuel(a.quota).left - fuel(b.quota).left)[0];
  if (low) tips.push([`Kuota ${low.alias} tinggal ${fuel(low.quota).left}%.`, () => { select(low.id); go('chat'); }]);
  const old = all.filter((a) => a.logged_in && a.quota?.updated_at_ms && Date.now() - a.quota.updated_at_ms > DAY_MS);
  if (old.length) tips.push([`Kuota ${old.length} akun belum diperbarui lebih dari sehari.`, () => $('refresh-all').click()]);
  if (state.trash?.length) tips.push([`${state.trash.length} akun ada di Sampah.`, () => go('pengaturan')]);
  $('tips').replaceChildren(...tips.map(([text, act]) => h('li', {}, h('button', { textContent: text, onclick: act }))));
}

const MENUS = [['Akun', 'akun'], ['Chat', 'chat'], ['Grup', 'grup'], ['Skills', 'skills'], ['Tugas', 'tugas'], ['Pengaturan', 'pengaturan']];

function quickResults() {
  const term = $('quick-input').value.trim().toLocaleLowerCase('id');
  const items = [
    ...state.accounts.map((a) => [a.alias, ['Akun', ...a.tags].join(' · '), () => { select(a.id); go('chat'); }]),
    ...MENUS.map(([name, tab]) => [name, 'Menu', () => go(tab)]),
  ].filter(([name, note]) => `${name} ${note}`.toLocaleLowerCase('id').includes(term)).slice(0, 8);
  $('quick-list').replaceChildren(...(items.length ? items.map(([name, note, act]) => h('li', {},
    h('button', { onclick: () => { $('quick').close(); act(); } }, h('b', { textContent: name }), h('span', { textContent: note })))) : [h('li', { textContent: 'Tidak ditemukan.' })]));
}

function openQuick() {
  if (document.body.dataset.screen !== 'siap' || $('quick').open || $('dialog').open) return;
  $('quick-input').value = '';
  quickResults();
  $('quick').showModal();
}
$('open-search').onclick = openQuick;
$('quick-input').oninput = quickResults;
$('quick-input').onkeydown = (e) => { if (e.key === 'Enter') $('quick-list').querySelector('button')?.click(); };
$('quick').onclick = (e) => { if (e.target === $('quick')) $('quick').close(); };
document.addEventListener('keydown', (e) => {
  if ((e.ctrlKey || e.metaKey) && e.key.toLowerCase() === 'k') { e.preventDefault(); openQuick(); }
});

$('open-help').onclick = () => ask({
  title: 'Pusat bantuan', ok: 'Tutup', submit: async () => {},
  body: [
    ['Pindah device', 'Masuk dengan akun Google dan kata sandi sinkronisasi yang sama di HP dan laptop.'],
    ['Kata sandi sinkronisasi', 'Tidak bisa dipulihkan bila lupa. Simpan baik-baik.'],
    ['Akun terhapus', 'Buka Pengaturan, lalu Sampah akun. Tersedia selama 30 hari.'],
    ['Cari cepat', 'Tekan Ctrl+K untuk melompat ke akun atau menu.'],
    ['Perlu masuk terus', 'Buka akun itu, masuk ke Muse lagi, lalu pilih Sinkronkan sekarang.'],
  ].map(([title, text]) => h('p', {}, h('b', { textContent: title }), h('br'), text)),
});

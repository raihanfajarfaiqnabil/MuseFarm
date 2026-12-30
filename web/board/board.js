// --- Beranda, stok + ACC, kalender, dan kantor ---
// Dipakai bersama oleh web laptop dan Android; penyimpanannya diberikan lewat `store`.
const Board = (() => {
  const STATUS = { menunggu: 'Menunggu ACC', disetujui: 'Disetujui', ditolak: 'Ditolak', tayang: 'Tayang' };
  const DAY = 24 * 60 * 60 * 1000;
  const EXAMPLE = 'STOK | Judul konten | Nama akun | 2027-01-02 19:30 | Catatan singkat';
  const PROMPT = `Setiap kali satu konten siap untuk saya periksa, tulis satu baris persis dengan format ini:\n${EXAMPLE}\nSatu konten satu baris. Kosongkan bagian jadwal bila belum ada. Jangan memakai tanda | di dalam judul atau catatan.`;

  const el = (tag, props = {}, ...children) => {
    const node = Object.assign(document.createElement(tag), props);
    node.append(...children.filter((c) => c !== null && c !== undefined && c !== false));
    return node;
  };
  const button = (text, onclick, className = '') => el('button', { type: 'button', textContent: text, className, onclick });
  const pad = (n) => String(n).padStart(2, '0');
  const dayOf = (d) => `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}`;
  // Jadwal disimpan sebagai waktu setempat "2027-01-02T19:30".
  const time = (at) => (at ? new Date(at).getTime() : NaN);
  const when = (at) => (at
    ? new Date(at).toLocaleString('id-ID', { weekday: 'short', day: 'numeric', month: 'short', hour: '2-digit', minute: '2-digit' })
    : 'Belum dijadwalkan');

  /** Baris "STOK | judul | akun | tanggal jam | catatan" dari balasan Muse. */
  function parse(text, accounts) {
    const found = [];
    for (const raw of String(text).split('\n')) {
      const line = raw.replace(/^[\s>*`•\-\d.)]+/, '').replace(/[*`]+/g, '').trim();
      if (!/^STOK\s*\|/i.test(line)) continue;
      const [, title = '', name = '', date = '', ...note] = line.split('|').map((part) => part.trim());
      if (!title || title === 'Judul konten') continue;
      const at = /^(\d{4}-\d{2}-\d{2})[ T](\d{1,2})[:.](\d{2})/.exec(date);
      const account = accounts.find((a) => a.name.toLowerCase() === name.toLowerCase());
      found.push({
        title: title.slice(0, 200),
        account: account?.id ?? '',
        at: at && Number(at[2]) < 24 && Number(at[3]) < 60 ? `${at[1]}T${pad(at[2])}:${at[3]}` : '',
        status: 'menunggu',
        // Nama akun yang tidak dikenal tetap dicatat.
        note: [!account && name ? `Akun: ${name}` : '', note.join(' | ')].filter(Boolean).join('. ').slice(0, 2000),
      });
    }
    return found;
  }

  const newId = () => Array.from(crypto.getRandomValues(new Uint8Array(12)), (b) => b.toString(16).padStart(2, '0')).join('');

  /** Akun yang punya konten tetapi tidak punya jadwal disetujui dalam dua hari ke depan. */
  function emptySlots(cards, accounts, now = Date.now()) {
    return accounts.filter((a) => {
      const mine = cards.filter((c) => c.account === a.id);
      return mine.length > 0 && !mine.some((c) => c.status === 'disetujui' && time(c.at) >= now && time(c.at) <= now + 2 * DAY);
    });
  }

  function mount(root, store) {
    let data = { cards: [], accounts: [] };
    let view = 'beranda';
    let filter = 'semua';
    let drawn = '';
    const tabs = el('div', { className: 'board-tabs', role: 'tablist' });
    const body = el('div', { className: 'board-body' });
    const note = el('p', { className: 'board-note', role: 'status' });
    const dialog = el('dialog', { className: 'board-dialog' });
    root.classList.add('board-root');
    root.replaceChildren(tabs, note, body, dialog);

    const say = (text) => { note.textContent = text; };
    const run = async (work) => {
      try { await work(); } catch (e) { say(`Gagal: ${e.message || e.code}`); }
    };
    const name = (id) => data.accounts.find((a) => a.id === id)?.name ?? 'Tanpa akun';
    const save = (card) => run(async () => { await store.save(card); await refresh(true); });

    function card(c) {
      const actions = el('div', { className: 'board-actions' });
      const set = (status, text) => () => { save({ ...c, status }); say(text); };
      if (c.status === 'menunggu') actions.append(button('ACC', set('disetujui', 'Disetujui.'), 'primary'), button('Tolak', set('ditolak', 'Ditolak.')));
      if (c.status === 'disetujui') actions.append(button('Sudah tayang', set('tayang', 'Ditandai tayang.')));
      if (c.status === 'ditolak') actions.append(button('Ajukan lagi', set('menunggu', 'Masuk antrean lagi.')));
      actions.append(button('Ubah', () => edit(c)));
      return el('article', { className: `board-card is-${c.status}` },
        el('b', { textContent: c.title }),
        el('small', { textContent: `${name(c.account)} · ${when(c.at)}` }),
        c.note && el('p', { textContent: c.note }),
        el('span', { className: 'board-badge', textContent: STATUS[c.status] }),
        actions);
    }
    const list = (cards, empty) => (cards.length ? el('div', { className: 'board-list' }, ...cards.map(card))
      : el('p', { className: 'board-empty', textContent: empty }));
    const bySchedule = (a, b) => (a.at || '9999').localeCompare(b.at || '9999') || a.title.localeCompare(b.title);

    function edit(c) {
      const title = el('input', { value: c.title, maxLength: 200, required: true });
      const account = el('select', {}, el('option', { value: '', textContent: 'Tanpa akun' }),
        ...data.accounts.map((a) => el('option', { value: a.id, textContent: a.name })));
      account.value = data.accounts.some((a) => a.id === c.account) ? c.account : '';
      const at = el('input', { type: 'datetime-local', value: c.at });
      const text = el('textarea', { value: c.note, rows: 3, maxLength: 2000 });
      const remove = button('Hapus', () => {
        if (remove.dataset.sure) {
          dialog.close();
          run(async () => { await store.remove(c.id); await refresh(true); say('Dihapus.'); });
        } else {
          remove.dataset.sure = '1';
          remove.textContent = 'Tekan lagi untuk hapus';
        }
      }, 'danger');
      const form = el('form', { method: 'dialog' },
        el('h3', { textContent: c.id ? 'Ubah konten' : 'Konten baru' }),
        el('label', {}, 'Judul', title), el('label', {}, 'Akun', account),
        el('label', {}, 'Jadwal', at), el('label', {}, 'Catatan', text),
        el('div', { className: 'board-actions' }, c.id && remove, button('Batal', () => dialog.close()),
          el('button', { type: 'submit', textContent: 'Simpan', className: 'primary' })));
      form.onsubmit = (event) => {
        event.preventDefault();
        if (!title.value.trim()) return;
        dialog.close();
        save({ ...c, id: c.id || newId(), title: title.value.trim(), account: account.value, at: at.value.slice(0, 16), note: text.value.trim() });
      };
      dialog.replaceChildren(form);
      dialog.showModal();
    }

    async function add(text) {
      const found = parse(text, data.accounts);
      const same = (a, b) => a.title === b.title && a.account === b.account && a.at === b.at;
      const fresh = found.filter((c, i) => !data.cards.some((old) => same(old, c)) && found.findIndex((x) => same(x, c)) === i);
      for (const c of fresh) await store.save({ ...c, id: newId() });
      await refresh(true);
      say(!found.length ? 'Tidak ada baris berawalan STOK | yang bisa dibaca.'
        : `${fresh.length} konten masuk antrean${found.length > fresh.length ? `, ${found.length - fresh.length} sudah ada` : ''}.`);
      return fresh.length;
    }

    function importBox() {
      const text = el('textarea', { rows: 4, placeholder: EXAMPLE, ariaLabel: 'Balasan Muse' });
      return el('details', { className: 'board-import' },
        el('summary', { textContent: 'Ambil dari chat Muse' }),
        el('p', { textContent: '1. Salin instruksi ini lalu kirim ke Muse sekali. 2. Tempel balasannya di bawah.' }),
        button('Salin instruksi untuk Muse', () => run(async () => { await store.copy(PROMPT); say('Instruksi tersalin.'); })),
        text,
        button('Masukkan ke antrean', () => run(async () => { if (await add(text.value)) text.value = ''; }), 'primary'));
    }

    const views = {
      beranda() {
        const waiting = data.cards.filter((c) => c.status === 'menunggu').sort(bySchedule);
        const upcoming = data.cards.filter((c) => c.status === 'disetujui' && time(c.at) >= Date.now());
        const slots = emptySlots(data.cards, data.accounts);
        const stat = (value, label, go) => el('button', { type: 'button', className: 'board-stat', onclick: () => show(go) },
          el('b', { textContent: value }), el('span', { textContent: label }));
        return [
          el('div', { className: 'board-stats' },
            stat(waiting.length, 'Menunggu ACC', 'stok'),
            stat(upcoming.length, 'Jadwal mendatang', 'kalender'),
            stat(data.accounts.length, 'Akun', 'kantor'),
            stat(data.accounts.filter((a) => a.login).length, 'Perlu masuk', 'kantor')),
          slots.length > 0 && el('h3', { textContent: 'Slot perlu diisi' }),
          slots.length > 0 && el('div', { className: 'board-list' }, ...slots.map((a) => el('article', { className: 'board-card is-slot' },
            el('b', { textContent: a.name }), el('small', { textContent: 'Belum ada konten disetujui untuk dua hari ke depan.' })))),
          el('h3', { textContent: 'Antrean ACC' }),
          list(waiting, 'Tidak ada yang menunggu. Tambah lewat tab Stok.'),
        ];
      },
      stok() {
        const select = el('select', { ariaLabel: 'Saring status' }, el('option', { value: 'semua', textContent: 'Semua status' }),
          ...Object.entries(STATUS).map(([value, textContent]) => el('option', { value, textContent })));
        select.value = filter;
        select.onchange = () => { filter = select.value; draw(true); };
        return [
          el('div', { className: 'board-actions' }, select,
            button('Tambah manual', () => edit({ id: '', title: '', account: '', at: '', status: 'menunggu', note: '' }))),
          importBox(),
          list(data.cards.filter((c) => filter === 'semua' || c.status === filter).sort(bySchedule), 'Belum ada konten.'),
        ];
      },
      kalender() {
        const now = new Date();
        const days = Array.from({ length: 14 }, (_, i) => new Date(now.getFullYear(), now.getMonth(), now.getDate() + i));
        const live = data.cards.filter((c) => c.status !== 'ditolak').sort(bySchedule);
        return [
          ...days.map((d) => {
            const items = live.filter((c) => c.at.startsWith(dayOf(d)));
            return el('section', { className: 'board-day' },
              el('h3', { textContent: d.toLocaleDateString('id-ID', { weekday: 'long', day: 'numeric', month: 'long' }) }),
              list(items, 'Kosong'));
          }),
          el('h3', { textContent: 'Belum dijadwalkan' }),
          list(live.filter((c) => !c.at), 'Tidak ada.'),
        ];
      },
      kantor() {
        const desk = (a) => {
          const waiting = data.cards.filter((c) => c.account === a.id && c.status === 'menunggu').length;
          const busy = data.cards.some((c) => c.account === a.id && c.status === 'disetujui' && time(c.at) >= Date.now());
          const [mood, text] = a.login ? ['tidur', 'Perlu masuk']
            : a.percent === 0 ? ['tidur', 'Kuota habis']
              : waiting ? ['panggil', `${waiting} menunggu ACC`]
                : busy ? ['kerja', 'Sedang menyiapkan jadwal'] : ['santai', 'Santai'];
          return el('figure', { className: `board-desk mood-${mood}` },
            el('div', { className: 'board-scene', ariaHidden: 'true' },
              el('i', { className: 'board-head' }), el('i', { className: 'board-screen' }), el('i', { className: 'board-table' })),
            el('figcaption', {}, el('b', { textContent: a.name }), el('small', { textContent: text }),
              a.percent !== null && el('small', { textContent: `Sisa kuota ${a.percent}%` })));
        };
        return data.accounts.length ? [el('div', { className: 'board-office' }, ...data.accounts.map(desk))]
          : [el('p', { className: 'board-empty', textContent: 'Tambahkan akun untuk mengisi kantor.' })];
      },
    };

    function draw(force) {
      // Jangan menimpa isian yang sedang diketik bila datanya tidak berubah.
      const key = JSON.stringify([view, filter, data]);
      if (!force && key === drawn) return;
      drawn = key;
      tabs.replaceChildren(...[['beranda', 'Ringkasan'], ['stok', 'Stok & ACC'], ['kalender', 'Kalender'], ['kantor', 'Kantor']]
        .map(([id, label]) => {
          const b = button(label, () => show(id));
          b.role = 'tab';
          b.ariaSelected = String(id === view);
          return b;
        }));
      const pasted = body.querySelector('.board-import');
      const open = pasted?.open;
      const typed = pasted?.querySelector('textarea').value;
      body.replaceChildren(...views[view]().filter(Boolean));
      const next = body.querySelector('.board-import');
      if (next && pasted) { next.open = open; next.querySelector('textarea').value = typed; }
    }
    function show(id) { view = id; say(''); draw(true); }
    async function refresh(force) { data = await store.load(); draw(force); }

    refresh(true).catch((e) => say(`Gagal: ${e.message || e.code}`));
    return { refresh: () => run(() => refresh(false)), add: async (text) => { await refresh(false); return add(text); } };
  }

  return { mount, parse, emptySlots };
})();

// --- Browser lama ---
// light-dark() belum dikenal Chrome di bawah 123, misalnya di HP lama yang membuka
// lewat Tailscale. Di sana dipakai warna gelapnya supaya tulisan tetap terbaca.
if (!CSS.supports('color', 'light-dark(#000, #fff)')) {
  for (const sheet of document.styleSheets) {
    for (const rule of sheet.cssRules) {
      for (const name of [...(rule.style ?? [])]) {
        const value = rule.style.getPropertyValue(name);
        if (name.startsWith('--') && value.includes('light-dark(')) {
          rule.style.setProperty(name, value.replace(/light-dark\([^,]+,\s*([^)]+)\)/g, '$1'));
        }
      }
    }
  }
}

// --- Beranda di web laptop ---
let board;
function openBoard() {
  board ??= Board.mount($('board'), {
    load: async () => {
      state.board = (await api('GET', '/board')).cards;
      return {
        cards: state.board,
        accounts: state.accounts.map((a) => ({
          id: a.id,
          name: a.alias,
          login: a.logged_in === false,
          percent: a.quota?.plan_used_percent == null ? null : Math.max(0, 100 - a.quota.plan_used_percent),
        })),
      };
    },
    save: (card) => api('PUT', `/board/${card.id}`, card),
    remove: (id) => api('DELETE', `/board/${id}`),
    copy: (text) => navigator.clipboard.writeText(text),
  });
  return board;
}
/** Tombol di bawah balasan Muse yang memuat baris stok. */
function stockButton(text) {
  if (!/^\W*STOK\s*\|/im.test(text)) return null;
  return h('button', {
    type: 'button', textContent: 'Masukkan ke antrean ACC',
    onclick: guard(async () => toast(`${await openBoard().add(text)} konten masuk antrean.`)),
  });
}
setInterval(() => { if (document.body.dataset.tab === 'beranda' && !document.hidden) board?.refresh(); }, 5000);

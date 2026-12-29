// --- Saran update ---

const LATEST = 'https://api.github.com/repos/raihanfajarfaiqnabil/MuseFarm/releases?per_page=30';
/** Versi baru diperiksa lagi setelah selang ini. */
const RECHECK_MS = 6 * 60 * 60 * 1000;
let updateCheckedAt = 0;
let latest = null;

/** Benar bila `a` lebih baru dari `b`, misalnya 0.10.0 dari 0.9.0. */
function newer(a, b) {
  const [x, y] = [a, b].map((v) => v.split('.').map(Number));
  const at = [0, 1, 2].find((i) => x[i] !== y[i]);
  return at !== undefined && x[at] > y[at];
}

function renderUpdate() {
  const available = latest && newer(latest, state.version);
  $('version').textContent = `Versi ${state.version}${available ? `. Versi ${latest} sudah tersedia.` : latest ? ', sudah yang terbaru.' : ''}`;
  $('version-link').hidden = !available;
  // Pemasangan hanya bisa dilakukan di laptop.
  $('update').hidden = !available || !state.local || localStorage.getItem('update-ditutup') === latest;
  $('update-text').textContent = available ? `Versi ${latest} tersedia` : '';
  $('update-now').textContent = `Sekarang memakai ${state.version}.`;
}
/** Hanya memeriksa dan memberi tahu. Pengunduhan selalu dilakukan pemilik. */
async function checkUpdate() {
  if (Date.now() - updateCheckedAt < RECHECK_MS) return;
  updateCheckedAt = Date.now();
  try {
    const res = await fetch(LATEST);
    if (!res.ok) throw new Error(res.status);
    latest = (await res.json())
      .filter((r) => !r.draft && r.assets.some((a) => a.name.endsWith('.exe')))
      .map((r) => /^v(\d+\.\d+\.\d+)$/.exec(r.tag_name)?.[1])
      .filter(Boolean)
      .reduce((best, v) => (!best || newer(v, best) ? v : best), null);
  } catch (_) {
    updateCheckedAt = 0;
  }
  renderUpdate();
}
$('update-close').onclick = () => { localStorage.setItem('update-ditutup', latest); renderUpdate(); };

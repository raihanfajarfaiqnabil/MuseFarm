// --- Saran update ---

const LATEST = 'https://api.github.com/repos/raihanfajarfaiqnabil/MuseFarm/releases?per_page=30';
/** Versi baru diperiksa lagi setelah selang ini. */
const RECHECK_MS = 60 * 60 * 1000;
let updateCheckedAt = 0;
let latest = null;
let installer = '';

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
  // Versi baru wajib dipasang; pemasangan hanya bisa dilakukan di laptop.
  const ask = Boolean(available && state.local);
  $('update-text').textContent = available ? `Versi ${latest} tersedia` : '';
  $('update-now').textContent = `Sekarang memakai ${state.version}. Unduh lalu jalankan installernya; data tidak hilang.`;
  if (installer) $('update-get').href = installer;
  if (ask && !$('update').open) $('update').showModal();
  else if (!ask && $('update').open) $('update').close();
}
/** Hanya memeriksa dan memberi tahu. Pengunduhan selalu dilakukan pemilik. */
async function checkUpdate() {
  if (Date.now() - updateCheckedAt < RECHECK_MS) return;
  updateCheckedAt = Date.now();
  try {
    const res = await fetch(LATEST);
    if (!res.ok) throw new Error(res.status);
    let best = null;
    for (const release of await res.json()) {
      const version = /^v(\d+\.\d+\.\d+)$/.exec(release.tag_name)?.[1];
      const file = release.assets.find((a) => a.name.endsWith('.exe'));
      if (release.draft || !version || !file || (best && !newer(version, best))) continue;
      best = version;
      installer = file.browser_download_url;
    }
    latest = best;
  } catch (_) {
    updateCheckedAt = 0;
  }
  renderUpdate();
}
// Jendela wajib: Esc diabaikan, dan bila tetap tertutup dibuka lagi.
$('update').addEventListener('cancel', (event) => event.preventDefault());
$('update').addEventListener('close', () => { if (latest) renderUpdate(); });
setInterval(checkUpdate, RECHECK_MS);

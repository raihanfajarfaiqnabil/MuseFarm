// Mengarahkan tombol ke berkas rilis terbaru. Tanpa rilis, tombol tetap ke halaman Releases.
fetch('https://api.github.com/repos/raihanfajarfaiqnabil/MuseFarm/releases')
  .then(r => (r.ok ? r.json() : Promise.reject()))
  .then(releases => {
    const found = {};
    for (const [id, ext, label] of [['windows', '.exe', 'Windows'], ['android', '.apk', 'Android']]) {
      const release = releases.find(x => !x.draft && x.assets.some(a => a.name.endsWith(ext)));
      if (!release) continue;
      const button = document.getElementById(id);
      button.href = release.assets.find(a => a.name.endsWith(ext)).browser_download_url;
      button.textContent = `Unduh untuk ${label}`;
      found[id] = true;
    }
    if (!found.windows || !found.android) {
      document.getElementById('note').textContent = 'Rilis belum lengkap. Unduhan akan muncul di sini setelah diterbitkan.';
    }
  })
  .catch(() => {});

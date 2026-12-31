// Mengarahkan tombol ke berkas rilis terbaru dan menampilkan versinya. Tanpa rilis, tombol tetap ke halaman Releases.
fetch('https://api.github.com/repos/raihanfajarfaiqnabil/MuseFarm/releases')
  .then(r => (r.ok ? r.json() : Promise.reject()))
  .then(releases => {
    const found = {};
    for (const [id, ext, label] of [['windows', '.exe', 'Windows'], ['android', '.apk', 'Android']]) {
      const release = releases.filter(x => !x.draft && x.assets.some(a => a.name.endsWith(ext)))
        .sort((a, b) => b.published_at.localeCompare(a.published_at))[0];
      if (!release) continue;
      const button = document.getElementById(id);
      button.href = release.assets.find(a => a.name.endsWith(ext)).browser_download_url;
      button.textContent = `Unduh untuk ${label}`;
      const version = release.tag_name.replace(/^(android-)?v/, '');
      const date = new Date(release.published_at).toLocaleDateString('id-ID', { dateStyle: 'long' });
      document.getElementById(`${id}-versi`).textContent = `Versi ${version} · dirilis ${date}`;
      found[id] = true;
    }
    if (!found.windows || !found.android) {
      document.getElementById('note').textContent = 'Rilis belum lengkap. Unduhan akan muncul di sini setelah diterbitkan.';
    }
  })
  .catch(() => {});

// Pengumuman dari admin.
fetch('https://firestore.googleapis.com/v1/projects/musefarmapp/databases/(default)/documents/announcements/current')
  .then(r => (r.ok ? r.json() : Promise.reject()))
  .then(({ fields }) => {
    if (!fields.active?.booleanValue || !fields.text?.stringValue) return;
    const box = document.getElementById('announce');
    box.textContent = fields.text.stringValue;
    box.hidden = false;
  })
  .catch(() => {});

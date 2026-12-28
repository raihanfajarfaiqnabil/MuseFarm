// WebRTC memakai UDP di luar proxy dan membocorkan IP asli, jadi dimatikan di jalur proxy.
// Skrip awal tidak dijalankan di iframe kosong, sehingga jendelanya ditutup dari induknya: iframe kosong
// memicu `load` seketika saat dipasang, sebelum kode halaman sempat memakainya.
(() => {
  const done = new WeakSet();
  const guard = w => {
    try {
      if (!w || done.has(w.document)) return;
      done.add(w.document);
      for (const k of ['RTCPeerConnection', 'webkitRTCPeerConnection'])
        Object.defineProperty(w, k, { value: undefined, configurable: false });
      const sweep = () => { for (let i = 0; i < w.length; i++) guard(w[i]); };
      w.document.addEventListener('load', sweep, true); // `load` tidak diteruskan ke window
      for (const type of ['HTMLIFrameElement', 'HTMLObjectElement', 'HTMLFrameElement'])
        for (const k of ['contentWindow', 'contentDocument']) {
          const d = Object.getOwnPropertyDescriptor(w[type].prototype, k);
          Object.defineProperty(w[type].prototype, k, { ...d, get() {
            const v = d.get.call(this);
            if (v) guard(k === 'contentWindow' ? v : v.defaultView);
            return v;
          } });
        }
      sweep();
    } catch (e) { /* Jendela beda origin menjalankan skrip ini sendiri. */ }
  };
  guard(window);
})();

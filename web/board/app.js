// Penghubung halaman ini dengan penyimpanan di aplikasi Android.
if (location.hash === '#terang') document.documentElement.classList.add('terang');
const waiting = [];
window.MuseFarmBoard.onmessage = ({ data }) => waiting.shift()?.(JSON.parse(data));
const ask = (message) => new Promise((done, fail) => {
  waiting.push((reply) => (reply.error ? fail(new Error(reply.error)) : done(reply)));
  window.MuseFarmBoard.postMessage(JSON.stringify(message));
});
const board = Board.mount(document.getElementById('board'), {
  load: () => ask({ op: 'load' }),
  save: (card) => ask({ op: 'save', card }),
  remove: (id) => ask({ op: 'remove', id }),
  copy: (text) => ask({ op: 'copy', text }),
});
// Sinkron dari device lain ikut tampil.
setInterval(() => { if (!document.hidden) board.refresh(); }, 5000);

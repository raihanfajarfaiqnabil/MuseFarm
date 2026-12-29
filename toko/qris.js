// QRIS statis milik toko diubah menjadi QRIS berisi nominal pesanan.
// Data merchant tidak diubah, jadi uang tetap masuk ke akun yang sama.
export const STATIC_QRIS = '00020101021126570011ID.DANA.WWW011893600915382748075102098274807510303UMI51440014ID.CO.QRIS.WWW0215ID10266426360580303UMI5204481453033605802ID5923Raihan Evermore, Konter6008Banyumas6105531946304BE25';

// CRC16-CCITT (awal 0xFFFF, polinom 0x1021), sesuai standar EMVCo.
export function crc16(text) {
  let crc = 0xffff;
  for (const byte of new TextEncoder().encode(text)) {
    crc ^= byte << 8;
    for (let i = 0; i < 8; i++) crc = ((crc & 0x8000 ? (crc << 1) ^ 0x1021 : crc << 1) & 0xffff);
  }
  return crc.toString(16).toUpperCase().padStart(4, '0');
}

// Isi QRIS berupa deretan: penanda 2 digit, panjang 2 digit, lalu nilainya.
function fields(text) {
  const list = [];
  for (let at = 0; at < text.length;) {
    const id = text.slice(at, at + 2);
    const length = Number(text.slice(at + 2, at + 4));
    const value = text.slice(at + 4, at + 4 + length);
    if (!/^\d{2}$/.test(id) || value.length !== length) throw new Error('QRIS tidak valid.');
    list.push([id, value]);
    at += 4 + length;
  }
  return list;
}

export function withAmount(qris, amount) {
  if (!Number.isInteger(amount) || amount < 1 || amount > 10_000_000) throw new Error('Nominal tidak valid.');
  if (crc16(qris.slice(0, -4)) !== qris.slice(-4)) throw new Error('QRIS tidak valid.');
  const list = fields(qris).filter(([id]) => id !== '54' && id !== '63');
  list.find(([id]) => id === '01')[1] = '12';
  list.splice(list.findIndex(([id]) => id === '58'), 0, ['54', String(amount)]);
  const body = `${list.map(([id, value]) => id + String(value.length).padStart(2, '0') + value).join('')}6304`;
  return body + crc16(body);
}

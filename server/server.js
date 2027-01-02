// Server Pengawasan Santri. Hanya modul bawaan Node.js (22.15 ke atas), tanpa npm install.
// Jalankan:  node server.js   lalu buka http://localhost:8080 dan buat akun admin.
// Lupa password:  node server.js --reset-akun
'use strict';

const http = require('node:http');
const https = require('node:https');
const tls = require('node:tls');
const fs = require('node:fs');
const path = require('node:path');
const crypto = require('node:crypto');
const { DatabaseSync } = require('node:sqlite');

const PORT = Number(process.env.PORT || 8080);
const HOST = process.env.HOST || '0.0.0.0';
const DB_PATH = process.env.DB_PATH || path.join(__dirname, 'data.db');
const { TLS_CERT, TLS_KEY } = process.env;

const DAY = 24 * 60 * 60 * 1000;
const KEEP_DAYS = [7, 14, 30]; // pilihan lama simpan data
const SESSION_MS = 12 * 60 * 60 * 1000;
// WorkManager Android paling cepat 15 menit, jadi beri kelonggaran.
const MAX_BODY = 256 * 1024;

// ---------- Database ----------
const db = new DatabaseSync(DB_PATH);
db.exec(`
  PRAGMA foreign_keys = ON;
  PRAGMA secure_delete = ON; -- isi data yang dihapus ikut ditimpa di file
  CREATE TABLE IF NOT EXISTS devices (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    name TEXT NOT NULL,
    token_hash TEXT NOT NULL UNIQUE,
    created INTEGER NOT NULL,
    last_seen INTEGER,
    accessibility INTEGER,
    vpn INTEGER,
    current_app TEXT NOT NULL DEFAULT '',
    apps TEXT NOT NULL DEFAULT '[]',
    rules TEXT NOT NULL
  );
  CREATE TABLE IF NOT EXISTS account (
    id INTEGER PRIMARY KEY CHECK (id = 1),
    username TEXT NOT NULL,
    salt BLOB NOT NULL,
    hash BLOB NOT NULL
  );
  CREATE TABLE IF NOT EXISTS settings (key TEXT PRIMARY KEY, value TEXT NOT NULL);
  CREATE TABLE IF NOT EXISTS alerts (id INTEGER PRIMARY KEY AUTOINCREMENT, time INTEGER NOT NULL, message TEXT NOT NULL);
  CREATE TABLE IF NOT EXISTS alert_tokens (token_hash TEXT PRIMARY KEY, created INTEGER NOT NULL);
  CREATE TABLE IF NOT EXISTS requests (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    device_id INTEGER NOT NULL REFERENCES devices(id) ON DELETE CASCADE,
    kind TEXT NOT NULL,
    status TEXT NOT NULL,
    created INTEGER NOT NULL,
    file TEXT
  );
  CREATE TABLE IF NOT EXISTS messages (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    device_id INTEGER NOT NULL REFERENCES devices(id) ON DELETE CASCADE,
    kind TEXT NOT NULL,
    text TEXT NOT NULL DEFAULT '',
    file TEXT,
    created INTEGER NOT NULL
  );
  CREATE TABLE IF NOT EXISTS replies (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    device_id INTEGER NOT NULL REFERENCES devices(id) ON DELETE CASCADE,
    text TEXT NOT NULL,
    time INTEGER NOT NULL
  );
  CREATE TABLE IF NOT EXISTS history (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    device_id INTEGER NOT NULL REFERENCES devices(id) ON DELETE CASCADE,
    type TEXT NOT NULL,
    name TEXT NOT NULL,
    time INTEGER NOT NULL
  );
  CREATE INDEX IF NOT EXISTS history_device ON history(device_id, id);
  CREATE INDEX IF NOT EXISTS history_time ON history(time);
`);

// Database dari versi sebelumnya belum punya kolom ini.
if (!db.prepare('PRAGMA table_info(devices)').all().some((c) => c.name === 'offline_alerted')) {
  db.exec('ALTER TABLE devices ADD COLUMN offline_alerted INTEGER NOT NULL DEFAULT 0');
}
if (!db.prepare('PRAGMA table_info(devices)').all().some((c) => c.name === 'location')) {
  db.exec('ALTER TABLE devices ADD COLUMN location TEXT'); // JSON lokasi terakhir
}
if (!db.prepare('PRAGMA table_info(devices)').all().some((c) => c.name === 'class_name')) {
  db.exec("ALTER TABLE devices ADD COLUMN class_name TEXT NOT NULL DEFAULT ''");
}
if (!db.prepare('PRAGMA table_info(devices)').all().some((c) => c.name === 'locate_at')) {
  db.exec('ALTER TABLE devices ADD COLUMN locate_at INTEGER'); // waktu ustadz minta lokasi baru
}

if (!db.prepare('PRAGMA table_info(devices)').all().some((c) => c.name === 'paused_until')) {
  db.exec('ALTER TABLE devices ADD COLUMN paused_until INTEGER'); // dinonaktifkan sementara sampai
}

for (const [table, column, type] of [['messages', 'reply', 'INTEGER NOT NULL DEFAULT 0'], ['devices', 'reply_until', 'INTEGER'],
  ['devices', 'pause_cmd', 'INTEGER'], ['devices', 'pause_cmd_id', 'INTEGER'],
  ['messages', 'must', 'INTEGER NOT NULL DEFAULT 0'], ['messages', 'volume', 'INTEGER NOT NULL DEFAULT 100'],
  ['devices', 'must_reply', 'TEXT'],
  ['replies', 'kind', "TEXT NOT NULL DEFAULT 'reply'"], ['replies', 'uid', 'TEXT'],
  ['replies', 'answered', 'INTEGER'], ['replies', 'answer', 'TEXT'],
  ['devices', 'track_wait', 'INTEGER'], ['devices', 'track_until', 'INTEGER'],
  ['devices', 'hwid', 'TEXT'], ['devices', 'info', 'TEXT'], ['devices', 'owner', "TEXT NOT NULL DEFAULT ''"]]) {
  if (!db.prepare(`PRAGMA table_info(${table})`).all().some((c) => c.name === column)) {
    db.exec(`ALTER TABLE ${table} ADD COLUMN ${column} ${type}`);
  }
}
const FOREVER = 4102444800000; // nonaktif sampai diaktifkan lagi

// ---------- Screenshot & video layar (hanya dengan izin santri di HP) ----------
const MEDIA_DIR = path.join(path.dirname(DB_PATH), 'media');
const MEDIA_MS = DAY; // file terhapus setelah 24 jam
const PENDING_MS = 10 * 60 * 1000;
const MAX_UPLOAD = 8 * 1024 * 1024;
const KINDS = { shot: { ext: 'jpg', type: 'image/jpeg', label: 'Screenshot' }, video: { ext: 'mp4', type: 'video/mp4', label: 'Video layar' },
  photo: { ext: 'jpg', type: 'image/jpeg', label: 'Foto salah sandi' } };

function removeFile(name) {
  if (name) fs.rmSync(path.join(MEDIA_DIR, name), { force: true });
}

function cleanMedia() {
  db.prepare("UPDATE requests SET status = 'kedaluwarsa' WHERE status = 'menunggu' AND created < ?")
    .run(Date.now() - PENDING_MS);
  const old = db.prepare('SELECT id, file FROM requests WHERE created < ?').all(Date.now() - MEDIA_MS);
  for (const row of old) {
    removeFile(row.file);
    db.prepare('DELETE FROM requests WHERE id = ?').run(row.id);
  }
}
cleanMedia();
setInterval(cleanMedia, 10 * 60 * 1000).unref();

if (process.argv.includes('--reset-akun')) {
  db.exec('DELETE FROM account; DELETE FROM alert_tokens');
  console.log('Akun admin dihapus. Data HP tetap ada. Jalankan server lagi, lalu buat akun baru.');
  process.exit(0);
}

const getAccount = () => db.prepare('SELECT * FROM account WHERE id = 1').get();
// Untuk membuat akun dari komputer lain (server tanpa layar). Dari komputer server tidak perlu.
// Kode untuk membuat akun dari komputer lain (hosting). Disimpan di kode.txt, di folder yang sama
// dengan database. File ini tidak bisa dibuka lewat web, hanya lewat file manager server.
const CODE_FILE = path.join(path.dirname(DB_PATH), 'kode.txt');
const removeCode = () => fs.rmSync(CODE_FILE, { force: true });

/** Isi kode.txt. Dibuat acak kalau belum ada atau kurang dari 8 karakter. */
function setupCode() {
  try {
    const saved = fs.readFileSync(CODE_FILE, 'utf8').replace(/^\uFEFF/, '').trim();
    if (saved.length >= 8) return saved;
  } catch (error) {
    if (error.code !== 'ENOENT') throw error;
  }
  const code = crypto.randomBytes(5).toString('hex');
  fs.writeFileSync(CODE_FILE, code + '\n', { mode: 0o600 });
  return code;
}

/** Data yang lebih lama dari waktu ini dihapus. Lamanya diatur di Pengaturan web. */
const oldestKept = () => Date.now() - getSettings().keepDays * DAY;

function purgeOldHistory() {
  const oldest = oldestKept();
  for (const table of ['history', 'alerts', 'replies']) db.prepare(`DELETE FROM ${table} WHERE time < ?`).run(oldest);
  // Lokasi terakhir HP yang sudah lama tidak memberi kabar.
  db.prepare("UPDATE devices SET location = NULL WHERE json_extract(location, '$.time') < ?").run(oldest);
  cleanMessages();
  // Batas jumlah per HP: yang paling lama dibuang.
  const limit = Number(db.prepare("SELECT value FROM settings WHERE key = 'historyLimit'").get()?.value || 2000);
  for (const { id } of db.prepare('SELECT id FROM devices').all()) trimHistory(id, limit);
}
function trimHistory(deviceId, limit) {
  db.prepare('DELETE FROM history WHERE id IN (SELECT id FROM history WHERE device_id = ? ORDER BY time DESC, id DESC LIMIT -1 OFFSET ?)')
    .run(deviceId, limit);
}
purgeOldHistory();
setInterval(purgeOldHistory, 60 * 60 * 1000).unref();

// ---------- Validasi ----------
class HttpError extends Error {
  constructor(status, message) {
    super(message);
    this.status = status;
  }
}
const bad = (message) => new HttpError(400, message);

const isObject = (v) => v !== null && typeof v === 'object' && !Array.isArray(v);
const PACKAGE_RE = /^[A-Za-z0-9_]+(\.[A-Za-z0-9_]+)+$/;
// Hanya nama situs: tanpa "http://", garis miring, atau parameter.
const DOMAIN_RE = /^(?=.{1,253}$)([a-z0-9_]([a-z0-9_-]{0,61}[a-z0-9_])?\.)+[a-z0-9-]{2,63}$/;
const TIME_RE = /^([01]\d|2[0-3]):[0-5]\d$/;

function text(value, field, max) {
  if (typeof value !== 'string') throw bad(`${field} harus teks`);
  const clean = value.replace(/[\u0000-\u001f\u007f]/g, ' ').trim();
  if (!clean || clean.length > max) throw bad(`${field} harus 1-${max} karakter`);
  return clean;
}

function list(value, field, max) {
  if (!Array.isArray(value) || value.length > max) throw bad(`${field} harus daftar, maksimal ${max}`);
  return value;
}

function matching(value, regex, field) {
  if (typeof value !== 'string' || value.length > 253 || !regex.test(value)) throw bad(`${field} tidak valid`);
  return value;
}

/** Sandi angka blokir tidak disimpan apa adanya, hanya "salt:hash" (PBKDF2, sama dengan di HP). */
function blockHash(input) {
  if (input.blockCode) {
    const code = matching(input.blockCode, /^\d{4,8}$/, 'sandi blokir (4-8 angka)');
    const salt = crypto.randomBytes(16);
    return `${salt.toString('hex')}:${crypto.pbkdf2Sync(code, salt, 20000, 32, 'sha256').toString('hex')}`;
  }
  return /^[a-f0-9]{32}:[a-f0-9]{64}$/.test(input.blockHash || '') ? input.blockHash : '';
}

function cleanRules(input) {
  if (!isObject(input)) throw bad('rules harus objek');
  const offset = input.utcOffsetMinutes ?? null;
  if (offset !== null && !(Number.isInteger(offset) && Math.abs(offset) <= 14 * 60)) {
    throw bad('utcOffsetMinutes tidak valid');
  }
  return {
    blockedApps: [...new Set(list(input.blockedApps ?? [], 'blockedApps', 500)
      .map((p) => matching(p, PACKAGE_RE, 'nama paket')))],
    blockInstallers: input.blockInstallers !== false,
    blockSettings: input.blockSettings === true,
    vpnEnabled: input.vpnEnabled === true,
    blockedSites: [...new Set(list(input.blockedSites ?? [], 'blockedSites', 1000)
      .map((s) => matching(s, DOMAIN_RE, 'nama situs')))],
    utcOffsetMinutes: offset,
    // Kosong = blokir tanpa sandi. Isi = aplikasi terblokir bisa dibuka dengan sandi angka.
    blockHash: blockHash(input),
    // Situs yang dinonaktifkan: disimpan, tetapi tidak diblokir.
    offSites: [...new Set(list(input.offSites ?? [], 'offSites', 1000)
      .map((s) => matching(s, DOMAIN_RE, 'nama situs')))],
    lockAllowedApps: [...new Set(list(input.lockAllowedApps ?? [], 'lockAllowedApps', 200)
      .map((p) => matching(p, PACKAGE_RE, 'nama paket')))],
    schedules: list(input.schedules ?? [], 'schedules', 30).map((s) => {
      if (!isObject(s)) throw bad('jadwal tidak valid');
      const days = [...new Set(list(s.days, 'days', 7))];
      if (!days.length || !days.every((d) => Number.isInteger(d) && d >= 1 && d <= 7)) {
        throw bad('hari tidak valid');
      }
      const start = matching(s.start, TIME_RE, 'jam mulai');
      const end = matching(s.end, TIME_RE, 'jam selesai');
      if (start === end) throw bad('jam mulai dan selesai tidak boleh sama');
      return { name: text(s.name, 'nama jadwal', 40), start, end, days: days.sort(), enabled: s.enabled !== false };
    }),
    // Alarm yang membacakan pesan. repeat 0 = berulang sampai dimatikan.
    alarms: list(input.alarms ?? [], 'alarms', 30).map((a) => {
      if (!isObject(a)) throw bad('alarm tidak valid');
      const days = [...new Set(list(a.days, 'days', 7))];
      if (!days.length || !days.every((d) => Number.isInteger(d) && d >= 1 && d <= 7)) throw bad('hari tidak valid');
      if (!(Number.isInteger(a.repeat) && a.repeat >= 0 && a.repeat <= 100)) throw bad('Jumlah pembacaan harus 1 sampai 100');
      return { text: text(a.text, 'pesan alarm', 300), time: matching(a.time, TIME_RE, 'jam alarm'),
        days: days.sort(), repeat: a.repeat, enabled: a.enabled !== false };
    }),
  };
}

// ---------- Keamanan ----------
const sha256 = (s) => crypto.createHash('sha256').update(s).digest();
const newToken = () => crypto.randomBytes(32).toString('hex');
const sessions = new Map(); // hash token -> waktu kedaluwarsa
const failures = new Map(); // IP -> { count, until }

function bearer(req) {
  const match = /^Bearer ([a-f0-9]{64})$/.exec(req.headers.authorization || '');
  if (!match) throw new HttpError(401, 'Belum masuk');
  return sha256(match[1]).toString('hex');
}

function requireUstadz(req) {
  const key = bearer(req);
  if (!(sessions.get(key) > Date.now())) {
    sessions.delete(key);
    throw new HttpError(401, 'Sesi habis, masuk lagi');
  }
  return key;
}

function requireDevice(req) {
  const row = db.prepare('SELECT * FROM devices WHERE token_hash = ?').get(bearer(req));
  if (!row) throw new HttpError(401, 'HP tidak terdaftar');
  return row;
}

const hashPassword = (password, salt) => crypto.scryptSync(password, salt, 64);

function newSession() {
  for (const [key, expires] of sessions) if (expires <= Date.now()) sessions.delete(key);
  const token = newToken();
  sessions.set(sha256(token).toString('hex'), Date.now() + SESSION_MS);
  return { token };
}

/** Permintaan dari browser di komputer server sendiri, bukan lewat proxy/tunnel. */
function isLocal(req) {
  const ip = req.socket.remoteAddress;
  return (ip === '127.0.0.1' || ip === '::1' || ip === '::ffff:127.0.0.1')
    && /^(localhost|127\.0\.0\.1|\[::1\])(:\d+)?$/.test(req.headers.host || '')
    && !req.headers['x-forwarded-for'] && !req.headers['cf-connecting-ip'] && !req.headers.forwarded;
}

function setup(req, body) {
  // Cegah situs lain membuat akun lewat browser Anda.
  const origin = req.headers.origin;
  if (origin && origin.replace(/^https?:\/\//, '') !== req.headers.host) throw new HttpError(403, 'Ditolak');
  if (getAccount()) throw new HttpError(409, 'Akun admin sudah ada');
  if (!isLocal(req) && String(body.code ?? '').trim() !== setupCode()) {
    throw new HttpError(403, 'Kode salah. Lihat file kode.txt di server.');
  }
  const username = typeof body.username === 'string' ? body.username.trim().toLowerCase() : '';
  if (!/^[a-z0-9_.-]{3,30}$/.test(username)) throw bad('ID 3-30 karakter: huruf, angka, titik, - atau _');
  const { password } = body;
  if (typeof password !== 'string' || password.length < 8 || password.length > 128) {
    throw bad('Password minimal 8 karakter');
  }
  const salt = crypto.randomBytes(16);
  db.prepare('INSERT INTO account (id, username, salt, hash) VALUES (1, ?, ?, ?)')
    .run(username, salt, hashPassword(password, salt));
  removeCode();
  return newSession();
}

function login(req, body) {
  const account = getAccount();
  if (!account) throw new HttpError(409, 'Belum ada akun. Buat dulu di panel web server.');
  const ip = req.socket.remoteAddress || '?';
  const fail = failures.get(ip);
  if (fail && fail.count >= 5) {
    if (fail.until > Date.now()) throw new HttpError(429, 'Terlalu banyak salah. Coba lagi 5 menit lagi.');
    failures.delete(ip);
  }
  const username = typeof body.username === 'string' ? body.username.trim().toLowerCase() : '';
  const given = typeof body.password === 'string' ? body.password.slice(0, 128) : '';
  const passwordOk = crypto.timingSafeEqual(hashPassword(given, account.salt), account.hash);
  if (!passwordOk || username !== account.username) {
    const count = (failures.get(ip)?.count || 0) + 1;
    failures.set(ip, { count, until: Date.now() + 5 * 60 * 1000 });
    throw new HttpError(401, 'ID atau password salah');
  }
  failures.delete(ip);
  return newSession();
}

// ---------- Notifikasi ----------
const EMAIL_RE = /^[A-Za-z0-9._%+-]{1,64}@[A-Za-z0-9.-]{1,190}\.[A-Za-z]{2,}$/;
const STARTED = Date.now();

function getSettings() {
  const saved = Object.fromEntries(db.prepare('SELECT key, value FROM settings').all().map((r) => [r.key, r.value]));
  return {
    gmail: saved.gmail || '',
    appPassword: saved.appPassword || '',
    emailTo: saved.emailTo || '',
    offlineMinutes: Number(saved.offlineMinutes || 60),
    historyLimit: Number(saved.historyLimit || 2000),
    keepDays: Number(saved.keepDays || 30),
    screenOnMinutes: Number(saved.screenOnMinutes || 1),
    screenOffMinutes: Number(saved.screenOffMinutes || 15),
    waNumbers: saved.waNumbers || '',
    webUrl: saved.webUrl ?? null, // null = belum pernah diatur, kosong = sengaja tanpa link
  };
}

/** Alamat web untuk link di email dan WhatsApp. Hanya alamat utamanya yang disimpan. */
function cleanWebUrl(value) {
  if (typeof value !== 'string' || value.length > 200) throw bad('Alamat web tidak valid');
  if (!value.trim()) return '';
  let url;
  try { url = new URL(value.trim()); } catch { throw bad('Alamat web tidak valid. Contoh: https://pondok.example.com'); }
  if (!['https:', 'http:'].includes(url.protocol) || url.username || url.password) throw bad('Alamat web harus diawali https://');
  return url.origin;
}

/** Baris link di bawah pesan. Tidak berisi token: yang membuka tetap harus masuk dulu. */
function webLink(hash) {
  const { webUrl } = getSettings();
  return webUrl ? `\n\nCek di web: ${webUrl}/${hash}` : '';
}

function saveSettings(body) {
  const old = getSettings();
  const email = (value, field) => {
    const clean = typeof value === 'string' ? value.trim() : '';
    if (clean && !EMAIL_RE.test(clean)) throw bad(`${field} tidak valid`);
    return clean;
  };
  const gmail = email(body.gmail, 'Gmail');
  const emailTo = email(body.emailTo, 'Email tujuan');
  // Google menampilkan sandi aplikasi dengan spasi. Kosong = pakai yang tersimpan.
  const typed = typeof body.appPassword === 'string' ? body.appPassword.replace(/\s/g, '') : '';
  if (typed && !/^[!-~]{8,100}$/.test(typed)) throw bad('Sandi aplikasi tidak valid');
  const appPassword = gmail ? typed || (gmail === old.gmail ? old.appPassword : '') : '';
  if (gmail && !appPassword) throw bad('Isi sandi aplikasi Gmail');
  const historyLimit = body.historyLimit ?? old.historyLimit;
  if (!Number.isInteger(historyLimit) || historyLimit < 100 || historyLimit > 20000) {
    throw bad('Batas riwayat harus 100 sampai 20000');
  }
  const keepDays = body.keepDays ?? old.keepDays;
  if (!KEEP_DAYS.includes(keepDays)) throw bad('Lama simpan harus 7, 14, atau 30 hari');
  const screenOnMinutes = body.screenOnMinutes ?? old.screenOnMinutes;
  const screenOffMinutes = body.screenOffMinutes ?? old.screenOffMinutes;
  if (![1, 2, 3, 5].includes(screenOnMinutes)) throw bad('Jeda layar menyala harus 1, 2, 3, atau 5 menit');
  if (![15, 30, 60].includes(screenOffMinutes)) throw bad('Jeda layar mati harus 15, 30, atau 60 menit');
  const waNumbers = body.waNumbers === undefined ? old.waNumbers : cleanNumbers(body.waNumbers);
  const webUrl = body.webUrl === undefined ? old.webUrl : cleanWebUrl(body.webUrl);
  const minutes = body.offlineMinutes;
  if (!Number.isInteger(minutes) || minutes < 20 || minutes > 1440) throw bad('Batas waktu 20-1440 menit');
  if (minutes < screenOffMinutes + 5) {
    throw bad(`Batas waktu minimal ${screenOffMinutes + 5} menit, karena jeda layar mati ${screenOffMinutes} menit`);
  }

  const put = db.prepare('INSERT INTO settings (key, value) VALUES (?, ?) ON CONFLICT(key) DO UPDATE SET value = excluded.value');
  for (const [key, value] of Object.entries({ gmail, emailTo, appPassword, offlineMinutes: minutes, historyLimit, keepDays,
    screenOnMinutes, screenOffMinutes, waNumbers, webUrl })) {
    if (value !== null) put.run(key, String(value));
  }
  purgeOldHistory();
  return publicSettings();
}

/** Sandi aplikasi tidak pernah dikirim balik ke browser. */
function publicSettings() {
  const { appPassword, ...rest } = getSettings();
  return { ...rest, hasPassword: appPassword !== '' };
}

/** Klien SMTP kecil untuk Gmail (TLS, port 465). */
async function sendMail(subject, text) {
  const { gmail, appPassword, emailTo } = getSettings();
  if (!gmail || !appPassword) return false;
  const to = emailTo || gmail;
  const host = process.env.SMTP_HOST || 'smtp.gmail.com';
  const socket = tls.connect({ host, port: Number(process.env.SMTP_PORT || 465), servername: 'smtp.gmail.com' });
  socket.setTimeout(20000, () => socket.destroy(new Error('Gmail tidak menjawab')));

  let buffer = '';
  let waiting = null;
  let failure = null;
  const deliver = () => {
    if (!waiting) return;
    // Jawaban selesai pada baris "kode<spasi>...".
    const match = /^(\d{3}) [^\n]*\n/m.exec(buffer);
    if (match) {
      buffer = buffer.slice(match.index + match[0].length);
      waiting.resolve(Number(match[1]));
      waiting = null;
    } else if (failure) {
      waiting.reject(failure);
      waiting = null;
    }
  };
  socket.on('data', (chunk) => { buffer += chunk; deliver(); });
  socket.on('error', (error) => { failure = error; deliver(); });
  socket.on('close', () => { failure = failure || new Error('Sambungan ke Gmail terputus'); deliver(); });

  async function step(line, expected) {
    const reply = new Promise((resolve, reject) => { waiting = { resolve, reject }; });
    if (line !== null) socket.write(line + '\r\n');
    deliver();
    const code = await reply;
    if (code !== expected) {
      throw new Error(code === 535 ? 'Gmail menolak: cek alamat dan sandi aplikasi' : `Gmail menjawab ${code}`);
    }
  }

  const base64 = (s) => Buffer.from(s, 'utf8').toString('base64');
  try {
    await step(null, 220);
    await step('EHLO pengawasan', 250);
    await step('AUTH PLAIN ' + base64(`\0${gmail}\0${appPassword}`), 235);
    await step(`MAIL FROM:<${gmail}>`, 250);
    await step(`RCPT TO:<${to}>`, 250);
    await step('DATA', 354);
    await step([
      `From: Pengawasan Santri <${gmail}>`,
      `To: <${to}>`,
      `Subject: =?UTF-8?B?${base64(subject)}?=`,
      `Date: ${new Date().toUTCString()}`,
      'MIME-Version: 1.0',
      'Content-Type: text/plain; charset=utf-8',
      'Content-Transfer-Encoding: base64',
      '',
      base64(text).replace(/.{76}/g, '$&\r\n'),
      '.',
    ].join('\r\n'), 250);
    socket.end('QUIT\r\n');
    return true;
  } finally {
    setTimeout(() => socket.destroy(), 1000).unref();
  }
}

/** Simpan peringatan (dibaca HP ustadz dan web) lalu kirim email dan WhatsApp kalau diatur. deviceId = link langsung ke HP itu. */
function raiseAlerts(messages, deviceId, fromSantri = false) {
  if (!messages.length) return;
  const insert = db.prepare('INSERT INTO alerts (time, message) VALUES (?, ?)');
  for (const message of messages) insert.run(Date.now(), message);
  const link = webLink(deviceId ? `#${fromSantri ? 'pesan' : 'hp'}-${deviceId}` : '#peringatan');
  const title = fromSantri ? 'Pesan dari Santri' : 'Peringatan Pengawasan Santri';
  sendMail(title, messages.join('\n\n') + link)
    .catch((error) => console.error('Email gagal:', error.message));
  sendWhatsApp(title + '\n\n' + messages.join('\n') + link)
    .catch((error) => console.error('WhatsApp gagal:', error.message));
}

/** Cari HP yang lama tidak memberi kabar, misalnya karena aplikasinya dihapus. */
function checkOffline() {
  const limit = getSettings().offlineMinutes * 60000;
  // Setelah server baru menyala, beri waktu dulu supaya semua HP tidak dianggap hilang.
  if (Date.now() - STARTED < Number(process.env.OFFLINE_GRACE_MS ?? limit)) return;
  const rows = db.prepare('SELECT id, name, last_seen FROM devices WHERE offline_alerted = 0 AND last_seen < ?')
    .all(Date.now() - limit);
  for (const row of rows) db.prepare('UPDATE devices SET offline_alerted = 1 WHERE id = ?').run(row.id);
  raiseAlerts(rows.map((row) =>
    `${row.name}: tidak ada kabar lebih dari ${limit / 60000} menit. `
    + 'Kemungkinan aplikasi dihapus/dihentikan, HP mati, atau tidak ada internet.'), rows.length === 1 ? rows[0].id : undefined);
}
setInterval(checkOffline, Number(process.env.ALERT_CHECK_MS || 60000)).unref();

function listAlerts(req, url) {
  // Boleh memakai sesi ustadz atau token notifikasi HP ustadz.
  if (!db.prepare('SELECT 1 FROM alert_tokens WHERE token_hash = ?').get(bearer(req))) requireUstadz(req);
  // Nomor terakhir yang pernah dipakai, jadi tetap benar walau peringatannya sudah dihapus.
  const lastId = db.prepare("SELECT seq FROM sqlite_sequence WHERE name = 'alerts'").get()?.seq || 0;
  const params = url.searchParams;
  if (params.has('page')) {
    const q = (params.get('q') || '').trim().slice(0, 100);
    const where = "message LIKE ? ESCAPE '\\'";
    const like = `%${q.replace(/[\\%_]/g, '\\$&')}%`;
    const total = db.prepare(`SELECT COUNT(*) AS n FROM alerts WHERE ${where}`).get(like).n;
    const { offset, ...info } = pageInfo(total, 10, params.get('page'));
    const alerts = db.prepare(`SELECT id, time, message FROM alerts WHERE ${where} ORDER BY id DESC LIMIT 10 OFFSET ?`)
      .all(like, offset);
    return { alerts, lastId, ...info, keepDays: getSettings().keepDays };
  }
  const after = Number(params.get('after')) || 0;
  const alerts = db.prepare('SELECT id, time, message FROM alerts WHERE id > ? ORDER BY id DESC LIMIT 50').all(after);
  return { alerts, lastId };
}

const logMedia = (deviceId, text) => db.prepare(
  "INSERT INTO history (device_id, type, name, time) VALUES (?, 'media', ?, ?)").run(deviceId, text, Date.now());

function createRequest(device, body) {
  if (!['shot', 'video'].includes(body.kind)) throw bad('Jenis permintaan tidak valid');
  cleanMedia();
  if (db.prepare("SELECT 1 FROM requests WHERE device_id = ? AND status = 'menunggu'").get(device.id)) {
    throw new HttpError(409, 'Masih ada permintaan yang menunggu jawaban santri');
  }
  const result = db.prepare("INSERT INTO requests (device_id, kind, status, created) VALUES (?, ?, 'menunggu', ?)")
    .run(device.id, body.kind, Date.now());
  logMedia(device.id, `${KINDS[body.kind].label} diminta`);
  return { id: Number(result.lastInsertRowid) };
}

function listRequests(deviceId, wanted) {
  const total = db.prepare('SELECT COUNT(*) AS n FROM requests WHERE device_id = ?').get(deviceId).n;
  const { offset, ...info } = pageInfo(total, 10, wanted);
  const requests = db.prepare('SELECT id, kind, status, created FROM requests WHERE device_id = ? ORDER BY id DESC LIMIT 10 OFFSET ?')
    .all(deviceId, offset);
  return { requests, ...info };
}

/** Permintaan milik HP ini yang masih menunggu. */
function pendingFor(device, id) {
  cleanMedia();
  const row = db.prepare("SELECT * FROM requests WHERE id = ? AND device_id = ? AND status = 'menunggu'")
    .get(Number(id), device.id);
  if (!row) throw new HttpError(404, 'Permintaan tidak ada atau sudah kedaluwarsa');
  return row;
}

function refuseRequest(device, id, body) {
  const row = pendingFor(device, id);
  if (!['ditolak', 'gagal'].includes(body.status)) throw bad('status tidak valid');
  db.prepare('UPDATE requests SET status = ? WHERE id = ?').run(body.status, row.id);
  logMedia(device.id, `${KINDS[row.kind].label} ${body.status}`);
  return { ok: true };
}

async function receiveFile(req, id) {
  const device = requireDevice(req);
  pendingFor(device, id); // tolak sebelum membaca data besar
  const data = await readBody(req, MAX_UPLOAD);
  const row = pendingFor(device, id);
  const valid = row.kind === 'shot'
    ? data.subarray(0, 3).equals(Buffer.from([0xff, 0xd8, 0xff]))
    : data.subarray(4, 8).toString('latin1') === 'ftyp';
  if (!valid) throw bad('Isi file tidak sesuai');
  const name = `${crypto.randomBytes(16).toString('hex')}.${KINDS[row.kind].ext}`;
  fs.mkdirSync(MEDIA_DIR, { recursive: true });
  fs.writeFileSync(path.join(MEDIA_DIR, name), data, { mode: 0o600 });
  db.prepare("UPDATE requests SET status = 'selesai', file = ? WHERE id = ?").run(name, row.id);
  const how = new URL(req.url, 'http://localhost').searchParams.get('auto') === '1'
    ? 'diambil (izin otomatis santri)' : 'diizinkan dan dikirim';
  logMedia(device.id, `${KINDS[row.kind].label} ${how}`);
  return { ok: true };
}

/** Foto kamera depan dari HP santri setelah sandi blokir salah 2 kali (diberi tahu di layar santri). */
async function receiveIntruder(req, url) {
  const device = requireDevice(req);
  const data = await readBody(req, MAX_UPLOAD);
  if (!data.subarray(0, 3).equals(Buffer.from([0xff, 0xd8, 0xff]))) throw bad('Isi file tidak sesuai');
  cleanMedia();
  const app = (url.searchParams.get('app') || 'aplikasi').slice(0, 60);
  const time = Number(url.searchParams.get('time'));
  const created = Number.isSafeInteger(time) && time > Date.now() - DAY && time <= Date.now() ? time : Date.now();
  // Maksimal 30 foto per HP, yang paling lama dibuang.
  const extra = db.prepare("SELECT id, file FROM requests WHERE device_id = ? AND kind = 'photo' ORDER BY id DESC LIMIT 100 OFFSET 29")
    .all(device.id);
  for (const row of extra) {
    removeFile(row.file);
    db.prepare('DELETE FROM requests WHERE id = ?').run(row.id);
  }
  const name = `${crypto.randomBytes(16).toString('hex')}.jpg`;
  fs.mkdirSync(MEDIA_DIR, { recursive: true });
  fs.writeFileSync(path.join(MEDIA_DIR, name), data, { mode: 0o600 });
  db.prepare("INSERT INTO requests (device_id, kind, status, created, file) VALUES (?, 'photo', 'selesai', ?, ?)")
    .run(device.id, created, name);
  logMedia(device.id, `Foto salah sandi (${app})`);
  raiseAlerts([`${device.name}: sandi salah 2 kali di ${app}. Foto ada di menu Layar.`], device.id);
  return { ok: true };
}

// ---------- Pesan suara, teks dibacakan, dan bel ke HP santri ----------
const MAX_VOICE = 2 * 1024 * 1024;
const MESSAGE_LABEL = { text: 'Pesan teks', voice: 'Pesan suara', bell: 'Bel' };

const pendingMessages = (deviceId) => {
  cleanMessages();
  return db.prepare('SELECT id, kind, text, reply, must, volume FROM messages WHERE device_id = ? ORDER BY id LIMIT 10').all(deviceId);
};

/** Pesan yang tidak diambil HP dalam 1 jam dibuang, supaya tidak berbunyi mendadak keesokan harinya. */
function cleanMessages() {
  const old = db.prepare('SELECT id, file FROM messages WHERE created < ?').all(Date.now() - 60 * 60 * 1000);
  for (const row of old) {
    removeFile(row.file);
    db.prepare('DELETE FROM messages WHERE id = ?').run(row.id);
  }
}

/** Keras suara di HP santri, 0-100 persen (0 = tanpa suara). Kosong (panel/APK lama) = 100. */
const volumeOf = (value) => {
  const number = value === null || value === undefined || value === '' ? NaN : Math.round(Number(value));
  return Number.isFinite(number) ? Math.min(100, Math.max(0, number)) : 100;
};

/** Pesan santri yang belum dijawab dianggap terjawab begitu ustadz mengirim teks/suara ke HP itu. */
const markAnswered = (deviceId, answer) => db.prepare(
  "UPDATE replies SET answered = ?, answer = ? WHERE device_id = ? AND kind = 'message' AND answered IS NULL")
  .run(Date.now(), answer, deviceId);

function listInbox(params) {
  const done = params.get('status') === 'sudah';
  const count = (sql) => db.prepare(`SELECT COUNT(*) AS n FROM replies WHERE kind = 'message' AND answered IS ${sql}`).get().n;
  const pending = count('NULL');
  const answered = count('NOT NULL');
  const { offset, ...info } = pageInfo(done ? answered : pending, 10, params.get('page'));
  const messages = db.prepare(`SELECT r.id, r.device_id AS deviceId, d.name, d.owner, r.text, r.time, r.answered, r.answer
    FROM replies r JOIN devices d ON d.id = r.device_id
    WHERE r.kind = 'message' AND r.answered IS ${done ? 'NOT NULL' : 'NULL'} ORDER BY r.id DESC LIMIT 10 OFFSET ?`).all(offset);
  return { messages, ...info, pending, answered, keepDays: getSettings().keepDays };
}

/** options.must = santri wajib membalas: HP terkunci sampai dibalas (telepon, SMS, dan darurat tetap bisa). */
function addMessage(deviceId, kind, textValue, file, options = {}) {
  cleanMessages();
  if (db.prepare('SELECT COUNT(*) AS n FROM messages WHERE device_id = ?').get(deviceId).n >= 10) {
    throw new HttpError(409, 'Masih ada 10 pesan yang belum diterima HP');
  }
  const result = db.prepare('INSERT INTO messages (device_id, kind, text, file, created, reply, must, volume) VALUES (?, ?, ?, ?, ?, ?, ?, ?)')
    .run(deviceId, kind, textValue, file, Date.now(), options.reply || options.must ? 1 : 0, options.must ? 1 : 0,
      volumeOf(options.volume));
  addStatus(deviceId, `${MESSAGE_LABEL[kind]} dikirim${textValue ? ': ' + textValue.slice(0, 60) : ''}`);
  return { id: Number(result.lastInsertRowid) };
}

function sendMessage(device, body) {
  const options = { reply: body.reply === true, must: body.must === true, volume: body.volume };
  if (body.kind === 'bell' && volumeOf(body.volume) === 0) throw bad('Bel tidak bisa tanpa suara');
  if (body.kind === 'bell') return addMessage(device.id, 'bell', '', null, options);
  if (body.kind === 'text') return addMessage(device.id, 'text', text(body.text, 'pesan', 300), null, options);
  throw bad('Jenis pesan tidak valid');
}

const allDevices = () => db.prepare('SELECT * FROM devices').all();

/** Kirim ke semua HP. HP yang antreannya penuh dilewati. */
function toAll(send) {
  let count = 0;
  for (const device of allDevices()) {
    try {
      send(device);
      count++;
    } catch (error) {
      if (error.status !== 409) throw error;
    }
  }
  return { count };
}

/** Pesan wajib balas yang belum dijawab: { id, text, time } atau null. */
const mustOf = (row) => (row.must_reply ? JSON.parse(row.must_reply) : null);

/** Balasan santri, hanya untuk pesan yang ditandai boleh dibalas (berlaku 24 jam). */
function saveReply(device, body) {
  const must = mustOf(device);
  if (!must && !(device.reply_until > Date.now())) throw new HttpError(403, 'Pesan ini sudah tidak bisa dibalas');
  const value = text(body.text, 'balasan', 300);
  db.prepare('INSERT INTO replies (device_id, text, time) VALUES (?, ?, ?)').run(device.id, value, Date.now());
  // Balasan yang telat untuk pesan lama tidak membuka kunci pesan yang lebih baru.
  if (must && (body.messageId === undefined || body.messageId === must.id)) {
    db.prepare('UPDATE devices SET must_reply = NULL WHERE id = ?').run(device.id);
  }
  addStatus(device.id, 'Santri membalas: ' + value.slice(0, 60));
  raiseAlerts([`${device.name} membalas: ${value}`], device.id, true);
  return { ok: true };
}

const MAX_SANTRI_MESSAGES = 5; // per HP dalam 10 menit, supaya WhatsApp dan email tidak dibanjiri

/** Pesan yang dikirim santri sendiri ke ustadz, tanpa menunggu pesan ustadz. */
function saveSantriMessage(device, body) {
  const value = text(body.text, 'pesan', 300);
  const uid = matching(body.uid, /^[a-f0-9-]{36}$/, 'nomor pesan');
  // HP mengulang kiriman kalau internet putus sebelum menerima jawaban.
  if (db.prepare('SELECT 1 FROM replies WHERE device_id = ? AND uid = ?').get(device.id, uid)) return { ok: true };
  const recent = db.prepare("SELECT COUNT(*) AS n FROM replies WHERE device_id = ? AND kind = 'message' AND time > ?")
    .get(device.id, Date.now() - 10 * 60 * 1000).n;
  if (recent >= MAX_SANTRI_MESSAGES) throw new HttpError(429, 'Terlalu sering. Tunggu beberapa menit, lalu coba lagi.');
  db.prepare("INSERT INTO replies (device_id, text, time, kind, uid) VALUES (?, ?, ?, 'message', ?)").run(device.id, value, Date.now(), uid);
  addStatus(device.id, 'Santri mengirim pesan: ' + value.slice(0, 60));
  raiseAlerts([`${device.name}${device.owner ? ` (${device.owner})` : ''} mengirim pesan: ${value}`], device.id, true);
  return { ok: true };
}

function listReplies(deviceId, wanted) {
  const total = db.prepare('SELECT COUNT(*) AS n FROM replies WHERE device_id = ?').get(deviceId).n;
  const { offset, ...info } = pageInfo(total, 10, wanted);
  const replies = db.prepare('SELECT id, text, time, kind FROM replies WHERE device_id = ? ORDER BY id DESC LIMIT 10 OFFSET ?')
    .all(deviceId, offset);
  return { replies, total, ...info, keepDays: getSettings().keepDays, must: mustOf(findDevice(deviceId)) };
}

async function receiveVoice(req, deviceId, options) {
  requireUstadz(req);
  const targets = deviceId === 'all' ? allDevices() : [findDevice(deviceId)];
  if (volumeOf(options.volume) === 0) throw bad('Rekaman suara tidak bisa dikirim tanpa suara');
  const data = await readBody(req, MAX_VOICE);
  const head = data.subarray(0, 12).toString('latin1');
  const ext = data.subarray(0, 4).equals(Buffer.from([0x1a, 0x45, 0xdf, 0xa3])) ? 'webm'
    : head.slice(4, 8) === 'ftyp' ? 'm4a' : head.startsWith('OggS') ? 'ogg' : null;
  if (!ext) throw bad('Rekaman tidak dikenali');
  fs.mkdirSync(MEDIA_DIR, { recursive: true });
  let count = 0;
  let failure = null;
  // Satu file per HP, karena dihapus setelah HP itu menerimanya.
  for (const device of targets) {
    const name = `${crypto.randomBytes(16).toString('hex')}.${ext}`;
    fs.writeFileSync(path.join(MEDIA_DIR, name), data, { mode: 0o600 });
    try {
      addMessage(device.id, 'voice', '', name, options);
      if (deviceId !== 'all') markAnswered(device.id, 'Rekaman suara');
      count++;
    } catch (error) {
      removeFile(name);
      failure = error;
    }
  }
  if (!count && failure) throw failure;
  return { count };
}

function messageOf(device, id) {
  const row = db.prepare('SELECT * FROM messages WHERE id = ? AND device_id = ?').get(Number(id), device.id);
  if (!row) throw new HttpError(404, 'Pesan tidak ada');
  return row;
}

function sendVoiceFile(req, res, id) {
  const row = messageOf(requireDevice(req), id);
  if (!row.file) throw new HttpError(404, 'Pesan tidak ada');
  const data = fs.readFileSync(path.join(MEDIA_DIR, row.file));
  res.writeHead(200, { 'Content-Type': 'application/octet-stream', 'Content-Length': data.length, 'Cache-Control': 'no-store' });
  res.end(data);
}

function messageDone(device, id) {
  const row = messageOf(device, id);
  removeFile(row.file);
  db.prepare('DELETE FROM messages WHERE id = ?').run(row.id);
  if (row.reply) db.prepare('UPDATE devices SET reply_until = ? WHERE id = ?').run(Date.now() + DAY, device.id);
  addStatus(device.id, `${MESSAGE_LABEL[row.kind]} sudah diterima HP santri`);
  if (!row.must) return { ok: true };
  const must = { id: row.id, text: row.text || MESSAGE_LABEL[row.kind], time: Date.now(), volume: row.volume };
  db.prepare('UPDATE devices SET must_reply = ? WHERE id = ?').run(JSON.stringify(must), device.id);
  addStatus(device.id, 'HP terkunci sampai santri membalas');
  return { ok: true, must };
}

/** Hapus hasil screenshot/video, atau batalkan permintaan yang masih menunggu. */
function deleteRequest(id) {
  const row = db.prepare('SELECT * FROM requests WHERE id = ?').get(Number(id));
  if (!row) throw new HttpError(404, 'Sudah dihapus');
  removeFile(row.file);
  db.prepare('DELETE FROM requests WHERE id = ?').run(row.id);
  logMedia(row.device_id, `${KINDS[row.kind].label} ${row.status === 'menunggu' ? 'dibatalkan' : 'dihapus'} ustadz`);
  return { ok: true };
}

function sendFile(req, res, id) {
  requireUstadz(req);
  cleanMedia();
  const row = db.prepare('SELECT * FROM requests WHERE id = ? AND file IS NOT NULL').get(Number(id));
  if (!row) throw new HttpError(404, 'File tidak ada atau sudah dihapus');
  const data = fs.readFileSync(path.join(MEDIA_DIR, row.file));
  res.writeHead(200, {
    'Content-Type': KINDS[row.kind].type,
    'Content-Length': data.length,
    'Cache-Control': 'no-store',
    'X-Content-Type-Options': 'nosniff',
  });
  res.end(data);
}

// ---------- Lokasi ----------
function cleanLocation(value) {
  if (value === undefined || value === null) return null;
  const { lat, lng, accuracy, time } = value;
  if (!(Number.isFinite(lat) && Math.abs(lat) <= 90 && Number.isFinite(lng) && Math.abs(lng) <= 180
    && Number.isFinite(accuracy) && accuracy >= 0 && Number.isInteger(time))) {
    throw bad('lokasi tidak valid');
  }
  return { lat, lng, accuracy: Math.round(accuracy), time: Math.min(time, Date.now()) };
}

/** Catat ke riwayat hanya kalau berpindah jauh atau sudah 30 menit. */
function logLocation(deviceId, location) {
  const last = db.prepare("SELECT name, time FROM history WHERE device_id = ? AND type = 'location' ORDER BY time DESC LIMIT 1")
    .get(deviceId);
  if (last) {
    const [lat, lng] = last.name.split(',').map(Number);
    const meters = Math.hypot(location.lat - lat, (location.lng - lng) * Math.cos(lat * Math.PI / 180)) * 111320;
    if (meters < 150 && location.time - last.time < 30 * 60 * 1000) return;
    if (location.time <= last.time) return;
  }
  db.prepare("INSERT INTO history (device_id, type, name, time) VALUES (?, 'location', ?, ?)")
    .run(deviceId, `${location.lat.toFixed(6)},${location.lng.toFixed(6)}`, location.time);
}

/** Pelacakan langsung: HP mengirim lokasi tiap 10 detik selama 10 menit, dihitung sejak HP menerima perintahnya. */
const TRACK_MS = 10 * 60 * 1000;
const trackLeft = (row) => Math.max(0, (row.track_until || 0) - Date.now());
const trackWaiting = (row) => row.track_wait !== null && Date.now() - row.track_wait < DAY;

function requestTrack(device, body) {
  if (body.on !== true) {
    db.prepare('UPDATE devices SET track_wait = NULL, track_until = NULL WHERE id = ?').run(device.id);
  } else if (trackLeft(device)) {
    db.prepare('UPDATE devices SET track_until = ? WHERE id = ?').run(Date.now() + TRACK_MS, device.id);
  } else {
    db.prepare('UPDATE devices SET track_wait = ? WHERE id = ?').run(Date.now(), device.id);
    logMedia(device.id, 'Pelacakan lokasi 10 menit diminta');
  }
  return placeOf(findDevice(device.id));
}

/** Dipanggil saat HP melapor: perintah yang menunggu mulai dihitung sekarang. */
function startTrack(device) {
  if (!trackWaiting(device)) return trackLeft(device);
  db.prepare('UPDATE devices SET track_wait = NULL, track_until = ? WHERE id = ?').run(Date.now() + TRACK_MS, device.id);
  return TRACK_MS;
}

/** Satu titik dari HP yang sedang dilacak. */
function saveTrack(device, body) {
  const left = trackLeft(device);
  const location = cleanLocation(body.location);
  if (left && location) {
    db.prepare('UPDATE devices SET location = ?, last_seen = ? WHERE id = ?').run(JSON.stringify(location), Date.now(), device.id);
    logLocation(device.id, location);
  }
  return { track: left };
}

const placeOf = (row) => ({
  location: row.location ? JSON.parse(row.location) : null, locating: isLocating(row),
  trackLeft: trackLeft(row), trackWaiting: trackWaiting(row),
});

const listLocations = () => ({
  devices: allDevices().map(summary).filter((d) => d.location)
    .map(({ id, name, owner, location, online }) => ({ id, name, owner, location, online })),
});

// ---------- Riwayat: cari, filter tanggal/jenis, halaman ----------
function queryHistory(deviceId, params) {
  const where = ['device_id = ?'];
  const values = [deviceId];
  const q = (params.get('q') || '').trim().slice(0, 100);
  if (q) {
    where.push("name LIKE ? ESCAPE '\\'");
    values.push(`%${q.replace(/[\\%_]/g, '\\$&')}%`);
  }
  if (params.get('type')) {
    where.push('type = ?');
    values.push(params.get('type').slice(0, 20));
  }
  for (const [key, operator] of [['from', '>='], ['to', '<=']]) {
    const time = Number(params.get(key));
    if (params.get(key) && Number.isSafeInteger(time)) {
      where.push(`time ${operator} ?`);
      values.push(time);
    }
  }
  const size = 10;
  const filter = where.join(' AND ');
  const total = db.prepare(`SELECT COUNT(*) AS n FROM history WHERE ${filter}`).get(...values).n;
  const pages = Math.max(1, Math.ceil(total / size));
  const page = Math.min(pages, Math.max(1, Math.floor(Number(params.get('page'))) || 1));
  const items = db.prepare(`SELECT id, type, name, time FROM history WHERE ${filter} ORDER BY time DESC, id DESC LIMIT ? OFFSET ?`)
    .all(...values, size, (page - 1) * size);
  return { items, total, page, pages };
}

/** Hapus peringatan: { all: true } atau { ids: [...] } (yang dicentang). */
function deleteAlerts(body) {
  if (body.all === true) return { count: Number(db.prepare('DELETE FROM alerts').run().changes) };
  const ids = list(body.ids, 'ids', 500);
  if (!ids.every(Number.isSafeInteger)) throw bad('ids tidak valid');
  const remove = db.prepare('DELETE FROM alerts WHERE id = ?');
  return { count: ids.reduce((n, id) => n + Number(remove.run(id).changes), 0) };
}

/** Hapus riwayat: { all: true } atau { ids: [...] } (yang dicentang). */
function deleteHistory(deviceId, body) {
  if (body.all === true) {
    return { count: Number(db.prepare('DELETE FROM history WHERE device_id = ?').run(deviceId).changes) };
  }
  const ids = list(body.ids, 'ids', 500);
  if (!ids.every(Number.isSafeInteger)) throw bad('ids tidak valid');
  const remove = db.prepare('DELETE FROM history WHERE id = ? AND device_id = ?');
  return { count: ids.reduce((n, id) => n + Number(remove.run(id, deviceId).changes), 0) };
}

function changePassword(req, body) {
  const session = requireUstadz(req);
  const account = getAccount();
  const ip = req.socket.remoteAddress || '?';
  const fail = failures.get(ip);
  if (fail && fail.count >= 5 && fail.until > Date.now()) {
    throw new HttpError(429, 'Terlalu banyak salah. Coba lagi 5 menit lagi.');
  }
  const old = typeof body.oldPassword === 'string' ? body.oldPassword.slice(0, 128) : '';
  if (!crypto.timingSafeEqual(hashPassword(old, account.salt), account.hash)) {
    failures.set(ip, { count: (fail?.count || 0) + 1, until: Date.now() + 5 * 60 * 1000 });
    throw bad('Password lama salah');
  }
  const next = body.newPassword;
  if (typeof next !== 'string' || next.length < 8 || next.length > 128) throw bad('Password baru minimal 8 karakter');
  failures.delete(ip);
  const salt = crypto.randomBytes(16);
  db.prepare('UPDATE account SET salt = ?, hash = ? WHERE id = 1').run(salt, hashPassword(next, salt));
  // Keluarkan semua sesi lain dan matikan notifikasi HP lama: mungkin password diganti karena bocor.
  for (const key of sessions.keys()) if (key !== session) sessions.delete(key);
  db.exec('DELETE FROM alert_tokens');
  return { ok: true };
}

/** Salin aturan satu HP ke semua HP, atau ke HP sekelas. */
function applyRules(source, body) {
  if (body.target === 'all') {
    return { count: Number(db.prepare('UPDATE devices SET rules = ? WHERE id <> ?').run(source.rules, source.id).changes) };
  }
  if (body.target !== 'class') throw bad('Tujuan tidak valid');
  if (!source.class_name) throw bad('Isi dulu kelas HP ini');
  const result = db.prepare('UPDATE devices SET rules = ? WHERE id <> ? AND class_name = ?')
    .run(source.rules, source.id, source.class_name);
  return { count: Number(result.changes) };
}

// ---------- Halaman (dihitung di server supaya hemat internet) ----------
function pageInfo(total, size, wanted) {
  const pages = Math.max(1, Math.ceil(total / size));
  const page = Math.min(pages, Math.max(1, Math.floor(Number(wanted)) || 1));
  return { total, page, pages, offset: (page - 1) * size };
}

/** Permintaan lokasi berlaku 10 menit. */
const isLocating = (row) => row.locate_at !== null && Date.now() - row.locate_at < 10 * 60 * 1000;

function statusWords(d) {
  if (d.pausedUntil) return 'dinonaktifkan sementara';
  if (d.lastSeen === null) return 'belum pernah lapor';
  if (!d.online) return 'offline';
  if (!d.accessibility) return 'online perlindungan mati';
  if (d.vpnWanted && !d.vpn) return 'online vpn mati';
  return 'online terlindungi aman';
}

/** Tanpa parameter page: semua HP (dipakai versi APK lama). */
function listDevices(params) {
  const all = db.prepare('SELECT * FROM devices ORDER BY name COLLATE NOCASE, id').all().map(summary);
  if (!params.has('page')) return { devices: all };
  const q = (params.get('q') || '').trim().toLowerCase().slice(0, 100);
  const found = all.filter((d) => `${d.name}\n${d.owner}\n${d.code || ''}\n${Object.values(d.info || {}).join(' ')}\n${d.className}\n${d.currentApp}\n${statusWords(d)}`.toLowerCase().includes(q));
  const { offset, ...info } = pageInfo(found.length, 10, params.get('page'));
  const safe = all.filter((d) => statusWords(d).endsWith('aman')).length;
  const unanswered = db.prepare("SELECT COUNT(*) AS n FROM replies WHERE kind = 'message' AND answered IS NULL").get().n;
  return { devices: found.slice(offset, offset + 10), ...info, stats: { total: all.length, safe }, unanswered };
}

// ---------- Logika ----------
function findDevice(id) {
  const row = db.prepare('SELECT * FROM devices WHERE id = ?').get(Number(id));
  if (!row) throw new HttpError(404, 'HP tidak ditemukan');
  return row;
}

/** Hal di HP santri yang membuat pengawasan kurang lengkap. HP mengirim kodenya. */
const PROBLEMS = {
  lokasi: 'lokasi mati atau tidak diizinkan',
  baterai: 'baterai dibatasi, laporan bisa terlambat',
  notifikasi: 'notifikasi dimatikan',
  dns: 'DNS pribadi menyala, blokir situs bisa terlewati',
  popup: 'layar kunci ditahan HP (izin pop-up latar belakang mati)',
};
const problemsOf = (info) => (info ? JSON.parse(info).problems : undefined);

/** Keterangan HP: merek, model, dll. Yang tidak dikenal dibuang. */
function cleanInfo(value) {
  if (!isObject(value)) return null;
  const info = {};
  for (const key of ['brand', 'model', 'deviceName', 'android', 'app']) {
    if (typeof value[key] === 'string') info[key] = value[key].trim().slice(0, 60);
  }
  if (Number.isInteger(value.battery) && value.battery >= 0 && value.battery <= 100) info.battery = value.battery;
  if (Array.isArray(value.problems)) info.problems = Object.keys(PROBLEMS).filter((code) => value.problems.includes(code));
  return JSON.stringify(info);
}
const cleanHwid = (value) => (/^[a-f0-9]{64}$/.test(value || '') ? value : null);
const ownerText = (value) => (value === undefined || value === '' ? '' : text(value, 'nama santri', 60));

function saveIdentity(device, body) {
  const info = cleanInfo(body.info);
  if (info) db.prepare('UPDATE devices SET info = ? WHERE id = ?').run(info, device.id);
  const hwid = cleanHwid(body.hwid);
  if (hwid && !device.hwid && !db.prepare('SELECT 1 FROM devices WHERE hwid = ?').get(hwid)) {
    db.prepare('UPDATE devices SET hwid = ? WHERE id = ?').run(hwid, device.id);
  }
}

/** HP yang sudah pernah terdaftar kembali ke kartu lamanya: riwayat dan aturannya tetap. */
function registerDevice(body) {
  const name = text(body.name, 'nama HP', 60);
  const owner = ownerText(body.owner);
  const rules = JSON.stringify(cleanRules(body.rules ?? {}));
  const hwid = cleanHwid(body.hwid);
  const info = cleanInfo(body.info);
  const token = newToken();
  const tokenHash = sha256(token).toString('hex');
  const old = hwid && db.prepare('SELECT * FROM devices WHERE hwid = ?').get(hwid);
  if (old) {
    db.prepare(`UPDATE devices SET token_hash = ?, info = COALESCE(?, info), owner = ?, paused_until = NULL,
                pause_cmd = NULL, offline_alerted = 0 WHERE id = ?`).run(tokenHash, info, owner || old.owner, old.id);
    addStatus(old.id, 'HP disambungkan lagi');
    return { id: old.id, token, existing: true, name: old.name };
  }
  const result = db.prepare('INSERT INTO devices (name, token_hash, created, rules, hwid, info, owner) VALUES (?, ?, ?, ?, ?, ?, ?)')
    .run(name, tokenHash, Date.now(), rules, hwid, info, owner);
  return { id: Number(result.lastInsertRowid), token, existing: false, name };
}

function summary(row) {
  const flag = (v) => (v === null ? null : v === 1);
  return {
    id: row.id,
    name: row.name,
    className: row.class_name,
    owner: row.owner,
    info: row.info ? JSON.parse(row.info) : null,
    problems: (problemsOf(row.info) || []).map((code) => PROBLEMS[code]),
    code: row.hwid ? row.hwid.slice(0, 8).toUpperCase() : null,
    created: row.created,
    lastSeen: row.last_seen,
    // Longgarkan sesuai jeda layar mati; WorkManager Android bisa terlambat.
    online: row.last_seen !== null
      && Date.now() - row.last_seen < Math.max(20, getSettings().screenOffMinutes + 10) * 60000,
    accessibility: flag(row.accessibility),
    vpn: flag(row.vpn),
    vpnWanted: JSON.parse(row.rules).vpnEnabled,
    currentApp: row.current_app,
    location: row.location ? JSON.parse(row.location) : null,
    locating: isLocating(row),
    pausedUntil: row.paused_until > Date.now() ? row.paused_until : null,
    pauseForever: row.paused_until === FOREVER,
    pauseWaiting: row.pause_cmd !== null,
  };
}

/** Ustadz (dengan PIN) menonaktifkan sementara di HP santri. Selama itu HP tidak mengirim data apa pun. */
function savePause(device, body) {
  const now = Date.now();
  const forever = body.paused === -1;
  if (!forever && !(Number.isInteger(body.paused) && body.paused >= 1 && body.paused <= DAY)) throw bad('paused tidak valid');
  db.prepare(`UPDATE devices SET last_seen = ?, paused_until = ?, offline_alerted = 0, current_app = '',
              accessibility = ?, vpn = NULL WHERE id = ?`)
    .run(now, forever ? FOREVER : now + body.paused, body.accessibility === true ? 1 : 0, device.id);
  if (!(device.paused_until > now)) {
    const span = forever ? 'sampai diaktifkan lagi' : `selama ${Math.ceil(body.paused / 60000)} menit`;
    addStatus(device.id, `Dinonaktifkan sementara (${span})`);
    raiseAlerts([`${device.name}: pengawasan DINONAKTIFKAN SEMENTARA ${span}.`], device.id);
  }
  const { screenOnMinutes, screenOffMinutes } = getSettings();
  // Pesan tetap dikirim (HP hanya menampilkan notifikasi). Rekaman suara menunggu di sini sampai HP aktif
  // lagi, jadi umurnya diperbarui supaya tidak ikut terbuang setelah 1 jam.
  db.prepare("UPDATE messages SET created = ? WHERE device_id = ? AND kind = 'voice'").run(now, device.id);
  // Rekaman yang masih menunggu sudah diberitahukan ke santri, jadi sudah boleh dibalas.
  if (db.prepare("SELECT 1 FROM messages WHERE device_id = ? AND kind = 'voice' AND reply = 1").get(device.id)) {
    db.prepare('UPDATE devices SET reply_until = ? WHERE id = ?').run(now + DAY, device.id);
  }
  return { serverTime: now, rules: JSON.parse(device.rules), request: null, locate: false,
    sync: { on: screenOnMinutes, off: screenOffMinutes }, pause: pauseCommand(device, body),
    messages: pendingMessages(device.id) };
}

/** Perintah nonaktif/aktif dari panel admin. Dikirim terus sampai HP menyebut nomornya. */
function pauseCommand(device, body) {
  if (device.pause_cmd === null) return null;
  if (body.cmdId === device.pause_cmd_id) {
    db.prepare('UPDATE devices SET pause_cmd = NULL WHERE id = ?').run(device.id);
    return null;
  }
  return { id: device.pause_cmd_id, ms: device.pause_cmd };
}

/** minutes: 0 = aktifkan lagi, -1 = sampai diaktifkan lagi, atau 1 sampai 1440. */
function requestPause(device, body) {
  const { minutes } = body;
  if (!(Number.isInteger(minutes) && minutes >= -1 && minutes <= 1440)) throw bad('Lama nonaktif tidak valid');
  db.prepare('UPDATE devices SET pause_cmd = ?, pause_cmd_id = ? WHERE id = ?')
    .run(minutes > 0 ? minutes * 60000 : minutes, Date.now(), device.id);
  addStatus(device.id, minutes === 0 ? 'Admin meminta diaktifkan lagi' : 'Admin meminta dinonaktifkan sementara');
  return { ok: true };
}

const addStatus = (deviceId, text) => db.prepare(
  "INSERT INTO history (device_id, type, name, time) VALUES (?, 'status', ?, ?)").run(deviceId, text, Date.now());

function saveReport(device, body) {
  if (body.paused !== undefined) return savePause(device, body);
  saveIdentity(device, body);
  const now = Date.now();
  const currentApp = typeof body.currentApp === 'string' ? body.currentApp.slice(0, 100) : '';
  let apps = device.apps;
  if (body.apps !== undefined) {
    apps = JSON.stringify(list(body.apps, 'apps', 600).map((a) => {
      if (!isObject(a)) throw bad('apps tidak valid');
      return { package: matching(a.package, PACKAGE_RE, 'nama paket'), label: text(a.label, 'label', 100) };
    }));
  }
  const events = list(body.events ?? [], 'events', 500).map((e) => {
    if (!isObject(e) || !['app', 'site', 'blocked'].includes(e.type)) throw bad('event tidak valid');
    if (!Number.isInteger(e.time)) throw bad('waktu event tidak valid');
    const name = e.type === 'site'
      ? matching(e.name, DOMAIN_RE, 'nama situs')
      : text(e.name, 'name', 100);
    // Jam HP bisa salah: jangan simpan waktu di masa depan.
    return { type: e.type, name, time: Math.min(e.time, now) };
  });

  const location = cleanLocation(body.location);
  const oldest = oldestKept();
  const insert = db.prepare('INSERT INTO history (device_id, type, name, time) VALUES (?, ?, ?, ?)');
  db.exec('BEGIN');
  try {
    db.prepare(`UPDATE devices SET last_seen = ?, accessibility = ?, vpn = ?, current_app = ?, apps = ?
                WHERE id = ?`)
      .run(now, body.accessibility === true ? 1 : 0, body.vpn === true ? 1 : 0, currentApp, apps, device.id);
    for (const e of events) {
      if (e.time >= oldest) insert.run(device.id, e.type, e.name, e.time);
    }
    db.prepare('UPDATE devices SET offline_alerted = 0 WHERE id = ?').run(device.id);
    // HP sudah menjawab permintaan "lokasi sekarang", berhasil atau tidak.
    if (body.located === true) db.prepare('UPDATE devices SET locate_at = NULL WHERE id = ?').run(device.id);
    if (location) {
      db.prepare('UPDATE devices SET location = ? WHERE id = ?').run(JSON.stringify(location), device.id);
      logLocation(device.id, location);
    }
    db.exec('COMMIT');
  } catch (error) {
    db.exec('ROLLBACK');
    throw error;
  }
  const messages = [];
  if (device.paused_until) {
    db.prepare('UPDATE devices SET paused_until = NULL WHERE id = ?').run(device.id);
    addStatus(device.id, 'Pengawasan aktif kembali');
    messages.push(`${device.name}: pengawasan aktif kembali.`);
  }
  if (device.offline_alerted) messages.push(`${device.name}: sudah memberi kabar lagi.`);
  if (device.accessibility === 1 && body.accessibility !== true) {
    messages.push(`${device.name}: PERLINDUNGAN DIMATIKAN (Aksesibilitas nonaktif).`);
  }
  if (device.vpn === 1 && body.vpn !== true && JSON.parse(device.rules).vpnEnabled) {
    messages.push(`${device.name}: VPN pencatat situs mati.`);
  }
  // Hanya masalah yang baru muncul, supaya tidak berulang tiap laporan.
  const before = problemsOf(device.info);
  const after = before && problemsOf(cleanInfo(body.info));
  if (after) for (const code of after) if (!before.includes(code)) messages.push(`${device.name}: ${PROBLEMS[code]}.`);
  trimHistory(device.id, getSettings().historyLimit);
  raiseAlerts(messages, device.id);
  cleanMedia();
  const request = db.prepare("SELECT id, kind FROM requests WHERE device_id = ? AND status = 'menunggu'").get(device.id);
  const { screenOnMinutes, screenOffMinutes } = getSettings();
  return { serverTime: now, rules: JSON.parse(device.rules), request: request || null,
    sync: { on: screenOnMinutes, off: screenOffMinutes }, messages: pendingMessages(device.id),
    pause: pauseCommand(device, body), must: mustOf(device), track: startTrack(device),
    locate: body.located !== true && isLocating(device) };
}

// ---------- WhatsApp (pustaka Baileys, BUKAN layanan resmi WhatsApp) ----------
// Opsional: kalau paketnya tidak dipasang, server tetap jalan tanpa WhatsApp.
const WA_DIR = path.join(path.dirname(DB_PATH), 'wa-auth'); // berisi kunci login WhatsApp: rahasiakan
const wa = { sock: null, status: 'terputus', code: '', number: '', delay: 3000, timer: null };

/** "0812-3456 789" jadi "628123456789". */
function cleanNumber(value) {
  const digits = String(value).replace(/[\s()+.-]/g, '').replace(/^0/, '62');
  if (!/^\d{8,15}$/.test(digits)) throw bad(`Nomor WhatsApp tidak valid: ${String(value).slice(0, 30)}`);
  return digits;
}

function cleanNumbers(value) {
  if (typeof value !== 'string') throw bad('Nomor WhatsApp tidak valid');
  const numbers = [...new Set(value.split(/[,;\n]+/).filter((v) => v.trim()).map(cleanNumber))];
  if (numbers.length > 10) throw bad('Maksimal 10 nomor WhatsApp');
  return numbers.join(',');
}

const waLibrary = () => import('baileys').catch(() => null);

function waStop() {
  clearTimeout(wa.timer);
  const sock = wa.sock;
  wa.sock = null;
  try { sock?.end(undefined); } catch {}
}

function waForget() {
  waStop();
  fs.rmSync(WA_DIR, { recursive: true, force: true });
  Object.assign(wa, { status: 'terputus', code: '', number: '' });
}

/** number diisi = minta kode tautan baru. Hasil: kode 8 huruf, atau kosong. */
async function waStart(number = '') {
  const lib = await waLibrary();
  if (!lib) throw bad('Paket WhatsApp belum terpasang. Jalankan "npm install" di folder server.');
  waStop();
  const { state, saveCreds } = await lib.useMultiFileAuthState(WA_DIR);
  const { default: pino } = await import('pino');
  const sock = lib.makeWASocket({ auth: state, logger: pino({ level: 'silent' }), markOnlineOnConnect: false,
    syncFullHistory: false, shouldSyncHistoryMessage: () => false });
  wa.sock = sock;
  wa.status = 'menyambung';
  sock.ev.on('creds.update', saveCreds);
  let asked = false;
  return new Promise((resolve) => {
    setTimeout(() => resolve(wa.code), 30000).unref();
    sock.ev.on('connection.update', async ({ connection, lastDisconnect, qr }) => {
      if (wa.sock !== sock) return;
      if (qr && number && !asked && !state.creds.registered) {
        asked = true;
        try {
          wa.code = await sock.requestPairingCode(number);
          wa.status = 'menunggu kode';
        } catch (error) {
          console.error('WhatsApp:', error.message);
          wa.status = 'gagal meminta kode';
        }
        resolve(wa.code);
      }
      if (connection === 'open') {
        Object.assign(wa, { status: 'tersambung', code: '', delay: 3000,
          number: (sock.user?.id || '').split(/[:@]/)[0] });
        resolve('');
      }
      if (connection === 'close') {
        wa.sock = null;
        if (lastDisconnect?.error?.output?.statusCode === lib.DisconnectReason.loggedOut) {
          waForget();
        } else if (state.creds.registered || state.creds.account) {
          // Sudah pernah tertaut: sambung lagi, makin lama makin jarang.
          wa.status = 'menyambung';
          wa.timer = setTimeout(() => waStart().catch(() => {}), wa.delay);
          wa.timer.unref();
          wa.delay = Math.min(wa.delay * 2, 60000);
        } else {
          Object.assign(wa, { status: 'terputus', code: '' });
        }
        resolve('');
      }
    });
  });
}

async function waInfo() {
  return { installed: Boolean(await waLibrary()), status: wa.status, code: wa.code, number: wa.number };
}

async function waLink(body) {
  const number = cleanNumber(body.number ?? '');
  waForget();
  const code = await waStart(number);
  if (!code) throw bad('WhatsApp tidak memberi kode. Cek internet server, lalu coba lagi beberapa menit lagi.');
  return { code };
}

async function waLogout() {
  try { await wa.sock?.logout(); } catch {}
  waForget();
  return { ok: true };
}

/** Kirim ke semua nomor yang didaftarkan. Hasil: jumlah yang terkirim. */
async function sendWhatsApp(message) {
  const numbers = getSettings().waNumbers.split(',').filter(Boolean);
  if (wa.status !== 'tersambung' || !wa.sock) return 0;
  let sent = 0;
  for (const number of numbers) {
    try {
      await wa.sock.sendMessage(`${number}@s.whatsapp.net`, { text: message });
      sent++;
    } catch (error) {
      console.error('WhatsApp gagal:', error.message);
    }
    await new Promise((r) => setTimeout(r, 1000));
  }
  return sent;
}

async function waTest() {
  if (wa.status !== 'tersambung') throw bad('WhatsApp belum tersambung');
  if (!getSettings().waNumbers) throw bad('Isi dulu nomor penerima, lalu Simpan');
  const sent = await sendWhatsApp('Percobaan Pengawasan Santri. Kalau pesan ini sampai, notifikasi WhatsApp sudah benar.' + webLink(''));
  if (!sent) throw bad('Gagal mengirim');
  return { sent };
}

// Pernah ditautkan sebelumnya: sambungkan lagi saat server menyala.
if (fs.existsSync(path.join(WA_DIR, 'creds.json'))) waStart().catch((error) => console.error('WhatsApp:', error.message));

// ---------- Panel admin web ----------
// Fungsi ini TIDAK jalan di server: isinya dikirim apa adanya ke browser.
// Semua data dimasukkan sebagai teks (bukan HTML), jadi nama aplikasi/HP tidak bisa menyisipkan skrip.
function webApp() {
  const root = document.getElementById('app');
  const toasts = document.getElementById('toasts');
  const DAYS = ['Sen', 'Sel', 'Rab', 'Kam', 'Jum', 'Sab', 'Ahd'];
  const TYPES = { app: 'Buka', site: 'Situs', blocked: 'DIBLOKIR', media: 'Layar', location: 'Lokasi', status: 'Status' };
  const STATUS = { menunggu: 'Menunggu santri', selesai: 'Diterima', ditolak: 'Ditolak santri', gagal: 'Gagal', kedaluwarsa: 'Tidak dijawab' };
  let blobs = []; // gambar/video yang sedang tampil
  let token = sessionStorage.getItem('token') || '';
  let view = 0; // supaya jawaban yang telat tidak menimpa layar lain
  let timer = null;
  let saving = Promise.resolve(); // antrean simpan, supaya urutannya tidak tertukar
  let knownAlert = null; // peringatan terakhir yang sudah dilihat di sesi ini

  function el(tag, props, ...children) {
    const node = Object.assign(document.createElement(tag), props || {});
    node.append(...children.flat(Infinity).filter((c) => c !== null && c !== undefined && c !== false));
    return node;
  }
  /** Semua simbol memakai SVG. Gambarnya tetap, bukan dari data. */
  const ICONS = {
    back: '<path d="M15 5l-7 7 7 7"/>',
    bell: '<path d="M6 17V11a6 6 0 0 1 12 0v6l2 2H4zM10 21h4"/>',
    menu: '<path d="M4 6h16M4 12h16M4 18h16"/>',
    close: '<path d="M5 5l14 14M19 5L5 19"/>',
    link: '<path d="M10 14a4 4 0 0 0 6 0l4-4a4 4 0 0 0-6-6l-1.5 1.5M14 10a4 4 0 0 0-6 0l-4 4a4 4 0 0 0 6 6l1.5-1.5"/>',
    dots: '<path d="M5 12h.01M12 12h.01M19 12h.01"/>',
    plus: '<path d="M12 5v14M5 12h14"/>',
    minus: '<path d="M5 12h14"/>',
    map: '<path d="M12 21s7-6.5 7-12a7 7 0 0 0-14 0c0 5.5 7 12 7 12z"/><path d="M12 9h.01"/>',
  };
  function icon(name) {
    const box = el('span', { className: 'icon' });
    box.innerHTML = '<svg viewBox="0 0 24 24" aria-hidden="true" fill="none" stroke="currentColor" stroke-width="3" '
      + 'stroke-linecap="round" stroke-linejoin="round">' + ICONS[name] + '</svg>';
    return box;
  }
  const button = (label, onclick, className) => el('button', { type: 'button', onclick, className: className || '' }, label);
  // Semua bagian awalnya tertutup, dan hanya satu yang terbuka. Yang terakhir dibuka diingat.
  let openPanel = '';
  function panel(title, color, ...children) {
    const section = el('section', { className: 'panel ' + color + (openPanel === title ? ' open' : '') });
    const head = button(title, () => {
      const open = !section.classList.contains('open');
      root.querySelectorAll('.panel.open').forEach((other) => {
        other.classList.remove('open');
        other.querySelector('.head').setAttribute('aria-expanded', 'false');
      });
      section.classList.toggle('open', open);
      openPanel = open ? title : '';
      head.setAttribute('aria-expanded', String(open));
      // Bagian di atasnya baru tertutup: jangan sampai judul ini terlempar ke luar layar.
      if (open && head.getBoundingClientRect().top < 0) section.scrollIntoView();
    }, 'head');
    head.setAttribute('aria-expanded', String(openPanel === title));
    section.append(el('h2', { className: color }, head), el('div', { className: 'inner' }, children));
    return section;
  }
  /** Kotak pembungkus berjudul yang selalu terbuka. */
  const group = (title, color, ...children) => el('section', { className: 'panel fixed ' + color },
    el('h2', { className: color }, title), el('div', { className: 'inner' }, children));
  /** Kotak kecil di dalam bagian: satu untuk filter, satu untuk tombol, jadi barisnya terpisah. */
  const tools = (label, kind, ...children) => el('div', { className: 'tools ' + kind },
    el('span', { className: 'tools-name' }, label), children);
  const filters = (...children) => tools('Cari & filter', 'filter', ...children);
  const actions = (...children) => tools('Tombol', 'act', el('div', { className: 'line' }, children));
  /** Yang perlu dibenahi di HP santri, misalnya lokasi dimatikan. */
  const problemText = (d) => (d.online && d.problems.length
    ? el('span', { className: 'small problem' }, el('b', {}, 'Perlu dibenahi: '), d.problems.join('; ')) : null);
  const no = (number) => el('b', { className: 'no' }, String(number));
  /** Nomor urut yang berlanjut antar halaman (10 per halaman). */
  const numberAt = (page, index) => no((page - 1) * 10 + index + 1);

  /** Pengganti confirm() dan prompt(). typed diisi = tombol baru aktif setelah teks itu diketik. */
  function popup({ title, message, ok = 'Ya', tone = 'red', typed = '' }) {
    return new Promise((resolve) => {
      const overlay = el('div', { className: 'overlay' });
      const close = (value) => { overlay.remove(); resolve(value); };
      const yes = button(ok, () => close(true), tone);
      const input = typed ? el('input', { placeholder: 'Ketik ' + typed, autocomplete: 'off' }) : null;
      if (input) {
        yes.disabled = true;
        input.oninput = () => { yes.disabled = input.value.trim().toLowerCase() !== typed.trim().toLowerCase(); };
      }
      overlay.onclick = (event) => { if (event.target === overlay) close(false); };
      overlay.append(el('div', { className: 'dialog', role: 'dialog' },
        el('h2', {}, title),
        el('p', {}, message),
        typed ? el('p', {}, 'Untuk melanjutkan, ketik: ', el('b', { className: 'confirm-name' }, typed)) : null,
        input,
        el('div', { className: 'actions' }, button('Batal', () => close(false), 'purple'), yes)));
      document.body.append(overlay);
      (input || yes).focus();
    });
  }

  const field = (label, input) => el('label', { className: 'field' }, el('span', {}, label), input);
  const empty = (text) => el('p', { className: 'empty' }, text);
  const time = (ms) => new Date(ms).toLocaleString('id-ID', { dateStyle: 'short', timeStyle: 'short' });

  /** Semua pemberitahuan muncul di kanan atas. key sama = pesan lama diganti. */
  function toast(text, tone = 'good', key = '') {
    if (key) [...toasts.children].filter((t) => t.dataset.key === key).forEach((t) => t.remove());
    const box = el('div', { className: 'toast ' + tone }, text);
    box.dataset.key = key;
    box.onclick = () => box.remove();
    toasts.append(box);
    while (toasts.children.length > 4) toasts.firstChild.remove();
    setTimeout(() => box.remove(), tone === 'bad' ? 8000 : 4500);
  }

  /** Nomor halaman saja. Selalu tampil, walau hanya 1 halaman. */
  function pager(page, pages, go) {
    const span = 9;
    const start = Math.max(1, Math.min(page - 4, pages - span + 1));
    const numbers = [];
    for (let n = start; n <= Math.min(pages, start + span - 1); n++) numbers.push(n);
    if (numbers[0] > 1) numbers.unshift(1, ...(numbers[0] > 2 ? [null] : []));
    const last = numbers[numbers.length - 1];
    if (last < pages) numbers.push(...(last < pages - 1 ? [null] : []), pages);
    return el('nav', { className: 'pager' }, numbers.map((n) => (typeof n === 'number'
      ? button(String(n), () => { if (n !== page) go(n); }, n === page ? 'num on' : 'num')
      : icon('dots'))));
  }

  /** Daftar dengan nomor halaman menempel di atas dan di bawahnya. */
  /** Kartu bayangan berkilau, selama data belum ada. */
  const skeletons = (count = 3) => Array.from({ length: count }, () => el('div', { className: 'skeleton' }, el('i'), el('i'), el('i')));
  const loadingBox = (...children) => {
    const box = el('div', { className: 'rows loading' }, children);
    box.setAttribute('role', 'status');
    box.setAttribute('aria-label', 'Memuat');
    return box;
  };
  /** Tiga titik memantul, untuk tombol dan peta. */
  const dots = () => {
    const box = el('span', { className: 'dots' }, el('i'), el('i'), el('i'));
    box.setAttribute('role', 'status');
    box.setAttribute('aria-label', 'Memuat');
    return box;
  };

  /** busy() dipanggil saat admin meminta data lain (halaman, cari, filter), failed() kalau gagal. */
  function paged() {
    const top = el('div');
    const bottom = el('div');
    const list = el('div', { className: 'rows' });
    const bar = el('div', { className: 'loadbar' });
    const note = el('p', { className: 'keep', hidden: true });
    const node = el('div', { className: 'paged' }, bar, note, top, list, bottom);
    let ready = false;
    const busy = () => node.classList.add('busy');
    list.replaceChildren(loadingBox(...skeletons()));
    return {
      node,
      busy,
      /** Keterangan kapan isi daftar ini dihapus otomatis, di atas nomor halaman. */
      keep(text) { note.textContent = text; note.hidden = !text; },
      failed() {
        node.classList.remove('busy');
        if (!ready) list.replaceChildren(empty('Belum bisa memuat data.'));
      },
      show(page, pages, items, emptyText, pick) {
        const go = (n) => { busy(); pick(n); };
        ready = true;
        node.classList.remove('busy');
        list.replaceChildren(...(items.length ? items : [empty(emptyText)]));
        top.replaceChildren(pager(page, pages, go));
        bottom.replaceChildren(pager(page, pages, go));
      },
    };
  }

  /** Kotak centang per baris dan tombol hapus melayang. Dipakai riwayat dan peringatan. */
  function picker(label, onDelete) {
    const picked = new Set();
    let ids = [];
    let boxes = [];
    const fab = button(label, onDelete, 'pink fab');
    const draw = () => {
      fab.textContent = label + ' (' + picked.size + ')';
      fab.hidden = !picked.size;
    };
    draw();
    return {
      picked,
      button: fab,
      clear() { picked.clear(); draw(); },
      toggleAll() {
        const on = ids.some((id) => !picked.has(id));
        ids.forEach((id) => (on ? picked.add(id) : picked.delete(id)));
        boxes.forEach((b) => { b.checked = on; });
        draw();
      },
      /** Buat kotak centang untuk baris yang sedang tampil. */
      show(shown) {
        ids = shown;
        boxes = ids.map((id) => {
          const box = el('input', { type: 'checkbox', checked: picked.has(id), className: 'pick' });
          box.onchange = () => { if (box.checked) picked.add(id); else picked.delete(id); draw(); };
          return box;
        });
        return boxes;
      },
    };
  }

  /** Jalankan fungsi setelah berhenti mengetik. */
  function debounce(action) {
    let wait = null;
    return () => {
      clearTimeout(wait);
      wait = setTimeout(action, 300);
    };
  }

  /** Logo: perisai bercentang. Gambar tetap, bukan dari data. */
  function mascot() {
    const box = el('div', { className: 'mascot' });
    box.innerHTML = '<svg viewBox="0 0 100 100" aria-hidden="true"><defs>'
      + '<linearGradient id="lg-gold" x1="0" y1="0" x2="0" y2="1"><stop offset="0" stop-color="#fff1a1"/><stop offset=".45" stop-color="#ffd12e"/><stop offset="1" stop-color="#ff9a2b"/></linearGradient>'
      + '<linearGradient id="lg-gloss" x1="0" y1="0" x2="0" y2="1"><stop offset="0" stop-color="#fff" stop-opacity=".85"/><stop offset="1" stop-color="#fff" stop-opacity=".12"/></linearGradient>'
      + '<linearGradient id="lg-green" x1="0" y1="0" x2="0" y2="1"><stop offset="0" stop-color="#a8f59a"/><stop offset="1" stop-color="#2fbf62"/></linearGradient>'
      + '<clipPath id="lg-clip"><path d="M50 7 89 21.5v26.5c0 25-17 39.5-39 47.5C28 87.5 11 73 11 48V21.5Z"/></clipPath></defs>'
      + '<path d="M50 7 89 21.5v26.5c0 25-17 39.5-39 47.5C28 87.5 11 73 11 48V21.5Z" fill="url(#lg-gold)"/>'
      + '<path d="M50 7 89 21.5v26.5c0 25-17 39.5-39 47.5Z" fill="#d96a00" opacity=".16"/>'
      + '<path d="M50 15.5 81 27v21c0 20-13 32-31 39C32 80 19 68 19 48V27Z" fill="none" stroke="#fff" stroke-opacity=".55" stroke-width="2"/>'
      + '<path d="M20.5 28 50 17 79.5 28v9C58 34 36 41 20.5 57Z" fill="url(#lg-gloss)"/>'
      + '<path d="M25 63c2 5 5 9 9 12" fill="none" stroke="#fff" stroke-opacity=".8" stroke-width="3.5" stroke-linecap="round"/>'
      + '<g clip-path="url(#lg-clip)"><path class="sheen" d="M-40 100-10 0H8L-22 100Z" fill="#fff" opacity=".6"/></g>'
      + '<path d="M50 7 89 21.5v26.5c0 25-17 39.5-39 47.5C28 87.5 11 73 11 48V21.5Z" fill="none" stroke="#141414" stroke-width="6" stroke-linejoin="round"/>'
      + '<path d="M32 51 45 64 69 37" fill="none" stroke="#141414" stroke-width="19" stroke-linecap="round" stroke-linejoin="round"/>'
      + '<path d="M32 51 45 64 69 37" fill="none" stroke="url(#lg-green)" stroke-width="10" stroke-linecap="round" stroke-linejoin="round"/>'
      + '<path d="M32.500 48.500 45 61 68 35.500" fill="none" stroke="#fff" stroke-opacity=".75" stroke-width="2.5" stroke-linecap="round" stroke-linejoin="round"/></svg>';
    return box;
  }

  function newView() {
    clearInterval(timer);
    blobs.forEach((url) => URL.revokeObjectURL(url));
    blobs = [];
    document.querySelectorAll('.overlay').forEach((o) => o.remove());
    stopMyPlace();
    window.scrollTo(0, 0);
    return ++view;
  }

  async function api(method, url, body) {
    let res;
    try {
      res = await fetch(url, {
        method,
        headers: token ? { Authorization: 'Bearer ' + token } : {},
        body: body === undefined ? undefined : JSON.stringify(body),
      });
    } catch {
      throw new Error('Tidak bisa menghubungi server');
    }
    const data = await res.json().catch(() => ({}));
    if (res.status === 401 && url !== '/api/login' && url !== '/api/setup') {
      showLogin('Sesi habis, masuk lagi');
      throw new Error('Sesi habis');
    }
    if (!res.ok) throw new Error(data.error || 'Gagal (' + res.status + ')');
    return data;
  }

  const failed = (message) => [empty(message), button('Kembali', () => showList(), 'purple')];

  function status(d) {
    if (d.pauseForever) return ['Dinonaktifkan sampai diaktifkan lagi', 'warn'];
    if (d.pausedUntil) return ['Dinonaktifkan sementara sampai ' + time(d.pausedUntil), 'warn'];
    if (d.lastSeen === null) return ['Belum pernah lapor', 'bad'];
    if (!d.online) return ['Offline sejak ' + time(d.lastSeen), 'bad'];
    if (!d.accessibility) return ['Online, PERLINDUNGAN MATI', 'bad'];
    if (d.vpnWanted && !d.vpn) return ['Online, VPN MATI', 'warn'];
    return ['Online, terlindungi', 'good'];
  }
  const badge = (d) => {
    const [text, tone] = status(d);
    return el('span', { className: 'badge tiny ' + tone }, text);
  };

  /** Akses pertama: buat ID dan password. Setelah itu: form masuk biasa. */
  async function showLogin(message) {
    const mine = newView();
    token = '';
    knownAlert = null;
    sessionStorage.removeItem('token');
    let info;
    root.replaceChildren(el('div', { className: 'center' }, mascot(), dots()));
    try {
      info = await api('GET', '/api/setup');
    } catch (e) {
      root.replaceChildren(empty(e.message), button('Coba lagi', () => showLogin()));
      return;
    }
    if (mine !== view) return;
    if (message) toast(message, 'bad', 'login');

    const username = el('input', { name: 'username', autocomplete: 'username', required: true });
    const password = el('input', { type: 'password', required: true,
      autocomplete: info.needed ? 'new-password' : 'current-password' });
    const repeat = el('input', { type: 'password', autocomplete: 'new-password', required: true });
    const code = el('input', { autocomplete: 'off', required: true });
    const label = info.needed ? 'Buat akun' : 'Masuk';
    const submit = el('button', { type: 'submit', className: 'wide' }, label);
    const form = el('form', { className: 'login' },
      mascot(),
      el('h1', {}, info.needed ? 'Buat akun admin' : 'Pengawasan Santri'),
      el('p', {}, info.needed
        ? 'Ini pertama kali. Buat ID dan password, lalu simpan baik-baik.'
        : 'Halo Ustadz! Silakan masuk dulu.'),
      field('ID', username),
      field(info.needed ? 'Password (minimal 8 karakter)' : 'Password', password),
      info.needed ? field('Ulangi password', repeat) : null,
      info.needed && info.needCode ? field('Kode (isi file kode.txt di server)', code) : null,
      submit);
    form.onsubmit = async (event) => {
      event.preventDefault();
      if (info.needed && password.value !== repeat.value) {
        toast('Password tidak sama', 'bad', 'login');
        return;
      }
      submit.disabled = true;
      submit.replaceChildren(dots());
      try {
        const data = { username: username.value, password: password.value };
        if (info.needed) data.code = code.value.trim();
        token = (await api('POST', info.needed ? '/api/setup' : '/api/login', data)).token;
        sessionStorage.setItem('token', token);
        openHome();
      } catch (e) {
        submit.disabled = false;
        submit.replaceChildren(label);
        toast(e.message, 'bad', 'login');
      }
    };
    root.replaceChildren(form);
    username.focus();
  }

  function showList() {
    const mine = newView();
    let page = 1;
    let ticket = 0;
    const bell = button([icon('bell'), 'Peringatan'], () => showAlerts(), 'yellow mini');
    const chat = button('Pesan', () => showInbox(), 'green');
    const stats = el('div', { className: 'stats' }, skeletons());
    const search = el('input', { type: 'search', placeholder: 'Cari santri, nama HP, merek, kelas, status...' });
    const list = paged();
    root.replaceChildren(
      el('header', {}, mascot(), el('h1', {}, 'Daftar HP'), bell),
      el('nav', { className: 'actions' },
        button('Pengaturan', () => showSettings(), 'blue'),
        chat,
        button('Keluar', async () => {
          await api('POST', '/api/logout').catch(() => {});
          showLogin();
        }, 'purple')),
      group('Ringkasan', 'yellow', stats,
        button([icon('map'), 'Lihat semua letak HP di peta'], () => showAllPhones(), 'blue wide gap')),
      group('HP santri', 'blue', filters(search), list.node));

    async function load() {
      const mineTicket = ++ticket;
      try {
        const [data, alerts] = await Promise.all([
          api('GET', '/api/devices?' + new URLSearchParams({ page: String(page), q: search.value.trim() })),
          api('GET', '/api/alerts?page=1'),
        ]);
        if (mine !== view || mineTicket !== ticket) return;
        page = data.page;

        stats.replaceChildren(...[[data.stats.total, 'Total HP', 'yellow'], [data.stats.safe, 'Aman', 'green'],
          [data.stats.total - data.stats.safe, 'Perlu dicek', 'pink']].map(([n, label, color]) =>
          el('div', { className: 'stat ' + color }, el('b', {}, String(n)), el('span', {}, label))));

        list.show(data.page, data.pages, data.devices.map((d, i) => el('button',
          { type: 'button', className: 'card', onclick: () => showDevice(d.id) },
          el('span', { className: 'title-row spread' }, numberAt(data.page, i), el('strong', {}, d.name), badge(d)),
          d.owner ? el('span', {}, 'Santri: ', el('b', {}, d.owner)) : null,
          phoneText(d) ? el('span', { className: 'small' }, phoneText(d)) : null,
          problemText(d),
          d.className ? el('span', { className: 'badge tiny info' }, d.className) : null,
          el('span', { className: 'small' }, d.online && d.currentApp ? 'Sedang membuka: ' + d.currentApp : 'Ketuk untuk mengatur'))),
        data.stats.total ? 'Tidak ada HP yang cocok.' : 'Belum ada HP. Sambungkan dari menu ustadz di HP santri.',
        (n) => { page = n; load(); });

        bell.replaceChildren(icon('bell'), 'Peringatan (' + alerts.total + ')');
        chat.textContent = data.unanswered ? 'Pesan (' + data.unanswered + ')' : 'Pesan';
        // Peringatan yang baru datang langsung muncul di kanan atas.
        if (knownAlert !== null) {
          alerts.alerts.filter((a) => a.id > knownAlert).slice(0, 3).reverse().forEach((a) => toast(a.message, 'bad'));
        }
        knownAlert = alerts.lastId;
      } catch (e) {
        if (mineTicket !== ticket) return;
        list.failed();
        if (mine === view) toast(e.message, 'bad', 'list');
      }
    }
    search.oninput = debounce(() => { page = 1; list.busy(); load(); });
    load();
    timer = setInterval(load, 30000);
  }

  /** Pesan dari semua santri, dipisah belum dan sudah dijawab. Dijawab langsung di bawah pesannya. */
  function showInbox() {
    const mine = newView();
    let page = 1;
    let status = 'belum';
    let open = 0; // pesan yang sedang dijawab
    let ticket = 0;
    const list = paged();
    const choose = (value) => () => { status = value; page = 1; open = 0; list.busy(); load(); };
    const waiting = button('Belum dijawab', choose('belum'));
    const done = button('Sudah dijawab', choose('sudah'));
    root.replaceChildren(
      button([icon('back'), 'Daftar HP'], () => showList(), 'purple'),
      el('header', {}, mascot(), el('h1', {}, 'Pesan')),
      el('div', { className: 'tabs' }, waiting, done),
      group('Pesan santri', 'green', list.node));

    let data = null;
    function draw() {
      waiting.textContent = 'Belum dijawab (' + data.pending + ')';
      done.textContent = 'Sudah dijawab (' + data.answered + ')';
      waiting.className = status === 'belum' ? 'pink' : '';
      done.className = status === 'sudah' ? 'pink' : '';
      list.keep('Dihapus otomatis setelah ' + data.keepDays + ' hari.');
      list.show(data.page, data.pages, data.messages.map((m, i) => el('div', { className: 'phone-message' },
        el('div', { className: 'row start' },
          numberAt(data.page, i),
          el('span', { className: 'grow' },
            el('small', {}, m.name + (m.owner ? ' (' + m.owner + ')' : '') + ', ' + time(m.time)),
            m.text,
            m.answered ? el('small', {}, 'Dijawab ' + time(m.answered) + ': ' + m.answer) : null)),
        el('div', { className: 'actions' },
          button(open === m.id ? 'Tutup' : m.answered ? 'Jawab lagi' : 'Jawab',
            () => { open = open === m.id ? 0 : m.id; draw(); }, 'blue mini'),
          button('Hapus', async () => {
            if (!await popup({ title: 'Hapus pesan?', ok: 'Hapus', message: m.text })) return;
            api('DELETE', '/api/replies/' + m.id).then(load, (e) => toast(e.message, 'bad', 'message'));
          }, 'pink mini')),
        open === m.id ? composer({ id: m.deviceId }, false, () => { open = 0; load(); }) : null)),
      status === 'belum' ? 'Tidak ada pesan yang menunggu jawaban.' : 'Belum ada pesan yang dijawab.',
      (n) => { page = n; open = 0; load(); });
    }
    async function load() {
      const mineTicket = ++ticket;
      try {
        const next = await api('GET', '/api/inbox?status=' + status + '&page=' + page);
        if (mine !== view || mineTicket !== ticket) return;
        data = next;
        page = data.page;
        draw();
      } catch (e) {
        if (mineTicket !== ticket) return;
        list.failed();
        if (mine === view) toast(e.message, 'bad', 'message');
      }
    }
    load();
    // Jangan menggambar ulang saat sedang menjawab, supaya ketikan dan rekaman tidak hilang.
    timer = setInterval(() => { if (!open) load(); }, 10000);
  }

  function showAlerts() {
    const mine = newView();
    let page = 1;
    const search = el('input', { type: 'search', placeholder: 'Cari peringatan...' });
    const list = paged();
    const picks = picker('Hapus yang dicentang', () => remove(false));
    async function remove(all) {
      if (!await popup(all
        ? { title: 'Hapus SEMUA peringatan?', typed: 'HAPUS', ok: 'Hapus semua',
          message: 'Semua peringatan dari semua HP dihapus permanen, termasuk yang tidak sedang tampil.' }
        : { title: 'Hapus yang dicentang?', message: picks.picked.size + ' peringatan akan dihapus.', ok: 'Hapus' })) return;
      try {
        const done = await api('POST', '/api/alerts/delete', all ? { all: true } : { ids: [...picks.picked] });
        toast(done.count + ' peringatan dihapus.', 'good', 'alerts');
        picks.clear();
        load();
      } catch (e) {
        toast(e.message, 'bad', 'alerts');
      }
    }
    root.replaceChildren(
      button([icon('back'), 'Daftar HP'], () => showList(), 'purple'),
      el('header', {}, mascot(), el('h1', {}, 'Peringatan')),
      group('Semua peringatan', 'yellow', filters(search),
        actions(button('Centang semua', picks.toggleAll, 'purple'), button('Hapus SEMUA', () => remove(true), 'pink')),
        list.node),
      picks.button);

    async function load() {
      try {
        const data = await api('GET', '/api/alerts?' + new URLSearchParams({ page: String(page), q: search.value.trim() }));
        if (mine !== view) return;
        page = data.page;
        knownAlert = data.lastId;
        const boxes = picks.show(data.alerts.map((a) => a.id));
        list.keep('Dihapus otomatis setelah ' + data.keepDays + ' hari.');
        list.show(data.page, data.pages, data.alerts.map((a, i) => el('div', { className: 'row start' },
          numberAt(data.page, i), boxes[i], el('span', { className: 'grow' }, el('small', {}, time(a.time)), a.message))), 'Belum ada peringatan.',
        (n) => { page = n; load(); });
      } catch (e) {
        list.failed();
        if (mine === view) toast(e.message, 'bad', 'alerts');
      }
    }
    search.oninput = debounce(() => { page = 1; picks.clear(); list.busy(); load(); });
    load();
  }

  async function showSettings() {
    const mine = newView();
    let saved;
    root.replaceChildren(button([icon('back'), 'Daftar HP'], () => showList(), 'purple'), loadingBox(...skeletons(4)));
    try {
      saved = await api('GET', '/api/settings');
    } catch (e) {
      root.replaceChildren(...failed(e.message));
      return;
    }
    if (mine !== view) return;

    const gmail = el('input', { type: 'email', value: saved.gmail, placeholder: 'pondok@gmail.com' });
    const appPassword = el('input', { type: 'password', autocomplete: 'new-password',
      placeholder: saved.hasPassword ? 'Tersimpan. Kosongkan kalau tidak diganti' : '16 huruf dari Google' });
    const emailTo = el('input', { type: 'email', value: saved.emailTo, placeholder: 'Kosong = sama dengan Gmail di atas' });
    const minutes = el('input', { type: 'number', min: 20, max: 1440, value: saved.offlineMinutes });
    const webUrl = el('input', { type: 'url', value: saved.webUrl ?? location.origin, placeholder: 'https://pondok.example.com' });
    const limit = el('input', { type: 'number', min: 100, max: 20000, value: saved.historyLimit });
    const choose = (values, current, unit = ' menit') => {
      const select = el('select', {}, values.map((v) => el('option', { value: v }, v + unit)));
      select.value = String(current);
      return select;
    };
    const keep = choose([7, 14, 30], saved.keepDays, ' hari');
    const onMinutes = choose([1, 2, 3, 5], saved.screenOnMinutes);
    const offMinutes = choose([15, 30, 60], saved.screenOffMinutes);
    const numbers = el('textarea', { rows: 3, value: saved.waNumbers.split(',').filter(Boolean).join('\n'),
      placeholder: '081234567890\n628987654321' });

    /** test: 'email' atau 'wa' = kirim percobaan setelah tersimpan. */
    async function save(test) {
      const days = Number(keep.value);
      if (days < saved.keepDays && !await popup({ title: 'Hapus data lama?', ok: 'Ya, hapus',
        message: 'Riwayat, lokasi, peringatan, dan balasan yang lebih dari ' + days
          + ' hari di semua HP langsung dihapus. Tidak bisa dibatalkan.' })) return;
      try {
        await api('PUT', '/api/settings', { gmail: gmail.value, appPassword: appPassword.value,
          emailTo: emailTo.value, offlineMinutes: Number(minutes.value), historyLimit: Number(limit.value), keepDays: days,
          screenOnMinutes: Number(onMinutes.value), screenOffMinutes: Number(offMinutes.value),
          waNumbers: numbers.value, webUrl: webUrl.value });
        saved.keepDays = days;
        appPassword.value = '';
        if (!test) {
          toast('Tersimpan.', 'good', 'settings');
          return;
        }
        toast('Tersimpan. Mengirim percobaan...', 'info', 'settings');
        try {
          await api('POST', test === 'wa' ? '/api/wa/test' : '/api/settings/test');
          toast(test === 'wa' ? 'WhatsApp percobaan terkirim.' : 'Email percobaan terkirim. Cek kotak masuk dan folder Spam.', 'good', 'settings');
        } catch (e) {
          toast('Tersimpan, tetapi percobaan gagal: ' + e.message, 'bad', 'settings');
        }
      } catch (e) {
        toast(e.message, 'bad', 'settings');
      }
    }

    root.replaceChildren(
      button([icon('back'), 'Daftar HP'], () => showList(), 'purple'),
      el('header', {}, mascot(), el('h1', {}, 'Pengaturan')),
      group('Pengaturan umum', 'blue',
        panel('Batas waktu', 'yellow', field('Anggap bermasalah kalau tidak ada kabar (menit)', minutes)),
        panel('Jeda kirim data (untuk semua HP)', 'green', field('Saat layar menyala', onMinutes),
          field('Saat layar mati', offMinutes),
          el('p', { className: 'small' }, 'Berlaku setelah HP melapor sekali lagi. Makin lama makin hemat baterai, '
            + 'tetapi aturan, pesan, dan permintaan juga makin lama sampai. Saat layar mati Android bisa menunda lebih lama.')),
        panel('Hapus data lama otomatis', 'orange', field('Simpan data selama', keep),
          field('Maksimal catatan riwayat per HP (yang paling lama dibuang)', limit),
          el('p', { className: 'small' }, 'Berlaku untuk riwayat, lokasi, peringatan, dan balasan. '
            + 'Screenshot, video, dan foto selalu dihapus setelah 24 jam.')),
        panel('Email (opsional)', 'blue',
          el('p', { className: 'small' }, 'Pakai "Sandi aplikasi" Google, BUKAN password Gmail biasa. Buat di '
            + 'myaccount.google.com/apppasswords (Verifikasi 2 Langkah harus aktif). Kosongkan Gmail untuk mematikan email.'),
          field('Gmail pengirim', gmail),
          field('Sandi aplikasi', appPassword),
          field('Email tujuan (opsional)', emailTo)),
        panel('Link web di pesan', 'purple', field('Alamat web', webUrl),
          el('p', { className: 'small' }, 'Ditautkan di setiap pesan email dan WhatsApp, supaya bisa langsung dicek. '
            + 'Yang membuka tetap harus masuk dulu. Kosongkan kalau tidak mau memakai link.')),
        whatsappPanel(numbers),
        actions(button('Simpan', () => save(), 'green'), button('Simpan & coba email', () => save('email'), 'blue'),
          button('Simpan & coba WA', () => save('wa'), 'yellow'))),
      passwordPanel());
  }

  function whatsappPanel(numbers) {
    const mine = view;
    const own = el('input', { inputMode: 'tel', placeholder: 'Nomor WhatsApp pengirim, contoh 0812...' });
    const state = el('p', {});
    const code = el('p', { className: 'pair' });
    const show = (info) => {
      state.textContent = !info.installed ? 'Paket WhatsApp belum terpasang di server (jalankan "npm install").'
        : 'Status: ' + info.status + (info.number ? ' (' + info.number + ')' : '');
      code.textContent = info.code ? 'Kode tautan: ' + info.code : '';
    };
    const fail = (e) => toast(e.message, 'bad', 'wa');
    const load = () => api('GET', '/api/wa').then((info) => { if (mine === view) show(info); }, fail);
    load();
    timer = setInterval(load, 5000);
    const link = button('Ambil kode tautan', async () => {
      link.disabled = true;
      toast('Meminta kode ke WhatsApp...', 'info', 'wa');
      try {
        await api('POST', '/api/wa/link', { number: own.value });
        toast('Kode muncul di bawah.', 'good', 'wa');
      } catch (e) {
        fail(e);
      }
      link.disabled = false;
      load();
    }, 'blue wide');

    return panel('WhatsApp (opsional)', 'green',
      el('p', { className: 'small' }, 'Memakai Baileys, bukan layanan resmi WhatsApp: nomor pengirim BISA diblokir WhatsApp. '
        + 'Sebaiknya pakai nomor khusus, bukan nomor pribadi.'),
      field('Nomor penerima peringatan (satu per baris, maksimal 10)', numbers),
      state, code,
      field('Tautkan nomor pengirim', own),
      link,
      el('p', { className: 'small' }, 'Di HP pengirim: WhatsApp > Perangkat tertaut > Tautkan perangkat > '
        + 'Tautkan dengan nomor telepon, lalu ketik kodenya.'),
      button('Putuskan WhatsApp', async () => {
          if (!await popup({ title: 'Putuskan WhatsApp?', message: 'Peringatan tidak lagi dikirim ke WhatsApp.' })) return;
          api('POST', '/api/wa/logout').then(load, fail);
        }, 'pink wide'));
  }

  function passwordPanel() {
    const old = el('input', { type: 'password', autocomplete: 'current-password' });
    const next = el('input', { type: 'password', autocomplete: 'new-password' });
    const repeat = el('input', { type: 'password', autocomplete: 'new-password' });
    return panel('Ganti password', 'pink',
      field('Password lama', old), field('Password baru (minimal 8 karakter)', next),
      field('Ulangi password baru', repeat),
      button('Ganti password', async () => {
        if (next.value !== repeat.value) {
          toast('Password baru tidak sama', 'bad', 'password');
          return;
        }
        try {
          await api('POST', '/api/password', { oldPassword: old.value, newPassword: next.value });
          old.value = next.value = repeat.value = '';
          toast('Password diganti. Nyalakan lagi notifikasi di HP ustadz.', 'good', 'password');
        } catch (e) {
          toast(e.message, 'bad', 'password');
        }
      }, 'wide'));
  }

  async function showDevice(id, tab = 'rules') {
    const mine = newView();
    root.replaceChildren(button([icon('back'), 'Daftar HP'], () => showList(), 'purple'), loadingBox(...skeletons(4)));
    let device;
    let historyTotal;
    try {
      await saving;
      [device, historyTotal] = await Promise.all([
        api('GET', '/api/devices/' + id),
        api('GET', '/api/devices/' + id + '/history?page=1').then((r) => r.total),
      ]);
    } catch (e) {
      if (mine === view) root.replaceChildren(...failed(e.message));
      return;
    }
    if (mine !== view) return;

    const body = el('div');
    const rulesTab = button('Aturan', () => open('rules'), 'tab');
    const historyTab = button('Riwayat (' + historyTotal + ')', () => open('history'), 'tab');
    const liveTab = button('Layar & Lokasi', () => open('live'), 'tab');
    const otherTab = button('Lainnya', () => open('other'), 'tab');
    function open(name) {
      tab = name;
      clearInterval(timer);
      rulesTab.classList.toggle('on', name === 'rules');
      historyTab.classList.toggle('on', name === 'history');
      liveTab.classList.toggle('on', name === 'live');
      otherTab.classList.toggle('on', name === 'other');
      body.replaceChildren(name === 'rules' ? rulesForm(device)
        : name === 'history' ? historyView(device, mine)
          : name === 'live' ? liveView(device, mine) : otherView(device));
    }

    root.replaceChildren(
      el('nav', { className: 'actions' }, button([icon('back'), 'Daftar HP'], () => showList(), 'purple'),
        button('Segarkan', () => showDevice(id, tab), 'blue')),
      el('div', { className: 'hero' },
        el('div', { className: 'title-row' }, el('h1', {}, device.name), badge(device)),
        device.owner ? el('p', {}, 'Santri: ', el('b', {}, device.owner)) : null,
        phoneText(device) ? el('p', { className: 'small' }, phoneText(device)) : null,
        problemText(device),
        device.currentApp ? el('p', { className: 'small' }, 'Terakhir membuka: ' + device.currentApp) : null),
      el('div', { className: 'tabs' }, rulesTab, historyTab, liveTab, otherTab),
      body);
    open(tab);
  }

  /** Hapus baru bisa setelah nama HP diketik, supaya tidak salah hapus. */
  async function askDelete(device) {
    if (!await popup({ title: 'Hapus HP ini?', ok: 'Ya, hapus', typed: device.name,
      message: 'Riwayat, screenshot, dan aturannya ikut terhapus. Tidak bisa dibatalkan.' })) return;
    try {
      await api('DELETE', '/api/devices/' + device.id);
      showList();
      toast('HP dihapus.');
    } catch (e) {
      toast(e.message, 'bad', 'delete');
    }
  }

  /** "Samsung SM-A125F, Android 13, baterai 80%" */
  function phoneText(d) {
    const i = d.info || {};
    return [[i.brand, i.model].filter(Boolean).join(' '), i.android ? 'Android ' + i.android : '',
      i.battery !== undefined ? 'baterai ' + i.battery + '%' : ''].filter(Boolean).join(', ');
  }

  function identityPanel(device) {
    const i = device.info || {};
    const name = el('input', { value: device.name, maxLength: 60 });
    const owner = el('input', { value: device.owner, maxLength: 60, placeholder: 'Contoh: Ahmad Fauzi' });
    const facts = [['Merek', i.brand], ['Model', i.model], ['Nama di Pengaturan HP', i.deviceName],
      ['Versi Android', i.android], ['Baterai', i.battery === undefined ? '' : i.battery + '%'], ['Versi aplikasi', i.app],
      ['Kode HP', device.code], ['Terdaftar sejak', time(device.created)]].filter((f) => f[1]);
    return panel('Identitas HP', 'blue',
      facts.map(([label, value]) => el('p', { className: 'small' }, label + ': ', el('b', {}, value))),
      i.model ? null : el('p', { className: 'small' }, 'Merek dan model muncul setelah HP santri memakai APK terbaru.'),
      field('Nama santri', owner),
      field('Nama HP', name),
      button('Simpan identitas', async () => {
        try {
          await api('PUT', '/api/devices/' + device.id + '/identity', { name: name.value, owner: owner.value.trim() });
          toast('Identitas disimpan.', 'good', 'identity');
          showDevice(device.id, 'other');
        } catch (e) {
          toast(e.message, 'bad', 'identity');
        }
      }, 'green wide'));
  }

  /** Nonaktif sementara, kelas & salin aturan, dan hapus HP. */
  function otherView(device) {
    const send = async (minutes, label) => {
      if (minutes && !await popup({ title: 'Nonaktifkan ' + device.name + '?', ok: 'Nonaktifkan',
        message: 'Blokir dan pengiriman data berhenti ' + label + '.' })) return;
      try {
        await api('POST', '/api/devices/' + device.id + '/pause', { minutes });
        toast('Perintah terkirim. Berlaku saat HP santri melapor.', 'info', 'pause');
        showDevice(device.id, 'other');
      } catch (e) {
        toast(e.message, 'bad', 'pause');
      }
    };
    const choices = [[30, '30 menit'], [60, '1 jam'], [180, '3 jam'], [720, '12 jam']];
    return el('div', {},
      panel('Nonaktifkan sementara', 'pink',
        el('p', {}, status(device)[0]),
        device.pauseWaiting ? el('p', { className: 'small' }, 'Menunggu HP santri menerima perintah...') : null,
        button('Sampai diaktifkan lagi', () => send(-1, 'sampai diaktifkan lagi'), 'pink wide gap'),
        el('div', { className: 'actions' }, choices.map(([minutes, label]) =>
          button(label, () => send(minutes, 'selama ' + label), 'purple'))),
        button('Aktifkan lagi', () => send(0), 'green wide')),
      identityPanel(device),
      classPanel(device),
      button('Hapus HP ini', () => askDelete(device), 'red wide last'));
  }

  const mapUrl = (lat, lng) => 'https://www.google.com/maps?q=' + encodeURIComponent(lat + ',' + lng);
  function mapLink(lat, lng) {
    return el('a', { className: 'link', target: '_blank', rel: 'noreferrer',
      href: mapUrl(lat, lng) }, icon('link'), 'Buka di Google Maps');
  }

  // ---------- Peta (Leaflet + OpenStreetMap) ----------
  let leaflet = null;
  function loadLeaflet() {
    const add = (tag, props) => new Promise((done, fail) => {
      document.head.append(el(tag, { ...props, crossOrigin: 'anonymous', onload: done,
        onerror: () => fail(new Error('Peta tidak bisa dimuat. Cek internet.')) }));
    });
    const from = 'https://unpkg.com/leaflet@1.9.4/dist/';
    leaflet = leaflet || Promise.all([
      add('link', { rel: 'stylesheet', href: from + 'leaflet.css', integrity: 'sha256-p4NxAoJBhIIN+hmNHrzRCf9tD/miZyoHS5obTRR9BMY=' }),
      add('script', { src: from + 'leaflet.js', integrity: 'sha256-20nQCchB9co0qIjJZRGuk2/Z9VM+kNiyxNV1lvTlZBo=' }),
    ]).catch((e) => { leaflet = null; throw e; });
    return leaflet;
  }

  // Lokasi admin sendiri: hanya dipakai di browser ini, tidak dikirim ke server.
  let myWatch = null;
  let myPlace = null;
  const placeListeners = new Set();
  function stopMyPlace() {
    if (myWatch !== null) navigator.geolocation.clearWatch(myWatch);
    myWatch = myPlace = null;
    placeListeners.forEach((listener) => listener());
  }
  function toggleMyPlace() {
    if (myWatch !== null) { stopMyPlace(); return; }
    if (!navigator.geolocation || !window.isSecureContext) {
      toast('Lokasimu hanya bisa dipakai kalau panel dibuka lewat https.', 'bad', 'me');
      return;
    }
    toast('Mencari lokasimu...', 'info', 'me');
    myWatch = navigator.geolocation.watchPosition((p) => {
      myPlace = { lat: p.coords.latitude, lng: p.coords.longitude };
      placeListeners.forEach((listener) => listener());
    }, (e) => {
      if (e.code !== 1 && myPlace) return; // sinyal hilang sebentar: pakai posisi terakhir
      stopMyPlace();
      toast(e.code === 1 ? 'Izin lokasi ditolak di browser.' : 'Lokasimu belum ditemukan. Coba lagi.', 'bad', 'me');
    }, { enableHighAccuracy: true });
    placeListeners.forEach((listener) => listener());
  }

  const meters = (a, b) => 111320 * Math.hypot(a.lat - b.lat, (a.lng - b.lng) * Math.cos(a.lat * Math.PI / 180));
  const distance = (m) => (m < 1000 ? Math.round(m) + ' m' : (m / 1000).toFixed(1) + ' km');

  /** Peta dengan tanda HP dan (kalau dinyalakan) tanda admin. points: [{ id, title, lat, lng, accuracy, time }] */
  function createMap(big) {
    const area = el('div', { className: 'map' }, el('div', { className: 'center' }, dots()));
    const info = el('p', { className: 'map-info' });
    const menu = el('div', { className: 'map-menu' });
    const node = el('div', { className: 'map-wrap' }, area, info, menu);
    let level = ''; // menu yang terbuka: '' (tertutup), main, me, atau list
    let listPage = 1;
    let wantMe = false; // pindah ke lokasi admin begitu ditemukan
    const marks = new Map();
    let points = [];
    let map = null;
    let follow = true; // berhenti mengikuti setelah peta digeser sendiri

    const pin = (color) => window.L.divIcon({ className: 'pin', iconSize: [34, 34], iconAnchor: [17, 33],
      html: '<svg viewBox="0 0 24 24"><path d="M12 23s8-7.5 8-14a8 8 0 0 0-16 0c0 6.5 8 14 8 14z" fill="' + color
        + '" stroke="#141414" stroke-width="2"/><circle cx="12" cy="9" r="3" fill="#141414"/></svg>' });
    function fit() {
      const all = [...points, ...(myPlace ? [myPlace] : [])].map((p) => [p.lat, p.lng]);
      if (!map || !follow || !all.length || !area.clientWidth) return;
      map.invalidateSize();
      map.fitBounds(all, { padding: [45, 45], maxZoom: 16, animate: false });
    }
    function mark(key, place, color, label) {
      const text = el('span', {}, el('b', {}, label), place.time ? el('span', {}, time(place.time)) : null);
      const old = marks.get(key);
      if (old) {
        old.setLatLng([place.lat, place.lng]).setTooltipContent(text);
        return;
      }
      marks.set(key, window.L.marker([place.lat, place.lng], { icon: pin(color) }).addTo(map)
        // Kalau HP-nya banyak, keterangan baru muncul saat tandanya disentuh supaya tidak bertumpuk.
        .bindTooltip(text, { permanent: points.length <= 15, direction: 'top', offset: [0, -32], className: 'pin-label' }));
    }
    function draw() {
      drawMenu();
      info.textContent = myPlace && points.length === 1 ? 'Jarak ke HP: ' + distance(meters(myPlace, points[0])) : '';
      if (!map) return;
      const keep = new Set(points.map((p) => p.id));
      if (myPlace) keep.add('me');
      for (const [key, marker] of marks) if (!keep.has(key)) { marker.remove(); marks.delete(key); }
      points.forEach((p) => mark(p.id, p, '#ff6b6b', p.title));
      if (myPlace) mark('me', myPlace, '#7cc6fe', 'Kamu');
      if (wantMe && myPlace) goMe(); else fit();
    }

    function goTo(place) {
      if (!map) return;
      follow = false;
      map.setView([place.lat, place.lng], 17, { animate: false }); // animasi yang belum selesai bisa menarik peta kembali
    }
    function goMe() {
      wantMe = !myPlace;
      if (myPlace) { goTo(myPlace); return; }
      if (myWatch === null) toggleMyPlace();
      if (myWatch === null) wantMe = false; // lokasi tidak bisa dipakai
    }

    /** Satu tombol kecil di pojok kiri bawah; tombol lain muncul bertingkat di atasnya. */
    function drawMenu() {
      const open = (next) => () => { level = next; drawMenu(); };
      const small = (label, action, color) => button(label, action, color + ' mini');
      const back = small([icon('back'), 'Kembali'], open('main'), 'orange');
      const items = {
        main: () => [
          big ? small('Daftar HP', open('list'), 'yellow') : points[0] && mapLink(points[0].lat, points[0].lng),
          small(big ? 'Semua HP' : 'Ke lokasi HP', () => { follow = true; wantMe = false; fit(); }, 'green'),
          small('Lokasi saya', open('me'), 'blue')],
        me: () => [
          small(myWatch === null ? 'Tampilkan lokasi saya' : 'Sembunyikan lokasi saya', toggleMyPlace, 'purple'),
          small('Ke lokasi saya', goMe, 'green'), back],
        list: () => {
          // 3 per halaman supaya tidak perlu digulung.
          const pages = Math.max(1, Math.ceil(points.length / 3));
          listPage = Math.min(listPage, pages);
          const from = (listPage - 1) * 3;
          return [
            ...points.slice(from, from + 3).map((p, i) => el('div', { className: 'phone' },
              small([el('b', {}, from + i + 1 + '. ' + p.title), el('small', {}, time(p.time) + (p.online ? '' : ', offline'))],
                () => goTo(p), 'yellow'),
              mapLink(p.lat, p.lng))),
            points.length ? pager(listPage, pages, (n) => { listPage = n; drawMenu(); })
              : small('Belum ada HP yang mengirim lokasi', open('main'), 'yellow'),
            back];
        },
      };
      const toggle = button(icon(level ? 'close' : 'menu'), open(level ? '' : 'main'), 'square ' + (level ? 'pink' : 'yellow'));
      toggle.setAttribute('aria-label', level ? 'Tutup menu peta' : 'Menu peta');
      menu.replaceChildren(...(level ? items[level]().filter(Boolean) : []), toggle);
    }
    const listener = () => {
      if (node.isConnected) draw(); else placeListeners.delete(listener);
    };
    placeListeners.add(listener);
    draw();
    loadLeaflet().then(() => {
      area.textContent = '';
      map = window.L.map(area, { zoomControl: false }).setView([-2.5, 118], 4);
      map.attributionControl.setPrefix('Leaflet');
      map.addControl(window.L.control.zoom({ zoomInText: icon('plus').innerHTML, zoomOutText: icon('minus').innerHTML,
        zoomInTitle: 'Perbesar', zoomOutTitle: 'Perkecil' }));
      window.L.tileLayer('https://tile.openstreetmap.org/{z}/{x}/{y}.png', { maxZoom: 19,
        attribution: '&copy; OpenStreetMap', referrerPolicy: 'strict-origin-when-cross-origin' }).addTo(map);
      map.on('dragstart', () => { follow = false; });
      new ResizeObserver(fit).observe(area); // bagian yang tertutup baru punya ukuran setelah dibuka
      draw();
    }, (e) => { area.textContent = e.message; });
    return { node, show(next) { points = next; draw(); } };
  }

  /** Semua HP dalam satu peta, diperbarui tiap 10 detik selama popup terbuka. */
  function showAllPhones() {
    const map = createMap(true);
    const overlay = el('div', { className: 'overlay' });
    let repeat = null;
    const close = button(icon('close'), () => { clearInterval(repeat); overlay.remove(); stopMyPlace(); }, 'pink square');
    close.setAttribute('aria-label', 'Tutup');
    overlay.append(el('div', { className: 'dialog full', role: 'dialog' },
      el('header', {}, el('h2', {}, 'Letak semua HP'), close), map.node));
    document.body.append(overlay);
    async function load() {
      if (!overlay.isConnected) { clearInterval(repeat); return; }
      try {
        const { devices } = await api('GET', '/api/locations');
        const title = (d) => (d.owner ? d.owner + ' - ' : '') + d.name;
        map.show(devices.map((d) => ({ id: d.id, title: title(d), online: d.online, ...d.location })));
      } catch (e) {
        toast(e.message, 'bad', 'map');
      }
    }
    load();
    repeat = setInterval(load, 10000);
  }

  /** Kirim bel, teks yang dibacakan, atau rekaman suara ke HP santri. */
  function composer(device, everyone, done) {
    const input = el('textarea', { maxLength: 300, rows: 3, placeholder: 'Contoh: Ahmad, segera ke masjid' });
    const player = el('audio', { controls: true, hidden: true });
    const base = '/api/devices/' + device.id;
    const toEveryone = el('input', { type: 'checkbox' });
    const allowReply = el('input', { type: 'checkbox' });
    const mustReply = el('input', { type: 'checkbox' });
    mustReply.onchange = () => { if (mustReply.checked) allowReply.checked = true; };
    allowReply.onchange = () => { if (!allowReply.checked) mustReply.checked = false; };
    const volume = el('input', { type: 'range', min: 0, max: 100, step: 10, value: 60 });
    const volumeText = el('b', {}, '60%');
    volume.oninput = () => {
      const silent = volume.value === '0';
      volumeText.textContent = silent ? 'tanpa suara' : volume.value + '%';
      bellButton.disabled = record.disabled = sendVoice.disabled = silent;
      textButton.textContent = silent ? 'Kirim tanpa suara' : 'Kirim sebagai suara';
    };
    const tick = (box, label) => el('label', { className: 'check' }, box, el('span', {}, label));
    const sent = (result) => toast('Terkirim' + (result && result.count !== undefined ? ' ke ' + result.count + ' HP' : '')
      + '. Sampai saat HP santri mengambilnya.', 'info', 'message');
    const fail = (e) => toast(e.message, 'bad', 'message');
    const sure = async () => !toEveryone.checked || popup({ title: 'Kirim ke SEMUA HP?', ok: 'Kirim', tone: 'green',
      message: 'Pesan akan dikirim ke semua HP santri.' });
    const send = async (body) => {
      if (!await sure()) return;
      api('POST', toEveryone.checked ? '/api/broadcast' : base + '/messages', { ...body, reply: allowReply.checked, must: mustReply.checked, volume: Number(volume.value) })
        .then((result) => { input.value = ''; sent(toEveryone.checked ? result : null); done(); }, fail);
    };

    let recorder = null;
    let voice = null;
    const sendVoice = button('Kirim rekaman', async () => {
      if (!await sure()) return;
      try {
        const url = '/api/devices/' + (toEveryone.checked ? 'all' : device.id) + '/voice?volume=' + volume.value
          + (mustReply.checked ? '&reply=1&must=1' : allowReply.checked ? '&reply=1' : '');
        const res = await fetch(url, { method: 'POST', headers: { Authorization: 'Bearer ' + token }, body: voice });
        const result = await res.json();
        if (!res.ok) throw new Error(result.error || 'Gagal mengirim');
        voice = null;
        player.hidden = sendVoice.hidden = true;
        sent(toEveryone.checked ? result : null);
        done();
      } catch (e) {
        fail(e);
      }
    }, 'green wide');
    sendVoice.hidden = true;

    const record = button('Mulai rekam suara', async () => {
      if (recorder) { recorder.stop(); return; }
      try {
        const stream = await navigator.mediaDevices.getUserMedia({ audio: true });
        const chunks = [];
        const current = new MediaRecorder(stream);
        const stop = setTimeout(() => current.state === 'recording' && current.stop(), 30000);
        current.ondataavailable = (e) => chunks.push(e.data);
        current.onstop = () => {
          clearTimeout(stop);
          stream.getTracks().forEach((t) => t.stop());
          recorder = null;
          record.textContent = 'Rekam ulang';
          voice = new Blob(chunks, { type: current.mimeType });
          const url = URL.createObjectURL(voice);
          blobs.push(url);
          player.src = url;
          player.hidden = sendVoice.hidden = false;
        };
        current.start();
        recorder = current;
        record.textContent = 'Selesai merekam (maksimal 30 detik)';
      } catch {
        fail(new Error('Mikrofon tidak bisa dipakai. Panel harus dibuka lewat https dan izin mikrofon disetujui.'));
      }
    }, 'pink wide');

    const bellButton = button('Bunyikan bel', () => send({ kind: 'bell' }), 'yellow wide gap');
    const textButton = button('Kirim sebagai suara', () => (input.value.trim() ? send({ kind: 'text', text: input.value.trim() })
      : toast('Tulis pesannya dulu', 'bad', 'message')), 'blue wide');
    return el('div', {},
      everyone ? tick(toEveryone, 'Kirim ke semua HP') : null,
      tick(allowReply, 'Santri boleh membalas'),
      tick(mustReply, 'Wajib dibalas'),
      el('p', { className: 'small' }, 'Wajib dibalas: HP tidak bisa dipakai sampai santri membalas. Telepon, SMS, dan darurat tetap bisa.'),
      el('label', { className: 'field' }, el('span', {}, 'Keras suara di HP santri: ', volumeText), volume),
      bellButton,
      field('Teks pesan', input),
      textButton,
      record, player, sendVoice);
  }

  /** Bagian pesan di halaman satu HP: kirim, dan daftar pesan dari santri itu. */
  function messagePanel(device) {
    const base = '/api/devices/' + device.id;
    const mustBox = el('div');
    const fail = (e) => toast(e.message, 'bad', 'message');
    let page = 1;
    const list = paged();
    async function load() {
      try {
        const data = await api('GET', base + '/replies?page=' + page);
        page = data.page;
        list.keep('Dihapus otomatis setelah ' + data.keepDays + ' hari.');
        mustBox.replaceChildren(...(data.must ? [
          el('p', {}, el('b', {}, 'HP terkunci, menunggu balasan: '), data.must.text),
          button('Buka kunci tanpa balasan', () => api('DELETE', base + '/must').then(() => {
            toast('Kunci dibuka saat HP santri melapor.', 'info', 'message');
            load();
          }, fail), 'green wide gap')] : []));
        list.show(data.page, data.pages, data.replies.map((r, i) => el('div', { className: 'row' },
          numberAt(data.page, i),
          el('span', { className: 'grow' }, el('small', {}, (r.kind === 'message' ? 'Pesan, ' : 'Balasan, ') + time(r.time)), r.text),
          button('Hapus', async () => {
            if (!await popup({ title: r.kind === 'message' ? 'Hapus pesan?' : 'Hapus balasan?', ok: 'Hapus', message: r.text })) return;
            api('DELETE', '/api/replies/' + r.id).then(load, fail);
          }, 'pink mini'))), 'Belum ada pesan atau balasan.', (n) => { page = n; load(); });
      } catch (e) {
        list.failed();
        fail(e);
      }
    }

    const node = el('div', {},
      panel('Kirim pesan ke HP santri', 'orange', composer(device, true, () => {})),
      panel('Pesan dari santri', 'blue', mustBox, list.node));
    return { node, load };
  }

  function liveView(device, mine) {
    let page = 1;
    let locating = 0; // waktu lokasi sebelum diminta, 0 = tidak sedang menunggu
    const spotBox = el('div');
    const map = createMap(false);
    const trackText = el('p', { className: 'small' });
    const trackButton = button('', () => track(!tracking), 'orange wide');
    let tracking = false;
    const list = paged();
    const viewer = el('div', { className: 'viewer' });
    const base = '/api/devices/' + device.id;

    function drawSpot(spot) {
      spotBox.replaceChildren(...(spot
        ? [el('p', {}, spot.lat.toFixed(5) + ', ' + spot.lng.toFixed(5)),
          el('p', { className: 'small' }, 'Akurasi sekitar ' + spot.accuracy + ' m, pada ' + time(spot.time)),
          mapLink(spot.lat, spot.lng)]
        : [el('p', {}, 'Belum ada lokasi. Cek izin lokasi di HP santri.')]));
      map.show(spot ? [{ id: device.id, title: device.owner || device.name, ...spot }] : []);
    }

    function drawTrack(place) {
      tracking = place.trackLeft > 0 || place.trackWaiting;
      trackButton.textContent = tracking ? 'Hentikan pelacakan langsung' : 'Lacak langsung 10 menit (tiap 10 detik)';
      trackText.textContent = place.trackLeft > 0
        ? 'Pelacakan langsung berjalan, sisa ' + Math.ceil(place.trackLeft / 60000) + ' menit.'
        : place.trackWaiting ? 'Menunggu HP menerima perintah: sekitar 1 menit kalau layarnya menyala, bisa 15 menit atau lebih kalau layarnya mati.' : '';
    }

    async function track(on) {
      try {
        drawTrack(await api('POST', base + '/track', { on }));
        if (on && device.pausedUntil) toast('HP ini sedang dinonaktifkan, jadi tidak mengirim lokasi. Aktifkan lagi dulu.', 'bad', 'locate');
      } catch (e) {
        toast(e.message, 'bad', 'locate');
      }
    }

    /** Lokasi terbaru dan keadaan pelacakan. */
    async function loadPlace() {
      try {
        const place = await api('GET', base + '/place');
        if (mine !== view) return;
        drawTrack(place);
        if (JSON.stringify(place.location) !== JSON.stringify(device.location)) drawSpot(place.location);
        if (locating && !place.locating) {
          const updated = place.location && place.location.time > (device.location?.time || 0);
          toast(updated ? 'Lokasi diperbarui.' : 'HP sudah menjawab, tetapi tidak ada posisi baru.', updated ? 'good' : 'bad', 'locate');
          locating = 0;
        } else if (locating && Date.now() - locating > 10 * 60000) {
          locating = 0;
          toast('HP tidak menjawab permintaan lokasi.', 'bad', 'locate');
        }
        device.location = place.location;
      } catch (e) {
        if (mine === view) toast(e.message, 'bad', 'live');
      }
    }

    async function locate() {
      try {
        await api('POST', base + '/locate', {});
        locating = Date.now();
        toast('Meminta lokasi baru. Sekitar 1 menit kalau layar HP menyala.', 'info', 'locate');
      } catch (e) {
        toast(e.message, 'bad', 'locate');
      }
    }

    async function ask(kind) {
      try {
        await api('POST', base + '/requests', { kind });
        toast('Terkirim. Diproses sekitar 1 menit kalau layar HP santri menyala.', 'info', 'ask');
        page = 1;
        load();
      } catch (e) {
        toast(e.message, 'bad', 'ask');
      }
    }

    async function show(item) {
      viewer.replaceChildren(el('div', { className: 'center' }, dots()));
      try {
        const res = await fetch('/api/requests/' + item.id + '/file', { headers: { Authorization: 'Bearer ' + token } });
        if (!res.ok) throw new Error('File tidak ada atau sudah dihapus');
        const url = URL.createObjectURL(await res.blob());
        blobs.push(url);
        viewer.replaceChildren(item.kind !== 'video'
          ? el('img', { src: url, alt: 'Gambar' })
          : el('video', { src: url, controls: true, autoplay: true, muted: true, playsInline: true }));
        viewer.scrollIntoView({ behavior: 'smooth' });
      } catch (e) {
        viewer.replaceChildren();
        toast(e.message, 'bad', 'file');
      }
    }

    async function remove(item) {
      if (!await popup({ title: 'Hapus hasil ini?', ok: 'Hapus', message: 'Permintaan beserta filenya dihapus.' })) return;
      try {
        await api('DELETE', '/api/requests/' + item.id);
        viewer.replaceChildren();
        toast('Dihapus.', 'good', 'file');
        load();
      } catch (e) {
        toast(e.message, 'bad', 'file');
      }
    }

    async function load() {
      try {
        const data = await api('GET', base + '/requests?page=' + page);
        if (mine !== view) return;
        list.keep('Dihapus otomatis setelah 24 jam.');
        page = data.page;
        list.show(data.page, data.pages, data.requests.map((r, i) => el('div', { className: 'row' },
          numberAt(data.page, i),
          el('span', { className: 'grow' }, el('small', {}, time(r.created)),
            ({ shot: 'Screenshot', video: 'Video layar', photo: 'Foto salah sandi' })[r.kind] + ': ' + STATUS[r.status]),
          el('span', { className: 'buttons' },
            r.status === 'selesai' ? button('Lihat', () => show(r), 'blue mini') : null,
            button(r.status === 'menunggu' ? 'Batalkan' : 'Hapus', () => remove(r), 'pink mini')))),
        'Belum ada permintaan.', (n) => { page = n; load(); });
      } catch (e) {
        list.failed();
        if (mine === view) toast(e.message, 'bad', 'live');
      }
    }
    const messages = messagePanel(device);
    drawSpot(device.location);
    load();
    messages.load();
    loadPlace();
    let turn = 0;
    timer = setInterval(() => {
      if (tracking || locating || turn % 2) loadPlace(); // tiap 5 detik saat dilacak, selain itu 10 detik
      if (turn++ % 2) { load(); messages.load(); }
    }, 5000);

    return el('div', {},
      panel('Lokasi', 'yellow', map.node, spotBox, trackText,
        button('Perbarui lokasi sekarang', locate, 'green wide'), trackButton),
      panel('Layar', 'blue',
        el('p', { className: 'small' }, 'Santri harus mengizinkan (screenshot bisa diizinkan untuk selanjutnya, dan bisa dicabut santri). '
          + 'Video 15 detik tanpa suara. Foto salah sandi juga muncul di sini.'),
        actions(button('Minta screenshot', () => ask('shot'), 'green'), button('Minta video', () => ask('video'), 'pink')),
        list.node),
      viewer, messages.node);
  }

  /** Riwayat dengan pencarian, filter tanggal & jenis, dan halaman. Disaring di server. */
  function historyView(device, mine) {
    let page = 1;
    let latest = 0;
    const search = el('input', { type: 'search', placeholder: 'Cari aplikasi atau situs...' });
    const from = el('input', { type: 'date' });
    const to = el('input', { type: 'date' });
    const kind = el('select', {}, el('option', { value: '' }, 'Semua jenis'),
      Object.entries(TYPES).map(([value, label]) => el('option', { value }, label)));
    const info = el('p', { className: 'small' });
    const list = paged();
    const picks = picker('Hapus yang dicentang', () => removeHistory(false));
    async function removeHistory(all) {
      if (!await popup(all
        ? { title: 'Hapus SEMUA riwayat?', typed: 'HAPUS', ok: 'Hapus semua',
          message: 'Semua riwayat ' + device.name + ' dihapus permanen, termasuk yang tidak sedang tampil.' }
        : { title: 'Hapus yang dicentang?', message: picks.picked.size + ' catatan akan dihapus.', ok: 'Hapus' })) return;
      try {
        const done = await api('POST', '/api/devices/' + device.id + '/history/delete',
          all ? { all: true } : { ids: [...picks.picked] });
        toast(done.count + ' catatan dihapus.', 'good', 'history');
        picks.clear();
        load();
      } catch (e) {
        toast(e.message, 'bad', 'history');
      }
    }

    // Tanggal dihitung menurut jam di perangkat admin.
    const dayStart = (value) => new Date(value + 'T00:00:00').getTime();

    async function load() {
      const ticket = ++latest;
      const query = new URLSearchParams({ page: String(page) });
      if (search.value.trim()) query.set('q', search.value.trim());
      if (kind.value) query.set('type', kind.value);
      if (from.value) query.set('from', String(dayStart(from.value)));
      if (to.value) query.set('to', String(dayStart(to.value) + 86400000 - 1));
      let data;
      try {
        data = await api('GET', '/api/devices/' + device.id + '/history?' + query);
      } catch (e) {
        if (ticket === latest) list.failed();
        toast(e.message, 'bad', 'history');
        return;
      }
      if (mine !== view || ticket !== latest) return;
      page = data.page;
      info.textContent = data.total + ' catatan';
      const boxes = picks.show(data.items.map((i) => i.id));
      list.keep('Dihapus otomatis setelah ' + data.keepDays + ' hari, atau kalau sudah lebih dari '
        + data.historyLimit.toLocaleString('id-ID') + ' catatan.');
      list.show(data.page, data.pages, data.items.map((i, n) => el('div', { className: 'row start' },
        numberAt(data.page, n),
        boxes[n],
        el('span', { className: 'badge ' + (i.type === 'blocked' ? 'bad' : i.type === 'site' ? 'info' : 'good') },
          TYPES[i.type] || i.type),
        el('span', {}, el('small', {}, time(i.time)),
          i.type === 'location' ? mapLink(...i.name.split(',')) : i.name))),
      'Belum ada riwayat.', (n) => { page = n; load(); });
    }

    const filter = () => { page = 1; picks.clear(); list.busy(); load(); };
    search.oninput = debounce(filter);
    from.onchange = to.onchange = kind.onchange = filter;
    load();

    return el('div', {},
      panel('Riwayat, cari & filter', 'yellow', el('div', { className: 'compact' },
        filters(search, el('div', { className: 'two' }, field('Dari tanggal', from), field('Sampai tanggal', to)), kind),
        actions(button('Reset filter', () => { search.value = from.value = to.value = kind.value = ''; filter(); }, 'purple mini'),
          button('Centang semua', picks.toggleAll, 'purple mini'),
          button('Hapus SEMUA', () => removeHistory(true), 'pink mini'))),
        info, list.node),
      picks.button);
  }

  /** Kelas HP, dan salin aturan HP ini ke HP lain. */
  function classPanel(device) {
    const input = el('input', { value: device.className, maxLength: 30, placeholder: 'Contoh: Kelas 7A' });
    const base = '/api/devices/' + device.id;

    // Lewat antrean simpan, supaya aturan terbaru sudah tersimpan sebelum disalin.
    function queue(action) {
      saving = saving.then(async () => {
        try {
          toast(await action(), 'good', 'class');
        } catch (e) {
          toast(e.message, 'bad', 'class');
        }
      });
    }
    const saveClass = async () => {
      device.className = (await api('PUT', base + '/class', { className: input.value.trim() })).className;
    };
    const apply = async (target, label) => {
      if (!await popup({ title: 'Salin aturan?', ok: 'Salin',
        message: 'Aturan ' + device.name + ' akan MENIMPA aturan ' + label + '.' })) return;
      queue(async () => {
        await saveClass();
        const { count } = await api('POST', base + '/apply', { target });
        return 'Aturan disalin ke ' + count + ' HP.';
      });
    };

    return panel('Kelas & salin aturan', 'orange',
      field('Kelas HP ini', input),
      button('Simpan kelas', () => queue(async () => { await saveClass(); return 'Kelas disimpan.'; }), 'purple wide gap'),
      el('div', { className: 'actions' },
        button('Salin ke sekelas', () => apply('class', 'semua HP di kelas ' + input.value.trim()), 'blue'),
        button('Salin ke semua HP', () => apply('all', 'SEMUA HP'), 'pink')));
  }

  /** Setiap perubahan langsung disimpan. */
  function rulesForm(device) {
    const rules = device.rules;
    rules.lockAllowedApps = rules.lockAllowedApps || [];
    const box = el('div');
    const changed = () => {
      toast('Menyimpan...', 'info', 'save');
      saving = saving.then(async () => {
        try {
          await api('PUT', '/api/devices/' + device.id + '/rules', rules);
          toast('Tersimpan. HP mengambilnya sekitar 1 menit (layar menyala).', 'good', 'save');
        } catch (e) {
          toast('BELUM tersimpan: ' + e.message, 'bad', 'save');
        }
      });
    };

    function check(label, checked, onchange) {
      const input = el('input', { type: 'checkbox', checked });
      input.onchange = () => { onchange(input.checked); changed(); };
      return el('label', { className: 'check' }, input, el('span', {}, label));
    }

    /** Kartu dengan tombol nonaktifkan/aktifkan, edit, dan hapus. */
    function itemCard(number, tone, title, detail, active, onToggle, onEdit, onDelete) {
      return el('div', { className: 'item ' + tone + (active ? '' : ' off') },
        el('div', { className: 'title-row spread' }, no(number), el('b', {}, title),
          el('span', { className: 'badge tiny ' + (active ? 'good' : '') }, active ? 'Aktif' : 'Nonaktif')),
        detail ? el('div', { className: 'small' }, detail) : null,
        el('div', { className: 'buttons' },
          button(active ? 'Nonaktifkan' : 'Aktifkan', onToggle, 'purple mini'),
          button('Edit', onEdit, 'blue mini'),
          button('Hapus', async () => {
            if (await popup({ title: 'Hapus?', message: '"' + title + '" akan dihapus.', ok: 'Hapus' })) onDelete();
          }, 'pink mini')));
    }

    // Form jadwal: untuk tambah baru, atau mengubah yang dipilih.
    let editing = null;
    const name = el('input', { placeholder: 'Ngaji, Sholat, Tidur', maxLength: 40 });
    const start = el('input', { type: 'time' });
    const end = el('input', { type: 'time' });
    const days = DAYS.map(() => el('input', { type: 'checkbox', checked: true }));
    const scheduleButton = button('Tambah jadwal', () => saveSchedule(), 'green wide');
    const scheduleCancel = button('Batal edit', () => editSchedule(null), 'purple wide');
    scheduleCancel.hidden = true;

    function editSchedule(item) {
      editing = item;
      name.value = item ? item.name : '';
      start.value = item ? item.start : '';
      end.value = item ? item.end : '';
      days.forEach((d, i) => { d.checked = item ? item.days.includes(i + 1) : true; });
      scheduleButton.textContent = item ? 'Simpan perubahan' : 'Tambah jadwal';
      scheduleCancel.hidden = !item;
      if (item) name.focus();
    }

    function saveSchedule() {
      const picked = days.map((d, i) => (d.checked ? i + 1 : 0)).filter(Boolean);
      if (!name.value.trim() || !start.value || !end.value || start.value === end.value || !picked.length) {
        toast('Isi nama, jam mulai dan selesai (tidak boleh sama), dan pilih hari.', 'bad', 'schedule');
        return;
      }
      const value = { name: name.value.trim(), start: start.value, end: end.value, days: picked,
        enabled: editing ? editing.enabled !== false : true };
      const at = editing ? rules.schedules.indexOf(editing) : -1;
      if (at >= 0) rules.schedules[at] = value;
      else rules.schedules.push(value);
      rules.utcOffsetMinutes = -new Date().getTimezoneOffset();
      editSchedule(null);
      changed();
      draw();
    }

    const scheduleCard = (s, i) => itemCard(i + 1, 'tone-blue', s.name,
      s.start + ' - ' + s.end + ' (' + s.days.map((d) => DAYS[d - 1]).join(' ') + ')',
      s.enabled !== false,
      () => { s.enabled = s.enabled === false; changed(); draw(); },
      () => editSchedule(s),
      () => { rules.schedules.splice(rules.schedules.indexOf(s), 1); editSchedule(null); changed(); draw(); });

    // Alarm: membacakan pesan pada jam tertentu.
    rules.alarms = rules.alarms || [];
    let editingAlarm = null;
    const alarmText = el('textarea', { maxLength: 300, rows: 2, placeholder: 'Contoh: Waktunya sholat subuh, ayo bangun' });
    const alarmTime = el('input', { type: 'time' });
    const alarmDays = DAYS.map(() => el('input', { type: 'checkbox', checked: true }));
    const alarmForever = el('input', { type: 'checkbox' });
    const alarmCount = el('input', { type: 'number', min: 1, max: 100, value: 5 });
    const countField = field('Dibacakan berapa kali', alarmCount);
    alarmForever.onchange = () => { countField.hidden = alarmForever.checked; };
    const alarmButton = button('Tambah alarm', () => saveAlarm(), 'green wide');
    const alarmCancel = button('Batal edit', () => editAlarm(null), 'orange wide');
    alarmCancel.hidden = true;

    function editAlarm(item) {
      editingAlarm = item;
      alarmText.value = item ? item.text : '';
      alarmTime.value = item ? item.time : '';
      alarmDays.forEach((d, i) => { d.checked = item ? item.days.includes(i + 1) : true; });
      alarmForever.checked = Boolean(item) && item.repeat === 0;
      alarmCount.value = item && item.repeat ? item.repeat : 5;
      countField.hidden = alarmForever.checked;
      alarmButton.textContent = item ? 'Simpan alarm' : 'Tambah alarm';
      alarmCancel.hidden = !item;
      if (item) alarmText.focus();
    }

    function saveAlarm() {
      const picked = alarmDays.map((d, i) => (d.checked ? i + 1 : 0)).filter(Boolean);
      const repeat = alarmForever.checked ? 0 : Number(alarmCount.value);
      if (!alarmText.value.trim() || !alarmTime.value || !picked.length) {
        toast('Isi pesan dan jam alarm, lalu pilih hari.', 'bad', 'alarm');
        return;
      }
      if (!alarmForever.checked && !(Number.isInteger(repeat) && repeat >= 1 && repeat <= 100)) {
        toast('Jumlah pembacaan harus 1 sampai 100.', 'bad', 'alarm');
        return;
      }
      const value = { text: alarmText.value.trim(), time: alarmTime.value, days: picked, repeat,
        enabled: editingAlarm ? editingAlarm.enabled !== false : true };
      const at = editingAlarm ? rules.alarms.indexOf(editingAlarm) : -1;
      if (at >= 0) rules.alarms[at] = value;
      else rules.alarms.push(value);
      rules.utcOffsetMinutes = -new Date().getTimezoneOffset();
      editAlarm(null);
      changed();
      draw();
    }

    const alarmCard = (a, i) => itemCard(i + 1, 'tone-purple', a.time + ' ' + a.text,
      (a.repeat ? 'Dibacakan ' + a.repeat + ' kali' : 'Berulang sampai dimatikan')
        + ' (' + a.days.map((d) => DAYS[d - 1]).join(' ') + ')',
      a.enabled !== false,
      () => { a.enabled = a.enabled === false; changed(); draw(); },
      () => editAlarm(a),
      () => { rules.alarms.splice(rules.alarms.indexOf(a), 1); editAlarm(null); changed(); draw(); });

    // Situs: aktif ada di blockedSites, nonaktif ada di offSites.
    rules.offSites = rules.offSites || [];
    let editingSite = null;
    const site = el('input', { placeholder: 'contoh: situs.com', inputMode: 'url' });
    const siteButton = button('Tambah situs', () => saveSite(), 'green wide');
    const siteCancel = button('Batal edit', () => editSite(null), 'purple wide');
    siteCancel.hidden = true;
    const without = (value) => {
      rules.blockedSites = rules.blockedSites.filter((x) => x !== value);
      rules.offSites = rules.offSites.filter((x) => x !== value);
    };

    function editSite(value) {
      editingSite = value;
      site.value = value || '';
      siteButton.textContent = value ? 'Simpan perubahan' : 'Tambah situs';
      siteCancel.hidden = !value;
      if (value) site.focus();
    }

    function saveSite() {
      // Kalau yang ditempel link lengkap, ambil nama situsnya saja.
      let host = '';
      try {
        const value = site.value.trim();
        host = new URL(value.includes('://') ? value : 'http://' + value).hostname.replace(/^www\./, '');
      } catch {}
      if (!/^([a-z0-9-]+\.)+[a-z0-9-]{2,63}$/.test(host)) {
        toast('Nama situs tidak valid', 'bad', 'site');
        return;
      }
      const off = editingSite !== null && rules.offSites.includes(editingSite);
      if (editingSite !== null) without(editingSite);
      without(host);
      (off ? rules.offSites : rules.blockedSites).push(host);
      editSite(null);
      changed();
      draw();
    }

    const siteCard = (value, i) => {
      const active = rules.blockedSites.includes(value);
      return itemCard(i + 1, 'tone-pink', value, null, active,
        () => { without(value); (active ? rules.offSites : rules.blockedSites).push(value); changed(); draw(); },
        () => editSite(value),
        () => { without(value); editSite(null); changed(); draw(); });
    };

    const siteSearch = el('input', { placeholder: 'Cari situs...', type: 'search' });
    const siteList = el('div');
    const drawSites = () => {
      const q = siteSearch.value.trim().toLowerCase();
      siteList.replaceChildren(...[...rules.blockedSites, ...rules.offSites].sort()
        .filter((s) => s.includes(q)).map(siteCard));
    };
    siteSearch.oninput = drawSites;

    /** Daftar centang aplikasi untuk satu aturan, dengan pencarian. */
    function appPicker(key) {
      // Yang sudah dicentang tetap ditampilkan walau sudah dicopot dari HP.
      const known = new Set(device.apps.map((a) => a.package));
      const apps = device.apps.concat(rules[key].filter((p) => !known.has(p)).map((p) => ({ package: p, label: p })));
      const search = el('input', { placeholder: 'Cari aplikasi...', type: 'search' });
      const list = el('div', { className: 'apps' });
      const redraw = () => {
        const q = search.value.toLowerCase();
        list.replaceChildren(...apps
          .filter((a) => (a.label + ' ' + a.package).toLowerCase().includes(q))
          .map((a) => check([el('b', {}, a.label), el('small', {}, a.package)], rules[key].includes(a.package), (on) => {
            rules[key] = rules[key].filter((p) => p !== a.package);
            if (on) rules[key].push(a.package);
          })));
        if (!apps.length) list.textContent = 'Daftar aplikasi belum dikirim oleh HP.';
      };
      search.oninput = redraw;
      return { search, list, redraw };
    }
    const blockedPicker = appPicker('blockedApps');
    const allowedPicker = appPicker('lockAllowedApps');

    // Cara blokir: tanpa sandi (bawaan), atau sandi angka.
    const codeBox = el('div');
    let wantCode = Boolean(rules.blockHash || rules.blockCode);
    function drawCode() {
      const active = Boolean(rules.blockHash || rules.blockCode);
      const code = el('input', { type: 'password', inputMode: 'numeric', maxLength: 8, autocomplete: 'new-password',
        placeholder: active ? 'Sudah diatur. Isi untuk mengganti' : '4 sampai 8 angka' });
      const off = () => {
        wantCode = false;
        if (active) { rules.blockHash = ''; delete rules.blockCode; changed(); }
        drawCode();
      };
      codeBox.replaceChildren(
        el('div', { className: 'actions' },
          button('Tanpa sandi', off, wantCode ? 'purple' : 'green'),
          button('Sandi angka', () => { wantCode = true; drawCode(); }, wantCode ? 'green' : 'purple')),
        el('p', { className: 'small' }, wantCode
          ? 'Aplikasi terblokir bisa dibuka 5 menit dengan sandi. Salah 2 kali: kamera depan memotret, dan santri diberi tahu di layar. Izinkan kamera di HP santri.'
          : 'Aplikasi terblokir langsung ditutup.'),
        ...(wantCode ? [
          el('p', { className: 'small' }, active ? 'Sandi aktif.' : 'Sandi BELUM diatur.'),
          field('Sandi angka', code),
          button('Simpan sandi', () => {
            if (!/^\d{4,8}$/.test(code.value)) { toast('Sandi harus 4-8 angka', 'bad', 'code'); return; }
            rules.blockCode = code.value;
            changed();
            drawCode();
          }, 'blue wide'),
        ] : []));
    }
    drawCode();

    function draw() {
      box.replaceChildren(
        panel('Perlindungan', 'yellow',
          check('Blokir Play Store & pemasang APK', rules.blockInstallers, (v) => { rules.blockInstallers = v; }),
          check('Blokir aplikasi Pengaturan', rules.blockSettings, (v) => { rules.blockSettings = v; }),
          check('Catat & blokir situs (VPN)', rules.vpnEnabled, (v) => { rules.vpnEnabled = v; })),

        panel('Cara blokir', 'green', codeBox),

        panel('Jam terkunci', 'blue',
          rules.schedules.map(scheduleCard),
          field('Nama jadwal', name),
          el('div', { className: 'two' }, field('Mulai', start), field('Selesai', end)),
          el('p', { className: 'small' }, 'Hari aktif (bertanda centang hijau):'),
          el('div', { className: 'chips' }, days.map((d, i) =>
            el('label', { className: 'chip' }, d, el('span', {}, DAYS[i])))),
          scheduleButton, scheduleCancel),

        panel('Alarm suara', 'purple',
          rules.alarms.map(alarmCard),
          field('Pesan yang dibacakan', alarmText),
          field('Jam alarm', alarmTime),
          el('p', { className: 'small' }, 'Hari alarm:'),
          el('div', { className: 'chips' }, alarmDays.map((d, i) =>
            el('label', { className: 'chip' }, d, el('span', {}, DAYS[i])))),
          el('label', { className: 'check' }, alarmForever, el('span', {}, 'Ulangi sampai dimatikan di HP santri')),
          countField,
          el('p', { className: 'small' }, 'Tetap berbunyi walau tanpa internet dan HP disenyapkan. '
            + 'Yang berulang berhenti sendiri setelah 30 menit supaya baterai tidak habis.'),
          alarmButton, alarmCancel),

        panel('Situs yang diblokir', 'pink',
          rules.blockedSites.length + rules.offSites.length ? siteSearch : null,
          siteList,
          field('Nama situs', site),
          siteButton, siteCancel),

        panel('Aplikasi yang diblokir', 'orange', blockedPicker.search, blockedPicker.list),
        panel('Boleh saat jam terkunci', 'blue',
          el('p', { className: 'small' }, "Misalnya Al-Qur'an atau kamus. Aplikasi yang diblokir tetap diblokir."),
          allowedPicker.search, allowedPicker.list));
      drawSites();
      blockedPicker.redraw();
      allowedPicker.redraw();
    }
    draw();
    return box;
  }

  // Tampilkan scrollbar hanya selama elemen itu digulung.
  const scrollTimers = new WeakMap();
  document.addEventListener('scroll', (event) => {
    const node = event.target === document ? document.documentElement : event.target;
    node.classList.add('scrolling');
    clearTimeout(scrollTimers.get(node));
    scrollTimers.set(node, setTimeout(() => node.classList.remove('scrolling'), 800));
  }, { capture: true, passive: true });

  /** Buka halaman dari link di email atau WhatsApp: #hp-12, #pesan-12, atau #peringatan. Selain itu daftar HP. */
  function openHome() {
    // Alamat lokal (localhost atau angka IP) tidak bisa dibuka orang lain, jadi tidak dipakai otomatis.
    if (location.protocol === 'https:' && !/^[0-9.]+$/.test(location.hostname) && location.hostname !== 'localhost') {
      api('POST', '/api/settings/web-url', { webUrl: location.origin }).catch(() => {});
    }
    const hash = location.hash;
    if (hash) history.replaceState(null, '', location.pathname);
    const phone = /^#hp-([0-9]{1,12})$/.exec(hash);
    const chat = /^#pesan-([0-9]{1,12})$/.exec(hash);
    if (chat) {
      openPanel = 'Pesan dari santri';
      showDevice(Number(chat[1]), 'live');
    } else if (phone) showDevice(Number(phone[1]));
    else if (hash === '#peringatan') showAlerts();
    else showList();
  }
  window.addEventListener('hashchange', () => { if (token && location.hash) openHome(); });

  if (token) openHome();
  else showLogin();
}

const CSS = `
  :root { --ink: #141414; --paper: #fff6e0; --yellow: #ffd93d; --pink: #ff8fb1; --blue: #7cc6fe;
          --green: #7ee081; --orange: #ffa552; --purple: #c9a7ff; --cream: #ffefb0; --red: #ff6b6b; --shadow: 4px 4px 0 var(--ink); }
  * { box-sizing: border-box; }
  /* Scrollbar kecil, hanya terlihat saat sedang digulung (kelas "scrolling" dipasang di webApp). */
  ::-webkit-scrollbar { width: 6px; height: 6px; } ::-webkit-scrollbar-track, ::-webkit-scrollbar-corner { background: transparent; }
  ::-webkit-scrollbar-thumb { background: transparent; border-radius: 6px; } .scrolling::-webkit-scrollbar-thumb { background: var(--ink); }
  @supports not selector(::-webkit-scrollbar) {
    * { scrollbar-width: thin; scrollbar-color: transparent transparent; } .scrolling { scrollbar-color: var(--ink) transparent; }
  }
  [hidden] { display: none !important; }
  body { margin: 0; color: var(--ink); background: var(--paper) radial-gradient(#e9d9ad 1.5px, transparent 1.5px);
         background-size: 22px 22px; font: 15px/1.5 Poppins, system-ui, sans-serif; }
  main { max-width: 760px; margin: 0 auto; padding: 16px 16px 40px; }
  h1, h2 { font-family: 'Lilita One', Poppins, sans-serif; font-weight: 400; letter-spacing: .5px; margin: 0; overflow-wrap: anywhere; }
  h1 { font-size: clamp(1.6rem, 6.5vw, 2.3rem); line-height: 1.15; }
  header { display: flex; align-items: center; gap: 12px; margin: 8px 0 16px; }
  header h1 { flex: 1; min-width: 0; }
  .mascot svg { display: block; width: 56px; height: 56px; }

  button { font: 600 15px Poppins, system-ui, sans-serif; min-height: 46px; padding: 10px 18px; color: var(--ink);
           background: var(--yellow); border: 3px solid var(--ink); border-radius: 14px; box-shadow: var(--shadow);
           cursor: pointer; transition: transform .08s, box-shadow .08s; }
  button:hover { transform: translate(-1px, -1px); box-shadow: 5px 5px 0 var(--ink); }
  button:active { transform: translate(4px, 4px); box-shadow: 0 0 0 var(--ink); }
  button:disabled { opacity: .4; cursor: default; transform: none; box-shadow: var(--shadow); }
  button:focus-visible, input:focus-visible + span { outline: 3px dashed var(--ink); outline-offset: 3px; }
  button.purple { background: var(--purple); } button.orange { background: var(--orange); }
  button.blue { background: var(--blue); } button.green { background: var(--green); }
  button.pink { background: var(--pink); }
  .icon { display: inline-flex; vertical-align: -4px; } .icon svg { width: 20px; height: 20px; } button .icon { margin-right: 6px; } button.red { background: var(--red); }
  button.wide { width: 100%; margin-top: 8px; }
  button.gap { margin-bottom: 18px; }
  button.mini { min-height: 36px; padding: 4px 12px; font-size: 13px; box-shadow: 2px 2px 0 var(--ink); flex: none; }
  button.last { margin-top: 28px; }
  .gap-top { margin-top: 14px; }
  .actions { display: grid; grid-template-columns: repeat(auto-fit, minmax(140px, 1fr)); gap: 12px; margin-bottom: 16px; }

  audio { width: 100%; }
  select, textarea, input:not([type=checkbox]) { display: block; width: 100%; min-height: 46px; padding: 10px 12px;
    font: 16px Poppins, system-ui, sans-serif; color: var(--ink); background: #fff; border: 3px solid var(--ink); border-radius: 12px; }
  input:not([type=checkbox]):focus { outline: none; box-shadow: var(--shadow); }
  .field { display: block; margin: 12px 0; } .field > span { display: block; font-weight: 600; margin-bottom: 4px; }

  .login { max-width: 420px; margin: 24px auto; padding: 24px 20px; background: var(--cream); border: 3px solid var(--ink);
           border-radius: 22px; box-shadow: 8px 8px 0 var(--ink); text-align: center; }
  .login .field { text-align: left; }
  .login .mascot svg { width: 110px; height: 110px; margin: 0 auto 8px; }

  .panel { margin: 20px 0; background: var(--cream); border: 3px solid var(--ink); border-radius: 18px; box-shadow: 6px 6px 0 var(--ink); }
  /* Isi bagian memakai warna judulnya, tetapi jauh lebih muda. */
  .panel.yellow { background: #fff6cc; } .panel.blue { background: #dff1ff; } .panel.pink { background: #ffe5ed; }
  .panel.green { background: #e1f9e2; } .panel.orange { background: #ffe8d1; } .panel.purple { background: #f0e6ff; }
  .panel > h2 { font-size: 1.25rem; border-radius: 15px; }
  .panel.open > h2 { border-bottom: 3px solid var(--ink); border-radius: 15px 15px 0 0; }
  .panel:not(.open):not(.fixed) > .inner { display: none; }
  .panel.fixed > h2 { padding: 12px 16px; border-bottom: 3px solid var(--ink); border-radius: 15px 15px 0 0; }
  .panel .panel { margin: 0 0 14px; box-shadow: 4px 4px 0 var(--ink); } .panel .panel + .tools { margin-bottom: 0; }
  .panel.fixed .stats { margin-bottom: 12px; } .panel.fixed button.gap { margin-bottom: 0; }
  button.head { display: flex; justify-content: space-between; align-items: center; gap: 10px; width: 100%; padding: 12px 16px;
                background: none; border: 0; box-shadow: none; font: inherit; text-align: left; border-radius: 15px; }
  button.head::after { content: ''; flex: none; width: 24px; height: 24px; background: url("data:image/svg+xml,%3Csvg xmlns='http://www.w3.org/2000/svg' viewBox='0 0 24 24'%3E%3Cpath d='M12 4v16M4 12h16' stroke='%23141414' stroke-width='4' stroke-linecap='round'/%3E%3C/svg%3E") center / contain no-repeat; }
  .panel.open > h2 > button.head::after { background-image: url("data:image/svg+xml,%3Csvg xmlns='http://www.w3.org/2000/svg' viewBox='0 0 24 24'%3E%3Cpath d='M4 12h16' stroke='%23141414' stroke-width='4' stroke-linecap='round'/%3E%3C/svg%3E"); }
  .no { flex: 0 0 auto; display: inline-flex; align-items: center; justify-content: center; min-width: 28px; height: 28px;
        padding: 0 5px; font: 600 12px Poppins, sans-serif; background: var(--yellow); border: 2px solid var(--ink); border-radius: 50%; }
  .grow { flex: 1; min-width: 0; }
  .title-row.spread { align-self: stretch; width: 100%; }
  .title-row.spread > strong, .title-row.spread > b:not(.no) { flex: 1; min-width: 0; }
  .title-row.spread > .badge { margin-left: auto; text-align: right; }
  button.fab { position: fixed; right: 16px; bottom: 16px; z-index: 8; width: auto; max-width: calc(100% - 32px); }
  button[hidden] { display: none; }
  .pair { font: 400 1.6rem 'Lilita One', sans-serif; letter-spacing: 3px; overflow-wrap: anywhere; }
  .inner { padding: 12px 16px 18px; }
  .yellow { background: var(--yellow); } h2.blue, .stat.blue { background: var(--blue); } h2.pink, .stat.pink { background: var(--pink); }
  h2.orange { background: var(--orange); } h2.green { background: var(--green); } h2.purple { background: var(--purple); }
  .stat.green { background: var(--green); }

  .stats { display: grid; grid-template-columns: repeat(3, 1fr); gap: 10px; margin-bottom: 18px; }
  .stat { text-align: center; padding: 8px 4px; border: 3px solid var(--ink); border-radius: 14px; box-shadow: var(--shadow); }
  .stat b { display: block; font: 400 2rem 'Lilita One', sans-serif; line-height: 1.1; } .stat span { font-size: 12px; font-weight: 600; }

  .tools { display: grid; gap: 8px; margin: 0 0 12px; padding: 8px 12px 14px; color: #fff; background: #3a3a44; border: 2px solid var(--ink); border-radius: 14px; }
  .tools input:focus, .tools select:focus { outline: none; box-shadow: 0 0 0 3px var(--yellow); }
  .tools-name { font-size: 12px; font-weight: 600; }
  .tools .line { display: grid; grid-template-columns: repeat(auto-fit, minmax(96px, 1fr)); gap: 10px; }
  .tools .line button { width: 100%; }
  .tools .field { margin: 0; }
  .keep { margin: 4px 0 0; font-size: 13px; font-weight: 600; text-align: left; }
  .keep[hidden] { display: none; }
  .problem { color: #8a1f1f; }
  .rows { display: flex; flex-direction: column; gap: 14px; }
  .row { display: flex; justify-content: space-between; align-items: center; gap: 10px; padding: 12px 14px; background: var(--cream);
         border: 3px solid var(--ink); border-radius: 14px; box-shadow: var(--shadow); overflow-wrap: anywhere; }
  .phone-message > .actions { margin: 8px 0 12px; }
  .row.start { justify-content: flex-start; } .row.start .badge { min-width: 88px; text-align: center; }
  button.card { display: flex; flex-direction: column; align-items: flex-start; gap: 6px; width: 100%; text-align: left;
                background: var(--cream); border-radius: 18px; padding: 14px 16px; box-shadow: 6px 6px 0 var(--ink); overflow-wrap: anywhere; }
  button.card strong { font: 400 1.3rem 'Lilita One', Poppins, sans-serif; }
  .title-row { display: flex; align-items: center; gap: 8px; max-width: 100%; }
  .title-row > strong, .title-row > h1 { min-width: 0; }
  .title-row > .badge { flex: 0 1 auto; max-width: 45%; line-height: 1.35; border-radius: 12px; overflow-wrap: normal; }
  .hero { margin-bottom: 18px; padding: 12px 14px; background: var(--cream); border: 3px solid var(--ink); border-radius: 18px; box-shadow: var(--shadow); }

  .pager { display: flex; flex-wrap: wrap; justify-content: center; align-items: center; gap: 8px; margin: 12px 0; }
  button.num { min-width: 38px; min-height: 38px; padding: 4px 8px; background: var(--yellow); border-radius: 10px; box-shadow: 2px 2px 0 var(--ink); }
  button.num.on { background: var(--ink); color: #fff; box-shadow: 2px 2px 0 var(--orange); }

  .badge { display: inline-block; flex: none; max-width: 100%; padding: 3px 12px; font-size: 13px; font-weight: 600; background: #e4e0d4;
           border: 2px solid var(--ink); border-radius: 999px; }
  .badge.tiny { padding: 1px 8px; font-size: 11px; }
  .badge.good { background: var(--green); } .badge.bad { background: var(--red); } .badge.warn { background: var(--orange); }
  .badge.info { background: var(--blue); }

  .tabs { display: grid; grid-template-columns: repeat(auto-fit, minmax(130px, 1fr)); gap: 12px; }
  button.tab { background: #fff; } button.tab.on { background: var(--ink); color: #fff; box-shadow: 4px 4px 0 var(--orange); }
  a, a:hover, .map a { text-decoration: none; }
  .link { display: inline-flex; align-items: center; gap: 6px; font-weight: 600; color: #0b3d91; }
  .link svg { width: 17px; height: 17px; }
  .viewer img, .viewer video { display: block; max-width: 100%; max-height: 75vh; margin: 12px auto 0; border: 3px solid var(--ink); border-radius: 12px; }

  ul { list-style: none; margin: 0; padding: 0; }
  li { display: flex; justify-content: space-between; align-items: center; gap: 10px; padding: 10px 0;
       border-bottom: 2px dashed var(--ink); overflow-wrap: anywhere; }
  li:last-child { border-bottom: 0; }
  .row small, .check small { display: block; font-size: 12px; opacity: .65; }

  .check { display: flex; align-items: center; gap: 12px; min-height: 48px; padding: 6px 0; font-weight: 600; cursor: pointer; overflow-wrap: anywhere; }
  .check input { appearance: none; flex: none; width: 28px; height: 28px; margin: 0; background: #fff; border: 3px solid var(--ink);
                 border-radius: 8px; box-shadow: 2px 2px 0 var(--ink); cursor: pointer; }
  .check input:checked { background: var(--green) url("data:image/svg+xml,%3Csvg xmlns='http://www.w3.org/2000/svg' viewBox='0 0 24 24'%3E%3Cpath d='M5 13l4 4 10-11' fill='none' stroke='%23141414' stroke-width='4' stroke-linecap='round'/%3E%3C/svg%3E") center / 20px no-repeat; }
  .check > span { min-width: 0; }
  .buttons { display: flex; flex-wrap: wrap; justify-content: flex-end; gap: 8px; }
  .item { margin: 10px 0; padding: 10px 12px; background: var(--cream); border: 3px solid var(--ink); border-radius: 14px;
          box-shadow: var(--shadow); overflow-wrap: anywhere; }
  .item.off { background: #e4e0d4; box-shadow: none; border-style: dashed; }
  .item .buttons { justify-content: flex-end; margin-top: 8px; }
  .item.tone-blue { background: #b5deff; } .item.tone-pink { background: #ffc4d6; } .item.tone-purple { background: #decaff; }
  .item.off.tone-blue, .item.off.tone-pink, .item.off.tone-purple { background: #e4e0d4; }
  input.pick { width: 22px; height: 22px; flex: 0 0 auto; }
  .apps { max-height: 360px; overflow-y: auto; margin-top: 10px; }

  .two { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 12px; }
  .two input { min-width: 0; padding: 10px 6px; font-size: 14px; }
  /* Filter yang rapat supaya daftarnya cepat terlihat. */
  .compact { display: grid; gap: 8px; } .compact .two { gap: 8px; } .compact .field { margin: 0; }
  .compact .field > span { font-size: 12px; margin-bottom: 1px; }
  .compact input:not([type=checkbox]), .compact select { min-height: 36px; padding: 4px 8px; font-size: 14px; border-width: 2px; border-radius: 10px; }
  .compact button { width: 100%; }
  .chips { display: flex; flex-wrap: wrap; gap: 12px 10px; margin: 10px 0 8px; }
  .chip { position: relative; cursor: pointer; }
  .chip input { position: absolute; opacity: 0; }
  .chip span { display: block; min-width: 52px; padding: 8px 10px; text-align: center; font-weight: 600; background: #e4e0d4;
               border: 3px solid var(--ink); border-radius: 12px; }
  .chip input:checked + span { background: var(--yellow); box-shadow: 3px 3px 0 var(--ink); }
  .chip input:checked + span::after { content: ''; position: absolute; top: -9px; right: -7px; width: 20px; height: 20px;
    background: var(--green) url("data:image/svg+xml,%3Csvg xmlns='http://www.w3.org/2000/svg' viewBox='0 0 24 24'%3E%3Cpath d='M5 13l4 4 10-11' fill='none' stroke='%23141414' stroke-width='4' stroke-linecap='round'/%3E%3C/svg%3E") center / 12px no-repeat;
    border: 2px solid var(--ink); border-radius: 50%; }

  #toasts { position: fixed; top: 12px; right: 12px; z-index: 20; display: flex; flex-direction: column; gap: 10px;
            width: min(320px, calc(100vw - 24px)); pointer-events: none; }
  body:has(.dialog.full) #toasts { top: calc(2.5vh + 76px); right: calc(2.5vw + 12px); } /* jangan menutupi tombol tutup */
  .toast { pointer-events: auto; padding: 10px 14px; font-size: 13px; font-weight: 600; background: var(--green);
           border: 3px solid var(--ink); border-radius: 14px; box-shadow: var(--shadow); overflow-wrap: anywhere; cursor: pointer; }
  .toast.bad { background: var(--red); } .toast.info { background: var(--yellow); }

  .overlay { position: fixed; inset: 0; z-index: 10; display: flex; align-items: center; justify-content: center; padding: 16px;
             background: rgba(20, 20, 20, .55); }
  .dialog { width: 100%; max-width: 420px; max-height: 90vh; overflow-y: auto; padding: 20px; background: var(--cream);
            border: 3px solid var(--ink); border-radius: 18px; box-shadow: 8px 8px 0 var(--ink); overflow-wrap: anywhere; }
  /* Popup peta: 95% layar, judul dan tombol tutup di atas, sisanya peta. Tidak menggulung. */
  .dialog.full { flex: none; display: flex; flex-direction: column; width: 95vw; height: 95vh; height: 95dvh; max-width: none; max-height: none;
                 padding: 0; overflow: hidden; }
  .dialog.full > header { flex: none; margin: 0; padding: 8px 12px 8px 16px; background: var(--blue); border-bottom: 3px solid var(--ink); }
  .dialog.full > header h2 { flex: 1; }
  .dialog.full .map-wrap { flex: 1; min-height: 0; margin: 0; }
  .dialog.full .map { height: 100%; border: 0; border-radius: 0; }
  button.square { min-width: 44px; min-height: 44px; padding: 6px; } button.square .icon { margin: 0; vertical-align: middle; }
  .map-wrap { position: relative; margin: 8px 0; }
  .map-menu { position: absolute; left: 10px; bottom: 10px; z-index: 1; display: flex; flex-direction: column; align-items: flex-start;
              gap: 8px; max-width: calc(100% - 20px); }
  .map-menu .phone { display: flex; flex-direction: column; align-items: flex-start; gap: 8px; max-width: 100%; margin-top: 6px; }
  .map-menu .link { padding: 4px 10px; font-size: 13px; background: var(--cream); border: 2px solid var(--ink); border-radius: 10px; }
  .map-menu .phone > button { max-width: 100%; text-align: left; overflow: hidden; }
  .map-menu .phone b, .map-menu .phone small { display: block; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
  .map-menu .phone small { font-weight: 400; }
  .map-menu .pager { margin: 0; }
  .map-info { position: absolute; right: 10px; top: 10px; z-index: 1; margin: 0; padding: 3px 10px; font-size: 13px; font-weight: 600;
              background: var(--green); border: 2px solid var(--ink); border-radius: 10px; }
  .map-info:empty { display: none; }
  .map { position: relative; z-index: 0; height: 300px; background: #dfe8d8; border: 3px solid var(--ink);
         border-radius: 14px; overflow: hidden; }
  .pin svg { width: 34px; height: 34px; }
  .leaflet-tooltip.pin-label { padding: 2px 8px; font: 12px/1.35 Poppins, sans-serif; color: var(--ink); background: var(--yellow);
         border: 2px solid var(--ink); border-radius: 8px; box-shadow: none; }
  .pin-label b, .pin-label span { display: block; max-width: 170px; overflow: hidden; text-overflow: ellipsis; }
  .map .leaflet-bar { border: 2px solid var(--ink); border-radius: 10px; overflow: hidden; }
  .map .leaflet-bar a { display: flex; align-items: center; justify-content: center; background: var(--yellow); }
  .map .leaflet-bar svg { width: 18px; height: 18px; }
  .leaflet-tooltip.pin-label::before { display: none; }
  .dialog .actions { margin: 16px 0 0; }

  .empty { padding: 18px; text-align: center; font-weight: 600; background: var(--cream); border: 3px dashed var(--ink); border-radius: 18px; }
  .small { font-size: 13px; font-weight: 400; margin: 4px 0; }

  main > button + .loading, main > nav + .loading { margin-top: 20px; } /* sama dengan jarak bagian setelah dimuat */
  .skeleton { position: relative; overflow: hidden; display: grid; gap: 10px; padding: 16px 14px; background: var(--cream);
    border: 3px solid var(--ink); border-radius: 14px; box-shadow: var(--shadow); }
  .skeleton i { height: 12px; border-radius: 6px; background: #e8d48a; } .skeleton i:nth-child(1) { height: 18px; width: 55%; }
  .skeleton i:nth-child(2) { width: 80%; } .skeleton i:nth-child(3) { width: 40%; }
  .skeleton::after { content: ''; position: absolute; inset: 0; transform: translateX(-100%);
    background: linear-gradient(100deg, transparent 20%, rgba(255,255,255,.8) 50%, transparent 80%); animation: sweep 1.3s infinite; }
  .stats .skeleton { padding: 12px 8px; }
  .loadbar { position: relative; height: 6px; margin: 8px 0 2px; border-radius: 3px; overflow: hidden; }
  .busy > .loadbar { background: #e8d48a; }
  .busy > .loadbar::after { content: ''; position: absolute; inset: 0 60% 0 0; border-radius: 3px; background: var(--ink); animation: slide 1s infinite ease-in-out; }
  .paged > .rows { transition: opacity .15s; } .busy > .rows { opacity: .45; }
  .dots { display: inline-flex; gap: 6px; align-items: center; height: 22px; }
  button:disabled:has(.dots) { opacity: 1; background: #d9d3c5; } /* titik tetap hitam jelas, tombol abu seperti di APK */
  .dots i { width: 12px; height: 12px; border-radius: 50%; background: var(--ink); animation: hop .8s infinite ease-in-out; }
  .dots i:nth-child(2) { animation-delay: .13s; } .dots i:nth-child(3) { animation-delay: .26s; }
  .center { display: grid; place-items: center; align-content: center; gap: 14px; min-height: 160px; height: 100%; }
  .sheen { animation: sheen 5s infinite ease-in-out; }
  @keyframes sweep { to { transform: translateX(100%); } }
  @keyframes slide { from { transform: translateX(-100%); } to { transform: translateX(250%); } }
  @keyframes hop { 0%, 60%, 100% { transform: none; } 30% { transform: translateY(-7px); } }
  @keyframes sheen { 0%, 60% { transform: none; } 85%, 100% { transform: translateX(145px); } }
  @media (prefers-reduced-motion: reduce) { button { transition: none; } .skeleton::after, .loadbar::after, .dots i, .sheen { animation: none !important; } }
`;

const FONTS = 'https://fonts.googleapis.com/css2?family=Lilita+One&family=Poppins:wght@400;600&display=swap';

// Pustaka peta. Isinya dicek browser lewat "integrity" di webApp, jadi tidak bisa diganti orang lain.
const LEAFLET = 'https://unpkg.com/leaflet@1.9.4/dist/';

function sendWeb(res) {
  const nonce = crypto.randomBytes(16).toString('base64');
  res.writeHead(200, {
    'Content-Type': 'text/html; charset=utf-8',
    'Cache-Control': 'no-store',
    'X-Content-Type-Options': 'nosniff',
    'Referrer-Policy': 'no-referrer',
    'Content-Security-Policy': `default-src 'none'; script-src 'nonce-${nonce}' ${LEAFLET}; `
      + `style-src 'nonce-${nonce}' ${LEAFLET} https://fonts.googleapis.com; font-src https://fonts.gstatic.com; `
      + "img-src data: blob: https://tile.openstreetmap.org; media-src blob:; connect-src 'self'; base-uri 'none'; form-action 'none'; frame-ancestors 'none'",
  });
  res.end(`<!DOCTYPE html>
<html lang="id">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<meta name="theme-color" content="#ffd93d">
<title>Admin Pengawasan Santri</title>
<link rel="stylesheet" href="${FONTS}">
<style nonce="${nonce}">${CSS}</style>
</head>
<body>
<div id="toasts" aria-live="polite"></div>
<main id="app">Panel ini butuh JavaScript.</main>
<script nonce="${nonce}">(${webApp})();</script>
</body>
</html>`);
}

// ---------- Rute ----------
function route(req, url, body) {
  const key = `${req.method} ${url.pathname}`;

  if (key === 'GET /api/setup') return { needed: !getAccount(), needCode: !isLocal(req) };
  if (key === 'POST /api/setup') return setup(req, body);
  if (key === 'POST /api/login') return login(req, body);
  if (key === 'POST /api/logout') {
    sessions.delete(requireUstadz(req));
    return { ok: true };
  }

  // Dipakai HP santri (token per HP)
  if (key === 'GET /api/rules') {
    return { serverTime: Date.now(), rules: JSON.parse(requireDevice(req).rules) };
  }
  if (key === 'POST /api/report') return saveReport(requireDevice(req), body);
  const refusal = /^\/api\/requests\/(\d{1,12})\/status$/.exec(url.pathname);
  if (req.method === 'POST' && refusal) return refuseRequest(requireDevice(req), refusal[1], body);

  const done = /^\/api\/messages\/(\d{1,12})\/done$/.exec(url.pathname);
  if (req.method === 'POST' && done) return messageDone(requireDevice(req), done[1]);

  if (key === 'POST /api/track') return saveTrack(requireDevice(req), body);
  if (key === 'POST /api/santri-message') return saveSantriMessage(requireDevice(req), body);
  if (key === 'POST /api/reply') return saveReply(requireDevice(req), body);

  // Dipakai ustadz
  if (key === 'POST /api/broadcast') {
    requireUstadz(req);
    return toAll((device) => sendMessage(device, body));
  }
  if (key === 'GET /api/inbox') {
    requireUstadz(req);
    return listInbox(url.searchParams);
  }
  const reply = /^\/api\/replies\/(\d{1,12})$/.exec(url.pathname);
  if (req.method === 'DELETE' && reply) {
    requireUstadz(req);
    db.prepare('DELETE FROM replies WHERE id = ?').run(Number(reply[1]));
    return { ok: true };
  }
  if (key === 'GET /api/wa') {
    requireUstadz(req);
    return waInfo();
  }
  if (key === 'POST /api/wa/link') {
    requireUstadz(req);
    return waLink(body);
  }
  if (key === 'POST /api/wa/logout') {
    requireUstadz(req);
    return waLogout();
  }
  if (key === 'POST /api/wa/test') {
    requireUstadz(req);
    return waTest();
  }
  if (key === 'GET /api/locations') {
    requireUstadz(req);
    return listLocations();
  }
  if (key === 'GET /api/devices') {
    requireUstadz(req);
    return listDevices(url.searchParams);
  }
  if (key === 'POST /api/devices') {
    requireUstadz(req);
    return registerDevice(body);
  }

  if (key === 'POST /api/password') return changePassword(req, body);
  if (key === 'POST /api/alerts/delete') {
    requireUstadz(req);
    return deleteAlerts(body);
  }
  if (key === 'GET /api/alerts') return listAlerts(req, url);
  if (key === 'POST /api/alert-token') {
    requireUstadz(req);
    const token = newToken();
    db.prepare('INSERT INTO alert_tokens (token_hash, created) VALUES (?, ?)')
      .run(sha256(token).toString('hex'), Date.now());
    return { token };
  }
  if (key === 'DELETE /api/alert-token') {
    db.prepare('DELETE FROM alert_tokens WHERE token_hash = ?').run(bearer(req));
    return { ok: true };
  }
  if (key === 'GET /api/settings') {
    requireUstadz(req);
    return publicSettings();
  }
  if (key === 'PUT /api/settings') {
    requireUstadz(req);
    return saveSettings(body);
  }
  if (key === 'POST /api/settings/web-url') {
    // Diisi otomatis dari alamat yang dipakai admin, hanya kalau belum pernah diatur.
    requireUstadz(req);
    const webUrl = cleanWebUrl(body.webUrl);
    if (webUrl && getSettings().webUrl === null) {
      db.prepare("INSERT INTO settings (key, value) VALUES ('webUrl', ?) ON CONFLICT(key) DO UPDATE SET value = excluded.value").run(webUrl);
    }
    return { ok: true };
  }
  if (key === 'POST /api/settings/test') {
    requireUstadz(req);
    return sendMail('Percobaan Pengawasan Santri', 'Kalau email ini sampai, notifikasi Gmail sudah benar.' + webLink(''))
      .then((sent) => {
        if (!sent) throw bad('Gmail belum diisi');
        return { ok: true };
      }, (error) => { throw bad(error.message); });
  }

  const media = /^\/api\/requests\/(\d{1,12})$/.exec(url.pathname);
  if (req.method === 'DELETE' && media) {
    requireUstadz(req);
    return deleteRequest(media[1]);
  }

  const match = /^\/api\/devices\/(\d{1,12})(\/rules|\/history\/delete|\/history|\/requests|\/class|\/apply|\/locate|\/messages|\/pause|\/replies|\/identity|\/place|\/track|\/must)?$/.exec(url.pathname);
  if (match) {
    requireUstadz(req);
    const device = findDevice(match[1]);
    const sub = match[2] || '';
    if (req.method === 'GET' && sub === '') {
      return { ...summary(device), rules: JSON.parse(device.rules), apps: JSON.parse(device.apps) };
    }
    if (req.method === 'PUT' && sub === '/rules') {
      // APK lama belum mengenal alarm: jangan sampai alarmnya terhapus.
      const rules = cleanRules({ ...body, alarms: body.alarms ?? JSON.parse(device.rules).alarms });
      db.prepare('UPDATE devices SET rules = ? WHERE id = ?').run(JSON.stringify(rules), device.id);
      return { rules };
    }
    if (req.method === 'POST' && sub === '/history/delete') return deleteHistory(device.id, body);
    if (req.method === 'GET' && sub === '/history') {
      purgeOldHistory();
      const { keepDays, historyLimit } = getSettings();
      return { ...queryHistory(device.id, url.searchParams), keepDays, historyLimit };
    }
    if (req.method === 'PUT' && sub === '/identity') {
      const name = text(body.name, 'nama HP', 60);
      const owner = ownerText(body.owner);
      db.prepare('UPDATE devices SET name = ?, owner = ? WHERE id = ?').run(name, owner, device.id);
      return { name, owner };
    }
    if (req.method === 'PUT' && sub === '/class') {
      // Boleh dikosongkan.
      const className = body.className === '' ? '' : text(body.className, 'kelas', 30);
      db.prepare('UPDATE devices SET class_name = ? WHERE id = ?').run(className, device.id);
      return { className };
    }
    if (req.method === 'GET' && sub === '/place') return placeOf(device);
    if (req.method === 'POST' && sub === '/track') return requestTrack(device, body);
    if (req.method === 'DELETE' && sub === '/must') {
      db.prepare('UPDATE devices SET must_reply = NULL WHERE id = ?').run(device.id);
      addStatus(device.id, 'Kunci wajib balas dibuka ustadz');
      return { ok: true };
    }
    if (req.method === 'POST' && sub === '/pause') return requestPause(device, body);
    if (req.method === 'GET' && sub === '/replies') return listReplies(device.id, url.searchParams.get('page'));
    if (req.method === 'POST' && sub === '/messages') {
      const result = sendMessage(device, body);
      if (body.kind === 'text') markAnswered(device.id, body.text.trim().slice(0, 300));
      return result;
    }
    if (req.method === 'POST' && sub === '/apply') return applyRules(device, body);
    if (req.method === 'POST' && sub === '/locate') {
      db.prepare('UPDATE devices SET locate_at = ? WHERE id = ?').run(Date.now(), device.id);
      logMedia(device.id, 'Lokasi sekarang diminta');
      return { ok: true };
    }
    if (sub === '/requests') {
      if (req.method === 'POST') return createRequest(device, body);
      cleanMedia();
      return listRequests(device.id, url.searchParams.get('page'));
    }
    if (req.method === 'DELETE' && sub === '') {
      for (const row of db.prepare('SELECT file FROM requests WHERE device_id = ? UNION ALL SELECT file FROM messages WHERE device_id = ?')
        .all(device.id, device.id)) removeFile(row.file);
      db.prepare('DELETE FROM devices WHERE id = ?').run(device.id);
      return { ok: true };
    }
  }
  throw new HttpError(404, 'Tidak ditemukan');
}

async function readBody(req, limit) {
  const chunks = [];
  let size = 0;
  for await (const chunk of req) {
    size += chunk.length;
    if (size > limit) throw new HttpError(413, 'Data terlalu besar');
    chunks.push(chunk);
  }
  return Buffer.concat(chunks);
}

async function readJson(req) {
  const raw = await readBody(req, MAX_BODY);
  if (!raw.length) return {};
  let data;
  try {
    data = JSON.parse(raw.toString('utf8'));
  } catch {
    throw bad('JSON tidak valid');
  }
  if (!isObject(data)) throw bad('JSON harus objek');
  return data;
}

async function handle(req, res) {
  if (req.method === 'GET' && req.url === '/') return sendWeb(res);
  let status = 200;
  let result;
  try {
    const url = new URL(req.url, 'http://localhost');
    const file = /^\/api\/requests\/(\d{1,12})\/file$/.exec(url.pathname);
    if (file && req.method === 'GET') return sendFile(req, res, file[1]);
    const voice = /^\/api\/devices\/(\d{1,12}|all)\/voice$/.exec(url.pathname);
    const sound = /^\/api\/messages\/(\d{1,12})\/file$/.exec(url.pathname);
    if (sound && req.method === 'GET') return sendVoiceFile(req, res, sound[1]);
    if (voice && req.method === 'POST') {
      result = await receiveVoice(req, voice[1],
        { reply: url.searchParams.get('reply') === '1', must: url.searchParams.get('must') === '1',
          volume: url.searchParams.get('volume') });
    } else if (url.pathname === '/api/intruder' && req.method === 'POST') {
      result = await receiveIntruder(req, url);
    } else if (file && req.method === 'POST') {
      result = await receiveFile(req, file[1]);
    } else {
      const body = req.method === 'POST' || req.method === 'PUT' ? await readJson(req) : {};
      result = await route(req, url, body);
    }
  } catch (error) {
    status = error.status || 500;
    if (status === 500) console.error(error);
    result = { error: status === 500 ? 'Kesalahan server' : error.message };
  }
  res.writeHead(status, {
    'Content-Type': 'application/json; charset=utf-8',
    'Cache-Control': 'no-store',
    'X-Content-Type-Options': 'nosniff',
  });
  res.end(JSON.stringify(result));
}

const secure = Boolean(TLS_CERT && TLS_KEY);
const server = secure
  ? https.createServer({ cert: fs.readFileSync(TLS_CERT), key: fs.readFileSync(TLS_KEY) }, handle)
  : http.createServer(handle);

server.listen(PORT, HOST, () => {
  console.log(`Server jalan di ${secure ? 'https' : 'http'}://${HOST}:${PORT}`);
  if (getAccount()) {
    removeCode();
  } else {
    setupCode();
    console.log(`Belum ada akun admin. Buka ${secure ? 'https' : 'http'}://localhost:${PORT} untuk membuatnya.`);
    console.log(`(Kalau dibuat dari komputer lain, kodenya ada di file ${CODE_FILE})`);
  }
  if (!secure) console.log('PERINGATAN: tanpa HTTPS. Hanya untuk uji coba di jaringan sendiri.');
});

/**
 * 零依赖授权后台 — 单文件，只用 Node 内置模块
 *
 *   启动      node server.js
 *   管理页    http://127.0.0.1:8088/?k=<管理口令>
 *   校验接口  GET /verify?code=VR-XXXX-XXXX-XXXX&acc=<账号>
 *
 * 设计取舍
 *   1. 不引数据库。一个 data.json，拷走就是备份，客户小批量授权够用。
 *   2. 签名密钥不进代码。首次启动随机生成并存进 data.json，
 *      也可用环境变量 VR_SECRET 注入，避免源码公开后密钥一并公开。
 *   3. 停用不等于锁死。App 收到 ok:false 退回免费模式，不弹窗不崩溃。
 *   4. 绑账号不绑设备。换手机不影响，借给别人用会失效。
 */
const http = require('http');
const fs = require('fs');
const path = require('path');
const crypto = require('crypto');

const PORT = Number(process.env.VR_PORT || 8088);
const DIR = __dirname;
const DB = path.join(DIR, 'data.json');

// ---------------------------------------------------------------- 存储
function load() {
  try { return JSON.parse(fs.readFileSync(DB, 'utf8')); }
  catch (e) { return null; }
}
function save(d) {
  fs.writeFileSync(DB, JSON.stringify(d, null, 2), 'utf8');
}

let db = load();
let firstRun = false;

if (!db) {
  firstRun = true;
  db = {
    adminKey: crypto.randomBytes(8).toString('hex'),
    secret: crypto.randomBytes(24).toString('hex'),
    clients: [],
  };
}
if (!db.adminKey) db.adminKey = crypto.randomBytes(8).toString('hex');
if (!db.secret) db.secret = crypto.randomBytes(24).toString('hex');
if (!Array.isArray(db.clients)) db.clients = [];

// 密钥优先级：环境变量 > data.json 里已存的
const SECRET = process.env.VR_SECRET || db.secret;
save(db);

// ---------------------------------------------------------------- 工具
function stamp(d = new Date()) {
  const p = n => String(n).padStart(2, '0');
  return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())} ${p(d.getHours())}:${p(d.getMinutes())}`;
}
function daysLeft(expire) {
  if (!expire) return -999;
  return Math.floor((new Date(expire + 'T23:59:59').getTime() - Date.now()) / 86400000);
}
/** 对 (code|ok|expire) 做 HMAC，只取前 16 位做完整性校验，不求保密性 */
function hmac(s) {
  return crypto.createHmac('sha256', SECRET).update(s).digest('hex').slice(0, 16);
}
function newCode() {
  const AB = 'ABCDEFGHJKLMNPQRSTUVWXYZ23456789'; // 去掉了 I O 0 1，避免手抄错
  const pick = n => {
    const b = crypto.randomBytes(n);
    let r = '';
    for (let i = 0; i < n; i++) r += AB[b[i] % AB.length];
    return r;
  };
  return `VR-${pick(4)}-${pick(4)}-${pick(4)}`;
}
function send(res, code, body, type = 'application/json; charset=utf-8') {
  const buf = Buffer.isBuffer(body) ? body : Buffer.from(String(body), 'utf8');
  res.writeHead(code, {
    'Content-Type': type,
    'Content-Length': buf.length,
    'Access-Control-Allow-Origin': '*',
    'Access-Control-Allow-Headers': 'content-type',
    'Access-Control-Allow-Methods': 'GET,POST,OPTIONS',
    'Cache-Control': 'no-store',
  });
  res.end(buf);
}
function readBody(req) {
  return new Promise(r => {
    let d = '';
    req.on('data', c => { d += c; if (d.length > 1e6) req.destroy(); });
    req.on('end', () => { try { r(JSON.parse(d || '{}')); } catch (e) { r({}); } });
  });
}

// ---------------------------------------------------------------- 校验
function handleVerify(q, res) {
  const code = (q.get('code') || '').trim().toUpperCase();
  const acc = (q.get('acc') || '').trim();
  const c = db.clients.find(x => x.code === code);
  let out;

  if (!c) {
    out = { ok: false, msg: '激活码不存在', plan: 'none', expire: '' };
  } else {
    c.lastSeen = stamp();
    if (acc) c.lastAcc = acc;
    c.seenCount = (c.seenCount || 0) + 1;
    save(db);

    if (c.status !== 'active') out = { ok: false, msg: '授权已停用', plan: c.plan, expire: c.expire };
    else if (daysLeft(c.expire) < 0) out = { ok: false, msg: '授权已到期', plan: c.plan, expire: c.expire };
    else if (c.account && acc && c.account !== acc) out = { ok: false, msg: '此码绑定的是另一个账号', plan: c.plan, expire: c.expire };
    else out = { ok: true, msg: '正常', plan: c.plan, expire: c.expire, left: daysLeft(c.expire) };
  }

  out.sig = hmac(`${code}|${out.ok}|${out.expire}`);
  send(res, 200, JSON.stringify(out));
}

// ---------------------------------------------------------------- 管理 API
const API = {
  gen(b) {
    const plan = b.plan || 'year';
    const days = plan === 'trial' ? 7 : plan === 'month' ? 30 : 365;
    const c = {
      code: newCode(),
      account: (b.account || '').trim(),
      plan, status: 'active',
      expire: stamp(new Date(Date.now() + days * 86400000)).slice(0, 10),
      created: stamp(), lastSeen: '—', lastAcc: '', seenCount: 0, note: b.note || '',
    };
    db.clients.unshift(c); save(db); return c;
  },
  set(b) {
    const c = db.clients.find(x => x.code === b.code);
    if (!c) return { err: '没有这个码' };
    if (b.status) c.status = b.status;
    if (b.account !== undefined) c.account = b.account;
    save(db); return c;
  },
  renew(b) {
    const c = db.clients.find(x => x.code === b.code);
    if (!c) return { err: '没有这个码' };
    const days = Number(b.days || 365);
    const base = Math.max(Date.now(), new Date((c.expire || '2000-01-01') + 'T23:59:59').getTime());
    c.expire = stamp(new Date(base + days * 86400000)).slice(0, 10);
    c.status = 'active'; save(db); return c;
  },
  del(b) {
    const i = db.clients.findIndex(x => x.code === b.code);
    if (i < 0) return { err: '没有这个码' };
    db.clients.splice(i, 1); save(db); return { ok: true };
  },
  list() {
    return { adminKey: db.adminKey, clients: db.clients.map(c => ({ ...c, left: daysLeft(c.expire) })) };
  },
};

// ---------------------------------------------------------------- 路由
const server = http.createServer(async (req, res) => {
  const u = new URL(req.url, `http://${req.headers.host || '127.0.0.1'}`);
  const q = u.searchParams;

  if (req.method === 'OPTIONS') return send(res, 204, '');

  try {
    if (u.pathname === '/verify') return handleVerify(q, res);

    if (u.pathname === '/' || u.pathname === '/admin') {
      const k = q.get('k') || '';
      if (k !== db.adminKey) {
        return send(res, 200,
          '<!doctype html><meta charset=utf-8><body style="font:15px/1.7 -apple-system,\'Microsoft YaHei\';padding:40px">' +
          '<h2>需要管理口令</h2><p>用 <code>/?k=你的口令</code> 打开。口令写在 <code>data.json</code> 的 <code>adminKey</code> 里，首次启动自动生成。</p></body>',
          'text/html; charset=utf-8');
      }
      return send(res, 200, fs.readFileSync(path.join(DIR, 'admin.html')), 'text/html; charset=utf-8');
    }

    if (u.pathname.startsWith('/api/')) {
      if ((q.get('k') || '') !== db.adminKey) return send(res, 403, '{"err":"口令不对"}');
      const name = u.pathname.slice(5);
      if (!API[name]) return send(res, 404, '{"err":"没有这个接口"}');
      const body = req.method === 'POST' ? await readBody(req) : {};
      return send(res, 200, JSON.stringify(API[name](body)));
    }

    send(res, 404, '{"err":"not found"}');
  } catch (e) {
    console.error('[ERR]', e);
    send(res, 500, JSON.stringify({ err: String(e && e.message || e) }));
  }
});

server.listen(PORT, '0.0.0.0', () => {
  console.log('');
  console.log('  授权后台已启动');
  console.log('  监听     : 0.0.0.0:' + PORT);
  console.log('  管理页   : http://127.0.0.1:' + PORT + '/?k=' + db.adminKey);
  console.log('  校验接口 : http://127.0.0.1:' + PORT + '/verify?code=VR-XXXX-XXXX-XXXX&acc=<账号>');
  console.log('  激活码数 : ' + db.clients.length);
  if (firstRun) {
    console.log('');
    console.log('  首次启动，已生成管理口令与签名密钥。');
    console.log('  这两项只存在 data.json 里 —— 请立刻备份，别提交到 Git。');
  }
  console.log('');
});

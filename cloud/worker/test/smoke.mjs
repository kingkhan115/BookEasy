// Local smoke test: runs the Worker against an in-memory mock Supabase REST API
// and a mock Telegram API. No network / no credentials required.
// Run: node test/smoke.mjs
import http from 'node:http';
import worker from '../src/index.js';

const db = { tenants: [], services: [], bookings: [], chat_state: [] };

function matches(row, key, expr) {
  const val = row[key];
  if (expr.startsWith('eq.')) return String(val ?? '') === expr.slice(3);
  if (expr.startsWith('neq.')) return String(val ?? '') !== expr.slice(4);
  if (expr.startsWith('gte.')) {
    const a = val, b = expr.slice(4);
    return typeof a === 'number' ? a >= Number(b) : String(a ?? '') >= b;
  }
  if (expr.startsWith('lte.')) {
    const a = val, b = expr.slice(4);
    return typeof a === 'number' ? a <= Number(b) : String(a ?? '') <= b;
  }
  if (expr.startsWith('gt.')) return Number(val ?? 0) > Number(expr.slice(3));
  if (expr.startsWith('in.(')) {
    const vals = expr.slice(4, -1).split(',');
    return vals.includes(String(val ?? ''));
  }
  return true;
}

const server = http.createServer(async (req, res) => {
  const url = new URL(req.url, 'http://localhost');
  const m = url.pathname.match(/^\/rest\/v1\/(\w+)$/);
  const send = (data, status = 200) => {
    res.writeHead(status, { 'content-type': 'application/json' });
    res.end(JSON.stringify(data));
  };
  if (!m) return send({}, 404);
  const table = m[1];
  const rows = (db[table] ||= []);
  let body = '';
  for await (const c of req) body += c;

  if (req.method === 'GET') {
    let out = rows.slice();
    for (const [k, v] of url.searchParams) {
      if (['select', 'order', 'limit', 'on_conflict'].includes(k)) continue;
      out = out.filter((r) => matches(r, k, v));
    }
    const order = url.searchParams.get('order');
    if (order) {
      const [col, dir] = order.split('.');
      out.sort((a, b) => {
        const x = a[col], y = b[col];
        const cmp = typeof x === 'number' && typeof y === 'number' ? x - y : String(x ?? '').localeCompare(String(y ?? ''));
        return dir === 'desc' ? -cmp : cmp;
      });
    }
    const limit = parseInt(url.searchParams.get('limit') || '0', 10);
    if (limit) out = out.slice(0, limit);
    return send(out);
  }
  if (req.method === 'POST') {
    const data = JSON.parse(body || '[]');
    const arr = Array.isArray(data) ? data : [data];
    const prefer = req.headers['prefer'] || '';
    const conflict = (url.searchParams.get('on_conflict') || '').split(',').filter(Boolean);
    const out = [];
    for (const row of arr) {
      let idx = -1;
      if (prefer.includes('merge-duplicates') && conflict.length) {
        idx = rows.findIndex((r) => conflict.every((k) => String(r[k]) === String(row[k])));
      }
      if (idx >= 0) {
        rows[idx] = { ...rows[idx], ...row };
        out.push(rows[idx]);
      } else {
        rows.push({ ...row });
        out.push(row);
      }
    }
    return send(out, 201);
  }
  if (req.method === 'PATCH') {
    const fields = JSON.parse(body || '{}');
    const out = [];
    for (let i = 0; i < rows.length; i++) {
      let ok = true;
      for (const [k, v] of url.searchParams) {
        if (k === 'select') continue;
        if (!matches(rows[i], k, v)) { ok = false; break; }
      }
      if (ok) {
        rows[i] = { ...rows[i], ...fields };
        out.push(rows[i]);
      }
    }
    return send(out);
  }
  send({}, 405);
});

await new Promise((resolve) => server.listen(0, '127.0.0.1', resolve));
const port = server.address().port;
const env = { SUPABASE_URL: `http://127.0.0.1:${port}`, SUPABASE_SERVICE_KEY: 'test-service-key' };

const tgCalls = [];
const realFetch = globalThis.fetch;
globalThis.fetch = async (input, init) => {
  const url = typeof input === 'string' ? input : input.url;
  if (url.startsWith('https://api.telegram.org/')) {
    const method = url.split('/').pop();
    let params = {};
    try { params = JSON.parse(init?.body || '{}'); } catch (_) {}
    tgCalls.push({ method, params });
    return new Response(JSON.stringify({ ok: true, result: { message_id: tgCalls.length } }), {
      status: 200, headers: { 'content-type': 'application/json' },
    });
  }
  return realFetch(input, init);
};

async function call(path, { method = 'GET', headers = {}, body } = {}) {
  const req = new Request('https://bookeasy.test' + path, {
    method,
    headers: { ...(body !== undefined ? { 'content-type': 'application/json' } : {}), ...headers },
    body: body !== undefined ? JSON.stringify(body) : undefined,
  });
  const res = await worker.fetch(req, env);
  const text = await res.text();
  let data;
  try { data = JSON.parse(text); } catch (_) { data = text; }
  return { status: res.status, data };
}

let passed = 0;
function check(cond, name) {
  if (!cond) { console.error('FAIL:', name); process.exitCode = 1; }
  else { passed++; console.log('ok  -', name); }
}

const SLUG = 'glow-salon';
const KEY = 'secret123';
const now = Date.now();
const settings = {
  business_name: 'Glow Salon', owner_name: 'Asha', phone: '9999999999', address: 'MG Road',
  currency: '₹', timezone: 'Asia/Kolkata', work_start: '10:00', work_end: '20:00', work_days: '1,2,3,4,5,6',
  slot_minutes: 30, lead_minutes: 30, auto_confirm: true, review_link: 'https://g.page/r/test',
  review_delay_minutes: 30, owner_chat_id: null, bot_token: '123456:TESTTOKEN', connect_code: '123456', updated_at: now,
};

// 1. first sync claims tenant
let r = await call('/api/sync', { method: 'POST', headers: { 'x-tenant': SLUG, 'x-key': KEY }, body: {
  since: 0,
  push: { settings, services: [{ uuid: 'svc-1', name: 'Haircut', duration_min: 30, price: 150, active: true, deleted: false, updated_at: now }], bookings: [] },
} });
check(r.status === 200, 'first sync returns 200');
check(r.data.settings && r.data.settings.business_name === 'Glow Salon', 'sync returns settings');
check(r.data.services.length === 1 && r.data.services[0].uuid === 'svc-1', 'sync returns service');
const t1 = r.data.serverTime;
check(tgCalls.some((c) => c.method === 'setWebhook' && String(c.params.url).endsWith('/bot/' + SLUG)), 'sync auto-registers Telegram webhook when bot token is set');

// 2. wrong key rejected
r = await call('/api/sync', { method: 'POST', headers: { 'x-tenant': SLUG, 'x-key': 'wrong' }, body: { since: 0, push: {} } });
check(r.status === 401, 'wrong sync key rejected');

// 3. public info
r = await call(`/api/public/${SLUG}/info`);
check(r.status === 200 && r.data.services.length === 1, 'public info lists service');
const today = r.data.today;
function addDays(iso, n) { const d = new Date(iso + 'T00:00:00Z'); d.setUTCDate(d.getUTCDate() + n); return d.toISOString().slice(0, 10); }
function dow(iso) { const d = new Date(iso + 'T00:00:00Z').getUTCDay(); return d === 0 ? 7 : d; }
let date = addDays(today, 1);
while (!r.data.work_days.includes(dow(date))) date = addDays(date, 1);

// 4. slots
r = await call(`/api/public/${SLUG}/slots?date=${date}&service=svc-1`);
check(r.status === 200 && r.data.slots.length > 0, 'slots available on a working day');
const slot = r.data.slots[0];

// 5. public booking
r = await call(`/api/public/${SLUG}/book`, { method: 'POST', body: { service_uuid: 'svc-1', date, time: slot, name: 'Ravi Kumar', phone: '9876543210', notes: '' } });
check(r.status === 200 && r.data.booking.status === 'confirmed' && r.data.booking.code, 'public booking created');
const publicCode = r.data.booking.code;

// 6. double booking blocked
r = await call(`/api/public/${SLUG}/book`, { method: 'POST', body: { service_uuid: 'svc-1', date, time: slot, name: 'Other', phone: '9876500000', notes: '' } });
check(r.status === 400, 'overlapping public booking rejected');

// 7. wrong phone rejected
r = await call(`/api/public/${SLUG}/book`, { method: 'POST', body: { service_uuid: 'svc-1', date, time: '11:00', name: 'X', phone: '12345', notes: '' } });
check(r.status === 400, 'invalid phone rejected');

// 8. sync pulls the public booking
r = await call('/api/sync', { method: 'POST', headers: { 'x-tenant': SLUG, 'x-key': KEY }, body: { since: t1, push: { settings } } });
check(r.status === 200 && r.data.bookings.some((b) => b.code === publicCode), 'app sync pulls public booking');
check(!('sync_key' in r.data.settings), 'sync response never leaks sync_key');

// 9. public my bookings
r = await call(`/api/public/${SLUG}/my?phone=9876543210`);
check(r.status === 200 && r.data.bookings.length === 1, 'my bookings by phone');

// helper for Telegram updates
let updateId = 1;
async function botUpdate(payload) {
  const res = await call(`/bot/${SLUG}`, { method: 'POST', body: { update_id: updateId++, ...payload } });
  return res;
}
const msg = (chatId, text) => ({ message: { chat: { id: chatId, type: 'private' }, from: { id: chatId }, text, message_id: updateId } });
const cb = (chatId, data, fromId = chatId) => ({ callback_query: { id: 'cb' + updateId, from: { id: fromId }, data, message: { chat: { id: chatId }, message_id: updateId } } });

// 10. owner connect
tgCalls.length = 0;
await botUpdate(msg(555, '/connect 000000'));
check(tgCalls.some((c) => c.params.text && c.params.text.includes('Galat')), 'wrong connect code rejected');
tgCalls.length = 0;
await botUpdate(msg(555, '/connect 123456'));
check(db.tenants[0].owner_chat_id === 555, '/connect binds owner chat id');
check(tgCalls.some((c) => c.params.text && c.params.text.includes('Connected')), 'owner gets connected message');

// 11. customer booking via bot
tgCalls.length = 0;
await botUpdate(msg(777, '/start'));
check(tgCalls.length && tgCalls[0].params.reply_markup.inline_keyboard, '/start sends main menu');

tgCalls.length = 0;
await botUpdate(cb(777, 'm:book'));
check(tgCalls.some((c) => c.method === 'sendMessage' && JSON.stringify(c.params.reply_markup || {}).includes('svc:svc-1')), 'm:book lists service button');

tgCalls.length = 0;
await botUpdate(cb(777, 'svc:svc-1'));
const dayMsg = tgCalls.find((c) => c.method === 'sendMessage');
const dayBtn = dayMsg.params.reply_markup.inline_keyboard.flat()[0];
check(dayBtn.callback_data.startsWith('day:'), 'svc shows day buttons');

tgCalls.length = 0;
await botUpdate(cb(777, dayBtn.callback_data));
const slotMsg = tgCalls.find((c) => c.method === 'sendMessage');
check(slotMsg && slotMsg.params.reply_markup && slotMsg.params.reply_markup.inline_keyboard.flat().length > 0, 'day shows slot buttons');
const slotBtn = slotMsg.params.reply_markup.inline_keyboard.flat()[0];

tgCalls.length = 0;
await botUpdate(cb(777, slotBtn.callback_data));
check(tgCalls.some((c) => c.params.text && c.params.text.includes('naam')), 'slot asks for name');

await botUpdate(msg(777, 'Ravi Bot'));
tgCalls.length = 0;
await botUpdate(msg(777, '9876543210'));
check(tgCalls.some((c) => c.params.text && c.params.text.includes('Confirm booking?')), 'phone asks confirmation');

tgCalls.length = 0;
await botUpdate(cb(777, 'cf:yes'));
check(db.bookings.some((b) => b.customer_name === 'Ravi Bot' && b.customer_chat_id === 777), 'bot booking saved');
check(tgCalls.some((c) => c.params.chat_id === 555 && c.params.text && c.params.text.includes('New booking')), 'owner notified of bot booking');
const botBooking = db.bookings.find((b) => b.customer_name === 'Ravi Bot');

// 12. owner marks booking completed -> customer gets review link
tgCalls.length = 0;
await botUpdate(cb(555, `st:${botBooking.uuid}:completed`, 555));
check(db.bookings.find((b) => b.uuid === botBooking.uuid).status === 'completed', 'owner completes booking');
check(tgCalls.some((c) => c.params.chat_id === 777 && c.params.text && c.params.text.includes('Thank you')), 'customer gets thank-you + review');
check(tgCalls.some((c) => c.params.chat_id === 777 && JSON.stringify(c.params.reply_markup || {}).includes('Leave a review')), 'review button sent');

// 13. non-owner cannot change status
tgCalls.length = 0;
await botUpdate(cb(777, `st:${botBooking.uuid}:cancelled`, 777));
check(db.bookings.find((b) => b.uuid === botBooking.uuid).status === 'completed', 'non-owner status change blocked');

// 14. app pushes status change and syncs down
tgCalls.length = 0;
r = await call('/api/sync', { method: 'POST', headers: { 'x-tenant': SLUG, 'x-key': KEY }, body: {
  since: 0, push: { settings, services: [], bookings: [{ ...botBooking, status: 'confirmed', updated_at: now + 5 }] },
} });
check(r.status === 200, 'sync accepts booking update from app');
check(db.bookings.find((b) => b.uuid === botBooking.uuid).status === 'confirmed', 'app status update persisted');
check(tgCalls.some((c) => c.params.chat_id === 777 && c.params.text && c.params.text.includes('Booking confirmed')), 'customer notified when owner confirms in app');

// 14b. sync with unchanged status sends no duplicate notification
tgCalls.length = 0;
r = await call('/api/sync', { method: 'POST', headers: { 'x-tenant': SLUG, 'x-key': KEY }, body: {
  since: 0, push: { settings, services: [], bookings: [{ ...botBooking, status: 'confirmed', updated_at: now + 6 }] },
} });
check(tgCalls.length === 0, 'no duplicate status notification on unchanged status');

// 15. cron reminders + review run without crashing
await worker.scheduled({}, env, {});
check(true, 'scheduled reminder run completes');

console.log(`\n${passed} checks passed`);
server.close();

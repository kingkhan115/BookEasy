// Local smoke test for the D1-backed Worker (no Cloudflare account needed).
// Uses Node's built-in SQLite to emulate the D1 binding.
// Run: node test/smoke_d1.mjs
import { DatabaseSync } from 'node:sqlite';
import fs from 'node:fs';
import worker from '../src/index.js';

const schema = fs.readFileSync(new URL('../../d1/schema.sql', import.meta.url), 'utf8');
const db = new DatabaseSync(':memory:');
db.exec(schema);

function d1Prepare(sql) {
  const stmt = db.prepare(sql);
  return {
    bind(...args) {
      return {
        async all() { return { results: stmt.all(...args) }; },
        async run() { const r = stmt.run(...args); return { meta: { changes: r.changes } }; },
        async first() { return stmt.get(...args) ?? null; },
      };
    },
    async all() { return { results: stmt.all() }; },
    async run() { const r = stmt.run(); return { meta: { changes: r.changes } }; },
    async first() { return stmt.get() ?? null; },
  };
}

const env = { DB: { prepare: d1Prepare } };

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

let r = await call('/api/sync', { method: 'POST', headers: { 'x-tenant': SLUG, 'x-key': KEY }, body: {
  since: 0,
  push: { settings, services: [{ uuid: 'svc-1', name: 'Haircut', duration_min: 30, price: 150, active: true, deleted: false, updated_at: now }], bookings: [] },
} });
check(r.status === 200, 'first sync returns 200');
check(r.data.settings && r.data.settings.business_name === 'Glow Salon', 'sync returns settings');
check(r.data.services.length === 1 && r.data.services[0].uuid === 'svc-1', 'sync returns service');
const t1 = r.data.serverTime;
check(tgCalls.some((c) => c.method === 'setWebhook' && String(c.params.url).endsWith('/bot/' + SLUG)), 'sync auto-registers Telegram webhook when bot token is set');

r = await call('/api/sync', { method: 'POST', headers: { 'x-tenant': SLUG, 'x-key': 'wrong' }, body: { since: 0, push: {} } });
check(r.status === 401, 'wrong sync key rejected');

r = await call(`/api/public/${SLUG}/info`);
check(r.status === 200 && r.data.services.length === 1, 'public info lists service');
const today = r.data.today;
function addDays(iso, n) { const d = new Date(iso + 'T00:00:00Z'); d.setUTCDate(d.getUTCDate() + n); return d.toISOString().slice(0, 10); }
function dow(iso) { const d = new Date(iso + 'T00:00:00Z').getUTCDay(); return d === 0 ? 7 : d; }
let date = addDays(today, 1);
while (!r.data.work_days.includes(dow(date))) date = addDays(date, 1);

r = await call(`/api/public/${SLUG}/slots?date=${date}&service=svc-1`);
check(r.status === 200 && r.data.slots.length > 0, 'slots available on a working day');
const slot = r.data.slots[0];

r = await call(`/api/public/${SLUG}/book`, { method: 'POST', body: { service_uuid: 'svc-1', date, time: slot, name: 'Ravi Kumar', phone: '9876543210', notes: '' } });
check(r.status === 200 && r.data.booking.status === 'confirmed' && r.data.booking.code, 'public booking created');
const publicCode = r.data.booking.code;

r = await call(`/api/public/${SLUG}/book`, { method: 'POST', body: { service_uuid: 'svc-1', date, time: slot, name: 'Other', phone: '9876500000', notes: '' } });
check(r.status === 400, 'overlapping public booking rejected');

r = await call(`/api/public/${SLUG}/book`, { method: 'POST', body: { service_uuid: 'svc-1', date, time: '11:00', name: 'X', phone: '12345', notes: '' } });
check(r.status === 400, 'invalid phone rejected');

r = await call('/api/sync', { method: 'POST', headers: { 'x-tenant': SLUG, 'x-key': KEY }, body: { since: t1, push: { settings } } });
check(r.status === 200 && r.data.bookings.some((b) => b.code === publicCode), 'app sync pulls public booking');
check(!('sync_key' in (r.data.settings || {})), 'sync response never leaks sync_key');

r = await call(`/api/public/${SLUG}/my?phone=9876543210`);
check(r.status === 200 && r.data.bookings.length === 1, 'my bookings by phone');

let updateId = 1;
async function botUpdate(payload) { return call(`/bot/${SLUG}`, { method: 'POST', body: { update_id: updateId++, ...payload } }); }
const msg = (chatId, text) => ({ message: { chat: { id: chatId, type: 'private' }, from: { id: chatId }, text, message_id: updateId } });
const cb = (chatId, data, fromId = chatId) => ({ callback_query: { id: 'cb' + updateId, from: { id: fromId }, data, message: { chat: { id: chatId }, message_id: updateId } } });

tgCalls.length = 0;
await botUpdate(msg(555, '/connect 000000'));
check(tgCalls.some((c) => c.params.text && c.params.text.includes('Galat')), 'wrong connect code rejected');
tgCalls.length = 0;
await botUpdate(msg(555, '/connect 123456'));
const tenantRow = db.prepare('SELECT owner_chat_id FROM tenants WHERE slug=?').get(SLUG);
check(tenantRow.owner_chat_id === 555, '/connect binds owner chat id');
check(tgCalls.some((c) => c.params.text && c.params.text.includes('Connected')), 'owner gets connected message');

tgCalls.length = 0;
await botUpdate(msg(777, '/start'));
check(tgCalls.length && tgCalls[0].params.reply_markup.inline_keyboard, '/start sends main menu');

tgCalls.length = 0;
await botUpdate(cb(777, 'm:book'));
check(tgCalls.some((c) => c.method === 'sendMessage' && JSON.stringify(c.params.reply_markup || {}).includes('svc:svc-1')), 'm:book lists service button');

tgCalls.length = 0;
await botUpdate(cb(777, 'svc:svc-1'));
const dayMsg = tgCalls.find((c) => c.method === 'sendMessage');
const dayButtons = dayMsg.params.reply_markup.inline_keyboard.flat();
// Aaj ke slots shaam ko khatam ho sakte hain (shop close) — pehla future button chuno jisme slots hon.
const dayBtn = dayButtons[dayButtons.length - 1];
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
const botBooking = db.prepare("SELECT * FROM bookings WHERE customer_name='Ravi Bot'").get();
check(!!botBooking && botBooking.customer_chat_id === 777, 'bot booking saved');
check(tgCalls.some((c) => c.params.chat_id === 555 && c.params.text && c.params.text.includes('New booking')), 'owner notified of bot booking');

tgCalls.length = 0;
await botUpdate(cb(555, `st:${botBooking.uuid}:completed`, 555));
check(db.prepare('SELECT status FROM bookings WHERE uuid=?').get(botBooking.uuid).status === 'completed', 'owner completes booking');
check(tgCalls.some((c) => c.params.chat_id === 777 && c.params.text && c.params.text.includes('Thank you')), 'customer gets thank-you + review');
check(tgCalls.some((c) => c.params.chat_id === 777 && JSON.stringify(c.params.reply_markup || {}).includes('Leave a review')), 'review button sent');

tgCalls.length = 0;
await botUpdate(cb(777, `st:${botBooking.uuid}:cancelled`, 777));
check(db.prepare('SELECT status FROM bookings WHERE uuid=?').get(botBooking.uuid).status === 'completed', 'non-owner status change blocked');

tgCalls.length = 0;
r = await call('/api/sync', { method: 'POST', headers: { 'x-tenant': SLUG, 'x-key': KEY }, body: {
  since: 0, push: { settings, services: [], bookings: [{ ...botBooking, status: 'confirmed', updated_at: now + 5 }] },
} });
check(r.status === 200, 'sync accepts booking update from app');
check(db.prepare('SELECT status FROM bookings WHERE uuid=?').get(botBooking.uuid).status === 'confirmed', 'app status update persisted');
check(tgCalls.some((c) => c.params.chat_id === 777 && c.params.text && c.params.text.includes('Booking confirmed')), 'customer notified when owner confirms in app');

tgCalls.length = 0;
r = await call('/api/sync', { method: 'POST', headers: { 'x-tenant': SLUG, 'x-key': KEY }, body: {
  since: 0, push: { settings, services: [], bookings: [{ ...botBooking, status: 'confirmed', updated_at: now + 6 }] },
} });
check(tgCalls.length === 0, 'no duplicate status notification on unchanged status');

await worker.scheduled({}, env, {});
check(true, 'scheduled reminder run completes');

console.log(`\n${passed} checks passed`);

/**
 * BookEasy Cloudflare Worker
 * ------------------------------------------------------------------
 * Free cloud side of the BookEasy system (no VPS):
 *   - POST /api/sync                  offline-first sync for the Android app
 *   - GET  /api/public/:slug/info     public booking page data
 *   - GET  /api/public/:slug/slots    available slots for a service/date
 *   - POST /api/public/:slug/book     create a booking from the booking page
 *   - GET  /api/public/:slug/my       bookings by phone number
 *   - POST /bot/:slug                 Telegram bot webhook (customer + owner)
 *   - scheduled()                     reminders + review requests (cron)
 * Storage: Supabase Postgres via REST (service_role key as Worker secret).
 */

const STATUSES = ['pending', 'confirmed', 'completed', 'cancelled', 'no_show'];
const ACTIVE = ['pending', 'confirmed'];
const MAX_DAYS_AHEAD = 30;
const DAY = 24 * 60 * 60 * 1000;
const HOUR = 60 * 60 * 1000;

// ------------------------------------------------------------------ utils

function json(data, status = 200) {
  return new Response(JSON.stringify(data), {
    status,
    headers: { 'content-type': 'application/json; charset=utf-8', 'cache-control': 'no-store' },
  });
}
function err(message, status = 400) {
  return json({ error: message }, status);
}
function str(v, d = '') {
  return v === undefined || v === null ? d : String(v);
}
function num(v, d = 0) {
  const n = Number(v);
  return Number.isFinite(n) ? n : d;
}
function int(v, d = 0) {
  const n = parseInt(v, 10);
  return Number.isFinite(n) ? n : d;
}
function bool(v, d = false) {
  if (v === undefined || v === null) return d;
  return v === true || v === 1 || v === '1' || v === 'true';
}
function clamp(n, lo, hi) {
  return Math.min(hi, Math.max(lo, n));
}
function esc(s) {
  return String(s ?? '')
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;');
}
function randomHex(bytes) {
  const a = new Uint8Array(bytes);
  crypto.getRandomValues(a);
  return Array.from(a, (b) => b.toString(16).padStart(2, '0')).join('').toUpperCase();
}
function validHhmm(v) {
  return /^([01]\d|2[0-3]):[0-5]\d$/.test(String(v || ''));
}
function parseHhmm(v) {
  const [h, m] = String(v || '').split(':').map((x) => parseInt(x, 10));
  return (h || 0) * 60 + (m || 0);
}
function fmtHhmm(mins) {
  return `${String(Math.floor(mins / 60)).padStart(2, '0')}:${String(mins % 60).padStart(2, '0')}`;
}
function time12(hhmm) {
  const m = parseHhmm(hhmm);
  const h = Math.floor(m / 60) % 24;
  const mm = m % 60;
  const suffix = h < 12 ? 'AM' : 'PM';
  const h12 = h % 12 || 12;
  return `${h12}:${String(mm).padStart(2, '0')} ${suffix}`;
}
function prettyDate(iso) {
  const d = new Date(`${iso}T00:00:00Z`);
  if (Number.isNaN(d.getTime())) return str(iso);
  return d.toLocaleDateString('en-IN', { weekday: 'short', day: '2-digit', month: 'short', timeZone: 'UTC' });
}
function fmtMoney(v, cur = '₹') {
  const n = num(v, 0);
  return n === Math.trunc(n) ? `${cur}${Math.trunc(n)}` : `${cur}${n.toFixed(2)}`;
}
function normalizePhone(raw) {
  let d = String(raw || '').replace(/\D/g, '');
  if (d.length === 12 && d.startsWith('91')) d = d.slice(2);
  else if (d.length === 11 && d.startsWith('0')) d = d.slice(1);
  else if (d.length === 13 && d.startsWith('091')) d = d.slice(3);
  return d.length === 10 && '6789'.includes(d[0]) ? d : null;
}
function workDaysList(t) {
  return String(t.work_days || '')
    .split(',')
    .map((x) => parseInt(x, 10))
    .filter((n) => n >= 1 && n <= 7);
}
function normalizeWorkDays(raw) {
  let days = [];
  if (Array.isArray(raw)) days = raw.map((x) => parseInt(x, 10));
  else days = String(raw || '').split(',').map((x) => parseInt(x, 10));
  days = [...new Set(days.filter((n) => n >= 1 && n <= 7))].sort();
  return (days.length ? days : [1, 2, 3, 4, 5, 6]).join(',');
}
function tzOf(t) {
  return (t && t.timezone) || 'Asia/Kolkata';
}
function localDateTimeParts(tz, date = new Date()) {
  let parts;
  try {
    parts = new Intl.DateTimeFormat('en-CA', {
      timeZone: tz, year: 'numeric', month: '2-digit', day: '2-digit',
      hour: '2-digit', minute: '2-digit', hourCycle: 'h23',
    }).formatToParts(date);
  } catch (_) {
    return localDateTimeParts('Asia/Kolkata', date);
  }
  const get = (t) => parts.find((p) => p.type === t)?.value;
  return {
    date: `${get('year')}-${get('month')}-${get('day')}`,
    time: `${get('hour')}:${get('minute')}`,
  };
}
function addDaysIso(iso, n) {
  const d = new Date(`${iso}T00:00:00Z`);
  d.setUTCDate(d.getUTCDate() + n);
  return d.toISOString().slice(0, 10);
}
function isWorkday(t, iso) {
  const dow = new Date(`${iso}T00:00:00Z`).getUTCDay();
  const isoDay = dow === 0 ? 7 : dow;
  return workDaysList(t).includes(isoDay);
}
function tzOffsetMs(date, tz) {
  let parts;
  try {
    parts = new Intl.DateTimeFormat('en-US', {
      timeZone: tz, hourCycle: 'h23', year: 'numeric', month: '2-digit', day: '2-digit',
      hour: '2-digit', minute: '2-digit', second: '2-digit',
    }).formatToParts(date);
  } catch (_) {
    return tzOffsetMs(date, 'Asia/Kolkata');
  }
  const g = (t) => parseInt(parts.find((p) => p.type === t).value, 10);
  const asUtc = Date.UTC(g('year'), g('month') - 1, g('day'), g('hour'), g('minute'), g('second'));
  return asUtc - date.getTime();
}
function zonedToUtcMs(dateStr, hhmm, tz) {
  const [y, m, d] = String(dateStr).split('-').map(Number);
  const [hh, mm] = String(hhmm).split(':').map(Number);
  const guess = Date.UTC(y, (m || 1) - 1, d || 1, hh || 0, mm || 0);
  return guess - tzOffsetMs(new Date(guess), tz);
}

// ------------------------------------------------------------------ D1 (Cloudflare SQLite) adapter
// Implements the small subset of the old Supabase-REST interface used by this worker.

function parseQuery(qs) {
  const out = { filters: [], order: null, limit: null, select: '*' };
  for (const part of String(qs || '').split('&')) {
    if (!part) continue;
    const i = part.indexOf('=');
    const k = i >= 0 ? decodeURIComponent(part.slice(0, i)) : part;
    const v = i >= 0 ? decodeURIComponent(part.slice(i + 1)) : '';
    if (k === 'select') { out.select = v || '*'; continue; }
    if (k === 'order') { const [col, dir] = v.split('.'); out.order = { col, dir: dir === 'desc' ? 'DESC' : 'ASC' }; continue; }
    if (k === 'limit') { out.limit = parseInt(v, 10) || null; continue; }
    if (k === 'on_conflict') continue;
    // filter: col=op.value  (eq, neq, gt, gte, lt, lte, in.(...))
    const m = v.match(/^(eq|neq|gt|gte|lt|lte|in)\.(.*)$/s);
    if (m) {
      const op = m[1];
      let val = m[2];
      if (op === 'in') {
        const inner = val.replace(/^\(/, '').replace(/\)$/, '');
        out.filters.push({ col: k, op: 'in', val: inner.split(',') });
      } else {
        // decode %2C etc already done; booleans stored as 0/1
        // NOTE: digit strings ko Number mat banao — D1 me JS number REAL bind hota hai
        // (8564063494 -> 8564063494.0) jisse TEXT phone column match nahi karta tha
        // aur "/my" bookings empty aa rahi thi. Typed columns ki affinity
        // (INTEGER/REAL) string ko khud convert kar deti hai, isliye string hi rakho.
        if (val === 'true') val = 1;
        else if (val === 'false') val = 0;
        out.filters.push({ col: k, op, val });
      }
    }
  }
  return out;
}

const OP_SQL = { eq: '=', neq: '!=', gt: '>', gte: '>=', lt: '<', lte: '<=' };

class Sb {
  constructor(env) {
    this.db = env.DB;
  }
  _ensure() {
    if (!this.db) throw new Error('D1 database binding (DB) is not configured');
  }
  _shapeOut(table, row) {
    if (!row) return row;
    if (table === 'chat_state' && typeof row.data === 'string') {
      try { row.data = JSON.parse(row.data); } catch (_) { row.data = {}; }
    }
    return row;
  }
  _shapeIn(table, row) {
    if (!row) return row;
    const out = { ...row };
    if (table === 'chat_state' && out.data && typeof out.data === 'object') {
      out.data = JSON.stringify(out.data);
    }
    return out;
  }
  async select(table, query) {
    this._ensure();
    const q = parseQuery(query);
    const cols = q.select && q.select !== '*' ? q.select.split(',').map((s) => s.trim()).join(', ') : '*';
    const where = [];
    const args = [];
    for (const f of q.filters) {
      if (f.op === 'in') {
        where.push(`${f.col} IN (${f.val.map(() => '?').join(',')})`);
        args.push(...f.val.map((v) => (v === 'true' ? 1 : v === 'false' ? 0 : v)));
      } else {
        where.push(`${f.col} ${OP_SQL[f.op] || '='} ?`);
        args.push(f.val);
      }
    }
    let sql = `SELECT ${cols} FROM ${table}`;
    if (where.length) sql += ` WHERE ${where.join(' AND ')}`;
    if (q.order) sql += ` ORDER BY ${q.order.col} ${q.order.dir}`;
    if (q.limit) sql += ` LIMIT ${Number(q.limit)}`;
    const r = await this.db.prepare(sql).bind(...args).all();
    return ((r && r.results) || []).map((row) => this._shapeOut(table, row));
  }
  async insert(table, row) {
    this._ensure();
    const shaped = this._shapeIn(table, row);
    const cols = Object.keys(shaped);
    const sql = `INSERT INTO ${table} (${cols.join(',')}) VALUES (${cols.map(() => '?').join(',')})`;
    await this.db.prepare(sql).bind(...cols.map((c) => norm(shaped[c]))).run();
    return [row];
  }
  async upsert(table, rows, conflict) {
    this._ensure();
    const list = Array.isArray(rows) ? rows : [rows];
    if (!list.length) return [];
    const conflictCols = String(conflict).split(',').map((s) => s.trim()).filter(Boolean);
    for (const row of list) {
      const shaped = this._shapeIn(table, row);
      const cols = Object.keys(shaped);
      const updates = cols.filter((c) => !conflictCols.includes(c));
      const setSql = updates.length ? updates.map((c) => `${c}=excluded.${c}`).join(', ') : `${conflictCols[0]}=${conflictCols[0]}`;
      const sql = `INSERT INTO ${table} (${cols.join(',')}) VALUES (${cols.map(() => '?').join(',')}) ON CONFLICT(${conflictCols.join(',')}) DO UPDATE SET ${setSql}`;
      await this.db.prepare(sql).bind(...cols.map((c) => norm(shaped[c]))).run();
    }
    return list;
  }
  async patch(table, query, fields) {
    this._ensure();
    const q = parseQuery(query);
    const cols = Object.keys(fields);
    const where = [];
    const args = cols.map((c) => norm(fields[c]));
    for (const f of q.filters) {
      if (f.op === 'in') {
        where.push(`${f.col} IN (${f.val.map(() => '?').join(',')})`);
        args.push(...f.val);
      } else {
        where.push(`${f.col} ${OP_SQL[f.op] || '='} ?`);
        args.push(f.val);
      }
    }
    let sql = `UPDATE ${table} SET ${cols.map((c) => `${c}=?`).join(', ')}`;
    if (where.length) sql += ` WHERE ${where.join(' AND ')}`;
    await this.db.prepare(sql).bind(...args).run();
    return null;
  }
}
function norm(v) {
  if (v === undefined) return null;
  if (v === true) return 1;
  if (v === false) return 0;
  return v;
}
// Back-compat no-op (old code imported this name in one place? no, but keep safe)
const q = encodeURIComponent;

async function getTenant(sb, slug) {
  if (!slug) return null;
  const rows = await sb.select('tenants', `slug=eq.${q(slug)}&select=*`);
  return (rows && rows[0]) || null;
}
async function getService(sb, slug, uuid) {
  if (!uuid) return null;
  const rows = await sb.select('services', `uuid=eq.${q(uuid)}&tenant_slug=eq.${q(slug)}&deleted=eq.false&select=*`);
  return (rows && rows[0]) || null;
}
async function getBooking(sb, slug, uuid) {
  if (!uuid) return null;
  const rows = await sb.select('bookings', `uuid=eq.${q(uuid)}&tenant_slug=eq.${q(slug)}&select=*`);
  return (rows && rows[0]) || null;
}

// ------------------------------------------------------------------ row mappers

function settingsRow(slug, key, s, updatedAt) {
  return {
    slug,
    business_name: str(s.business_name, 'My Business').slice(0, 80) || 'My Business',
    business_type: str(s.business_type, 'Salon').slice(0, 30) || 'Salon',
    owner_name: str(s.owner_name).slice(0, 60),
    phone: str(s.phone).slice(0, 20),
    address: str(s.address).slice(0, 200),
    currency: str(s.currency, '₹').slice(0, 3) || '₹',
    timezone: str(s.timezone, 'Asia/Kolkata').slice(0, 60) || 'Asia/Kolkata',
    work_start: validHhmm(s.work_start) ? str(s.work_start) : '10:00',
    work_end: validHhmm(s.work_end) ? str(s.work_end) : '20:00',
    work_days: normalizeWorkDays(s.work_days),
    slot_minutes: clamp(int(s.slot_minutes, 30), 5, 240),
    lead_minutes: clamp(int(s.lead_minutes, 30), 0, 1440),
    auto_confirm: bool(s.auto_confirm, true),
    review_link: str(s.review_link).slice(0, 300),
    review_delay_minutes: clamp(int(s.review_delay_minutes, 30), 0, 10080),
    owner_chat_id: s.owner_chat_id === undefined || s.owner_chat_id === null ? null : int(s.owner_chat_id, 0) || null,
    bot_token: str(s.bot_token).slice(0, 200),
    connect_code: str(s.connect_code).slice(0, 10),
    sync_key: key,
    deleted: false,
    updated_at: updatedAt,
  };
}
function tenantSettingsOut(t) {
  return {
    business_name: t.business_name, business_type: t.business_type || 'Salon', owner_name: t.owner_name, phone: t.phone, address: t.address,
    currency: t.currency, timezone: t.timezone, work_start: t.work_start, work_end: t.work_end,
    work_days: t.work_days, slot_minutes: t.slot_minutes, lead_minutes: t.lead_minutes,
    auto_confirm: t.auto_confirm, review_link: t.review_link, review_delay_minutes: t.review_delay_minutes,
    owner_chat_id: t.owner_chat_id, bot_token: t.bot_token, connect_code: t.connect_code,
    updated_at: t.updated_at,
  };
}
function mapService(r, slug, updatedAt) {
  return {
    uuid: str(r.uuid),
    tenant_slug: slug,
    name: str(r.name, 'Service').slice(0, 60) || 'Service',
    duration_min: clamp(int(r.duration_min, 30), 5, 480),
    price: Math.max(0, num(r.price, 0)),
    active: bool(r.active, true),
    deleted: bool(r.deleted, false),
    updated_at: updatedAt,
  };
}
function mapBooking(r, slug, updatedAt) {
  return {
    uuid: str(r.uuid),
    tenant_slug: slug,
    code: str(r.code).slice(0, 20),
    service_uuid: str(r.service_uuid),
    service_name: str(r.service_name).slice(0, 60),
    customer_name: str(r.customer_name).slice(0, 60),
    customer_phone: str(r.customer_phone).slice(0, 20),
    customer_chat_id: r.customer_chat_id === undefined || r.customer_chat_id === null ? null : int(r.customer_chat_id, 0) || null,
    date: str(r.date),
    time: str(r.time),
    end_time: str(r.end_time),
    status: STATUSES.includes(r.status) ? r.status : 'confirmed',
    notes: str(r.notes).slice(0, 300),
    price: Math.max(0, num(r.price, 0)),
    reminded_24h: bool(r.reminded_24h, false),
    reminded_2h: bool(r.reminded_2h, false),
    review_sent: bool(r.review_sent, false),
    created_at: str(r.created_at),
    deleted: bool(r.deleted, false),
    updated_at: updatedAt,
  };
}
function serviceOut(r) {
  return {
    uuid: r.uuid, name: r.name, duration_min: r.duration_min, price: r.price,
    active: r.active, deleted: r.deleted, updated_at: r.updated_at,
  };
}
function bookingOut(r) {
  return {
    uuid: r.uuid, code: r.code, service_uuid: r.service_uuid, service_name: r.service_name,
    customer_name: r.customer_name, customer_phone: r.customer_phone, customer_chat_id: r.customer_chat_id,
    date: r.date, time: r.time, end_time: r.end_time, status: r.status, notes: r.notes, price: r.price,
    reminded_24h: r.reminded_24h, reminded_2h: r.reminded_2h, review_sent: r.review_sent,
    created_at: r.created_at, deleted: r.deleted, updated_at: r.updated_at,
  };
}
function publicBooking(r) {
  return {
    uuid: r.uuid, code: r.code, service_uuid: r.service_uuid, service_name: r.service_name,
    customer_name: r.customer_name, customer_phone: r.customer_phone, date: r.date, time: r.time,
    end_time: r.end_time, status: r.status, notes: r.notes, price: r.price, pretty_date: prettyDate(r.date),
  };
}

// ------------------------------------------------------------------ availability + booking

async function availableSlots(sb, tenant, service, dateIso) {
  dateIso = str(dateIso);
  if (!/^\d{4}-\d{2}-\d{2}$/.test(dateIso) || Number.isNaN(new Date(`${dateIso}T00:00:00Z`).getTime())) {
    return { slots: [], error: 'Invalid date.' };
  }
  const now = localDateTimeParts(tzOf(tenant));
  const today = now.date;
  if (dateIso < today) return { slots: [], error: 'Past date.' };
  if (dateIso > addDaysIso(today, MAX_DAYS_AHEAD)) return { slots: [], error: `Only bookings up to ${MAX_DAYS_AHEAD} days ahead are allowed.` };
  if (!isWorkday(tenant, dateIso)) return { slots: [] };

  const open = parseHhmm(tenant.work_start);
  const close = parseHhmm(tenant.work_end);
  if (close <= open) return { slots: [] };
  const step = Math.max(5, int(tenant.slot_minutes, 30));
  const dur = Math.max(5, int(service.duration_min, step));
  const lead = Math.max(0, int(tenant.lead_minutes, 0));
  const rows = await sb.select(
    'bookings',
    `tenant_slug=eq.${q(tenant.slug)}&date=eq.${q(dateIso)}&status=in.(pending,confirmed)&deleted=eq.false&select=time,end_time`
  );
  const booked = (rows || []).map((r) => [parseHhmm(r.time), parseHhmm(r.end_time)]);
  const nowMin = parseHhmm(now.time);
  const slots = [];
  for (let t = open; t + dur <= close; t += step) {
    const futureOk = dateIso > today || t >= nowMin + lead;
    const free = !booked.some(([bs, be]) => t < be && t + dur > bs);
    if (futureOk && free) slots.push(fmtHhmm(t));
  }
  return { slots };
}

async function createBooking(sb, tenant, { service, dateIso, time, name, phone, chatId = null, notes = '' }) {
  const cleanName = String(name || '').trim().replace(/\s+/g, ' ').slice(0, 60);
  if (cleanName.length < 2) return { error: 'Please enter your name.' };
  const cleanPhone = normalizePhone(phone);
  if (!cleanPhone) return { error: 'Please enter a valid 10-digit mobile number.' };
  const { slots, error } = await availableSlots(sb, tenant, service, dateIso);
  if (error) return { error };
  if (!slots.includes(time)) return { error: 'This slot is no longer available. Please choose another time.' };
  const now = Date.now();
  let code = randomHex(3);
  for (let i = 0; i < 5; i++) {
    const ex = await sb.select('bookings', `tenant_slug=eq.${q(tenant.slug)}&code=eq.${q(code)}&select=uuid`);
    if (!ex || !ex.length) break;
    code = randomHex(3);
  }
  const row = {
    uuid: crypto.randomUUID(),
    tenant_slug: tenant.slug,
    code,
    service_uuid: service.uuid,
    service_name: service.name,
    customer_name: cleanName,
    customer_phone: cleanPhone,
    customer_chat_id: chatId,
    date: dateIso,
    time,
    end_time: fmtHhmm(parseHhmm(time) + Math.max(5, int(service.duration_min, 30))),
    status: bool(tenant.auto_confirm, true) ? 'confirmed' : 'pending',
    notes: String(notes || '').trim().slice(0, 300),
    price: num(service.price, 0),
    reminded_24h: false,
    reminded_2h: false,
    review_sent: false,
    created_at: new Date(now).toISOString(),
    deleted: false,
    updated_at: now,
  };
  await sb.insert('bookings', row);
  return { booking: row };
}

// ------------------------------------------------------------------ sync API

async function handleSync(request, env) {
  const sb = new Sb(env);
  const slug = String(request.headers.get('x-tenant') || '').trim().toLowerCase();
  const key = String(request.headers.get('x-key') || '').trim();
  if (!slug || !key) return err('Missing tenant/key', 401);
  let body;
  try { body = await request.json(); } catch (_) { return err('Invalid JSON'); }
  const push = body.push || {};
  const since = num(body.since, 0);
  const now = Date.now();

  let tenant = await getTenant(sb, slug);
  const ps = push.settings;
  if (!tenant) {
    // First sync for this slug claims it with the provided sync key.
    if (!ps || !String(ps.business_name || '').trim()) return err('Unknown tenant', 404);
    const row = settingsRow(slug, key, ps, now);
    await sb.insert('tenants', row);
    tenant = await getTenant(sb, slug);
  } else if (tenant.sync_key !== key) {
    return err('Invalid sync key', 401);
  }

  // Settings: the app is authoritative. Never blank out owner_chat_id that the
  // Telegram /connect flow saved on the server. Server stamps updated_at = now.
  if (ps) {
    const patch = settingsRow(slug, key, ps, now);
    delete patch.slug;
    delete patch.sync_key;
    if (patch.owner_chat_id === null && tenant.owner_chat_id !== null && tenant.owner_chat_id !== undefined) {
      patch.owner_chat_id = tenant.owner_chat_id;
    }
    if (!patch.bot_token && tenant.bot_token) patch.bot_token = tenant.bot_token;
    if (!patch.connect_code && tenant.connect_code) patch.connect_code = tenant.connect_code;
    if (!patch.business_type && tenant.business_type) patch.business_type = tenant.business_type;
    await sb.patch('tenants', `slug=eq.${q(slug)}`, patch);
  }

  // Services + bookings: pushed rows are local pending changes (dirty=1) so they
  // win, stamped with server time so clocks never need to match across devices.
  const svcIn = Array.isArray(push.services) ? push.services : [];
  if (svcIn.length) {
    const rows = svcIn.filter((r) => str(r.uuid)).map((r) => mapService(r, slug, now));
    if (rows.length) await sb.upsert('services', rows, 'uuid');
  }
  const bkIn = Array.isArray(push.bookings) ? push.bookings : [];
  const transitioned = [];
  if (bkIn.length) {
    const rows = bkIn.filter((r) => str(r.uuid) && str(r.date) && str(r.time)).map((r) => mapBooking(r, slug, now));
    if (rows.length) {
      // Remember bookings whose status the app just changed (Pending -> Confirmed,
      // Confirmed -> Done/Cancel, etc.) so the customer gets a Telegram update.
      for (const row of rows) {
        const prev = await getBooking(sb, slug, row.uuid);
        if (prev && prev.status !== row.status) {
          row.customer_chat_id = row.customer_chat_id ?? prev.customer_chat_id ?? null;
          transitioned.push(row);
        }
      }
      await sb.upsert('bookings', rows, 'uuid');
    }
  }

  tenant = await getTenant(sb, slug);

  // Register the Telegram webhook automatically whenever a bot token is saved.
  if (tenant && tenant.bot_token) {
    const hookUrl = `${new URL(request.url).origin}/bot/${slug}`;
    const stamp = `${tenant.bot_token}|${hookUrl}`;
    if (tenant.webhook_token !== stamp) {
      try {
        const hook = await tg(tenant, 'setWebhook', { url: hookUrl, allowed_updates: ['message', 'callback_query'] });
        if (hook && hook.ok) {
          await sb.patch('tenants', `slug=eq.${q(slug)}`, { webhook_token: stamp });
        }
      } catch (e) {
        console.error('setWebhook error', e);
      }
    }
  }

  for (const row of transitioned) {
    if (row.deleted) continue;
    try {
      if (row.status === 'completed' && tenant.review_link && !row.review_sent) {
        row.review_sent = true;
        await sb.patch('bookings', `uuid=eq.${q(row.uuid)}`, { review_sent: true, updated_at: now });
      }
      await notifyCustomerStatus(tenant, row, row.status);
    } catch (e) {
      console.error('sync transition notify error', e);
    }
  }
  const services = await sb.select('services', `tenant_slug=eq.${q(slug)}&updated_at=gt.${since}&order=updated_at.asc`);
  const bookings = await sb.select('bookings', `tenant_slug=eq.${q(slug)}&updated_at=gt.${since}&order=updated_at.asc&limit=500`);
  const settingsOut = Number(tenant.updated_at) > since ? tenantSettingsOut(tenant) : null;
  return json({
    serverTime: now,
    settings: settingsOut,
    services: (services || []).map(serviceOut),
    bookings: (bookings || []).map(bookingOut),
  });
}

// ------------------------------------------------------------------ public API

async function handleApi(request, env, url) {
  const method = request.method;
  if (url.pathname === '/api/sync' && method === 'POST') {
    try { return await handleSync(request, env); } catch (e) { return err(String(e.message || e), 500); }
  }
  const m = url.pathname.match(/^\/api\/public\/([^/]+)\/(info|slots|book|my)$/);
  if (!m) return err('Not found', 404);
  const slug = decodeURIComponent(m[1]).toLowerCase();
  const action = m[2];
  try {
    const sb = new Sb(env);
    const tenant = await getTenant(sb, slug);
    if (!tenant || tenant.deleted) return err('Business not found', 404);

    if (action === 'info' && method === 'GET') {
      const services = await sb.select('services', `tenant_slug=eq.${q(slug)}&active=eq.true&deleted=eq.false&order=name.asc&select=*`);
      const now = localDateTimeParts(tzOf(tenant));
      return json({
        slug: tenant.slug, business_name: tenant.business_name, business_type: tenant.business_type || 'Salon', address: tenant.address, phone: tenant.phone,
        currency: tenant.currency, work_days: workDaysList(tenant), work_start: tenant.work_start, work_end: tenant.work_end,
        slot_minutes: tenant.slot_minutes, timezone: tenant.timezone, today: now.date,
        max_date: addDaysIso(now.date, MAX_DAYS_AHEAD),
        services: (services || []).map((s) => ({ uuid: s.uuid, name: s.name, duration_min: s.duration_min, price: s.price })),
      });
    }

    if (action === 'slots' && method === 'GET') {
      const date = url.searchParams.get('date') || '';
      const uuid = url.searchParams.get('service') || '';
      const service = await getService(sb, slug, uuid);
      if (!service || !service.active) return err('Service not found', 404);
      const out = await availableSlots(sb, tenant, service, date);
      return json({ date, slots: out.slots, error: out.error || null });
    }

    if (action === 'book' && method === 'POST') {
      let body;
      try { body = await request.json(); } catch (_) { return err('Invalid JSON'); }
      const service = await getService(sb, slug, str(body.service_uuid));
      if (!service || !service.active) return err('Service not found', 404);
      const out = await createBooking(sb, tenant, {
        service, dateIso: str(body.date), time: str(body.time), name: str(body.name),
        phone: str(body.phone), notes: str(body.notes),
      });
      if (out.error) return err(out.error, 400);
      await notifyOwnerNewBooking(sb, tenant, out.booking);
      return json({
        message: out.booking.status === 'confirmed' ? 'Booking confirmed!' : 'Booking request received!',
        booking: publicBooking(out.booking),
      });
    }

    if (action === 'my' && method === 'GET') {
      const clean = normalizePhone(url.searchParams.get('phone'));
      if (!clean) return err('Valid 10-digit mobile number daalein');
      const today = localDateTimeParts(tzOf(tenant)).date;
      const from = addDaysIso(today, -7);
      const rows = await sb.select(
        'bookings',
        `tenant_slug=eq.${q(slug)}&customer_phone=eq.${q(clean)}&date=gte.${from}&deleted=eq.false&order=date.desc,time.desc&limit=20`
      );
      return json({ phone: clean, bookings: (rows || []).map(publicBooking) });
    }
    return err('Not found', 404);
  } catch (e) {
    return err(String(e.message || e), 500);
  }
}

// ------------------------------------------------------------------ Telegram API

async function tg(tenant, method, params) {
  if (!tenant.bot_token) return null;
  try {
    const r = await fetch(`https://api.telegram.org/bot${tenant.bot_token}/${method}`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(params || {}),
    });
    return await r.json().catch(() => null);
  } catch (_) {
    return null;
  }
}
async function send(tenant, chatId, text, replyMarkup) {
  if (!tenant.bot_token || !chatId) return null;
  const params = { chat_id: chatId, text, parse_mode: 'HTML', disable_web_page_preview: true };
  if (replyMarkup) params.reply_markup = replyMarkup;
  return tg(tenant, 'sendMessage', params);
}
function mainMenu(isOwner) {
  const rows = [
    [{ text: '📅 Book Appointment', callback_data: 'm:book' }],
    [{ text: '📋 My Bookings', callback_data: 'm:my' }],
    [{ text: '📍 Contact & Hours', callback_data: 'm:contact' }],
  ];
  if (isOwner) rows.push([{ text: '🛠 Admin help', callback_data: 'm:admin' }]);
  return { inline_keyboard: rows };
}
function bookingDetail(tenant, b) {
  return [
    `✂️ ${esc(b.service_name)} — ${fmtMoney(b.price, tenant.currency)}`,
    `📅 ${prettyDate(b.date)} at ${time12(b.time)}`,
    `👤 ${esc(b.customer_name)}`,
    `📞 ${esc(b.customer_phone)}`,
  ].join('\n');
}

async function notifyOwnerNewBooking(sb, tenant, booking) {
  if (!tenant.bot_token || !tenant.owner_chat_id) return;
  const text = `🔔 <b>New booking #${esc(booking.code)}</b>\n\n${bookingDetail(tenant, booking)}`;
  const rows = [];
  if (booking.status === 'pending') {
    rows.push([
      { text: '✅ Confirm', callback_data: `st:${booking.uuid}:confirmed` },
      { text: '❌ Cancel', callback_data: `st:${booking.uuid}:cancelled` },
    ]);
  } else {
    rows.push([
      { text: '✅ Done', callback_data: `st:${booking.uuid}:completed` },
      { text: '🚫 No-show', callback_data: `st:${booking.uuid}:no_show` },
      { text: '❌ Cancel', callback_data: `st:${booking.uuid}:cancelled` },
    ]);
  }
  await send(tenant, tenant.owner_chat_id, text, { inline_keyboard: rows });
}

async function notifyCustomerStatus(tenant, booking, status) {
  if (!booking.customer_chat_id || !tenant.bot_token) return;
  const head = `Booking #${esc(booking.code)} — ${esc(booking.service_name)}\n📅 ${prettyDate(booking.date)} at ${time12(booking.time)}`;
  if (status === 'confirmed') {
    await send(tenant, booking.customer_chat_id, `✅ <b>Booking confirmed!</b>\n\n${head}\n\nMilne par apna booking code batayein.`);
  } else if (status === 'completed') {
    if (tenant.review_link) {
      await send(
        tenant, booking.customer_chat_id,
        `🎉 <b>Thank you for visiting ${esc(tenant.business_name)}!</b>\n\n${head}\n\nAapka anubhav kaisa raha? Ek chhota review humare liye bahut madad karega 🙏`,
        { inline_keyboard: [[{ text: '⭐ Leave a review', url: tenant.review_link }]] }
      );
    } else {
      await send(tenant, booking.customer_chat_id, `🎉 <b>Thank you for visiting ${esc(tenant.business_name)}!</b>\n\n${head}\n\nPhir milte hain 🙏`);
    }
  } else if (status === 'cancelled') {
    await send(tenant, booking.customer_chat_id, `❌ Booking #${esc(booking.code)} cancel kar di gayi hai.\n\nDobara book karne ke liye /start bhejein.`);
  }
}

async function getState(sb, slug, chatId) {
  const rows = await sb.select('chat_state', `tenant_slug=eq.${q(slug)}&chat_id=eq.${chatId}&select=*`);
  return (rows && rows[0]) || null;
}
async function setState(sb, slug, chatId, state, data) {
  await sb.upsert(
    'chat_state',
    [{ tenant_slug: slug, chat_id: chatId, state, data: data || {}, updated_at: Date.now() }],
    'tenant_slug,chat_id'
  );
}
async function clearState(sb, slug, chatId) {
  await setState(sb, slug, chatId, null, {});
}

function ownerHelpText() {
  return [
    '<b>Owner commands</b>',
    '/today — aaj ki bookings',
    '/upcoming — next 7 days ki bookings',
    '/stats — is mahine ka summary',
    '/help — ye madad',
    '',
    'Nayi booking aane par yahin notification aayegi — Done / No-show / Cancel buttons ke saath.',
  ].join('\n');
}

async function handleOwnerCommand(sb, tenant, chatId, text) {
  const tz = tzOf(tenant);
  const today = localDateTimeParts(tz).date;
  if (text.startsWith('/today')) {
    const rows = await sb.select('bookings', `tenant_slug=eq.${q(tenant.slug)}&date=eq.${today}&deleted=eq.false&order=time.asc&select=*`);
    const list = (rows || []).filter((b) => b.status !== 'cancelled');
    if (!list.length) { await send(tenant, chatId, `📅 Aaj (${prettyDate(today)}) koi booking nahi hai.`); return; }
    const lines = list.map((b) => `• ${time12(b.time)} — ${esc(b.customer_name)} (${esc(b.service_name)}) — #${esc(b.code)} [${esc(b.status)}]`);
    await send(tenant, chatId, `📅 <b>Today — ${prettyDate(today)}</b>\n\n${lines.join('\n')}`);
    return;
  }
  if (text.startsWith('/upcoming')) {
    const to = addDaysIso(today, 7);
    const rows = await sb.select('bookings', `tenant_slug=eq.${q(tenant.slug)}&date=gte.${today}&date=lte.${to}&status=in.(pending,confirmed)&deleted=eq.false&order=date.asc,time.asc&limit=40&select=*`);
    if (!rows || !rows.length) { await send(tenant, chatId, '🗓️ Next 7 days me koi upcoming booking nahi hai.'); return; }
    const lines = rows.map((b) => `• ${prettyDate(b.date)} ${time12(b.time)} — ${esc(b.customer_name)} (${esc(b.service_name)}) [${esc(b.status)}]`);
    await send(tenant, chatId, `🗓️ <b>Upcoming (7 days)</b>\n\n${lines.join('\n')}`);
    return;
  }
  if (text.startsWith('/stats')) {
    const month = today.slice(0, 7);
    const rows = await sb.select('bookings', `tenant_slug=eq.${q(tenant.slug)}&date=gte.${month}-01&date=lte.${month}-31&deleted=eq.false&select=*`);
    const all = rows || [];
    const completed = all.filter((b) => b.status === 'completed');
    const revenue = completed.reduce((sum, b) => sum + num(b.price, 0), 0);
    const pending = all.filter((b) => b.status === 'pending' && b.date >= today).length;
    await send(
      tenant, chatId,
      `📊 <b>This month (${month})</b>\n\nTotal bookings: ${all.filter((b) => b.status !== 'cancelled').length}\nCompleted: ${completed.length}\nRevenue (completed): ${fmtMoney(revenue, tenant.currency)}\nPending confirmation: ${pending}`
    );
  }
}

async function handleMessage(sb, tenant, msg) {
  const chat = msg.chat || {};
  const chatId = chat.id;
  if (!chatId) return;
  const text = String(msg.text || '').trim();
  const isOwner = tenant.owner_chat_id !== null && Number(tenant.owner_chat_id) === Number(chatId);

  if (chat.type !== 'private') {
    if (text.startsWith('/start')) await send(tenant, chatId, 'Private chat me message karein taaki appointment book kar sakein.');
    return;
  }

  if (text.startsWith('/connect')) {
    const code = text.replace('/connect', '').trim();
    if (tenant.connect_code && code === tenant.connect_code) {
      await sb.patch('tenants', `slug=eq.${q(tenant.slug)}`, { owner_chat_id: chatId, updated_at: Date.now() });
      await send(tenant, chatId, `✅ <b>Connected!</b>\nYe Telegram account ab <b>${esc(tenant.business_name)}</b> ka owner hai.\n\n${ownerHelpText()}`);
    } else {
      await send(tenant, chatId, '❌ Galat connect code. App → Settings → Telegram bot me code dekhein.');
    }
    return;
  }

  if (text.startsWith('/start')) {
    await clearState(sb, tenant.slug, chatId);
    await send(tenant, chatId, `👋 Welcome to <b>${esc(tenant.business_name)}</b>!\n\nNeeche se appointment book karein.`, mainMenu(isOwner));
    return;
  }
  if (text.startsWith('/cancel')) {
    await clearState(sb, tenant.slug, chatId);
    await send(tenant, chatId, 'Cancelled. Dobara shuru karne ke liye /start bhejein.');
    return;
  }
  if (text.startsWith('/help')) {
    await send(tenant, chatId, isOwner ? ownerHelpText() : 'Appointment book karne ke liye /start bhejein.');
    return;
  }
  if (isOwner && (text.startsWith('/today') || text.startsWith('/upcoming') || text.startsWith('/stats'))) {
    await handleOwnerCommand(sb, tenant, chatId, text);
    return;
  }
  if (isOwner && text.startsWith('/admin')) {
    await send(tenant, chatId, ownerHelpText());
    return;
  }

  const st = await getState(sb, tenant.slug, chatId);
  if (st && st.state === 'name') {
    const name = text.replace(/\s+/g, ' ').slice(0, 60);
    if (name.length < 2) { await send(tenant, chatId, 'Naam thoda bada likhein:'); return; }
    const data = { ...(st.data || {}), name };
    await setState(sb, tenant.slug, chatId, 'phone', data);
    await send(tenant, chatId, '📱 Apna 10-digit mobile number bhejein (jaise 9876543210):');
    return;
  }
  if (st && st.state === 'phone') {
    const phone = normalizePhone(text);
    if (!phone) { await send(tenant, chatId, 'Valid 10-digit mobile number bhejein (jaise 9876543210):'); return; }
    const data = { ...(st.data || {}), phone };
    const service = await getService(sb, tenant.slug, data.service_uuid);
    if (!service) {
      await clearState(sb, tenant.slug, chatId);
      await send(tenant, chatId, 'Sorry, ye service ab available nahi hai. /start se dobara try karein.');
      return;
    }
    await setState(sb, tenant.slug, chatId, 'confirm', data);
    await send(
      tenant, chatId,
      `<b>Confirm booking?</b>\n\n✂️ ${esc(service.name)} — ${fmtMoney(service.price, tenant.currency)}\n📅 ${prettyDate(data.date)} at ${time12(data.time)}\n👤 ${esc(data.name)}\n📞 ${phone}`,
      { inline_keyboard: [[{ text: '✅ Confirm', callback_data: 'cf:yes' }, { text: '❌ Cancel', callback_data: 'cf:no' }]] }
    );
    return;
  }
  await send(tenant, chatId, 'Appointment book karne ke liye /start bhejein.', mainMenu(isOwner));
}

async function handleCallback(sb, tenant, cb) {
  const chatId = cb.from?.id ?? cb.message?.chat?.id;
  const data = String(cb.data || '');
  if (!chatId) return;
  const isOwner = tenant.owner_chat_id !== null && Number(tenant.owner_chat_id) === Number(chatId);
  const answer = (text) => tg(tenant, 'answerCallbackQuery', { callback_query_id: cb.id, text: text || undefined });
  const tz = tzOf(tenant);
  const today = localDateTimeParts(tz).date;

  if (data === 'm:book') {
    const services = await sb.select('services', `tenant_slug=eq.${q(tenant.slug)}&active=eq.true&deleted=eq.false&order=name.asc&select=*`);
    if (!services || !services.length) { await answer(); await send(tenant, chatId, 'Abhi koi service available nahi hai. Thodi der baad try karein.'); return; }
    const kb = { inline_keyboard: services.map((s) => [{ text: `${s.name} — ${fmtMoney(s.price, tenant.currency)} (${s.duration_min} min)`, callback_data: `svc:${s.uuid}` }]) };
    await answer();
    await send(tenant, chatId, '✂️ <b>Kaunsi service chahiye?</b>', kb);
    return;
  }
  if (data === 'm:my') {
    await answer();
    const rows = await sb.select('bookings', `tenant_slug=eq.${q(tenant.slug)}&customer_chat_id=eq.${chatId}&status=in.(pending,confirmed)&date=gte.${today}&deleted=eq.false&order=date.asc,time.asc&limit=10&select=*`);
    if (!rows || !rows.length) { await send(tenant, chatId, '📋 Aapki koi upcoming booking nahi hai. /start se nayi booking karein.'); return; }
    const lines = rows.map((b) => `• #${esc(b.code)} — ${esc(b.service_name)}\n  📅 ${prettyDate(b.date)} at ${time12(b.time)} [${esc(b.status)}]`);
    const kb = { inline_keyboard: rows.slice(0, 5).map((b) => [{ text: `❌ Cancel #${b.code}`, callback_data: `cx:${b.uuid}` }]) };
    await send(tenant, chatId, `📋 <b>Your bookings</b>\n\n${lines.join('\n')}`, kb);
    return;
  }
  if (data === 'm:contact') {
    await answer();
    const days = workDaysList(tenant).map((d) => ['', 'Mon', 'Tue', 'Wed', 'Thu', 'Fri', 'Sat', 'Sun'][d]).join(', ');
    await send(
      tenant, chatId,
      `📍 <b>${esc(tenant.business_name)}</b>\n\n${esc(tenant.address || '—')}\n📞 ${esc(tenant.phone || '—')}\n🕒 ${days}: ${time12(tenant.work_start)} – ${time12(tenant.work_end)}`
    );
    return;
  }
  if (data === 'm:admin') {
    await answer();
    await send(tenant, chatId, isOwner ? ownerHelpText() : 'Ye owner ke liye hai. Appointment book karne ke liye /start bhejein.');
    return;
  }

  if (data.startsWith('svc:')) {
    const uuid = data.slice(4);
    const service = await getService(sb, tenant.slug, uuid);
    if (!service || !service.active) { await answer('Service available nahi hai'); return; }
    // Next 14 days (only working days)
    const buttons = [];
    for (let i = 0; i <= 14 && buttons.length < 10; i++) {
      const iso = addDaysIso(today, i);
      if (!isWorkday(tenant, iso)) continue;
      const label = i === 0 ? 'Today' : prettyDate(iso);
      buttons.push([{ text: label, callback_data: `day:${iso}` }]);
    }
    await setState(sb, tenant.slug, chatId, 'day', { service_uuid: service.uuid });
    await answer();
    await send(tenant, chatId, `📅 <b>${esc(service.name)}</b> — kaunsi date chahiye?`, { inline_keyboard: buttons });
    return;
  }

  if (data.startsWith('day:')) {
    const dateIso = data.slice(4);
    const st = await getState(sb, tenant.slug, chatId);
    const service = st && st.data ? await getService(sb, tenant.slug, st.data.service_uuid) : null;
    if (!service) { await answer('Session expire ho gaya, /start se dobara try karein'); return; }
    const out = await availableSlots(sb, tenant, service, dateIso);
    if (!out.slots || !out.slots.length) { await answer('Is din koi slot available nahi hai'); return; }
    const rows = [];
    for (let i = 0; i < out.slots.length; i += 3) {
      rows.push(out.slots.slice(i, i + 3).map((s) => ({ text: time12(s), callback_data: `slot:${s}` })));
    }
    await setState(sb, tenant.slug, chatId, 'slot', { service_uuid: service.uuid, date: dateIso });
    await answer();
    await send(tenant, chatId, `🕒 <b>${prettyDate(dateIso)}</b> — kaunsa time chahiye?`, { inline_keyboard: rows });
    return;
  }

  if (data.startsWith('slot:')) {
    const time = data.slice(5);
    const st = await getState(sb, tenant.slug, chatId);
    const d = (st && st.data) || {};
    const service = await getService(sb, tenant.slug, d.service_uuid);
    if (!service || !d.date) { await answer('Session expire ho gaya, /start se dobara try karein'); return; }
    const out = await availableSlots(sb, tenant, service, d.date);
    if (!out.slots.includes(time)) { await answer('Ye slot ab available nahi hai — dusra choose karein'); return; }
    await setState(sb, tenant.slug, chatId, 'name', { service_uuid: service.uuid, date: d.date, time });
    await answer();
    await send(tenant, chatId, `👤 <b>${esc(service.name)}</b> — ${prettyDate(d.date)} at ${time12(time)}\n\nApna naam likhein:`);
    return;
  }

  if (data === 'cf:yes' || data === 'cf:no') {
    const st = await getState(sb, tenant.slug, chatId);
    if (!st || st.state !== 'confirm' || !st.data) { await answer('Session expire ho gaya, /start se dobara try karein'); return; }
    if (data === 'cf:no') {
      await clearState(sb, tenant.slug, chatId);
      await answer('Cancelled');
      await send(tenant, chatId, '❌ Booking cancel kar di gayi. /start se dobara try karein.');
      return;
    }
    const d = st.data;
    const service = await getService(sb, tenant.slug, d.service_uuid);
    if (!service) { await clearState(sb, tenant.slug, chatId); await answer('Service available nahi hai'); return; }
    const out = await createBooking(sb, tenant, {
      service, dateIso: str(d.date), time: str(d.time), name: str(d.name), phone: str(d.phone), chatId,
    });
    if (out.error) { await answer(out.error); await send(tenant, chatId, `⚠️ ${esc(out.error)}`); return; }
    const booking = out.booking;
    await clearState(sb, tenant.slug, chatId);
    await answer('Booked!');
    const statusLine = booking.status === 'confirmed'
      ? '✅ <b>Booking confirmed!</b>'
      : '⏳ <b>Booking request received!</b>\nOwner confirm karte hi aapko update milegi.';
    await send(
      tenant, chatId,
      `${statusLine}\n\n<b>#${esc(booking.code)}</b>\n${bookingDetail(tenant, booking)}\n\nMilne par apna code batayein. Cancel ya dekhne ke liye /start → My Bookings.`
    );
    await notifyOwnerNewBooking(sb, tenant, booking);
    return;
  }

  if (data.startsWith('cx:')) {
    const uuid = data.slice(3);
    const b = await getBooking(sb, tenant.slug, uuid);
    if (!b || Number(b.customer_chat_id) !== Number(chatId)) { await answer('Booking nahi mili'); return; }
    if (!['pending', 'confirmed'].includes(b.status)) { await answer('Ye booking ab active nahi hai'); return; }
    await sb.patch('bookings', `uuid=eq.${q(uuid)}`, { status: 'cancelled', updated_at: Date.now() });
    await answer('Cancelled');
    await send(tenant, chatId, `❌ Booking #${esc(b.code)} cancel kar di gayi hai.`);
    if (tenant.owner_chat_id) {
      await send(tenant, tenant.owner_chat_id, `❌ Customer ne booking #${esc(b.code)} cancel kar di — ${esc(b.customer_name)}, ${prettyDate(b.date)} ${time12(b.time)}`);
    }
    return;
  }

  if (data.startsWith('st:')) {
    if (!isOwner) { await answer('Sirf owner ye button use kar sakta hai'); return; }
    const parts = data.split(':');
    const uuid = parts[1];
    const status = parts[2];
    if (!uuid || !STATUSES.includes(status)) { await answer('Invalid'); return; }
    const b = await getBooking(sb, tenant.slug, uuid);
    if (!b) { await answer('Booking nahi mili'); return; }
    const patch = { status, updated_at: Date.now() };
    if (status === 'completed' && tenant.review_link) patch.review_sent = true;
    await sb.patch('bookings', `uuid=eq.${q(uuid)}`, patch);
    const updated = { ...b, ...patch };
    await answer('Updated → ' + status);
    await notifyCustomerStatus(tenant, updated, status);
    try {
      if (cb.message) {
        await tg(tenant, 'editMessageReplyMarkup', { chat_id: chatId, message_id: cb.message.message_id, reply_markup: { inline_keyboard: [] } });
      }
    } catch (_) { /* ignore */ }
    return;
  }

  await answer();
}

async function handleBot(request, env, slug) {
  if (request.method !== 'POST') return new Response('ok');
  const sb = new Sb(env);
  let tenant;
  try { tenant = await getTenant(sb, slug.toLowerCase()); } catch (_) { return new Response('ok'); }
  if (!tenant || tenant.deleted || !tenant.bot_token) return new Response('ok');
  let update;
  try { update = await request.json(); } catch (_) { return new Response('ok'); }
  try {
    if (update.message) await handleMessage(sb, tenant, update.message);
    else if (update.callback_query) await handleCallback(sb, tenant, update.callback_query);
  } catch (e) {
    console.error('bot handler error', e);
  }
  return new Response('ok');
}

// ------------------------------------------------------------------ reminders / cron

async function runReminders(sb) {
  const now = Date.now();
  const tenants = (await sb.select('tenants', 'deleted=eq.false&select=*')) || [];
  for (const tenant of tenants) {
    if (!tenant.bot_token) continue;
    try {
      const tz = tzOf(tenant);
      const today = localDateTimeParts(tz).date;
      const from = addDaysIso(today, -1);
      const to = addDaysIso(today, 2);
      const rows = await sb.select(
        'bookings',
        `tenant_slug=eq.${q(tenant.slug)}&deleted=eq.false&date=gte.${from}&date=lte.${to}&status=in.(pending,confirmed,completed)&select=*`
      );
      for (const b of rows || []) {
        if (!b.customer_chat_id) continue;
        const start = zonedToUtcMs(b.date, b.time, tz);
        const end = zonedToUtcMs(b.date, b.end_time || b.time, tz);
        const patch = {};
        if (b.status === 'confirmed' && now < start) {
          const win24 = now >= start - DAY && now < start - 2 * HOUR;
          const win2 = now >= start - 2 * HOUR;
          if (!b.reminded_24h && win24) {
            await send(
              tenant, b.customer_chat_id,
              `⏰ <b>Reminder — kal ki appointment</b>\n\n#${esc(b.code)} • ${esc(b.service_name)}\n📅 ${prettyDate(b.date)} at ${time12(b.time)}\n📍 ${esc(tenant.business_name)}, ${esc(tenant.address || '')}`,
              mainMenu(false)
            );
            patch.reminded_24h = true;
          }
          if (!b.reminded_2h && win2) {
            await send(
              tenant, b.customer_chat_id,
              `⏰ <b>Reminder — ${time12(b.time)} baje appointment hai!</b>\n\n#${esc(b.code)} • ${esc(b.service_name)}\n📍 ${esc(tenant.business_name)}, ${esc(tenant.address || '')}`,
              mainMenu(false)
            );
            patch.reminded_2h = true;
            if (!b.reminded_24h) patch.reminded_24h = true;
          }
        }
        if (
          tenant.review_link && !b.review_sent && ['confirmed', 'completed'].includes(b.status) &&
          now >= end + Math.max(0, int(tenant.review_delay_minutes, 30)) * 60000 && now < end + 7 * DAY
        ) {
          await send(
            tenant, b.customer_chat_id,
            `🎉 <b>Thank you for visiting ${esc(tenant.business_name)}!</b>\n\nAapka anubhav kaisa raha? Ek chhota review humare liye bahut madad karega 🙏`,
            { inline_keyboard: [[{ text: '⭐ Leave a review', url: tenant.review_link }]] }
          );
          patch.review_sent = true;
        }
        if (Object.keys(patch).length) {
          await sb.patch('bookings', `uuid=eq.${q(b.uuid)}`, { ...patch, updated_at: Date.now() });
        }
      }
    } catch (e) {
      console.error('reminder error for tenant', tenant.slug, e);
    }
  }
}

// ------------------------------------------------------------------ Worker entry

export default {
  async fetch(request, env) {
    const url = new URL(request.url);
    if (url.pathname === '/api/sync' || url.pathname.startsWith('/api/')) {
      return handleApi(request, env, url);
    }
    const bot = url.pathname.match(/^\/bot\/([^/]+)$/);
    if (bot) return handleBot(request, env, decodeURIComponent(bot[1]));
    // Public booking page: /b/<slug> -> serve booking.html (slug read from URL in JS)
    if (url.pathname.startsWith('/b/')) {
      return env.ASSETS.fetch(new Request(new URL('/booking.html', url.origin).toString(), { method: 'GET' }));
    }
    return env.ASSETS.fetch(request);
  },

  async scheduled(event, env, ctx) {
    try {
      await runReminders(new Sb(env));
    } catch (e) {
      console.error('scheduled error', e);
    }
  },
};

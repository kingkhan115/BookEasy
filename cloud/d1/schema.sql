-- BookEasy D1 (SQLite) schema
-- Run via: npx wrangler d1 execute bookeasy-db --remote --file=../d1/schema.sql
CREATE TABLE IF NOT EXISTS tenants (
  slug TEXT PRIMARY KEY,
  business_name TEXT NOT NULL DEFAULT '',
  business_type TEXT NOT NULL DEFAULT 'Salon',
  owner_name TEXT NOT NULL DEFAULT '',
  phone TEXT NOT NULL DEFAULT '',
  address TEXT NOT NULL DEFAULT '',
  currency TEXT NOT NULL DEFAULT '₹',
  timezone TEXT NOT NULL DEFAULT 'Asia/Kolkata',
  work_start TEXT NOT NULL DEFAULT '10:00',
  work_end TEXT NOT NULL DEFAULT '20:00',
  work_days TEXT NOT NULL DEFAULT '1,2,3,4,5,6',
  slot_minutes INTEGER NOT NULL DEFAULT 30,
  lead_minutes INTEGER NOT NULL DEFAULT 30,
  auto_confirm INTEGER NOT NULL DEFAULT 1,
  review_link TEXT NOT NULL DEFAULT '',
  review_delay_minutes INTEGER NOT NULL DEFAULT 30,
  owner_chat_id INTEGER,
  bot_token TEXT NOT NULL DEFAULT '',
  connect_code TEXT NOT NULL DEFAULT '',
  webhook_token TEXT NOT NULL DEFAULT '',
  sync_key TEXT NOT NULL,
  deleted INTEGER NOT NULL DEFAULT 0,
  updated_at INTEGER NOT NULL DEFAULT 0
);
CREATE TABLE IF NOT EXISTS services (
  uuid TEXT PRIMARY KEY,
  tenant_slug TEXT NOT NULL,
  name TEXT NOT NULL,
  duration_min INTEGER NOT NULL DEFAULT 30,
  price REAL NOT NULL DEFAULT 0,
  active INTEGER NOT NULL DEFAULT 1,
  deleted INTEGER NOT NULL DEFAULT 0,
  updated_at INTEGER NOT NULL DEFAULT 0
);
CREATE INDEX IF NOT EXISTS idx_services_tenant ON services(tenant_slug);
CREATE TABLE IF NOT EXISTS bookings (
  uuid TEXT PRIMARY KEY,
  tenant_slug TEXT NOT NULL,
  code TEXT NOT NULL DEFAULT '',
  service_uuid TEXT NOT NULL DEFAULT '',
  service_name TEXT NOT NULL DEFAULT '',
  customer_name TEXT NOT NULL,
  customer_phone TEXT NOT NULL,
  customer_chat_id INTEGER,
  date TEXT NOT NULL,
  time TEXT NOT NULL,
  end_time TEXT NOT NULL,
  status TEXT NOT NULL DEFAULT 'confirmed',
  notes TEXT NOT NULL DEFAULT '',
  price REAL NOT NULL DEFAULT 0,
  reminded_24h INTEGER NOT NULL DEFAULT 0,
  reminded_2h INTEGER NOT NULL DEFAULT 0,
  review_sent INTEGER NOT NULL DEFAULT 0,
  created_at TEXT NOT NULL DEFAULT '',
  deleted INTEGER NOT NULL DEFAULT 0,
  updated_at INTEGER NOT NULL DEFAULT 0
);
CREATE INDEX IF NOT EXISTS idx_bookings_tenant_date ON bookings(tenant_slug, date);
CREATE INDEX IF NOT EXISTS idx_bookings_updated ON bookings(tenant_slug, updated_at);
CREATE TABLE IF NOT EXISTS chat_state (
  tenant_slug TEXT NOT NULL,
  chat_id INTEGER NOT NULL,
  state TEXT,
  data TEXT NOT NULL DEFAULT '{}',
  updated_at INTEGER NOT NULL DEFAULT 0,
  PRIMARY KEY (tenant_slug, chat_id)
);

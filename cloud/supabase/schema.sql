-- BookEasy — Supabase schema (run this in Supabase Dashboard → SQL Editor → Run)
-- Security model: Row Level Security is ON and NO policies are created, so the
-- anon/public API keys cannot read or write anything. Only the Cloudflare Worker
-- (using the service_role key stored as a Worker secret) can access these tables.

create table if not exists tenants (
  slug text primary key,
  business_name text not null default '',
  business_type text not null default 'Salon',
  owner_name text not null default '',
  phone text not null default '',
  address text not null default '',
  currency text not null default '₹',
  timezone text not null default 'Asia/Kolkata',
  work_start text not null default '10:00',
  work_end text not null default '20:00',
  work_days text not null default '1,2,3,4,5,6',
  slot_minutes int not null default 30,
  lead_minutes int not null default 30,
  auto_confirm boolean not null default true,
  review_link text not null default '',
  review_delay_minutes int not null default 30,
  owner_chat_id bigint,
  bot_token text not null default '',
  connect_code text not null default '',
  webhook_token text not null default '',
  sync_key text not null,
  deleted boolean not null default false,
  updated_at bigint not null default 0
);

create table if not exists services (
  uuid text primary key,
  tenant_slug text not null references tenants(slug) on delete cascade,
  name text not null,
  duration_min int not null default 30,
  price numeric not null default 0,
  active boolean not null default true,
  deleted boolean not null default false,
  updated_at bigint not null default 0
);
create index if not exists idx_services_tenant on services(tenant_slug);

create table if not exists bookings (
  uuid text primary key,
  tenant_slug text not null references tenants(slug) on delete cascade,
  code text not null default '',
  service_uuid text not null default '',
  service_name text not null default '',
  customer_name text not null,
  customer_phone text not null,
  customer_chat_id bigint,
  date text not null,
  time text not null,
  end_time text not null,
  status text not null default 'confirmed',
  notes text not null default '',
  price numeric not null default 0,
  reminded_24h boolean not null default false,
  reminded_2h boolean not null default false,
  review_sent boolean not null default false,
  created_at text not null default '',
  deleted boolean not null default false,
  updated_at bigint not null default 0
);
create index if not exists idx_bookings_tenant_date on bookings(tenant_slug, date);
create index if not exists idx_bookings_updated on bookings(tenant_slug, updated_at);

create table if not exists chat_state (
  tenant_slug text not null,
  chat_id bigint not null,
  state text,
  data jsonb not null default '{}'::jsonb,
  updated_at bigint not null default 0,
  primary key (tenant_slug, chat_id)
);

-- Lock everything down: only the service_role key (Worker secret) bypasses RLS.
alter table tenants enable row level security;
alter table services enable row level security;
alter table bookings enable row level security;
alter table chat_state enable row level security;

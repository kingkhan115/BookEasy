# BookEasy — Offline-First Booking App + Free Cloud Sync

Local businesses (salon, clinic, gym, coaching, spa, repair shop) ke liye appointment booking system:

- **Android app (offline-first):** owner ke phone par pura booking manager — SQLite local DB, koi internet zaroori nahi. Bookings, services, today's schedule, revenue, Call/WhatsApp buttons — sab offline chalta hai.
- **Free cloud (optional):** phone jab online ho to data Cloudflare Worker → Supabase (free Postgres) se sync hota hai. Isse 24x7 chalta hai:
  - **Public booking page:** `https://<worker>/b/<slug>` — customer khud service, date, slot chun kar book karta hai.
  - **Telegram bot:** customer bot se booking kar sakta hai; owner ko nayi booking ka notification + Done/No-show/Cancel buttons; customer ko confirmation, 24h & 2h reminders aur review link.
  - **App se sync hone wali updates:** owner app me status badle (Confirm/Done/Cancel) to customer ko Telegram par turant update chala jata hai.
- **Zero VPS:** sab kuch free tier me — Supabase free project + Cloudflare Workers free plan + Telegram Bot API.

```
┌────────────────────┐   POST /api/sync     ┌──────────────────────┐      REST      ┌────────────┐
│  BookEasy Android  │ ───────────────────► │  Cloudflare Worker   │ ─────────────► │  Supabase  │
│  SQLite (source    │ ◄─────────────────── │  /api/sync           │ ◄───────────── │  Postgres  │
│  of truth, offline)│   pull changes       │  /api/public/:slug/* │                └────────────┘
└────────────────────┘                      │  /bot/:slug (bot)    │
                                            │  cron */5 (reminders)│ ─────────────► Telegram Bot API
┌────────────────────┐   HTTPS              └──────────────────────┘
│ Customer (browser) │ ───────────────────► /b/<slug>  (public booking page)
│ Customer (Telegram)│ ───────────────────► /bot/<slug>
└────────────────────┘
```

---

## Folder structure

```
BookEasy/
├── app/                                  Android app (Kotlin + Jetpack Compose Material3)
│   └── build/outputs/apk/debug/app-debug.apk   ← ready debug APK
├── cloud/
│   ├── supabase/schema.sql               Tables + RLS (run in Supabase SQL Editor)
│   └── worker/
│       ├── wrangler.toml                 Worker config (assets + cron)
│       ├── package.json
│       ├── src/index.js                  Sync API + public API + Telegram bot + reminders
│       ├── public/index.html             Landing page
│       ├── public/booking.html           Public booking page (/b/<slug>)
│       └── test/smoke.mjs                Local tests (mock Supabase + mock Telegram, no credentials)
└── README.md
```

---

## Part 1 — Android app (abhi use kar sakte hain, offline)

APK: `app/build/outputs/apk/debug/app-debug.apk` (~11.9 MB)

1. Phone par APK copy karke file manager se open karein → "Install unknown apps" allow karein → Install.
2. App kholte hi **Settings** tab me jayein aur business profile bhar kar **Save Settings** dabayein:
   - Business name, owner name, phone, address, currency (₹)
   - Opens / Closes time (default 10:00–20:00), working days, slot size (30 min), min notice (30 min)
   - Auto-confirm ON = nayi booking seedha Confirmed; OFF = Pending (aap confirm karenge)
   - Google review link + review delay
3. **Services** tab: apni services add karein (naam, duration minutes, price). Toggle se hide/show, Edit, Delete (soft delete).
4. **Home / Bookings** tab: ＋ New Booking se walk-in/phone booking add karein — service, date (next 14 days, sirf working days), free slot chips, customer name/phone. Booking card par Call, WhatsApp (prefilled reminder message), Confirm / Done / No-show / Cancel buttons.
5. Home par stats: Today count, Pending, Next 7 days, Month revenue + aaj ka schedule.

**Offline behaviour:** internet na ho to bhi sab kaam karta hai — data phone ke SQLite me safe rehta hai. Cloud Sync off (default) hone tak app koi network call nahi karta.

**Permissions:** INTERNET, ACCESS_NETWORK_STATE, RECEIVE_BOOT_COMPLETED (background sync ke liye) — koi runtime permission popup nahi aata, koi contact/photo access nahi mangta.

**Background sync:** JobScheduler se har 15 min (network available hone par) + har local edit ke ~1.2 sec baad debounced sync + app khulte hi sync.

### Cloud Sync bharne se pehle
Settings → Cloud Sync me 4 cheezein chahiye (Part 2 me banengi):
- **Worker URL** (jaise `https://bookeasy.yourname.workers.dev`)
- **Tenant slug** (lowercase, unique: `glow-salon`)
- **Sync key** (secret password jaisa — koi lamba random text, sirf aapke paas)
- **Online mode** switch ON → **Save & Sync Now**

Pehla sync hi slug ko "claim" karta hai us sync key ke saath. Agar dusra koi wahi slug dusri key se sync karega to 401 milega. Isliye slug unique rakhein aur key kisi ko na dein (customer ko sirf `/b/<slug>` link dein).

---

## Part 2 — Free cloud setup (ek baar, ~20–30 min)

Sab kuch free tier me hai, credit card nahi chahiye. Aapko sirf 3 accounts chahiye: Supabase, Cloudflare, Telegram.

### Step A — Supabase (free Postgres database)

1. https://supabase.com par sign up karein → **New project** (name: `bookeasy`, region: Mumbai/Singapore, database password yaad rakhein).
2. Project banne ke baad left menu **SQL Editor** → **New query** → is repo ki `cloud/supabase/schema.sql` ka poora content paste karke **Run** dabayein. 4 tables banengi: `tenants`, `services`, `bookings`, `chat_state` (RLS ON, koi public policy nahi — sirf service_role key kaam karegi).
3. **Project Settings → API** (ya Connect → API) se do cheezein copy karein:
   - `Project URL` → `https://xxxx.supabase.co`
   - `service_role` secret key (anon key nahi — **service_role** chahiye; ise kabhi app ya public kahin na daalein)

> Free tier: 500 MB DB, 5 GB bandwidth/month. 1–2 salons ke liye kaafi. Note: Supabase free project 7 din bilkul idle rehne par pause ho sakta hai — regular use me (ya dashboard visit) active rehta hai.

### Step B — Cloudflare Worker (free serverless server)

Apne computer par (Node.js 18+ installed ho):

```bash
cd cloud/worker
npm install                         # wrangler install hota hai
npx wrangler login                  # browser me Cloudflare account login (free plan chalega)
npx wrangler secret put SUPABASE_URL
#   paste karein: https://xxxx.supabase.co
npx wrangler secret put SUPABASE_SERVICE_KEY
#   paste karein: Supabase service_role key
npx wrangler deploy
```

Deploy ke baad output me URL milega, jaise:
`https://bookeasy.<your-subdomain>.workers.dev`

- `wrangler.toml` me pehle se set hai: static assets (`public/`), cron trigger `*/5 * * * *` (har 5 min reminders), aur Worker pehle chalega (`run_worker_first = true`).
- Worker secrets me kabhi `bot_token` nahi daalna — bot token app ke Settings se sync hokar DB me aata hai.
- **Test URL:** browser me `https://<worker>/` khulega landing page. `https://<worker>/b/<slug>` app ke Settings me save & sync ke baad hi kaam karega (pehle tenant DB me create hota hai).

### Step C — App ko cloud se jodein

1. App → Settings → Cloud Sync:
   - Worker URL: `https://bookeasy.<your-subdomain>.workers.dev`
   - Tenant slug: `glow-salon` (apna chuna hua)
   - Sync key: koi lamba secret (jaise 24+ random characters)
   - Online mode: ON
2. **Save & Sync Now** → banner 🟢 Synced dikhna chahiye.
3. Settings me **Customer booking link** ban jayega: `https://<worker>/b/<slug>`
   - **Copy** karke WhatsApp status, Instagram bio, Google Maps profile me daalein.
   - **Open** se khud test booking karein — app me sync hokar turant dikhegi.

Agar sync error aaye: banner par error message dikhega (401 = galat sync key / pehle koi aur slug claim kar chuka; 404 = slug nahi mila; network error = URL galat ya internet nahi).

### Step D — Telegram bot (customers + owner notifications)

**1. Bot banayein:**
- Telegram me **@BotFather** → `/newbot` → naam (jaise `Glow Salon Booking`) → username (end me `bot` hona chahiye, jaise `glowsalon_booking_bot`).
- BotFather token dega: `123456789:AAH...` — copy karein.

**2. App me daalein:**
- Settings → Telegram bot (cloud) → **Bot token** paste karein → **Save & Sync Now**.
- Worker sync ke waqt khud hi Telegram webhook register kar deta hai (`https://<worker>/bot/<slug>`) — alag se setWebhook chalane ki zaroorat nahi.
- App me **Connect code** (6 digit) dikhega. Apne Telegram me apna naya bot kholein aur bhejein:
  `/connect 123456` (apna code).
- Jawab aayega "✅ Connected!" — ab ye Telegram account owner hai. Nayi booking ka notification isi chat par aayega.

**3. Customer flow (Telegram):**
- Customer bot ko `/start` bhejta hai → **📅 Book Appointment** → service → date → slot → naam → 10-digit mobile → **Confirm**.
- Booking confirm hote hi customer ko booking code milta hai; owner ko booking card milta hai (Confirm/Cancel ya Done/No-show/Cancel buttons ke saath).
- Owner bot button dabaye to customer ko status update jata hai (Completed par thank-you + review link).
- Customer `/start → 📋 My Bookings` se apni upcoming bookings dekh/cancel kar sakta hai.

**4. Owner commands (bot chat me):**
- `/today` — aaj ki bookings
- `/upcoming` — next 7 days
- `/stats` — is mahine ka total/completed/revenue/pending
- `/help` — madad
- `/connect <code>` — owner account bind karna
- `/start` — booking menu

**5. Automatic reminders (Worker cron, har 5 min):**
- Confirmed booking ke liye customer ko **24 ghante pehle** aur **2 ghante pehle** reminder (Telegram par).
- Service ke baad (review delay ke baad) **Google review link** wala message — agar review link set hai.
- Sirf Telegram users ko (jin bookings me `customer_chat_id` hai). Public booking page wale customers ko Telegram reminder nahi jayega jab tak wo bot se book na karein.

> Telegram bot sirf un customers ko message kar sakta hai jinhone bot ko kabhi `/start` kiya ho (Telegram ka rule). Isliye reminder/review messages sirf bot se book karne wale customers ko jate hain.

### Step E — Public booking page kaise kaam karta hai

- Customer `https://<worker>/b/<slug>` kholta hai → business name/address/phone + services dikhte hain.
- Service → date (next 15 days, working days enabled) → available slots → naam, mobile, notes → **Confirm Booking**.
- Overlapping/double booking server par block hoti hai (SQLite wale app jaisa hi rule: slot size, service duration, lead time, working days, max 30 days ahead).
- Booking hote hi owner ko Telegram notification (agar bot configured hai) aur app agle sync par booking pull kar leta hai.
- Page par **"Already booked? Check your booking"** bhi hai — mobile number se recent bookings dekh sakte hain (last 7 days + upcoming).

### URL endpoints summary

| Endpoint | Kaam |
|---|---|
| `POST /api/sync` | App sync (headers `X-Tenant`, `X-Key`; body `{push:{settings,services,bookings}, since}`) |
| `GET /api/public/:slug/info` | Business info + active services + working days |
| `GET /api/public/:slug/slots?date=&service=` | Free slots |
| `POST /api/public/:slug/book` | Booking create |
| `GET /api/public/:slug/my?phone=` | Phone se bookings |
| `POST /bot/:slug` | Telegram webhook (auto-register hota hai) |
| `GET /b/:slug` | Public booking page |
| cron `*/5 * * * *` | Reminders + review requests |

---

## Local testing (bina cloud account ke)

```bash
cd cloud/worker
node --check src/index.js
node test/smoke.mjs
```

`test/smoke.mjs` in-memory mock Supabase + mock Telegram API ke against Worker chalata hai aur 33 checks verify karta hai: first sync claim, wrong key reject, public info/slots/booking, double-booking block, invalid phone, sync pull, `my` bookings, `/connect`, bot booking flow (service → date → slot → name → phone → confirm), owner notification, Done + review link, non-owner block, app-se status update par customer notification, duplicate notification na aana, webhook auto-registration, cron run.

APK rebuild:

```bash
ANDROID_HOME=$HOME/android-sdk ./gradlew assembleDebug
# output: app/build/outputs/apk/debug/app-debug.apk
```

---

## Data model (sync)

| Table | Key fields |
|---|---|
| `tenants` | `slug` PK, business profile, hours, `work_days`, `slot_minutes`, `lead_minutes`, `auto_confirm`, `review_link`, `owner_chat_id`, `bot_token`, `connect_code`, `webhook_token`, `sync_key`, `updated_at` |
| `services` | `uuid` PK, `tenant_slug`, `name`, `duration_min`, `price`, `active`, `deleted`, `updated_at` |
| `bookings` | `uuid` PK, `tenant_slug`, `code`, `service_*`, `customer_name`, `customer_phone`, `customer_chat_id`, `date`, `time`, `end_time`, `status` (pending/confirmed/completed/cancelled/no_show), `notes`, `price`, `reminded_24h`, `reminded_2h`, `review_sent`, `created_at`, `deleted`, `updated_at` |
| `chat_state` | `tenant_slug` + `chat_id` PK, Telegram bot conversation state (`state`, `data` jsonb) |

Sync rules:
- Local SQLite source of truth; rows me `dirty` flag — sirf pending changes push hote hain.
- Worker server time se `updated_at` stamp karta hai (phone/cloud clocks match karne ki zaroorat nahi).
- Pull: `updated_at > since` (`since = lastSyncAt - 2000ms` overlap safety).
- Merge: last-write-wins (`remote.updated_at > local.updated_at`), soft delete via `deleted`.
- Settings app se push hote hain; server `/connect` se save kiya `owner_chat_id` app ke blank push se overwrite nahi hota. Response me `sync_key` kabhi wapas nahi aati.

---

## Security notes

- Supabase tables par RLS ON + koi policy nahi → `anon` key se koi data read/write nahi kar sakta. Sirf Worker ke paas `SUPABASE_SERVICE_KEY` secret hai.
- Public API sirf utna data deta hai jitna booking ke liye chahiye (business info, active services, free slots, booking apne code ke saath). `my` endpoint ke liye 10-digit phone chahiye.
- `sync_key` aur `bot_token` app ki Settings me hain — phone kisi aur ke haath na dein. Bot token leak ho jaye to BotFather `/revoke` se naya token lein aur app me update karke sync karein.
- Debug APK debug key se signed hai (testing/personal use ke liye theek). Play Store/distribution ke liye release signing key banana hoga (Play Console ke liye AAB bhi).

## Known limitations (honest list)

- Debug-signed APK hai; Play Store publish ke liye release keystore + privacy policy + data safety form chahiye.
- Reminders sirf Telegram bot users ko jate hain; WhatsApp/SMS reminders automatic nahi hain (booking card se manual WhatsApp bhej sakte hain).
- Payment/advance booking link nahi hai; payment off-line/cash/UPI handle hoga (price sirf record hota hai).
- Multi-staff / calendar availability per staff nahi — ek business = ek schedule.
- Public page par customer apni booking khud cancel nahi kar sakta (owner ko call/WhatsApp karna hoga; Telegram wale customer `/start → My Bookings` se cancel kar sakte hain).
- Sync conflict: last-write-wins; same booking ko ek hi waqt do jagah edit karna practical nahi hoga kyunki owner app + bot buttons hi edit karte hain.
- Supabase free project 7 din idle rehne par pause ho sakta hai; Cloudflare free plan me 100k requests/day.

---

## Paise kamane ka plan (30-day practical)

Product: **BookEasy — Salon/Clinic booking app + public link + Telegram reminders**, setup aap khud karke doge (1–2 ghante per client).

1. **Week 1 — Demo ready:** apne phone par APK install karein, ek demo slug (`demo-salon`) banayein, public link + Telegram bot live karein. 2–3 local salons/clinics me jaakar free demo dikhayein, unke business name se demo page turant bana kar WhatsApp par bhejein.
2. **Week 2 — First paying clients (target 2–3):** ₹1,500–3,000 setup fee + ₹1,500–2,500/month (ya sirf ₹2,500–5,000/month with free setup). Family/friends ke through pehle 2 clients target karein.
3. **Week 3 — Proof:** kisi khush client se 1 line ka testimonial + screenshot (booking page + Telegram notification) lein. Local WhatsApp groups / Instagram par salon/coaching owners ko DM karein.
4. **Week 4 — Scale:** referral offer (1 client laane par 1 mahina 50% off), quarterly plan (₹7,000–12,000/quarter) se cash upfront.

**Pitch lines:** "Missed call se hoti hai booking loss — customer ko WhatsApp par booking link bhejiye, wo khud slot chun lega, aapko Telegram par notification aa jayegi, aur reminders se no-show kam honge."

**Cost:** Supabase ₹0 + Cloudflare ₹0 + Telegram ₹0 (free tier). 5–10 clients tak ek hi Supabase project me alag-alag slug se chal jaate hain, ya per-client project bana sakte hain.

**Honest expectation:** coding ho gayi hai, par paise clients se milenge — pehle 30 din me 10–20 shops se baat karni padegi; 2–3 client bhi mile to ~₹5,000–10,000/month recurring se shuruat ho sakti hai. Cloud setup (Step A–D) aapko ek baar khud karna hoga kyunki isme aapke Supabase/Cloudflare accounts ke credentials lagte hain.

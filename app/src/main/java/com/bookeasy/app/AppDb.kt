package com.bookeasy.app

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/** Local offline-first SQLite database (source of truth on the phone). */
class AppDb(context: Context) : SQLiteOpenHelper(context.applicationContext, DB_NAME, null, 3) {

    companion object {
        const val DB_NAME = "bookeasy.db"
        const val DEFAULT_SYNC_URL = "https://bookeasy.khansherali5426.workers.dev"
        const val DEFAULT_SYNC_SLUG = "mysalon"
        const val DEFAULT_SYNC_KEY = "lFAWjkdAixrB8kUnoX_cozpe"
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE settings(
                id INTEGER PRIMARY KEY,
                business_name TEXT NOT NULL DEFAULT 'My Business',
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
                sync_enabled INTEGER NOT NULL DEFAULT 1,
                sync_url TEXT NOT NULL DEFAULT 'https://bookeasy.khansherali5426.workers.dev',
                sync_slug TEXT NOT NULL DEFAULT 'mysalon',
                sync_key TEXT NOT NULL DEFAULT 'lFAWjkdAixrB8kUnoX_cozpe',
                last_sync_at INTEGER NOT NULL DEFAULT 0,
                updated_at INTEGER NOT NULL DEFAULT 0
            )"""
        )
        db.execSQL(
            """CREATE TABLE services(
                uuid TEXT PRIMARY KEY,
                name TEXT NOT NULL,
                duration_min INTEGER NOT NULL DEFAULT 30,
                price REAL NOT NULL DEFAULT 0,
                active INTEGER NOT NULL DEFAULT 1,
                updated_at INTEGER NOT NULL DEFAULT 0,
                deleted INTEGER NOT NULL DEFAULT 0,
                dirty INTEGER NOT NULL DEFAULT 0
            )"""
        )
        db.execSQL(
            """CREATE TABLE bookings(
                uuid TEXT PRIMARY KEY,
                code TEXT NOT NULL,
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
                updated_at INTEGER NOT NULL DEFAULT 0,
                deleted INTEGER NOT NULL DEFAULT 0,
                dirty INTEGER NOT NULL DEFAULT 0
            )"""
        )
        db.execSQL("CREATE INDEX idx_bookings_date ON bookings(date)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            try { db.execSQL("ALTER TABLE settings ADD COLUMN business_type TEXT NOT NULL DEFAULT 'Salon'") } catch (_: Exception) {}
        }
        if (oldVersion < 3) {
            // Auto-connect migration: purani installs me blank sync fields ko live cloud se bhar do,
            // taaki user ko Worker URL / slug / key manually nahi bharna pade.
            try {
                db.execSQL("UPDATE settings SET sync_url=? WHERE sync_url='' OR sync_url IS NULL", arrayOf<Any>(DEFAULT_SYNC_URL))
                db.execSQL("UPDATE settings SET sync_slug=? WHERE sync_slug='' OR sync_slug IS NULL", arrayOf<Any>(DEFAULT_SYNC_SLUG))
                db.execSQL("UPDATE settings SET sync_key=? WHERE sync_key='' OR sync_key IS NULL", arrayOf<Any>(DEFAULT_SYNC_KEY))
                db.execSQL("UPDATE settings SET sync_enabled=1 WHERE id=1")
                db.execSQL("UPDATE settings SET business_type='Salon' WHERE business_type='' OR business_type IS NULL")
            } catch (_: Exception) {}
        }
    }

    // ------------------------------------------------------------ settings

    private fun readSettings(c: Cursor): TenantSettings = TenantSettings(
        businessName = c.getString(c.getColumnIndexOrThrow("business_name")),
        businessType = c.getString(c.getColumnIndexOrThrow("business_type")),
        ownerName = c.getString(c.getColumnIndexOrThrow("owner_name")),
        phone = c.getString(c.getColumnIndexOrThrow("phone")),
        address = c.getString(c.getColumnIndexOrThrow("address")),
        currency = c.getString(c.getColumnIndexOrThrow("currency")),
        timezone = c.getString(c.getColumnIndexOrThrow("timezone")),
        workStart = c.getString(c.getColumnIndexOrThrow("work_start")),
        workEnd = c.getString(c.getColumnIndexOrThrow("work_end")),
        workDays = c.getString(c.getColumnIndexOrThrow("work_days")),
        slotMinutes = c.getInt(c.getColumnIndexOrThrow("slot_minutes")),
        leadMinutes = c.getInt(c.getColumnIndexOrThrow("lead_minutes")),
        autoConfirm = c.getInt(c.getColumnIndexOrThrow("auto_confirm")) != 0,
        reviewLink = c.getString(c.getColumnIndexOrThrow("review_link")),
        reviewDelayMinutes = c.getInt(c.getColumnIndexOrThrow("review_delay_minutes")),
        ownerChatId = c.getColumnIndexOrThrow("owner_chat_id").let { i -> if (c.isNull(i)) null else c.getLong(i) },
        botToken = c.getString(c.getColumnIndexOrThrow("bot_token")),
        connectCode = c.getString(c.getColumnIndexOrThrow("connect_code")),
        syncEnabled = c.getInt(c.getColumnIndexOrThrow("sync_enabled")) != 0,
        syncUrl = c.getString(c.getColumnIndexOrThrow("sync_url")),
        syncSlug = c.getString(c.getColumnIndexOrThrow("sync_slug")),
        syncKey = c.getString(c.getColumnIndexOrThrow("sync_key")),
        lastSyncAt = c.getLong(c.getColumnIndexOrThrow("last_sync_at")),
        updatedAt = c.getLong(c.getColumnIndexOrThrow("updated_at")),
    )

    fun loadSettings(): TenantSettings {
        var existing: TenantSettings? = null
        readableDatabase.query("settings", null, "id=1", null, null, null, null).use { c ->
            if (c.moveToFirst()) existing = readSettings(c)
        }
        val loaded = existing
        if (loaded != null) {
            // Background auto-connect: agar purani install me sync fields blank hain
            // to live Cloudflare defaults auto-bhar do (user ko kuch type nahi karna).
            val fixed = loaded.copy(
                businessType = loaded.businessType.ifBlank { "Salon" },
                syncEnabled = true,
                syncUrl = loaded.syncUrl.ifBlank { DEFAULT_SYNC_URL },
                syncSlug = loaded.syncSlug.ifBlank { DEFAULT_SYNC_SLUG },
                syncKey = loaded.syncKey.ifBlank { DEFAULT_SYNC_KEY },
            )
            if (fixed != loaded) saveSettings(fixed)
            return fixed
        }
        val defaults = TenantSettings(
            connectCode = Core.newConnectCode(),
            updatedAt = System.currentTimeMillis(),
        )
        saveSettings(defaults)
        return defaults
    }

    fun saveSettings(s: TenantSettings) {
        val cv = ContentValues().apply {
            put("id", 1)
            put("business_name", s.businessName)
            put("business_type", s.businessType)
            put("owner_name", s.ownerName)
            put("phone", s.phone)
            put("address", s.address)
            put("currency", s.currency)
            put("timezone", s.timezone)
            put("work_start", s.workStart)
            put("work_end", s.workEnd)
            put("work_days", s.workDays)
            put("slot_minutes", s.slotMinutes)
            put("lead_minutes", s.leadMinutes)
            put("auto_confirm", if (s.autoConfirm) 1 else 0)
            put("review_link", s.reviewLink)
            put("review_delay_minutes", s.reviewDelayMinutes)
            if (s.ownerChatId == null) putNull("owner_chat_id") else put("owner_chat_id", s.ownerChatId)
            put("bot_token", s.botToken)
            put("connect_code", s.connectCode)
            put("sync_enabled", if (s.syncEnabled) 1 else 0)
            put("sync_url", s.syncUrl)
            put("sync_slug", s.syncSlug)
            put("sync_key", s.syncKey)
            put("last_sync_at", s.lastSyncAt)
            put("updated_at", s.updatedAt)
        }
        writableDatabase.insertWithOnConflict("settings", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun setLastSyncAt(value: Long) {
        val db = writableDatabase
        db.execSQL("UPDATE settings SET last_sync_at=? WHERE id=1", arrayOf<Any>(value))
    }

    // ------------------------------------------------------------ services

    private fun readService(c: Cursor): Service = Service(
        uuid = c.getString(c.getColumnIndexOrThrow("uuid")),
        name = c.getString(c.getColumnIndexOrThrow("name")),
        durationMin = c.getInt(c.getColumnIndexOrThrow("duration_min")),
        price = c.getDouble(c.getColumnIndexOrThrow("price")),
        active = c.getInt(c.getColumnIndexOrThrow("active")) != 0,
        updatedAt = c.getLong(c.getColumnIndexOrThrow("updated_at")),
        deleted = c.getInt(c.getColumnIndexOrThrow("deleted")) != 0,
        dirty = c.getInt(c.getColumnIndexOrThrow("dirty")) != 0,
    )

    private fun serviceValues(s: Service): ContentValues = ContentValues().apply {
        put("uuid", s.uuid)
        put("name", s.name)
        put("duration_min", s.durationMin)
        put("price", s.price)
        put("active", if (s.active) 1 else 0)
        put("updated_at", s.updatedAt)
        put("deleted", if (s.deleted) 1 else 0)
        put("dirty", if (s.dirty) 1 else 0)
    }

    fun saveService(s: Service) {
        writableDatabase.insertWithOnConflict("services", null, serviceValues(s), SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun loadAllServices(includeDeleted: Boolean = false): List<Service> {
        val where = if (includeDeleted) null else "deleted=0"
        val out = ArrayList<Service>()
        readableDatabase.query("services", null, where, null, null, null, "name COLLATE NOCASE").use { c ->
            while (c.moveToNext()) out.add(readService(c))
        }
        return out
    }

    fun findService(uuid: String): Service? {
        readableDatabase.query("services", null, "uuid=?", arrayOf(uuid), null, null, null).use { c ->
            if (c.moveToFirst()) return readService(c)
        }
        return null
    }

    fun pendingServices(): List<Service> {
        val out = ArrayList<Service>()
        readableDatabase.query("services", null, "dirty=1", null, null, null, null).use { c ->
            while (c.moveToNext()) out.add(readService(c))
        }
        return out
    }

    fun markServicesClean(uuids: List<String>) {
        if (uuids.isEmpty()) return
        val db = writableDatabase
        db.beginTransaction()
        try {
            for (u in uuids) db.execSQL("UPDATE services SET dirty=0 WHERE uuid=?", arrayOf<Any>(u))
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    // ------------------------------------------------------------ bookings

    private fun readBooking(c: Cursor): Booking = Booking(
        uuid = c.getString(c.getColumnIndexOrThrow("uuid")),
        code = c.getString(c.getColumnIndexOrThrow("code")),
        serviceUuid = c.getString(c.getColumnIndexOrThrow("service_uuid")),
        serviceName = c.getString(c.getColumnIndexOrThrow("service_name")),
        customerName = c.getString(c.getColumnIndexOrThrow("customer_name")),
        customerPhone = c.getString(c.getColumnIndexOrThrow("customer_phone")),
        customerChatId = c.getColumnIndexOrThrow("customer_chat_id").let { i -> if (c.isNull(i)) null else c.getLong(i) },
        date = c.getString(c.getColumnIndexOrThrow("date")),
        time = c.getString(c.getColumnIndexOrThrow("time")),
        endTime = c.getString(c.getColumnIndexOrThrow("end_time")),
        status = c.getString(c.getColumnIndexOrThrow("status")),
        notes = c.getString(c.getColumnIndexOrThrow("notes")),
        price = c.getDouble(c.getColumnIndexOrThrow("price")),
        reminded24h = c.getInt(c.getColumnIndexOrThrow("reminded_24h")) != 0,
        reminded2h = c.getInt(c.getColumnIndexOrThrow("reminded_2h")) != 0,
        reviewSent = c.getInt(c.getColumnIndexOrThrow("review_sent")) != 0,
        createdAt = c.getString(c.getColumnIndexOrThrow("created_at")),
        updatedAt = c.getLong(c.getColumnIndexOrThrow("updated_at")),
        deleted = c.getInt(c.getColumnIndexOrThrow("deleted")) != 0,
        dirty = c.getInt(c.getColumnIndexOrThrow("dirty")) != 0,
    )

    private fun bookingValues(b: Booking): ContentValues = ContentValues().apply {
        put("uuid", b.uuid)
        put("code", b.code)
        put("service_uuid", b.serviceUuid)
        put("service_name", b.serviceName)
        put("customer_name", b.customerName)
        put("customer_phone", b.customerPhone)
        if (b.customerChatId == null) putNull("customer_chat_id") else put("customer_chat_id", b.customerChatId)
        put("date", b.date)
        put("time", b.time)
        put("end_time", b.endTime)
        put("status", b.status)
        put("notes", b.notes)
        put("price", b.price)
        put("reminded_24h", if (b.reminded24h) 1 else 0)
        put("reminded_2h", if (b.reminded2h) 1 else 0)
        put("review_sent", if (b.reviewSent) 1 else 0)
        put("created_at", b.createdAt)
        put("updated_at", b.updatedAt)
        put("deleted", if (b.deleted) 1 else 0)
        put("dirty", if (b.dirty) 1 else 0)
    }

    fun saveBooking(b: Booking) {
        writableDatabase.insertWithOnConflict("bookings", null, bookingValues(b), SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun loadAllBookings(includeDeleted: Boolean = false): List<Booking> {
        val where = if (includeDeleted) null else "deleted=0"
        val out = ArrayList<Booking>()
        readableDatabase.query("bookings", null, where, null, null, null, "date ASC, time ASC").use { c ->
            while (c.moveToNext()) out.add(readBooking(c))
        }
        return out
    }

    fun findBooking(uuid: String): Booking? {
        readableDatabase.query("bookings", null, "uuid=?", arrayOf(uuid), null, null, null).use { c ->
            if (c.moveToFirst()) return readBooking(c)
        }
        return null
    }

    fun pendingBookings(): List<Booking> {
        val out = ArrayList<Booking>()
        readableDatabase.query("bookings", null, "dirty=1", null, null, null, null).use { c ->
            while (c.moveToNext()) out.add(readBooking(c))
        }
        return out
    }

    fun markBookingsClean(uuids: List<String>) {
        if (uuids.isEmpty()) return
        val db = writableDatabase
        db.beginTransaction()
        try {
            for (u in uuids) db.execSQL("UPDATE bookings SET dirty=0 WHERE uuid=?", arrayOf<Any>(u))
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun dirtyCount(): Int {
        var n = 0
        readableDatabase.rawQuery("SELECT (SELECT COUNT(*) FROM services WHERE dirty=1) + (SELECT COUNT(*) FROM bookings WHERE dirty=1)", null).use { c ->
            if (c.moveToFirst()) n = c.getInt(0)
        }
        return n
    }
}

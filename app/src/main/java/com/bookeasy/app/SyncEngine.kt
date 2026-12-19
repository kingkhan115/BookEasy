package com.bookeasy.app

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Offline-first sync with the Cloudflare Worker (which stores data in Supabase).
 * Local SQLite stays the source of truth on the phone; the cloud is an optional
 * relay so a public booking page and Telegram bot can run 24x7.
 */
object SyncEngine {
    data class Result(val ok: Boolean, val message: String, val serverTime: Long = 0L)

    // ------------------------------------------------------------ JSON out

    private fun settingsToJson(s: TenantSettings): JSONObject = JSONObject().apply {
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
        put("auto_confirm", s.autoConfirm)
        put("review_link", s.reviewLink)
        put("review_delay_minutes", s.reviewDelayMinutes)
        if (s.ownerChatId == null) put("owner_chat_id", JSONObject.NULL) else put("owner_chat_id", s.ownerChatId)
        put("bot_token", s.botToken)
        put("connect_code", s.connectCode)
        put("updated_at", s.updatedAt)
        put("deleted", false)
    }

    private fun serviceToJson(s: Service): JSONObject = JSONObject().apply {
        put("uuid", s.uuid)
        put("name", s.name)
        put("duration_min", s.durationMin)
        put("price", s.price)
        put("active", s.active)
        put("updated_at", s.updatedAt)
        put("deleted", s.deleted)
    }

    private fun bookingToJson(b: Booking): JSONObject = JSONObject().apply {
        put("uuid", b.uuid)
        put("code", b.code)
        put("service_uuid", b.serviceUuid)
        put("service_name", b.serviceName)
        put("customer_name", b.customerName)
        put("customer_phone", b.customerPhone)
        if (b.customerChatId == null) put("customer_chat_id", JSONObject.NULL) else put("customer_chat_id", b.customerChatId)
        put("date", b.date)
        put("time", b.time)
        put("end_time", b.endTime)
        put("status", b.status)
        put("notes", b.notes)
        put("price", b.price)
        put("reminded_24h", b.reminded24h)
        put("reminded_2h", b.reminded2h)
        put("review_sent", b.reviewSent)
        put("created_at", b.createdAt)
        put("updated_at", b.updatedAt)
        put("deleted", b.deleted)
    }

    // ------------------------------------------------------------ JSON in

    private fun str(o: JSONObject, key: String, def: String = ""): String {
        if (!o.has(key) || o.isNull(key)) return def
        return o.optString(key, def)
    }

    private fun bool(o: JSONObject, key: String, def: Boolean = false): Boolean {
        if (!o.has(key) || o.isNull(key)) return def
        return when (val v = o.opt(key)) {
            is Boolean -> v
            is Number -> v.toInt() != 0
            is String -> v.equals("true", true) || v == "1"
            else -> def
        }
    }

    private fun longOrNull(o: JSONObject, key: String): Long? {
        if (!o.has(key) || o.isNull(key)) return null
        return when (val v = o.opt(key)) {
            is Number -> v.toLong()
            is String -> v.toLongOrNull()
            else -> null
        }
    }

    private fun serviceFromJson(o: JSONObject): Service? {
        val uuid = str(o, "uuid")
        if (uuid.isBlank()) return null
        return Service(
            uuid = uuid,
            name = str(o, "name", "Service"),
            durationMin = o.optInt("duration_min", 30),
            price = o.optDouble("price", 0.0),
            active = bool(o, "active", true),
            updatedAt = o.optLong("updated_at", 0L),
            deleted = bool(o, "deleted", false),
            dirty = false,
        )
    }

    private fun bookingFromJson(o: JSONObject): Booking? {
        val uuid = str(o, "uuid")
        if (uuid.isBlank()) return null
        return Booking(
            uuid = uuid,
            code = str(o, "code"),
            serviceUuid = str(o, "service_uuid"),
            serviceName = str(o, "service_name"),
            customerName = str(o, "customer_name"),
            customerPhone = str(o, "customer_phone"),
            customerChatId = longOrNull(o, "customer_chat_id"),
            date = str(o, "date"),
            time = str(o, "time"),
            endTime = str(o, "end_time"),
            status = str(o, "status", "confirmed"),
            notes = str(o, "notes"),
            price = o.optDouble("price", 0.0),
            reminded24h = bool(o, "reminded_24h"),
            reminded2h = bool(o, "reminded_2h"),
            reviewSent = bool(o, "review_sent"),
            createdAt = str(o, "created_at"),
            updatedAt = o.optLong("updated_at", 0L),
            deleted = bool(o, "deleted"),
            dirty = false,
        )
    }

    // ------------------------------------------------------------ merge

    private fun mergeService(db: AppDb, remote: Service) {
        val local = db.findService(remote.uuid)
        if (local == null || remote.updatedAt > local.updatedAt) {
            db.saveService(remote)
        }
    }

    private fun mergeBooking(db: AppDb, remote: Booking) {
        val local = db.findBooking(remote.uuid)
        if (local == null || remote.updatedAt > local.updatedAt) {
            db.saveBooking(remote)
        }
    }

    /** Business settings normally live on the phone; we only pull if another device updated them. */
    private fun mergeSettings(db: AppDb, o: JSONObject) {
        val remoteUpdatedAt = o.optLong("updated_at", 0L)
        val local = db.loadSettings()
        if (remoteUpdatedAt <= local.updatedAt || remoteUpdatedAt <= 0L) return
        val merged = local.copy(
            businessName = str(o, "business_name", local.businessName),
            businessType = str(o, "business_type", local.businessType).ifBlank { local.businessType },
            ownerName = str(o, "owner_name", local.ownerName),
            phone = str(o, "phone", local.phone),
            address = str(o, "address", local.address),
            currency = str(o, "currency", local.currency),
            timezone = str(o, "timezone", local.timezone),
            workStart = str(o, "work_start", local.workStart),
            workEnd = str(o, "work_end", local.workEnd),
            workDays = str(o, "work_days", local.workDays),
            slotMinutes = o.optInt("slot_minutes", local.slotMinutes),
            leadMinutes = o.optInt("lead_minutes", local.leadMinutes),
            autoConfirm = bool(o, "auto_confirm", local.autoConfirm),
            reviewLink = str(o, "review_link", local.reviewLink),
            reviewDelayMinutes = o.optInt("review_delay_minutes", local.reviewDelayMinutes),
            ownerChatId = longOrNull(o, "owner_chat_id") ?: local.ownerChatId,
            botToken = str(o, "bot_token", local.botToken).ifBlank { local.botToken },
            connectCode = str(o, "connect_code", local.connectCode).ifBlank { local.connectCode },
            updatedAt = remoteUpdatedAt,
        )
        db.saveSettings(merged)
    }

    // ------------------------------------------------------------ sync

    fun sync(db: AppDb): Result {
        val s = db.loadSettings()
        if (!s.syncConfigured) return Result(false, "Sync configure nahi hai")
        val base = s.syncUrl.trim().trimEnd('/')
        return try {
            val pendingServices = db.pendingServices()
            val pendingBookings = db.pendingBookings()

            val push = JSONObject().apply {
                put("settings", settingsToJson(s))
                put("services", JSONArray().apply { pendingServices.forEach { put(serviceToJson(it)) } })
                put("bookings", JSONArray().apply { pendingBookings.forEach { put(bookingToJson(it)) } })
            }
            val body = JSONObject().apply {
                put("push", push)
                put("since", (s.lastSyncAt - 2000L).coerceAtLeast(0L))
            }

            val conn = (URL("$base/api/sync").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 15000
                readTimeout = 25000
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                setRequestProperty("X-Tenant", s.syncSlug.trim())
                setRequestProperty("X-Key", s.syncKey.trim())
            }
            try {
                conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
                val code = conn.responseCode
                val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
                if (code !in 200..299) {
                    val detail = try { JSONObject(text).optString("error") } catch (e: Exception) { "" }
                    return Result(false, "Server error $code${if (detail.isNotBlank()) ": $detail" else ""}")
                }
                val resp = JSONObject(text)
                val serverTime = resp.optLong("serverTime", System.currentTimeMillis())

                resp.optJSONArray("services")?.let { arr ->
                    for (i in 0 until arr.length()) {
                        arr.optJSONObject(i)?.let { o -> serviceFromJson(o)?.let { mergeService(db, it) } }
                    }
                }
                resp.optJSONArray("bookings")?.let { arr ->
                    for (i in 0 until arr.length()) {
                        arr.optJSONObject(i)?.let { o -> bookingFromJson(o)?.let { mergeBooking(db, it) } }
                    }
                }
                resp.optJSONObject("settings")?.let { mergeSettings(db, it) }

                db.markServicesClean(pendingServices.map { it.uuid })
                db.markBookingsClean(pendingBookings.map { it.uuid })
                db.setLastSyncAt(serverTime)
                Result(true, "Synced", serverTime)
            } finally {
                conn.disconnect()
            }
        } catch (e: Exception) {
            Result(false, e.message ?: "Network error")
        }
    }
}

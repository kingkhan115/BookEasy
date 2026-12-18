package com.bookeasy.app

import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDateTime

/** UI-facing state holder: talks to the local SQLite DB and triggers background sync. */
class AppController(context: Context) {
    private val appCtx = context.applicationContext
    val db = AppDb(appCtx)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    var settings by mutableStateOf(db.loadSettings())
    var services by mutableStateOf(db.loadAllServices())
    var bookings by mutableStateOf(db.loadAllBookings())
    var syncing by mutableStateOf(false)
    var syncError by mutableStateOf<String?>(null)

    init {
        if (settings.connectCode.isBlank()) {
            val s = settings.copy(connectCode = Core.newConnectCode(), updatedAt = System.currentTimeMillis())
            db.saveSettings(s)
            settings = s
        }
        scheduleBackgroundSync()
    }

    fun reload() {
        settings = db.loadSettings()
        services = db.loadAllServices()
        bookings = db.loadAllBookings()
    }

    // ------------------------------------------------------------ settings

    fun updateSettings(new: TenantSettings) {
        val stamped = new.copy(updatedAt = System.currentTimeMillis())
        db.saveSettings(stamped)
        settings = stamped
        scheduleSync()
    }

    // ------------------------------------------------------------ services

    fun addService(name: String, durationMin: Int, price: Double) {
        val s = Service(
            uuid = Core.newUuid(),
            name = name.trim(),
            durationMin = durationMin,
            price = price,
            active = true,
            updatedAt = System.currentTimeMillis(),
            dirty = true,
        )
        db.saveService(s)
        reload()
        scheduleSync()
    }

    fun updateService(updated: Service) {
        db.saveService(updated.copy(updatedAt = System.currentTimeMillis(), dirty = true))
        reload()
        scheduleSync()
    }

    fun deleteService(uuid: String) {
        val s = db.findService(uuid) ?: return
        db.saveService(s.copy(deleted = true, active = false, updatedAt = System.currentTimeMillis(), dirty = true))
        reload()
        scheduleSync()
    }

    // ------------------------------------------------------------ bookings

    fun createBooking(
        service: Service,
        date: String,
        time: String,
        name: String,
        phone: String,
        notes: String,
    ): Pair<Booking?, String?> {
        val cleanName = name.trim().replace(Regex("\\s+"), " ").take(60)
        if (cleanName.length < 2) return null to "Customer ka naam likhein"
        val cleanPhone = Core.normalizePhone(phone) ?: return null to "Valid 10-digit mobile number daalein"
        val slots = Core.availableSlots(settings, bookings, service, date)
        if (time !in slots) return null to "Ye slot available nahi hai, dusra time chunein"
        val now = System.currentTimeMillis()
        var code: String
        do {
            code = Core.newCode()
        } while (bookings.any { it.code == code })
        val end = Core.fmtHhmm(Core.parseHhmm(time) + service.durationMin)
        val booking = Booking(
            uuid = Core.newUuid(),
            code = code,
            serviceUuid = service.uuid,
            serviceName = service.name,
            customerName = cleanName,
            customerPhone = cleanPhone,
            date = date,
            time = time,
            endTime = end,
            status = if (settings.autoConfirm) "confirmed" else "pending",
            notes = notes.trim().take(300),
            price = service.price,
            createdAt = LocalDateTime.now().withNano(0).toString(),
            updatedAt = now,
            dirty = true,
        )
        db.saveBooking(booking)
        reload()
        scheduleSync()
        return booking to null
    }

    fun setBookingStatus(uuid: String, status: String) {
        val b = db.findBooking(uuid) ?: return
        db.saveBooking(b.copy(status = status, updatedAt = System.currentTimeMillis(), dirty = true))
        reload()
        scheduleSync()
    }

    // ------------------------------------------------------------ sync

    private var syncJob: Job? = null

    fun scheduleSync(delayMs: Long = 1200L) {
        if (!settings.syncConfigured) return
        syncJob?.cancel()
        syncJob = scope.launch {
            delay(delayMs)
            syncNow()
        }
    }

    fun syncNow() {
        if (syncing) return
        if (!settings.syncConfigured) {
            syncError = "Sync configure nahi hai — Settings me Worker URL, slug aur key bharo"
            return
        }
        scope.launch {
            syncing = true
            syncError = null
            val res = withContext(Dispatchers.IO) { SyncEngine.sync(db) }
            reload()
            syncing = false
            if (!res.ok) syncError = res.message
        }
    }

    fun dirtyCount(): Int = db.dirtyCount()

    private fun scheduleBackgroundSync() {
        try {
            val js = appCtx.getSystemService(Context.JOB_SCHEDULER_SERVICE) as JobScheduler
            if (js.allPendingJobs.any { it.id == JOB_ID }) return
            val info = JobInfo.Builder(JOB_ID, ComponentName(appCtx, SyncJobService::class.java))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setPeriodic(15 * 60 * 1000L)
                .setPersisted(true)
                .build()
            js.schedule(info)
        } catch (_: Exception) {
        }
    }

    companion object {
        const val JOB_ID = 9001
    }
}

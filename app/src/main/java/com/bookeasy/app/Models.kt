package com.bookeasy.app

data class Service(
    val uuid: String,
    val name: String,
    val durationMin: Int,
    val price: Double,
    val active: Boolean = true,
    val updatedAt: Long = 0L,
    val deleted: Boolean = false,
    val dirty: Boolean = false,
)

data class Booking(
    val uuid: String,
    val code: String,
    val serviceUuid: String,
    val serviceName: String,
    val customerName: String,
    val customerPhone: String,
    val customerChatId: Long? = null,
    val date: String,
    val time: String,
    val endTime: String,
    val status: String,
    val notes: String = "",
    val price: Double = 0.0,
    val reminded24h: Boolean = false,
    val reminded2h: Boolean = false,
    val reviewSent: Boolean = false,
    val createdAt: String = "",
    val updatedAt: Long = 0L,
    val deleted: Boolean = false,
    val dirty: Boolean = false,
) {
    val isActive: Boolean get() = status == "pending" || status == "confirmed"
}

val STATUS_LABELS = mapOf(
    "pending" to "Pending",
    "confirmed" to "Confirmed",
    "completed" to "Completed",
    "cancelled" to "Cancelled",
    "no_show" to "No-show",
)

val BUSINESS_TYPES = listOf("Salon", "Clinic", "Gym", "Coaching", "Spa", "Repair", "Other")

data class TenantSettings(
    val businessName: String = "My Business",
    val businessType: String = "Salon",
    val ownerName: String = "",
    val phone: String = "",
    val address: String = "",
    val currency: String = "₹",
    val timezone: String = "Asia/Kolkata",
    val workStart: String = "10:00",
    val workEnd: String = "20:00",
    val workDays: String = "1,2,3,4,5,6",
    val slotMinutes: Int = 30,
    val leadMinutes: Int = 30,
    val autoConfirm: Boolean = true,
    val reviewLink: String = "",
    val reviewDelayMinutes: Int = 30,
    val ownerChatId: Long? = null,
    val botToken: String = "",
    val connectCode: String = "",
    val syncEnabled: Boolean = true,
    val syncUrl: String = "https://bookeasy.khansherali5426.workers.dev",
    val syncSlug: String = "mysalon",
    val syncKey: String = "lFAWjkdAixrB8kUnoX_cozpe",
    val lastSyncAt: Long = 0L,
    val updatedAt: Long = 0L,
) {
    val syncConfigured: Boolean get() = syncEnabled && syncUrl.isNotBlank() && syncSlug.isNotBlank() && syncKey.isNotBlank()
    val publicLink: String get() = if (syncUrl.isBlank() || syncSlug.isBlank()) "" else "${syncUrl.trim().trimEnd('/')}/b/$syncSlug"
}

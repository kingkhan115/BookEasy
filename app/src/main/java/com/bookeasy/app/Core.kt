package com.bookeasy.app

import java.security.SecureRandom
import java.text.DecimalFormat
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID

/** Pure booking rules — mirrors cloud/worker logic so offline & online behave the same. */
object Core {
    const val MAX_DAYS_AHEAD = 30
    private val rnd = SecureRandom()

    fun zoneOf(timezone: String): ZoneId =
        try {
            ZoneId.of(timezone.ifBlank { "Asia/Kolkata" })
        } catch (e: Exception) {
            ZoneId.of("Asia/Kolkata")
        }

    fun nowLocal(timezone: String): LocalDateTime = LocalDateTime.now(zoneOf(timezone))

    fun parseHhmm(value: String): Int {
        val parts = value.trim().split(":")
        val h = parts.getOrNull(0)?.toIntOrNull() ?: 0
        val m = parts.getOrNull(1)?.toIntOrNull() ?: 0
        return h * 60 + m
    }

    fun fmtHhmm(minutes: Int): String = String.format(Locale.US, "%02d:%02d", minutes / 60, minutes % 60)

    fun validHhmm(value: String): Boolean = Regex("^([01]\\d|2[0-3]):[0-5]\\d$").matches(value)

    fun time12(hhmm: String): String {
        val m = parseHhmm(hhmm)
        val h = (m / 60) % 24
        val min = m % 60
        val suffix = if (h < 12) "AM" else "PM"
        val h12 = if (h % 12 == 0) 12 else h % 12
        return String.format(Locale.US, "%d:%02d %s", h12, min, suffix)
    }

    fun fmtMoney(value: Double, currency: String = "₹"): String {
        return if (value == value.toLong().toDouble()) {
            "$currency${value.toLong()}"
        } else {
            "$currency${DecimalFormat("0.00").format(value)}"
        }
    }

    fun workDays(workDays: String): List<Int> =
        workDays.split(",").mapNotNull { it.trim().toIntOrNull() }.filter { it in 1..7 }

    fun isWorkday(settings: TenantSettings, date: LocalDate): Boolean =
        date.dayOfWeek.value in workDays(settings.workDays)

    fun normalizePhone(raw: String): String? {
        var digits = raw.filter { it.isDigit() }
        digits = when {
            digits.length == 12 && digits.startsWith("91") -> digits.substring(2)
            digits.length == 11 && digits.startsWith("0") -> digits.substring(1)
            digits.length == 13 && digits.startsWith("091") -> digits.substring(3)
            else -> digits
        }
        return if (digits.length == 10 && digits[0] in "6789") digits else null
    }

    fun prettyDate(iso: String): String = try {
        LocalDate.parse(iso).format(DateTimeFormatter.ofPattern("EEE, dd MMM", Locale.ENGLISH))
    } catch (e: Exception) {
        iso
    }

    /** Slots for the given service on a date, excluding closed days, past slots and overlaps. */
    fun availableSlots(
        settings: TenantSettings,
        bookings: List<Booking>,
        service: Service,
        dateIso: String,
    ): List<String> {
        val date = try {
            LocalDate.parse(dateIso)
        } catch (e: Exception) {
            return emptyList()
        }
        val now = nowLocal(settings.timezone)
        val today = now.toLocalDate()
        if (date < today || date > today.plusDays(MAX_DAYS_AHEAD.toLong())) return emptyList()
        if (!isWorkday(settings, date)) return emptyList()
        val open = parseHhmm(settings.workStart)
        val close = parseHhmm(settings.workEnd)
        if (close <= open) return emptyList()
        val step = settings.slotMinutes.coerceAtLeast(5)
        val dur = service.durationMin.coerceAtLeast(5)
        val booked = bookings
            .filter { it.date == dateIso && it.isActive && !it.deleted }
            .map { parseHhmm(it.time) to parseHhmm(it.endTime) }
        val earliest = now.plusMinutes(settings.leadMinutes.coerceAtLeast(0).toLong())
        val slots = ArrayList<String>()
        var t = open
        while (t + dur <= close) {
            val startLocal = LocalDateTime.of(date, LocalTime.of((t / 60) % 24, t % 60))
            val futureOk = date > today || !startLocal.isBefore(earliest)
            val free = booked.none { (s, e) -> t < e && t + dur > s }
            if (futureOk && free) slots.add(fmtHhmm(t))
            t += step
        }
        return slots
    }

    fun newCode(): String {
        val bytes = ByteArray(3)
        rnd.nextBytes(bytes)
        return bytes.joinToString("") { String.format(Locale.US, "%02X", it) }
    }

    fun newUuid(): String = UUID.randomUUID().toString()

    fun newConnectCode(): String = String.format(Locale.US, "%06d", rnd.nextInt(1_000_000))
}

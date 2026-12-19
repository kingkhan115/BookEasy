package com.bookeasy.app

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.launch

// ---------------------------------------------------------------- theme

private val Teal = Color(0xFF0F766E)
private val BgColor = Color(0xFFF5F6F8)
private val Ink = Color(0xFF0F172A)
private val Muted = Color(0xFF64748B)

@Composable
fun BookEasyTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = lightColorScheme(
            primary = Teal,
            onPrimary = Color.White,
            primaryContainer = Color(0xFFCCFBF1),
            onPrimaryContainer = Color(0xFF134E4A),
            secondary = Color(0xFFD97706),
            onSecondary = Color.White,
            secondaryContainer = Color(0xFFFEF3C7),
            onSecondaryContainer = Color(0xFF78350F),
            background = BgColor,
            onBackground = Ink,
            surface = Color.White,
            onSurface = Ink,
            surfaceVariant = Color(0xFFF1F5F9),
            onSurfaceVariant = Color(0xFF475569),
            outline = Color(0xFFCBD5E1),
            error = Color(0xFFDC2626),
        ),
        content = content,
    )
}

private fun statusColors(status: String): Pair<Color, Color> = when (status) {
    "pending" -> Color(0xFFFEF3C7) to Color(0xFF92400E)
    "confirmed" -> Color(0xFFDBEAFE) to Color(0xFF1E40AF)
    "completed" -> Color(0xFFD1FAE5) to Color(0xFF065F46)
    "no_show" -> Color(0xFFFEE2E2) to Color(0xFF991B1B)
    else -> Color(0xFFE2E8F0) to Color(0xFF475569)
}

@Composable
private fun StatusBadge(status: String) {
    val (bg, fg) = statusColors(status)
    Surface(color = bg, shape = RoundedCornerShape(50)) {
        Text(
            STATUS_LABELS[status] ?: status,
            color = fg,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
        )
    }
}

@Composable
private fun SectionCard(title: String, content: @Composable ColumnScope.() -> Unit) {
    Card(
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = Color.White),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(title, fontWeight = FontWeight.Bold, fontSize = 16.sp, color = Ink)
            content()
        }
    }
}

@Composable
private fun FormField(
    label: String,
    value: String,
    onChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    keyboardType: KeyboardType = KeyboardType.Text,
    placeholder: String = "",
) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label, fontSize = 13.sp) },
        placeholder = if (placeholder.isNotBlank()) ({ Text(placeholder, fontSize = 13.sp, color = Color(0xFF94A3B8)) }) else null,
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = keyboardType),
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
    )
}

@Composable
private fun StatCard(label: String, value: String, modifier: Modifier = Modifier, accent: Color = Teal) {
    Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = Color.White),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
        modifier = modifier,
    ) {
        Column(Modifier.padding(14.dp)) {
            Text(label, fontSize = 12.sp, color = Muted)
            Spacer(Modifier.height(4.dp))
            Text(value, fontSize = 22.sp, fontWeight = FontWeight.Bold, color = accent, maxLines = 1)
        }
    }
}

private fun openWhatsApp(ctx: Context, phone: String, text: String) {
    val url = "https://wa.me/91$phone?text=${Uri.encode(text)}"
    try {
        ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    } catch (_: Exception) {
    }
}

private fun openDial(ctx: Context, phone: String) {
    try {
        ctx.startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:$phone")))
    } catch (_: Exception) {
    }
}

// ---------------------------------------------------------------- app shell

enum class Tab(val label: String, val emoji: String) {
    Dash("Home", "🏠"),
    Bookings("Bookings", "📅"),
    Services("Services", "✂️"),
    Settings("Settings", "⚙️"),
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BookEasyApp(controller: AppController) {
    var tab by remember { mutableStateOf(Tab.Dash) }
    var showAddBooking by remember { mutableStateOf(false) }
    val snackbarHost = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    fun say(msg: String) {
        scope.launch {
            snackbarHost.currentSnackbarData?.dismiss()
            snackbarHost.showSnackbar(msg)
        }
    }

    LaunchedEffect(Unit) {
        controller.reload()
        controller.syncNow()
    }

    BookEasyTheme {
        Scaffold(
            containerColor = BgColor,
            snackbarHost = { SnackbarHost(snackbarHost) },
            topBar = {
                CenterAlignedTopAppBar(
                    colors = TopAppBarDefaults.centerAlignedTopAppBarColors(
                        containerColor = Color.White,
                        titleContentColor = Ink,
                    ),
                    title = {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text("BookEasy", fontWeight = FontWeight.Bold, fontSize = 18.sp)
                            Text(
                                controller.settings.businessName,
                                fontSize = 11.sp,
                                color = Muted,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    },
                )
            },
            bottomBar = {
                NavigationBar(containerColor = Color.White) {
                    Tab.entries.forEach { t ->
                        NavigationBarItem(
                            selected = tab == t,
                            onClick = { tab = t },
                            icon = { Text(t.emoji, fontSize = 19.sp) },
                            label = { Text(t.label, fontSize = 11.sp) },
                        )
                    }
                }
            },
        ) { padding ->
            Box(Modifier.fillMaxSize().padding(padding)) {
                when (tab) {
                    Tab.Dash -> DashboardScreen(
                        controller = controller,
                        onNewBooking = { showAddBooking = true },
                        onGoSettings = { tab = Tab.Settings },
                        onMessage = ::say,
                    )
                    Tab.Bookings -> BookingsScreen(
                        controller = controller,
                        onNewBooking = { showAddBooking = true },
                        onMessage = ::say,
                    )
                    Tab.Services -> ServicesScreen(controller = controller, onMessage = ::say)
                    Tab.Settings -> SettingsScreen(controller = controller, onMessage = ::say)
                }
            }
        }

        if (showAddBooking) {
            AddBookingDialog(
                controller = controller,
                onDismiss = { showAddBooking = false },
                onMessage = ::say,
            )
        }
    }
}

// ---------------------------------------------------------------- sync banner

@Composable
private fun SyncBanner(controller: AppController, onGoSettings: (() -> Unit)?) {
    val s = controller.settings
    val dirty = controller.dirtyCount()
    val (text, bg, fg) = when {
        !s.syncConfigured -> Triple(
            "📴 Offline mode — data phone me safe hai. Customer bookings ke liye Cloud Sync on karein.",
            Color(0xFFFFFBEB), Color(0xFF92400E),
        )
        controller.syncing -> Triple("🔄 Syncing…", Color(0xFFE0F2FE), Color(0xFF075985))
        controller.syncError != null -> Triple("⚠️ Sync error: ${controller.syncError} — Tap to retry", Color(0xFFFEE2E2), Color(0xFF991B1B))
        dirty > 0 -> Triple("🟡 $dirty change${if (dirty > 1) "s" else ""} pending sync — Tap to sync", Color(0xFFFFFBEB), Color(0xFF92400E))
        else -> {
            val time = if (s.lastSyncAt > 0) DateTimeFormatter.ofPattern("HH:mm", Locale.ENGLISH)
                .format(java.time.Instant.ofEpochMilli(s.lastSyncAt).atZone(java.time.ZoneId.systemDefault())) else "—"
            Triple("🟢 Synced at $time", Color(0xFFECFDF5), Color(0xFF065F46))
        }
    }
    Surface(
        color = bg,
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clickable {
                if (s.syncConfigured) controller.syncNow() else onGoSettings?.invoke()
            },
    ) {
        Text(text, color = fg, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp))
    }
}

// ---------------------------------------------------------------- dashboard

@Composable
private fun DashboardScreen(
    controller: AppController,
    onNewBooking: () -> Unit,
    onGoSettings: () -> Unit,
    onMessage: (String) -> Unit,
) {
    val s = controller.settings
    val today = Core.nowLocal(s.timezone).toLocalDate().toString()
    val weekEnd = LocalDate.parse(today).plusDays(7).toString()
    val monthPrefix = today.take(7)
    val all = controller.bookings.filter { !it.deleted }
    val todayList = all.filter { it.date == today }.sortedBy { it.time }
    val todayCount = todayList.count { it.isActive }
    val weekCount = all.count { it.isActive && it.date in today..weekEnd }
    val pendingCount = all.count { it.status == "pending" && it.date >= today }
    val monthRevenue = all.filter { it.status == "completed" && it.date.startsWith(monthPrefix) }.sumOf { it.price }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        SyncBanner(controller, onGoSettings)

        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            StatCard("Today", todayCount.toString(), Modifier.weight(1f))
            StatCard("Pending", pendingCount.toString(), Modifier.weight(1f), accent = Color(0xFFD97706))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            StatCard("Next 7 days", weekCount.toString(), Modifier.weight(1f), accent = Color(0xFF2563EB))
            StatCard("Month revenue", Core.fmtMoney(monthRevenue, s.currency), Modifier.weight(1f), accent = Color(0xFF059669))
        }

        Button(
            onClick = onNewBooking,
            modifier = Modifier.fillMaxWidth().height(50.dp),
            shape = RoundedCornerShape(14.dp),
        ) {
            Text("＋ New Booking")
        }

        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Text("Today's Schedule", fontWeight = FontWeight.Bold, fontSize = 17.sp, color = Ink)
            Spacer(Modifier.weight(1f))
            Text(Core.prettyDate(today), fontSize = 12.sp, color = Muted)
        }

        if (todayList.isEmpty()) {
            Card(
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = Color.White),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(Modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("🗓️", fontSize = 30.sp)
                    Spacer(Modifier.height(6.dp))
                    Text("Aaj koi booking nahi hai", fontWeight = FontWeight.SemiBold, color = Ink)
                    Spacer(Modifier.height(2.dp))
                    Text("Naya appointment add karne ke liye ＋ New Booking dabayein", fontSize = 12.sp, color = Muted)
                }
            }
        } else {
            todayList.forEach { b ->
                BookingCard(controller, b, showDate = false, onMessage = onMessage)
            }
        }

        val upcomingList = all
            .filter { it.isActive && it.date > today }
            .sortedWith(compareBy<Booking> { it.date }.thenBy { it.time })
            .take(5)
        if (upcomingList.isNotEmpty()) {
            Text("Upcoming Bookings", fontWeight = FontWeight.Bold, fontSize = 17.sp, color = Ink)
            upcomingList.forEach { b ->
                BookingCard(controller, b, showDate = true, onMessage = onMessage)
            }
        }

        if (!s.syncConfigured) {
            Card(
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = Color(0xFFF0FDFA)),
                modifier = Modifier.fillMaxWidth().clickable { onGoSettings() },
            ) {
                Column(Modifier.padding(14.dp)) {
                    Text("🌐 Online bookings chalu karein", fontWeight = FontWeight.SemiBold, color = Color(0xFF115E59))
                    Spacer(Modifier.height(3.dp))
                    Text(
                        "Free Cloud Sync on karein — customers aapke booking link ya Telegram bot se khud appointment book karenge, reminders auto jayenge. Settings → Cloud Sync.",
                        fontSize = 12.sp, color = Color(0xFF134E4A),
                    )
                }
            }
        }
        Spacer(Modifier.height(12.dp))
    }
}

// ---------------------------------------------------------------- booking card

@Composable
private fun BookingCard(controller: AppController, b: Booking, showDate: Boolean, onMessage: (String) -> Unit) {
    val ctx = LocalContext.current
    val s = controller.settings
    Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = Color.White),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.width(66.dp)) {
                    Text(Core.time12(b.time), fontWeight = FontWeight.Bold, color = Teal, fontSize = 15.sp)
                    Text(Core.time12(b.endTime), fontSize = 11.sp, color = Muted)
                }
                Column(Modifier.weight(1f).padding(horizontal = 6.dp)) {
                    Text(b.customerName, fontWeight = FontWeight.SemiBold, fontSize = 16.sp, color = Ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        listOfNotNull(if (showDate) Core.prettyDate(b.date) else null, b.serviceName).joinToString(" • "),
                        fontSize = 12.sp, color = Color(0xFF475569), maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
                StatusBadge(b.status)
            }

            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("📞 ${b.customerPhone}", fontSize = 12.sp, color = Color(0xFF475569))
                Spacer(Modifier.weight(1f))
                Text(Core.fmtMoney(b.price, s.currency), fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = Ink)
            }
            if (b.notes.isNotBlank()) {
                Spacer(Modifier.height(4.dp))
                Text("📝 ${b.notes}", fontSize = 12.sp, color = Muted)
            }

            Spacer(Modifier.height(4.dp))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                TextButton(onClick = { openDial(ctx, b.customerPhone) }, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)) {
                    Text("Call", fontSize = 12.sp)
                }
                TextButton(
                    onClick = {
                        val msg = "Namaste ${b.customerName}, ${s.businessName} se reminder: aapki appointment ${Core.prettyDate(b.date)} ko ${Core.time12(b.time)} baje (${b.serviceName}) hai. Dhanyavaad!"
                        openWhatsApp(ctx, b.customerPhone, msg)
                    },
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                ) {
                    Text("WhatsApp", fontSize = 12.sp, color = Color(0xFF15803D))
                }
                Text("#${b.code}", fontSize = 11.sp, color = Color(0xFF94A3B8), modifier = Modifier.padding(start = 4.dp))
            }

            val actions = when (b.status) {
                "pending" -> listOf("confirmed" to "Confirm", "cancelled" to "Cancel")
                "confirmed" -> listOf("completed" to "Done", "no_show" to "No-show", "cancelled" to "Cancel")
                else -> emptyList()
            }
            if (actions.isNotEmpty()) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    actions.forEachIndexed { index, (status, label) ->
                        val onClick = {
                            controller.setBookingStatus(b.uuid, status)
                            onMessage("Booking #${b.code} → ${STATUS_LABELS[status]}")
                        }
                        if (index == 0) {
                            Button(onClick = onClick, contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp), modifier = Modifier.height(34.dp)) {
                                Text(label, fontSize = 12.sp)
                            }
                        } else {
                            OutlinedButton(onClick = onClick, contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp), modifier = Modifier.height(34.dp)) {
                                Text(label, fontSize = 12.sp)
                            }
                        }
                    }
                }
            }
        }
    }
}

// ---------------------------------------------------------------- bookings list

@Composable
private fun BookingsScreen(controller: AppController, onNewBooking: () -> Unit, onMessage: (String) -> Unit) {
    val today = Core.nowLocal(controller.settings.timezone).toLocalDate().toString()
    var range by remember { mutableStateOf("upcoming") }
    var statusFilter by remember { mutableStateOf("all") }

    val filtered = controller.bookings
        .filter { !it.deleted }
        .filter { statusFilter == "all" || it.status == statusFilter }
        .filter {
            when (range) {
                "today" -> it.date == today
                "upcoming" -> it.date >= today
                "past" -> it.date < today
                else -> true
            }
        }
        .let { list ->
            if (range == "past" || range == "all") list.sortedWith(compareByDescending<Booking> { it.date }.thenByDescending { it.time })
            else list.sortedWith(compareBy<Booking> { it.date }.thenBy { it.time })
        }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item(key = "header") {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(
                    onClick = onNewBooking,
                    modifier = Modifier.fillMaxWidth().height(48.dp),
                    shape = RoundedCornerShape(14.dp),
                ) { Text("＋ New Booking") }

                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("today" to "Today", "upcoming" to "Upcoming", "past" to "Past", "all" to "All").forEach { (key, label) ->
                        FilterChip(selected = range == key, onClick = { range = key }, label = { Text(label, fontSize = 12.sp) })
                    }
                }
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("all" to "All status").plus(STATUS_LABELS.map { it.key to it.value }).forEach { (key, label) ->
                        FilterChip(selected = statusFilter == key, onClick = { statusFilter = key }, label = { Text(label, fontSize = 12.sp) })
                    }
                }
            }
        }
        if (filtered.isEmpty()) {
            item(key = "empty") {
                Card(
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(containerColor = Color.White),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(Modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("📭", fontSize = 28.sp)
                        Spacer(Modifier.height(6.dp))
                        Text("Koi booking nahi mili", color = Muted, fontSize = 13.sp)
                    }
                }
            }
        } else {
            items(filtered, key = { it.uuid }) { b ->
                BookingCard(controller, b, showDate = true, onMessage = onMessage)
            }
        }
        item(key = "bottom") { Spacer(Modifier.height(12.dp)) }
    }
}

// ---------------------------------------------------------------- add booking dialog

@Composable
private fun AddBookingDialog(controller: AppController, onDismiss: () -> Unit, onMessage: (String) -> Unit) {
    val s = controller.settings
    val activeServices = controller.services.filter { it.active && !it.deleted }
    val today = Core.nowLocal(s.timezone).toLocalDate()
    val dates = remember { (0..13).map { today.plusDays(it.toLong()) } }

    var name by remember { mutableStateOf("") }
    var phone by remember { mutableStateOf("") }
    var notes by remember { mutableStateOf("") }
    var serviceUuid by remember { mutableStateOf(activeServices.firstOrNull()?.uuid ?: "") }
    var dateIso by remember { mutableStateOf(today.toString()) }
    var time by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }

    val service = activeServices.firstOrNull { it.uuid == serviceUuid }
    val slots = remember(serviceUuid, dateIso, controller.bookings, controller.settings) {
        if (service == null) emptyList() else Core.availableSlots(s, controller.bookings, service, dateIso)
    }
    LaunchedEffect(serviceUuid, dateIso) { time = "" }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Color.White,
        shape = RoundedCornerShape(20.dp),
        title = { Text("New Booking", fontWeight = FontWeight.Bold) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                FormField("Customer name", name, { name = it })
                FormField("Mobile number (10 digits)", phone, { phone = it.filter { ch -> ch.isDigit() }.take(13) }, keyboardType = KeyboardType.Phone)

                Text("Service", fontSize = 12.sp, color = Muted, fontWeight = FontWeight.SemiBold)
                if (activeServices.isEmpty()) {
                    Text("Pehle Services tab me koi service add karein.", fontSize = 13.sp, color = Color(0xFFB45309))
                } else {
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        activeServices.forEach { svc ->
                            FilterChip(
                                selected = serviceUuid == svc.uuid,
                                onClick = { serviceUuid = svc.uuid },
                                label = { Text("${svc.name} • ${Core.fmtMoney(svc.price, s.currency)}", fontSize = 12.sp) },
                            )
                        }
                    }
                }

                Text("Date", fontSize = 12.sp, color = Muted, fontWeight = FontWeight.SemiBold)
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    dates.forEach { d ->
                        val iso = d.toString()
                        val closed = !Core.isWorkday(s, d)
                        FilterChip(
                            selected = dateIso == iso,
                            onClick = { if (!closed) dateIso = iso },
                            enabled = !closed,
                            label = {
                                Text(
                                    if (iso == today.toString()) "Today" else d.format(DateTimeFormatter.ofPattern("EEE dd", Locale.ENGLISH)),
                                    fontSize = 12.sp,
                                )
                            },
                        )
                    }
                }

                Text("Time slot", fontSize = 12.sp, color = Muted, fontWeight = FontWeight.SemiBold)
                if (service == null) {
                    Text("Service select karein", fontSize = 12.sp, color = Muted)
                } else if (slots.isEmpty()) {
                    Text("Is din koi slot available nahi hai — dusri date chunein.", fontSize = 12.sp, color = Color(0xFFB45309))
                } else {
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        slots.forEach { slot ->
                            FilterChip(
                                selected = time == slot,
                                onClick = { time = slot },
                                label = { Text(Core.time12(slot), fontSize = 12.sp) },
                            )
                        }
                    }
                }

                FormField("Notes (optional)", notes, { notes = it })

                error?.let { Text(it, color = MaterialTheme.colorScheme.error, fontSize = 12.sp) }
            }
        },
        confirmButton = {
            Button(
                enabled = activeServices.isNotEmpty(),
                onClick = {
                    val svc = service
                    if (svc == null) {
                        error = "Service select karein"
                    } else if (time.isBlank()) {
                        error = "Time slot select karein"
                    } else {
                        val (booking, err) = controller.createBooking(svc, dateIso, time, name, phone, notes)
                        if (err != null) {
                            error = err
                        } else {
                            onMessage("Booking #${booking?.code} ${if (booking?.status == "confirmed") "confirmed" else "saved"} ✓")
                            onDismiss()
                        }
                    }
                },
            ) { Text("Save Booking") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

// ---------------------------------------------------------------- services

@Composable
private fun ServicesScreen(controller: AppController, onMessage: (String) -> Unit) {
    var showAdd by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<Service?>(null) }
    val services = controller.services.filter { !it.deleted }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item(key = "add") {
            Button(
                onClick = { showAdd = true },
                modifier = Modifier.fillMaxWidth().height(48.dp),
                shape = RoundedCornerShape(14.dp),
            ) { Text("＋ Add Service") }
        }
        if (services.isEmpty()) {
            item(key = "empty") {
                Card(
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(containerColor = Color.White),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(Modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("✂️", fontSize = 28.sp)
                        Spacer(Modifier.height(6.dp))
                        Text("Abhi koi service nahi hai", fontWeight = FontWeight.SemiBold, color = Ink)
                        Text("Haircut, Facial, Consultation — apni services add karein", fontSize = 12.sp, color = Muted)
                    }
                }
            }
        } else {
            items(services, key = { it.uuid }) { svc ->
                Card(
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(containerColor = Color.White),
                    elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(Modifier.padding(14.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(svc.name, fontWeight = FontWeight.SemiBold, fontSize = 16.sp, color = Ink)
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    "${svc.durationMin} min • ${Core.fmtMoney(svc.price, controller.settings.currency)}",
                                    fontSize = 12.sp, color = Muted,
                                )
                            }
                            Switch(
                                checked = svc.active,
                                onCheckedChange = { checked ->
                                    controller.updateService(svc.copy(active = checked))
                                    onMessage(if (checked) "${svc.name} active" else "${svc.name} hidden")
                                },
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            TextButton(onClick = { editing = svc }, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)) {
                                Text("Edit", fontSize = 12.sp)
                            }
                            TextButton(
                                onClick = {
                                    controller.deleteService(svc.uuid)
                                    onMessage("${svc.name} deleted")
                                },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                            ) {
                                Text("Delete", fontSize = 12.sp, color = MaterialTheme.colorScheme.error)
                            }
                        }
                    }
                }
            }
        }
        item(key = "bottom") { Spacer(Modifier.height(12.dp)) }
    }

    if (showAdd) {
        ServiceDialog(
            initial = null,
            onDismiss = { showAdd = false },
            onSave = { name, dur, price ->
                controller.addService(name, dur, price)
                onMessage("$name added ✓")
                showAdd = false
            },
        )
    }
    editing?.let { svc ->
        ServiceDialog(
            initial = svc,
            onDismiss = { editing = null },
            onSave = { name, dur, price ->
                controller.updateService(svc.copy(name = name, durationMin = dur, price = price))
                onMessage("$name updated ✓")
                editing = null
            },
        )
    }
}

@Composable
private fun ServiceDialog(initial: Service?, onDismiss: () -> Unit, onSave: (String, Int, Double) -> Unit) {
    var name by remember { mutableStateOf(initial?.name ?: "") }
    var duration by remember { mutableStateOf((initial?.durationMin ?: 30).toString()) }
    var price by remember { mutableStateOf(initial?.price?.let { if (it == it.toLong().toDouble()) it.toLong().toString() else it.toString() } ?: "") }
    var error by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Color.White,
        shape = RoundedCornerShape(20.dp),
        title = { Text(if (initial == null) "Add Service" else "Edit Service", fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                FormField("Service name", name, { name = it })
                FormField("Duration (minutes)", duration, { duration = it.filter { ch -> ch.isDigit() } }, keyboardType = KeyboardType.Number)
                FormField("Price (₹)", price, { price = it.filter { ch -> ch.isDigit() || ch == '.' } }, keyboardType = KeyboardType.Decimal)
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, fontSize = 12.sp) }
            }
        },
        confirmButton = {
            Button(onClick = {
                val dur = duration.toIntOrNull()
                val p = price.toDoubleOrNull() ?: 0.0
                when {
                    name.trim().length < 2 -> error = "Service ka naam likhein"
                    dur == null || dur < 5 || dur > 480 -> error = "Duration 5 se 480 minutes ke beech ho"
                    p < 0 -> error = "Price valid ho"
                    else -> onSave(name.trim(), dur, p)
                }
            }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

// ---------------------------------------------------------------- settings

@Composable
private fun SettingsScreen(controller: AppController, onMessage: (String) -> Unit) {
    val settings = controller.settings
    var draft by remember(settings) { mutableStateOf(settings) }
    var ownerChatText by remember(settings) { mutableStateOf(settings.ownerChatId?.toString() ?: "") }
    var slotText by remember(settings) { mutableStateOf(settings.slotMinutes.toString()) }
    var leadText by remember(settings) { mutableStateOf(settings.leadMinutes.toString()) }
    var delayText by remember(settings) { mutableStateOf(settings.reviewDelayMinutes.toString()) }
    val clipboard = LocalClipboardManager.current
    val uriHandler = LocalUriHandler.current

    fun commit(syncNow: Boolean = false) {
        if (draft.businessName.isBlank()) {
            onMessage("Business name daalein"); return
        }
        if (!Core.validHhmm(draft.workStart.trim()) || !Core.validHhmm(draft.workEnd.trim())) {
            onMessage("Time HH:MM format me daalein (jaise 10:00)"); return
        }
        if (Core.parseHhmm(draft.workEnd.trim()) <= Core.parseHhmm(draft.workStart.trim())) {
            onMessage("Closing time opening time ke baad hona chahiye"); return
        }
        if (Core.workDays(draft.workDays).isEmpty()) {
            onMessage("Kam se kam ek working day chunein"); return
        }
        val clean = draft.copy(
            businessName = draft.businessName.trim(),
            ownerName = draft.ownerName.trim(),
            phone = draft.phone.trim(),
            address = draft.address.trim(),
            currency = draft.currency.trim().ifBlank { "₹" },
            workStart = draft.workStart.trim(),
            workEnd = draft.workEnd.trim(),
            slotMinutes = (slotText.toIntOrNull() ?: draft.slotMinutes).coerceIn(5, 240),
            leadMinutes = (leadText.toIntOrNull() ?: draft.leadMinutes).coerceIn(0, 1440),
            reviewDelayMinutes = (delayText.toIntOrNull() ?: draft.reviewDelayMinutes).coerceIn(0, 10080),
            reviewLink = draft.reviewLink.trim(),
            botToken = draft.botToken.trim(),
            ownerChatId = ownerChatText.trim().toLongOrNull(),
            syncUrl = draft.syncUrl.trim().trimEnd('/'),
            syncSlug = draft.syncSlug.trim().lowercase(),
            syncKey = draft.syncKey.trim(),
        )
        controller.updateSettings(clean)
        draft = clean
        slotText = clean.slotMinutes.toString()
        leadText = clean.leadMinutes.toString()
        delayText = clean.reviewDelayMinutes.toString()
        onMessage("Settings saved ✓")
        if (syncNow) controller.syncNow()
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        SyncBanner(controller, null)

        SectionCard("☁️ Cloud Sync — auto-connected") {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.weight(1f)) {
                    Text("Online mode", fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                    Text("Auto-connected hai — background me sync hota hai. Off = pura offline", fontSize = 11.sp, color = Muted)
                }
                Switch(checked = draft.syncEnabled, onCheckedChange = { draft = draft.copy(syncEnabled = it) })
            }
            FormField("Worker URL", draft.syncUrl, { draft = draft.copy(syncUrl = it) }, keyboardType = KeyboardType.Uri, placeholder = "https://bookeasy.xxx.workers.dev")
            FormField("Tenant slug", draft.syncSlug, { draft = draft.copy(syncSlug = it) }, placeholder = "glow-salon")
            FormField("Sync key (secret)", draft.syncKey, { draft = draft.copy(syncKey = it) }, placeholder = "tenant ki secret key")

            val link = draft.publicLink
            if (link.isNotBlank()) {
                Surface(color = Color(0xFFF0FDFA), shape = RoundedCornerShape(12.dp)) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Customer booking link (QR scan / share)", fontSize = 11.sp, color = Muted, fontWeight = FontWeight.SemiBold)
                        Text(link, fontSize = 12.sp, color = Color(0xFF115E59), fontFamily = FontFamily.Monospace)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.horizontalScroll(rememberScrollState())) {
                            OutlinedButton(
                                onClick = {
                                    clipboard.setText(AnnotatedString(link))
                                    onMessage("Link copied ✓")
                                },
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 2.dp),
                                modifier = Modifier.height(32.dp),
                            ) { Text("Copy", fontSize = 12.sp) }
                            OutlinedButton(
                                onClick = { try { uriHandler.openUri(link) } catch (_: Exception) { } },
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 2.dp),
                                modifier = Modifier.height(32.dp),
                            ) { Text("Open", fontSize = 12.sp) }
                            OutlinedButton(
                                onClick = {
                                    val msg = "Namaste! ${draft.businessName} me appointment book karne ke liye yahan click karein: $link"
                                    try { uriHandler.openUri("https://wa.me/?text=${Uri.encode(msg)}") } catch (_: Exception) { }
                                },
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 2.dp),
                                modifier = Modifier.height(32.dp),
                            ) { Text("WhatsApp", fontSize = 12.sp, color = Color(0xFF15803D)) }
                            OutlinedButton(
                                onClick = {
                                    val qr = "https://api.qrserver.com/v1/create-qr-code/?size=500x500&data=${Uri.encode(link)}"
                                    try { uriHandler.openUri(qr) } catch (_: Exception) { }
                                },
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 2.dp),
                                modifier = Modifier.height(32.dp),
                            ) { Text("QR Code", fontSize = 12.sp) }
                        }
                        Text("QR Code button se QR image khulegi — ise print karke counter par rakho, customer scan karke khud slot book karega.", fontSize = 11.sp, color = Muted)
                    }
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = { commit(syncNow = true) },
                    enabled = !controller.syncing,
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(12.dp),
                ) { Text(if (controller.syncing) "Syncing…" else "Save & Sync Now") }
            }
            controller.syncError?.let { Text("⚠️ $it", fontSize = 12.sp, color = Color(0xFFB91C1C)) }
            Text(
                "Cloud pehle se connected hai (Worker URL / slug / key auto-bhare hue hain). Tumhe kuch bharne ki zaroorat nahi — bas business details save karo, app background me sync kar dega. Internet na ho to bhi app offline chalega, internet aate hi sync ho jayega.",
                fontSize = 11.sp, color = Muted,
            )
        }

        SectionCard("🏠 Business profile") {
            FormField("Business name", draft.businessName, { draft = draft.copy(businessName = it) })
            Text("Business type", fontSize = 12.sp, color = Muted, fontWeight = FontWeight.SemiBold)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                BUSINESS_TYPES.forEach { t ->
                    FilterChip(
                        selected = draft.businessType == t,
                        onClick = { draft = draft.copy(businessType = t) },
                        label = { Text(t, fontSize = 12.sp) },
                    )
                }
            }
            FormField("Owner name", draft.ownerName, { draft = draft.copy(ownerName = it) })
            FormField("Phone / WhatsApp number", draft.phone, { draft = draft.copy(phone = it) }, keyboardType = KeyboardType.Phone)
            FormField("Address", draft.address, { draft = draft.copy(address = it) })
            FormField("Currency symbol", draft.currency, { draft = draft.copy(currency = it.take(3)) })
        }

        SectionCard("🕒 Shop hours & booking rules") {
            Text("Shop open/close time — isi window me slots dikhte hain. Jo slot pehle se booked hai wo customer ko nahi dikhega.", fontSize = 11.sp, color = Muted)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                FormField("Shop opens (HH:MM)", draft.workStart, { draft = draft.copy(workStart = it) }, Modifier.weight(1f))
                FormField("Shop closes (HH:MM)", draft.workEnd, { draft = draft.copy(workEnd = it) }, Modifier.weight(1f))
            }
            Text("Working days", fontSize = 12.sp, color = Muted, fontWeight = FontWeight.SemiBold)
            val selectedDays = Core.workDays(draft.workDays)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(1 to "Mon", 2 to "Tue", 3 to "Wed", 4 to "Thu", 5 to "Fri", 6 to "Sat", 7 to "Sun").forEach { (num, label) ->
                    FilterChip(
                        selected = num in selectedDays,
                        onClick = {
                            val next = if (num in selectedDays) selectedDays - num else selectedDays + num
                            draft = draft.copy(workDays = next.sorted().joinToString(","))
                        },
                        label = { Text(label, fontSize = 11.sp) },
                    )
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                FormField("Slot size (min)", slotText, { slotText = it.filter { ch -> ch.isDigit() } }, Modifier.weight(1f), KeyboardType.Number)
                FormField("Min notice (min)", leadText, { leadText = it.filter { ch -> ch.isDigit() } }, Modifier.weight(1f), KeyboardType.Number)
            }
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.weight(1f)) {
                    Text("Auto-confirm bookings", fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                    Text("Off = nayi booking 'Pending' me aayegi, aap confirm karenge", fontSize = 11.sp, color = Muted)
                }
                Switch(checked = draft.autoConfirm, onCheckedChange = { draft = draft.copy(autoConfirm = it) })
            }
            FormField("Google review link", draft.reviewLink, { draft = draft.copy(reviewLink = it) }, keyboardType = KeyboardType.Uri, placeholder = "https://g.page/r/...")
            FormField("Review request delay (min after service)", delayText, { delayText = it.filter { ch -> ch.isDigit() } }, keyboardType = KeyboardType.Number)
        }

        SectionCard("🤖 Telegram bot (cloud)") {
            FormField("Bot token (@BotFather)", draft.botToken, { draft = draft.copy(botToken = it) }, placeholder = "123456:ABC...")
            FormField("Owner chat ID (optional)", ownerChatText, { ownerChatText = it.filter { ch -> ch.isDigit() || ch == '-' } }, keyboardType = KeyboardType.Number)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Connect code", fontSize = 12.sp, color = Muted)
                    Text(draft.connectCode, fontWeight = FontWeight.Bold, fontSize = 20.sp, fontFamily = FontFamily.Monospace, color = Teal)
                }
                TextButton(onClick = { draft = draft.copy(connectCode = Core.newConnectCode()) }) { Text("New code") }
            }
            Text(
                "Setup: @BotFather se naya bot banao → token yahan paste karke Save & Sync karo → Telegram me apne bot ko /connect ${draft.connectCode} bhejo. Iske baad customers bot pe book kar payenge, aapko nayi booking aur reminders ki update aayegi.",
                fontSize = 11.sp, color = Muted,
            )
        }

        Button(
            onClick = { commit() },
            modifier = Modifier.fillMaxWidth().height(52.dp),
            shape = RoundedCornerShape(14.dp),
        ) { Text("💾 Save Settings", fontSize = 15.sp) }
        Spacer(Modifier.height(24.dp))
    }
}

package com.ahmed.dawaya.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ahmed.dawaya.core.*
import com.ahmed.dawaya.data.FamilyStore
import com.ahmed.dawaya.data.Prefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

@Composable
internal fun FamilyScreen(
    ar: Boolean,
    now: Long,
    transport: FamilySyncTransport = LocalOnlyFamilyTransport
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefs = remember { Prefs(ctx) }
    val dark = LocalDark.current
    val zone = ZoneId.systemDefault()
    val today = LocalDate.now(zone)

    val members by FamilyStore.flow(ctx).collectAsState()
    var missedMin by remember { mutableIntStateOf(prefs.familyMissedMinutes) }
    var activeCode by remember { mutableStateOf<PairingCode?>(null) }
    var codeClock by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var showCreateCodeDialog by remember { mutableStateOf(false) }
    var showEnterCodeDialog by remember { mutableStateOf(false) }
    var toUnlink by remember { mutableStateOf<FamilyMember?>(null) }

    LaunchedEffect(activeCode) {
        while (activeCode != null) {
            codeClock = System.currentTimeMillis()
            if (activeCode?.isExpired(codeClock) == true) break
            delay(1000L)
        }
    }

    val fmt = remember(ar) {
        DateTimeFormatter.ofPattern("h:mm a", if (ar) Locale("ar") else Locale.ENGLISH)
    }

    if (showCreateCodeDialog) {
        val code = activeCode
        val remaining = code?.remainingSeconds(codeClock) ?: 0L
        val mins = remaining / 60
        val secs = remaining % 60
        AlertDialog(
            onDismissRequest = { showCreateCodeDialog = false },
            title = { Text(if (ar) "كود ربط مؤقت" else "Short-lived pairing code") },
            text = {
                Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
                    if (code != null && !code.isExpired(codeClock)) {
                        Box(
                            Modifier
                                .background(softSurface(), RoundedCornerShape(16.dp))
                                .padding(horizontal = 24.dp, vertical = 14.dp)
                        ) {
                            Text(
                                code.code,
                                fontSize = 28.sp,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                        Spacer(Modifier.height(8.dp))
                        Text(
                            if (ar) "ينتهي خلال %d:%02d".format(mins, secs)
                            else "Expires in %d:%02d".format(mins, secs),
                            color = Color.Gray,
                            fontSize = 14.sp
                        )
                    } else {
                        Text(
                            if (ar) "انتهت صلاحية الكود" else "Code expired",
                            color = if (dark) Color(0xFFF28B82) else Color(0xFFB3261E),
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Spacer(Modifier.height(12.dp))
                    Card(
                        colors = CardDefaults.cardColors(containerColor = amberSurface()),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Text(
                            if (ar) "المزامنة عن بُعد غير متصلة بعد. ده نموذج محلي فقط ولم يتم إرسال أي بيانات للإنترنت."
                            else "Remote sync is not connected yet. This is a local preview code only — nothing was sent over the internet.",
                            Modifier.padding(10.dp),
                            fontSize = 13.sp
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val t = System.currentTimeMillis()
                    codeClock = t
                    activeCode = generatePairingCode(now = t)
                }) { Text(if (ar) "كود جديد" else "New code") }
            },
            dismissButton = {
                TextButton(onClick = { showCreateCodeDialog = false }) {
                    Text(if (ar) "إغلاق" else "Close")
                }
            }
        )
    }

    if (showEnterCodeDialog) {
        var input by remember { mutableStateOf("") }
        var feedback by remember { mutableStateOf<String?>(null) }
        AlertDialog(
            onDismissRequest = { showEnterCodeDialog = false },
            title = { Text(if (ar) "ربط موبايل بكود" else "Link phone with code") },
            text = {
                Column {
                    Text(
                        if (ar) "اكتب الكود المكوّن من 6 حروف/أرقام (مثال: K7M-492)."
                        else "Enter the 6-character code (e.g. K7M-492).",
                        color = Color.Gray,
                        fontSize = 14.sp
                    )
                    Spacer(Modifier.height(10.dp))
                    OutlinedTextField(
                        value = input,
                        onValueChange = { input = it; feedback = null },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp),
                        placeholder = { Text("K7M-492") }
                    )
                    feedback?.let {
                        Spacer(Modifier.height(8.dp))
                        Text(
                            it,
                            color = if (dark) Color(0xFFF28B82) else Color(0xFFB3261E),
                            fontSize = 13.sp
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val normalized = normalizePairingCode(input)
                    if (normalized == null) {
                        feedback = if (ar) "الكود لازم يكون 6 حروف/أرقام صحيحة"
                        else "Enter a valid 6-character code"
                    } else {
                        scope.launch {
                            when (transport.redeemPairingCode(normalized)) {
                                is FamilySyncResult.NotConnected -> {
                                    feedback = if (ar)
                                        "المزامنة عن بُعد غير متصلة بعد — الربط الحقيقي سيتفعّل بعد ربط خدمة المزامنة."
                                    else
                                        "Remote sync is not connected yet — real linking will activate once the sync backend is connected."
                                }
                                is FamilySyncResult.Error -> {
                                    feedback = if (ar) "تعذّر الربط حاليًا" else "Could not link right now"
                                }
                                is FamilySyncResult.Ok -> {
                                    showEnterCodeDialog = false
                                }
                            }
                        }
                    }
                }) { Text(if (ar) "ربط" else "Link") }
            },
            dismissButton = {
                TextButton(onClick = { showEnterCodeDialog = false }) {
                    Text(if (ar) "إلغاء" else "Cancel")
                }
            }
        )
    }

    toUnlink?.let { member ->
        AlertDialog(
            onDismissRequest = { toUnlink = null },
            title = { Text(if (ar) "حذف ${member.name}؟" else "Remove ${member.name}?") },
            text = {
                Text(
                    if (ar) "هيتشال من شاشة العائلة على موبايلك."
                    else "They will be removed from your Family screen."
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val id = member.memberId
                    toUnlink = null
                    scope.launch(Dispatchers.IO) { FamilyStore.remove(ctx, id) }
                }) {
                    Text(
                        if (ar) "حذف" else "Remove",
                        color = if (dark) Color(0xFFF28B82) else Color(0xFFB3261E),
                        fontWeight = FontWeight.Bold
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { toUnlink = null }) {
                    Text(if (ar) "إلغاء" else "Cancel")
                }
            }
        )
    }

    Column(
        Modifier
            .fillMaxSize()
            .padding(16.dp)
            .verticalScroll(rememberScrollState())
    ) {
        Text(
            if (ar) "العائلة" else "Family",
            fontSize = 26.sp,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.primary
        )
        Text(
            if (ar) "اطمئن على جرعات أهلك بهدوء ومن غير حساب"
            else "Calmly check on loved ones' doses, no account needed",
            color = Color.Gray,
            fontSize = 14.sp
        )
        Spacer(Modifier.height(14.dp))

        // Clear, honest "Not connected yet" notice
        if (!transport.isConnected) {
            Card(
                colors = CardDefaults.cardColors(containerColor = amberSurface()),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(Modifier.padding(14.dp)) {
                    Text(
                        if (ar) "المزامنة عن بُعد غير متصلة بعد"
                        else "Remote sync not connected yet",
                        fontWeight = FontWeight.Bold,
                        color = if (dark) Amber else Color(0xFF9A6200),
                        fontSize = 15.sp
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        if (ar) "كل بياناتك ما زالت على موبايلك فقط. ربط موبايلين عن بُعد سيتفعّل بعد اختيار خدمة المزامنة."
                        else "All data still stays on your phone only. Linking two phones remotely will activate once the sync backend is approved and connected.",
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
            }
            Spacer(Modifier.height(14.dp))
        }

        // Pairing actions card
        Card(
            colors = CardDefaults.cardColors(containerColor = softSurface()),
            shape = RoundedCornerShape(18.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(Modifier.padding(14.dp)) {
                Text(
                    if (ar) "ربط موبايلين بكود مؤقت" else "Link two phones with a code",
                    fontWeight = FontWeight.Bold,
                    fontSize = 16.sp,
                    color = MaterialTheme.colorScheme.primary
                )
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(
                        onClick = {
                            val t = System.currentTimeMillis()
                            codeClock = t
                            activeCode = generatePairingCode(now = t)
                            showCreateCodeDialog = true
                        },
                        modifier = Modifier.weight(1f).height(46.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = LocalTheme.current.primary)
                    ) {
                        Text(if (ar) "إنشاء كود" else "Create code", fontSize = 15.sp, maxLines = 1)
                    }
                    OutlinedButton(
                        onClick = { showEnterCodeDialog = true },
                        modifier = Modifier.weight(1f).height(46.dp)
                    ) {
                        Text(if (ar) "إدخال كود" else "Enter code", fontSize = 15.sp, maxLines = 1)
                    }
                }
            }
        }

        Spacer(Modifier.height(18.dp))

        // Linked members section
        Text(
            if (ar) "حالة جرعات النهاردة" else "Today's dose status",
            fontSize = 19.sp,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.primary
        )
        Spacer(Modifier.height(8.dp))

        if (members.isEmpty()) {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                shape = RoundedCornerShape(18.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    Modifier.fillMaxWidth().padding(18.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text("👨‍👩‍👧", fontSize = 36.sp)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        if (ar) "مفيش أفراد مرتبطين لسه" else "No linked family members yet",
                        fontWeight = FontWeight.Bold,
                        fontSize = 16.sp
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        if (ar) "بعد ربط موبايلين، هتظهر هنا جرعات كل فرد النهاردة وحالتها."
                        else "Once two phones are linked, each member's today doses and status will appear here.",
                        color = Color.Gray,
                        fontSize = 13.sp
                    )
                    Spacer(Modifier.height(10.dp))
                    TextButton(onClick = {
                        scope.launch {
                            withContext(Dispatchers.IO) {
                                FamilyStore.upsert(ctx, buildLocalPreviewMember(now, zone, ar))
                            }
                        }
                    }) {
                        Text(if (ar) "معاينة محلية ببيانات تجريبية" else "Preview locally with sample data")
                    }
                }
            }
        } else {
            members.forEach { member ->
                FamilyMemberCard(
                    ar = ar,
                    dark = dark,
                    member = member,
                    today = today,
                    now = now,
                    zone = zone,
                    fmt = fmt,
                    missedMin = missedMin,
                    onRemove = { toUnlink = member }
                )
                Spacer(Modifier.height(10.dp))
            }
        }

        Spacer(Modifier.height(14.dp))

        // Adjustable missed-dose alert delay (default 30 min)
        Card(
            colors = CardDefaults.cardColors(containerColor = softSurface()),
            shape = RoundedCornerShape(18.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(Modifier.padding(14.dp)) {
                Text(
                    if (ar) "⏰ تنبيه الجرعة الفائتة" else "⏰ Missed-dose alert delay",
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    if (ar) "التنبيه بعد المدة دي من ميعاد الجرعة (يتفعّل مع المزامنة عن بُعد)"
                    else "Alert watcher after this delay past due time (activates with remote sync)",
                    color = Color.Gray,
                    fontSize = 13.sp
                )
                Spacer(Modifier.height(10.dp))
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    listOf(0, 15, 30, 45, 60).forEach { m ->
                        val on = m == missedMin
                        val label = when {
                            m == 0 -> if (ar) "إيقاف" else "Off"
                            m == 60 -> if (ar) "ساعة" else "1h"
                            else -> if (ar) "${m}د" else "${m}m"
                        }
                        Box(
                            Modifier
                                .weight(1f)
                                .background(
                                    if (on) LocalTheme.current.primary else MaterialTheme.colorScheme.surface,
                                    RoundedCornerShape(999.dp)
                                )
                                .clickable {
                                    missedMin = m
                                    prefs.familyMissedMinutes = m
                                }
                                .padding(vertical = 8.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                label,
                                color = if (on) Color.White else if (dark) MaterialTheme.colorScheme.onSurface else Color(0xFF33454F),
                                fontSize = 13.sp,
                                fontWeight = if (on) FontWeight.Bold else FontWeight.Normal,
                                maxLines = 1
                            )
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(28.dp))
    }
}

@Composable
private fun FamilyMemberCard(
    ar: Boolean,
    dark: Boolean,
    member: FamilyMember,
    today: LocalDate,
    now: Long,
    zone: ZoneId,
    fmt: DateTimeFormatter,
    missedMin: Int,
    onRemove: () -> Unit
) {
    val doses = memberTodayDoses(member, today, zone)
    val summary = summarizeMemberToday(doses, now, missedMin)
    val stateLabel = when (member.state) {
        FamilyConnectionState.LOCAL_PREVIEW ->
            if (ar) "معاينة محلية · غير متصل" else "Local preview · Not connected"
        FamilyConnectionState.NOT_CONNECTED ->
            if (ar) "غير متصل بعد" else "Not connected yet"
    }

    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        shape = RoundedCornerShape(18.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.fillMaxWidth().padding(14.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f)) {
                    Text(member.name, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                    Text(stateLabel, color = Color.Gray, fontSize = 12.sp)
                }
                Box(
                    Modifier
                        .background(softSurface(), RoundedCornerShape(999.dp))
                        .padding(horizontal = 12.dp, vertical = 5.dp)
                ) {
                    Text(
                        if (summary.total == 0) (if (ar) "لا جرعات" else "No doses")
                        else if (ar) "${summary.taken} / ${summary.total} اتاخدت"
                        else "${summary.taken} / ${summary.total} taken",
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.Bold,
                        fontSize = 13.sp
                    )
                }
            }

            if (doses.isNotEmpty()) {
                Spacer(Modifier.height(10.dp))
                doses.forEach { dose ->
                    val state = familyDoseState(dose, now, missedMin)
                    val (statusText, statusColor) = when (state) {
                        FamilyDoseState.TAKEN ->
                            (if (ar) "اتاخدت ✓" else "Taken ✓") to Color(0xFF2E8B6E)
                        FamilyDoseState.SKIPPED ->
                            (if (ar) "اتخطت" else "Skipped") to Color.Gray
                        FamilyDoseState.MISSED_OVERDUE ->
                            (if (ar) "فاتت" else "Missed") to (if (dark) Color(0xFFF28B82) else Color(0xFFB3261E))
                        FamilyDoseState.DUE ->
                            (if (ar) "مستحقة" else "Due") to (if (dark) Amber else Color(0xFF9A6200))
                        FamilyDoseState.UPCOMING ->
                            (if (ar) "قادمة" else "Upcoming") to MaterialTheme.colorScheme.primary
                    }
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 4.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            dose.med.name,
                            modifier = Modifier.weight(1f),
                            fontWeight = FontWeight.Medium,
                            color = if (dose.taken) Color.Gray else MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            Instant.ofEpochMilli(dose.effectiveAt).atZone(zone).format(fmt),
                            color = Color.Gray,
                            fontSize = 13.sp
                        )
                        Spacer(Modifier.width(10.dp))
                        Text(statusText, color = statusColor, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                    }
                }
            }

            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = onRemove) {
                    Text(
                        if (ar) "إزالة" else "Remove",
                        color = if (dark) Color(0xFFF28B82) else Color(0xFFB3261E),
                        fontSize = 14.sp
                    )
                }
            }
        }
    }
}

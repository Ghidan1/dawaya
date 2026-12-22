package com.ahmed.dawaya.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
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
import com.ahmed.dawaya.notify.FamilyNotify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

@Composable
internal fun FamilyScreen(ar: Boolean, meds: List<Medication>, logs: List<DoseLog>, now: Long) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefs = remember { Prefs(ctx) }
    val dark = LocalDark.current
    val zone = ZoneId.systemDefault()
    val today = LocalDate.now(zone)

    val members by FamilyStore.flow(ctx).collectAsState()
    val myMemberId = remember { prefs.familyMemberId }
    val myLinkCode = remember { prefs.familyLinkCode }
    var myName by remember { mutableStateOf(prefs.familyDisplayName) }
    var missedMin by remember { mutableIntStateOf(prefs.familyMissedMinutes) }
    var showLinkDialog by remember { mutableStateOf(false) }
    var showNameDialog by remember { mutableStateOf(false) }
    var toUnlink by remember { mutableStateOf<FamilyMember?>(null) }
    var statusBanner by remember { mutableStateOf<String?>(null) }

    val fmt = remember(ar) {
        DateTimeFormatter.ofPattern("h:mm a", if (ar) Locale("ar") else Locale.ENGLISH)
    }

    fun currentSnapshot(): FamilyMember = buildLocalFamilySnapshot(
        memberId = myMemberId,
        linkCode = myLinkCode,
        name = myName.ifBlank { if (ar) "أنا" else "Me" },
        meds = meds,
        logs = logs,
        now = System.currentTimeMillis(),
        zone = zone
    )

    if (showNameDialog) {
        var draft by remember { mutableStateOf(myName) }
        AlertDialog(
            onDismissRequest = { showNameDialog = false },
            title = { Text(if (ar) "اسمك للعائلة" else "Your name for family") },
            text = {
                OutlinedTextField(
                    value = draft,
                    onValueChange = { draft = it },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    placeholder = { Text(if (ar) "مثال: ماما أو أحمد" else "e.g. Mom or Ahmed") }
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    myName = draft.trim()
                    prefs.familyDisplayName = myName
                    showNameDialog = false
                }) { Text(if (ar) "حفظ" else "Save") }
            },
            dismissButton = {
                TextButton(onClick = { showNameDialog = false }) {
                    Text(if (ar) "إلغاء" else "Cancel")
                }
            }
        )
    }

    if (showLinkDialog) {
        var pasted by remember { mutableStateOf("") }
        var error by remember { mutableStateOf<String?>(null) }
        AlertDialog(
            onDismissRequest = { showLinkDialog = false },
            title = { Text(if (ar) "ربط أو تحديث فرد من العائلة" else "Link or update family member") },
            text = {
                Column {
                    Text(
                        if (ar) "الصق كود العائلة اللي بعتهولك من دوايا (من غير حساب ولا سيرفر)."
                        else "Paste the family code shared from Dawaya (no account, no server).",
                        color = Color.Gray,
                        fontSize = 14.sp
                    )
                    Spacer(Modifier.height(10.dp))
                    OutlinedTextField(
                        value = pasted,
                        onValueChange = { pasted = it; error = null },
                        modifier = Modifier.fillMaxWidth(),
                        minLines = 2,
                        maxLines = 4,
                        shape = RoundedCornerShape(14.dp),
                        placeholder = { Text("DAWAYA-F1:...") }
                    )
                    Spacer(Modifier.height(8.dp))
                    TextButton(onClick = {
                        val cm = ctx.getSystemService(ClipboardManager::class.java)
                        val clip = cm?.primaryClip?.takeIf { it.itemCount > 0 }
                            ?.getItemAt(0)?.coerceToText(ctx)?.toString()
                        if (!clip.isNullOrBlank()) {
                            pasted = clip
                            error = null
                        }
                    }) {
                        Text(if (ar) "📋 لصق من الحافظة" else "📋 Paste from clipboard")
                    }
                    error?.let {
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
                    val decoded = runCatching { decodeFamilyCode(pasted) }.getOrNull()
                    if (decoded == null) {
                        error = if (ar) "الكود مش صحيح، انسخ الرسالة كاملة وجرب تاني"
                        else "Invalid code — copy the full message and try again"
                    } else if (decoded.memberId == myMemberId) {
                        error = if (ar) "ده كود موبايلك إنت، الصق كود الموبايل التاني"
                        else "That's your own phone's code — paste the other phone's code"
                    } else {
                        showLinkDialog = false
                        scope.launch {
                            withContext(Dispatchers.IO) {
                                FamilyStore.upsert(ctx, decoded)
                                FamilyNotify.scheduleForMember(ctx, decoded)
                            }
                            statusBanner = if (ar) "تم ربط/تحديث ${decoded.name} ✓"
                            else "Linked/updated ${decoded.name} ✓"
                        }
                    }
                }) { Text(if (ar) "ربط" else "Link") }
            },
            dismissButton = {
                TextButton(onClick = { showLinkDialog = false }) {
                    Text(if (ar) "إلغاء" else "Cancel")
                }
            }
        )
    }

    toUnlink?.let { member ->
        AlertDialog(
            onDismissRequest = { toUnlink = null },
            title = { Text(if (ar) "فك ربط ${member.name}؟" else "Unlink ${member.name}?") },
            text = {
                Text(
                    if (ar) "هيتشال من شاشة العائلة وهتقف تنبيهات جرعاته الفائتة على موبايلك."
                    else "They will be removed from your Family screen and missed-dose alerts will stop."
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val id = member.memberId
                    toUnlink = null
                    scope.launch(Dispatchers.IO) {
                        FamilyStore.remove(ctx, id)
                        FamilyNotify.cancelForMember(ctx, id)
                    }
                }) {
                    Text(
                        if (ar) "فك الربط" else "Unlink",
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
            if (ar) "اطمئن على جرعات أهلك — البيانات بتفضل على الموبايلات بس"
            else "Check on loved ones' doses — data stays on your phones",
            color = Color.Gray,
            fontSize = 14.sp
        )
        Spacer(Modifier.height(14.dp))

        // 1) Share this phone's code & today's status
        Card(
            colors = CardDefaults.cardColors(containerColor = softSurface()),
            shape = RoundedCornerShape(20.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(Modifier.padding(16.dp)) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            if (ar) "كود موبايلك" else "Your phone's code",
                            fontWeight = FontWeight.Bold,
                            fontSize = 17.sp
                        )
                        Text(
                            if (myName.isBlank()) (if (ar) "الاسم: اضغط للتعديل" else "Name: tap to set")
                            else myName,
                            color = Color.Gray,
                            fontSize = 14.sp,
                            modifier = Modifier.clickable { showNameDialog = true }
                        )
                    }
                    Box(
                        Modifier
                            .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(12.dp))
                            .clickable { showNameDialog = true }
                            .padding(horizontal = 12.dp, vertical = 6.dp)
                    ) {
                        Text(
                            myLinkCode,
                            fontWeight = FontWeight.Bold,
                            fontSize = 16.sp,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(
                        onClick = {
                            val msg = formatFamilyShareMessage(currentSnapshot(), ar)
                            val send = Intent(Intent.ACTION_SEND).apply {
                                type = "text/plain"
                                putExtra(Intent.EXTRA_TEXT, msg)
                            }
                            runCatching {
                                ctx.startActivity(
                                    Intent.createChooser(
                                        send,
                                        if (ar) "مشاركة كود العائلة" else "Share family code"
                                    )
                                )
                            }
                        },
                        modifier = Modifier.weight(1f).height(46.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = LocalTheme.current.primary)
                    ) {
                        Text(if (ar) "مشاركة الحالة" else "Share status", fontSize = 15.sp)
                    }
                    OutlinedButton(
                        onClick = {
                            val msg = formatFamilyShareMessage(currentSnapshot(), ar)
                            val cm = ctx.getSystemService(ClipboardManager::class.java)
                            cm?.setPrimaryClip(ClipData.newPlainText("Dawaya family code", msg))
                            statusBanner = if (ar) "اتنسخ الكود ✓ ابعته للموبايل التاني"
                            else "Code copied ✓ Send it to the other phone"
                        },
                        modifier = Modifier.weight(1f).height(46.dp)
                    ) {
                        Text(if (ar) "نسخ الكود" else "Copy code", fontSize = 15.sp)
                    }
                }
            }
        }

        statusBanner?.let {
            Spacer(Modifier.height(10.dp))
            Text(it, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold, fontSize = 14.sp)
        }

        Spacer(Modifier.height(16.dp))

        // 2) Linked family members header + Link button
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                if (ar) "الأفراد المرتبطين" else "Linked members",
                fontSize = 19.sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary
            )
            TextButton(onClick = { showLinkDialog = true }) {
                Text(
                    if (ar) "+ ربط بكود" else "+ Link with code",
                    fontWeight = FontWeight.Bold,
                    fontSize = 15.sp
                )
            }
        }
        Spacer(Modifier.height(6.dp))

        if (members.isEmpty()) {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                shape = RoundedCornerShape(18.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    Modifier.fillMaxWidth().padding(20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text("👨‍👩‍👧", fontSize = 36.sp)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        if (ar) "لسه مفيش حد مرتبط" else "No one linked yet",
                        fontWeight = FontWeight.Bold,
                        fontSize = 17.sp
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        if (ar) "اطلب من فرد العائلة يضغط «مشاركة الحالة» في دوايا، والصق الكود هنا."
                        else "Ask your family member to tap \"Share status\" in Dawaya, then paste the code here.",
                        color = Color.Gray,
                        fontSize = 14.sp
                    )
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
                    onUpdate = { showLinkDialog = true },
                    onUnlink = { toUnlink = member }
                )
                Spacer(Modifier.height(10.dp))
            }
        }

        Spacer(Modifier.height(16.dp))

        // 3) Adjustable missed-dose alert delay (default 30 min)
        Card(
            colors = CardDefaults.cardColors(containerColor = softSurface()),
            shape = RoundedCornerShape(18.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(Modifier.padding(14.dp)) {
                Text(
                    if (ar) "⏰ تنبيه لو جرعة فاتت" else "⏰ Alert if a dose is missed",
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    if (ar) "ينبهك بعد المدة دي لو مسجلش إن الجرعة اتاخدت"
                    else "Notifies you after this delay if no taken update arrived",
                    color = Color.Gray,
                    fontSize = 13.sp
                )
                Spacer(Modifier.height(10.dp))
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    val options = listOf(0, 15, 30, 45, 60)
                    options.forEach { m ->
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
                                    scope.launch(Dispatchers.IO) { FamilyNotify.rescheduleAll(ctx) }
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
    onUpdate: () -> Unit,
    onUnlink: () -> Unit
) {
    val doses = memberTodayDoses(member, today, zone)
    val takenCount = doses.count { it.taken }
    val updatedTime = Instant.ofEpochMilli(member.updatedAt).atZone(zone).format(fmt)
    val delayMs = missedMin.coerceAtLeast(0) * 60_000L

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
                    Text(member.name, fontSize = 19.sp, fontWeight = FontWeight.Bold)
                    Text(
                        if (ar) "كود ${member.linkCode} · آخر تحديث $updatedTime"
                        else "Code ${member.linkCode} · Updated $updatedTime",
                        color = Color.Gray,
                        fontSize = 13.sp
                    )
                }
                Box(
                    Modifier
                        .background(softSurface(), RoundedCornerShape(999.dp))
                        .padding(horizontal = 12.dp, vertical = 5.dp)
                ) {
                    Text(
                        if (doses.isEmpty()) (if (ar) "لا جرعات" else "No doses")
                        else if (ar) "$takenCount / ${doses.size} اتاخدت"
                        else "$takenCount / ${doses.size} taken",
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.Bold,
                        fontSize = 13.sp
                    )
                }
            }

            if (doses.isNotEmpty()) {
                Spacer(Modifier.height(10.dp))
                doses.forEach { dose ->
                    val overdue = !dose.taken && !dose.skipped &&
                        (if (delayMs > 0) now >= dose.effectiveAt + delayMs else dose.isMissed(now))
                    val statusText = when {
                        dose.taken -> if (ar) "اتاخدت ✓" else "Taken ✓"
                        dose.skipped -> if (ar) "اتخطت" else "Skipped"
                        overdue -> if (ar) "فاتت" else "Missed"
                        dose.isMissed(now) -> if (ar) "مستحقة" else "Due"
                        else -> if (ar) "قادمة" else "Upcoming"
                    }
                    val statusColor = when {
                        dose.taken -> Color(0xFF2E8B6E)
                        dose.skipped -> Color.Gray
                        overdue -> if (dark) Color(0xFFF28B82) else Color(0xFFB3261E)
                        dose.isMissed(now) -> if (dark) Amber else Color(0xFF9A6200)
                        else -> MaterialTheme.colorScheme.primary
                    }
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 4.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                dose.med.name,
                                fontWeight = FontWeight.Medium,
                                color = if (dose.taken) Color.Gray else MaterialTheme.colorScheme.onSurface
                            )
                        }
                        Text(
                            Instant.ofEpochMilli(dose.effectiveAt).atZone(zone).format(fmt),
                            color = Color.Gray,
                            fontSize = 13.sp
                        )
                        Spacer(Modifier.width(10.dp))
                        Text(
                            statusText,
                            color = statusColor,
                            fontWeight = FontWeight.Bold,
                            fontSize = 13.sp
                        )
                    }
                }
            }

            Spacer(Modifier.height(6.dp))
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End
            ) {
                TextButton(onClick = onUpdate) {
                    Text(if (ar) "تحديث بالكود" else "Update code", fontSize = 14.sp)
                }
                TextButton(onClick = onUnlink) {
                    Text(
                        if (ar) "فك الربط" else "Unlink",
                        color = if (dark) Color(0xFFF28B82) else Color(0xFFB3261E),
                        fontSize = 14.sp
                    )
                }
            }
        }
    }
}

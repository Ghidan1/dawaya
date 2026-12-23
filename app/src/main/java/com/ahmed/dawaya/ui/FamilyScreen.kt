package com.ahmed.dawaya.ui

import android.app.NotificationManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.provider.Settings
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
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.ahmed.dawaya.core.*
import com.ahmed.dawaya.data.FamilyStore
import com.ahmed.dawaya.data.FirebaseFamilySync
import com.ahmed.dawaya.data.Prefs
import com.ahmed.dawaya.notify.FamilyNotify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FamilyScreen(
    ar: Boolean,
    meds: List<Medication>,
    logs: List<DoseLog>,
    now: Long
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefs = remember { Prefs(ctx) }
    val dark = LocalDark.current
    val zone = ZoneId.systemDefault()
    val today = remember(now) { Instant.ofEpochMilli(now).atZone(zone).toLocalDate() }
    val nm = remember { ctx.getSystemService(NotificationManager::class.java) }

    var enabled by remember { mutableStateOf(prefs.familyEnabled) }
    var busy by remember { mutableStateOf(false) }
    var banner by remember { mutableStateOf<String?>(null) }
    var ringingPairId by remember { mutableStateOf<String?>(null) }

    val members by FamilyStore.flow(ctx).collectAsState()
    val ringLogs by FamilyStore.ringLogsFlow(ctx).collectAsState()
    var sharedCount by remember { mutableIntStateOf(prefs.familySharedPairIds.size) }
    var displayName by remember { mutableStateOf(prefs.familyDisplayName) }
    var genericLabels by remember { mutableStateOf(prefs.familyGenericLabels) }
    var missedMin by remember { mutableIntStateOf(prefs.familyMissedMinutes) }
    var summaryEnabled by remember { mutableStateOf(prefs.familyDailySummaryEnabled) }
    var summaryMinute by remember { mutableIntStateOf(prefs.familyDailySummaryMinute) }
    var pickingSummaryTime by remember { mutableStateOf(false) }
    var ringConsent by remember { mutableStateOf(prefs.familyRingConsent) }
    var showRingConsentDialog by remember { mutableStateOf(false) }
    var dndGranted by remember { mutableStateOf(nm?.isNotificationPolicyAccessGranted == true) }

    var activeCode by remember { mutableStateOf<PairingCode?>(null) }
    var codeClock by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var showCreateDialog by remember { mutableStateOf(false) }
    var showEnterDialog by remember { mutableStateOf(false) }
    var toUnlink by remember { mutableStateOf<FamilyMember?>(null) }
    var confirmStopSharing by remember { mutableStateOf(false) }
    var confirmDisable by remember { mutableStateOf(false) }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                dndGranted = nm?.isNotificationPolicyAccessGranted == true
                sharedCount = prefs.familySharedPairIds.size
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    if (pickingSummaryTime) {
        val state = rememberTimePickerState(summaryMinute / 60, summaryMinute % 60, is24Hour = false)
        AlertDialog(
            onDismissRequest = { pickingSummaryTime = false },
            confirmButton = {
                TextButton(onClick = {
                    val m = state.hour * 60 + state.minute
                    summaryMinute = m
                    prefs.familyDailySummaryMinute = m
                    pickingSummaryTime = false
                    scope.launch(Dispatchers.IO) { FamilyNotify.scheduleDailySummary(ctx) }
                }) { Text(if (ar) "تمام" else "OK") }
            },
            dismissButton = {
                TextButton(onClick = { pickingSummaryTime = false }) {
                    Text(if (ar) "إلغاء" else "Cancel")
                }
            },
            text = { TimePicker(state) }
        )
    }

    if (showRingConsentDialog) {
        AlertDialog(
            onDismissRequest = { showRingConsentDialog = false },
            title = { Text(if (ar) "السماح بالرنين عند فوات جرعة؟" else "Allow Ring-now for missed doses?") },
            text = {
                Text(
                    if (ar)
                        "لو وافقت، أفراد العائلة المرتبطين يقدروا يرنّوا على موبايلك بصوت عالي (حتى لو صامت أو اهتزاز) فقط لما تفوتك جرعة.\n" +
                        "• بيتوقف تلقائيًا بعد $RING_AUTO_STOP_SECONDS ثانية.\n" +
                        "• الحد الأقصى $RING_DAILY_LIMIT مرات في اليوم.\n" +
                        "• تقدر تقفله في أي وقت."
                    else
                        "If you agree, linked family members can ring your phone loudly (even on silent or vibrate) ONLY when a dose is missed.\n" +
                        "• Auto-stops after $RING_AUTO_STOP_SECONDS seconds.\n" +
                        "• Limited to $RING_DAILY_LIMIT times per day.\n" +
                        "• You can turn this off anytime."
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    showRingConsentDialog = false
                    ringConsent = true
                    scope.launch(Dispatchers.IO) {
                        FirebaseFamilySync.updateRingConsent(ctx, true)
                    }
                    banner = if (ar) "تم تفعيل استقبال الرنين على موبايلك ✓"
                    else "Ring-now consent enabled on this phone ✓"
                }) {
                    Text(if (ar) "أوافق" else "I agree", fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showRingConsentDialog = false }) {
                    Text(if (ar) "إلغاء" else "Cancel")
                }
            }
        )
    }

    LaunchedEffect(enabled) {
        if (enabled) {
            FirebaseFamilySync.startWatchingAll(ctx)
            if (ringConsent) FirebaseFamilySync.startListeningForRings(ctx)
        }
    }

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

    // Create short-lived pairing code dialog
    if (showCreateDialog) {
        var nameDraft by remember { mutableStateOf(displayName) }
        var createError by remember { mutableStateOf<String?>(null) }
        var creating by remember { mutableStateOf(false) }
        val code = activeCode
        val remaining = code?.remainingSeconds(codeClock) ?: 0L
        val mins = remaining / 60
        val secs = remaining % 60

        AlertDialog(
            onDismissRequest = { if (!creating) showCreateDialog = false },
            title = { Text(if (ar) "إنشاء كود ربط مؤقت" else "Create short-lived code") },
            text = {
                Column(modifier = Modifier.fillMaxWidth()) {
                    if (code == null || code.isExpired(codeClock)) {
                        Text(
                            if (ar) "اكتب اسمك اللي هيظهر عند فرد العائلة. الكود صالح 10 دقايق ولمرة واحدة."
                            else "Enter the nickname your family member will see. Code expires in 10 minutes and works once.",
                            color = Color.Gray,
                            fontSize = 14.sp
                        )
                        Spacer(Modifier.height(10.dp))
                        OutlinedTextField(
                            value = nameDraft,
                            onValueChange = { nameDraft = it.take(40); createError = null },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(14.dp),
                            placeholder = { Text(if (ar) "مثال: ماما أو أحمد" else "e.g. Mom or Ahmed") }
                        )
                        createError?.let {
                            Spacer(Modifier.height(8.dp))
                            Text(
                                it,
                                color = if (dark) Color(0xFFF28B82) else Color(0xFFB3261E),
                                fontSize = 13.sp
                            )
                        }
                    } else {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier.fillMaxWidth()
                        ) {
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
                            Spacer(Modifier.height(6.dp))
                            TextButton(onClick = {
                                val cm = ctx.getSystemService(ClipboardManager::class.java)
                                cm?.setPrimaryClip(ClipData.newPlainText("Dawaya pairing code", code.code))
                                banner = if (ar) "اتنسخ الكود ${code.code} ✓" else "Copied code ${code.code} ✓"
                            }) {
                                Text(if (ar) "📋 نسخ الكود" else "📋 Copy code")
                            }
                        }
                    }
                }
            },
            confirmButton = {
                if (code == null || code.isExpired(codeClock)) {
                    TextButton(
                        enabled = !creating,
                        onClick = {
                            val clean = nameDraft.trim()
                            if (clean.isEmpty()) {
                                createError = if (ar) "اكتب اسم الأول" else "Please enter a nickname"
                                return@TextButton
                            }
                            creating = true
                            scope.launch {
                                val res = withContext(Dispatchers.IO) {
                                    FirebaseFamilySync.createPairingCode(ctx, clean, meds, logs, ar)
                                }
                                creating = false
                                when (res) {
                                    is FamilySyncResult.Ok -> {
                                        displayName = clean
                                        sharedCount = prefs.familySharedPairIds.size
                                        codeClock = System.currentTimeMillis()
                                        activeCode = res.value
                                    }
                                    is FamilySyncResult.Error -> {
                                        createError = if (ar) "تعذّر إنشاء الكود، اتأكد من الإنترنت وجرب تاني"
                                        else "Could not create code — check internet and try again"
                                    }
                                    FamilySyncResult.NotEnabled -> {
                                        createError = if (ar) "ميزة العائلة غير مفعّلة" else "Family is not enabled"
                                    }
                                }
                            }
                        }
                    ) { Text(if (creating) (if (ar) "لحظة…" else "Creating…") else (if (ar) "إنشاء" else "Create")) }
                } else {
                    TextButton(onClick = { showCreateDialog = false }) {
                        Text(if (ar) "تمام" else "Done")
                    }
                }
            },
            dismissButton = {
                if (code == null || code.isExpired(codeClock)) {
                    TextButton(enabled = !creating, onClick = { showCreateDialog = false }) {
                        Text(if (ar) "إلغاء" else "Cancel")
                    }
                }
            }
        )
    }

    // Redeem pairing code dialog
    if (showEnterDialog) {
        var input by remember { mutableStateOf("") }
        var feedback by remember { mutableStateOf<String?>(null) }
        var redeeming by remember { mutableStateOf(false) }

        AlertDialog(
            onDismissRequest = { if (!redeeming) showEnterDialog = false },
            title = { Text(if (ar) "ربط موبايل بكود" else "Link phone with code") },
            text = {
                Column {
                    Text(
                        if (ar) "اكتب الكود المكوّن من 6 حروف/أرقام من موبايل فرد العائلة."
                        else "Enter the 6-character code shown on your family member's phone.",
                        color = Color.Gray,
                        fontSize = 14.sp
                    )
                    Spacer(Modifier.height(10.dp))
                    OutlinedTextField(
                        value = input,
                        onValueChange = { input = it.take(10); feedback = null },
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
                TextButton(
                    enabled = !redeeming,
                    onClick = {
                        val normalized = normalizePairingCode(input)
                        if (normalized == null) {
                            feedback = if (ar) "اكتب كود صحيح من 6 حروف/أرقام"
                            else "Enter a valid 6-character code"
                            return@TextButton
                        }
                        redeeming = true
                        scope.launch {
                            val res = withContext(Dispatchers.IO) {
                                FirebaseFamilySync.redeemPairingCode(ctx, normalized)
                            }
                            redeeming = false
                            when (res) {
                                is FamilySyncResult.Ok -> {
                                    showEnterDialog = false
                                    banner = if (ar) "تم ربط ${res.value.name} ✓"
                                    else "Linked ${res.value.name} ✓"
                                }
                                is FamilySyncResult.Error -> {
                                    feedback = when (res.reason) {
                                        "not_found" -> if (ar) "الكود غير موجود أو منتهي" else "Code not found"
                                        "expired" -> if (ar) "انتهت صلاحية الكود، اطلب كود جديد" else "Code expired — ask for a new one"
                                        "already_used" -> if (ar) "الكود ده اتستخدم قبل كده" else "Code was already used"
                                        "own_code" -> if (ar) "ده كود موبايلك إنت، اكتبه على الموبايل التاني" else "That's your own code — enter it on the other phone"
                                        else -> if (ar) "تعذّر الربط، اتأكد من الإنترنت وجرب تاني" else "Could not link — check internet and try again"
                                    }
                                }
                                FamilySyncResult.NotEnabled -> {
                                    feedback = if (ar) "ميزة العائلة غير مفعّلة" else "Family is not enabled"
                                }
                            }
                        }
                    }
                ) { Text(if (redeeming) (if (ar) "جاري الربط…" else "Linking…") else (if (ar) "ربط" else "Link")) }
            },
            dismissButton = {
                TextButton(enabled = !redeeming, onClick = { showEnterDialog = false }) {
                    Text(if (ar) "إلغاء" else "Cancel")
                }
            }
        )
    }

    // Unlink watched member confirmation
    toUnlink?.let { member ->
        AlertDialog(
            onDismissRequest = { toUnlink = null },
            title = { Text(if (ar) "فك ربط ${member.name}؟" else "Unlink ${member.name}?") },
            text = {
                Text(
                    if (ar) "هيتم مسح الربط والبيانات المتزامنة فورًا وتوقف تنبيهات الجرعات الفائتة."
                    else "This deletes the remote link immediately and stops missed-dose alerts."
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val pairId = member.pairId
                    toUnlink = null
                    scope.launch(Dispatchers.IO) {
                        FirebaseFamilySync.unlinkWatchedMember(ctx, pairId)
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

    // Stop sharing confirmation
    if (confirmStopSharing) {
        AlertDialog(
            onDismissRequest = { confirmStopSharing = false },
            title = { Text(if (ar) "إيقاف مشاركة حالتك؟" else "Stop sharing your status?") },
            text = {
                Text(
                    if (ar) "هيتم مسح بيانات اليوم المتزامنة وفصل كل الموبايلات اللي بتتابعك فورًا."
                    else "Synced today data will be deleted and watchers will be unlinked immediately."
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmStopSharing = false
                    scope.launch {
                        withContext(Dispatchers.IO) { FirebaseFamilySync.stopAllSharing(ctx) }
                        sharedCount = 0
                        activeCode = null
                        banner = if (ar) "تم إيقاف المشاركة ومسح البيانات المتزامنة ✓"
                        else "Sharing stopped and remote data deleted ✓"
                    }
                }) {
                    Text(
                        if (ar) "إيقاف" else "Stop",
                        color = if (dark) Color(0xFFF28B82) else Color(0xFFB3261E),
                        fontWeight = FontWeight.Bold
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmStopSharing = false }) {
                    Text(if (ar) "إلغاء" else "Cancel")
                }
            }
        )
    }

    // Disable Family completely confirmation
    if (confirmDisable) {
        AlertDialog(
            onDismissRequest = { confirmDisable = false },
            title = { Text(if (ar) "إيقاف ميزة العائلة؟" else "Turn off Family?") },
            text = {
                Text(
                    if (ar) "هيتم فك كل الروابط ومسح بيانات العائلة المتزامنة، والتطبيق هيرجع أوفلاين 100%."
                    else "All family links and synced data will be deleted, returning Dawaya to 100% offline mode."
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmDisable = false
                    busy = true
                    scope.launch {
                        withContext(Dispatchers.IO) { FirebaseFamilySync.disableFamily(ctx) }
                        enabled = false
                        ringConsent = false
                        sharedCount = 0
                        activeCode = null
                        busy = false
                    }
                }) {
                    Text(
                        if (ar) "إيقاف" else "Turn off",
                        color = if (dark) Color(0xFFF28B82) else Color(0xFFB3261E),
                        fontWeight = FontWeight.Bold
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmDisable = false }) {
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

        if (!enabled) {
            // Explicit opt-in card: zero Firebase calls until user taps Enable.
            Card(
                colors = CardDefaults.cardColors(containerColor = softSurface()),
                shape = RoundedCornerShape(20.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(Modifier.padding(18.dp)) {
                    Text("👨‍👩‍👧", fontSize = 36.sp)
                    Spacer(Modifier.height(8.dp))
                    Text(
                        if (ar) "ميزة العائلة اختيارية" else "Family sync is optional",
                        fontWeight = FontWeight.Bold,
                        fontSize = 19.sp,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        if (ar)
                            "من غير تفعيلها، دوايا أوفلاين 100% ولا يتصل بأي خدمة. لو فعّلتها:\n" +
                            "• ربط موبايلين بكود مؤقت (10 دقايق) من غير حساب ولا إيميل ولا رقم موبايل.\n" +
                            "• بيتبعت بس: الاسم المستعار وحالة جرعات النهاردة (وممكن أسماء عامة زي «الجرعة 1»).\n" +
                            "• الملاحظات والمخزون والسجل الكامل بيفضلوا على موبايلك بس."
                        else
                            "While off, Dawaya stays 100% offline with zero sync calls. If you turn it on:\n" +
                            "• Link two phones with a 10-minute code — no account, email, or phone number.\n" +
                            "• Only your nickname and today's minimal dose status sync (generic labels optional).\n" +
                            "• Notes, pill stock, and full history never leave your phone.",
                        fontSize = 14.sp,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Spacer(Modifier.height(14.dp))
                    Button(
                        enabled = !busy,
                        onClick = {
                            busy = true
                            banner = null
                            scope.launch {
                                val res = withContext(Dispatchers.IO) {
                                    FirebaseFamilySync.enableAndSignIn(ctx)
                                }
                                busy = false
                                when (res) {
                                    is FamilySyncResult.Ok -> enabled = true
                                    is FamilySyncResult.Error -> {
                                        prefs.familyEnabled = false
                                        banner = if (ar) "تعذّر الاتصال، اتأكد من الإنترنت وجرب تاني"
                                        else "Could not connect — check internet and try again"
                                    }
                                    FamilySyncResult.NotEnabled -> {}
                                }
                            }
                        },
                        modifier = Modifier.fillMaxWidth().height(50.dp),
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = LocalTheme.current.primary)
                    ) {
                        Text(
                            if (busy) (if (ar) "جاري التفعيل…" else "Enabling…")
                            else (if (ar) "تفعيل ميزة العائلة" else "Enable Family"),
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
            banner?.let {
                Spacer(Modifier.height(10.dp))
                Text(it, color = if (dark) Color(0xFFF28B82) else Color(0xFFB3261E), fontSize = 14.sp)
            }
            return@Column
        }

        // 1) Linked members: one calm card per member, one-line status, Ring button ONLY on missed dose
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
                    Text("👨‍👩‍👧", fontSize = 34.sp)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        if (ar) "مفيش أفراد مرتبطين لسه" else "No linked family members yet",
                        fontWeight = FontWeight.Bold,
                        fontSize = 16.sp
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        if (ar) "اعمل كود على موبايل فرد العائلة واكتبه تحت في «إدخال كود»."
                        else "Create a code on your family member's phone, then tap \"Enter code\" below.",
                        color = Color.Gray,
                        fontSize = 13.sp
                    )
                }
            }
        } else {
            members.forEach { member ->
                val missed = firstMissedDose(member, now, missedMin, zone)
                val statusLine = familyMemberOneLineStatus(member, now, missedMin, zone, ar)
                CalmFamilyMemberCard(
                    ar = ar,
                    dark = dark,
                    member = member,
                    statusLine = statusLine,
                    missedDose = missed,
                    ringing = ringingPairId == member.pairId,
                    onRing = { dose ->
                        if (!member.ringConsent) {
                            banner = if (ar) "${member.name} لسه مفعّلش استقبال الرنين على موبايله"
                            else "${member.name} hasn't enabled Ring-now consent on their phone yet"
                            return@CalmFamilyMemberCard
                        }
                        if (!canRingMemberToday(member, today)) {
                            banner = if (ar) "وصلت للحد اليومي للرنين ($RING_DAILY_LIMIT مرات النهاردة)"
                            else "Daily ring limit reached ($RING_DAILY_LIMIT/day)"
                            return@CalmFamilyMemberCard
                        }
                        ringingPairId = member.pairId
                        banner = null
                        scope.launch {
                            val res = withContext(Dispatchers.IO) {
                                FirebaseFamilySync.sendRingNow(ctx, member, dose, displayName, ar)
                            }
                            ringingPairId = null
                            when (res) {
                                is FamilySyncResult.Ok -> {
                                    banner = if (ar) "🔔 تم إرسال الرنين إلى ${member.name}"
                                    else "🔔 Ring sent to ${member.name}"
                                }
                                is FamilySyncResult.Error -> {
                                    banner = when (res.reason) {
                                        "no_consent" -> if (ar) "${member.name} لسه مفعّلش استقبال الرنين" else "${member.name} hasn't enabled Ring-now"
                                        "daily_limit" -> if (ar) "وصلت للحد اليومي للرنين ($RING_DAILY_LIMIT مرات)" else "Daily ring limit reached ($RING_DAILY_LIMIT/day)"
                                        "permission_denied" -> if (ar) "تعذّر الرنين (اتأكد من موافقة ${member.name} والحد اليومي)" else "Ring blocked (check consent or daily limit)"
                                        else -> if (ar) "تعذّر إرسال الرنين، اتأكد من الإنترنت" else "Could not send ring — check internet"
                                    }
                                }
                                FamilySyncResult.NotEnabled -> {}
                            }
                        }
                    },
                    onUnlink = { toUnlink = member }
                )
                Spacer(Modifier.height(10.dp))
            }
        }

        banner?.let {
            Spacer(Modifier.height(6.dp))
            Text(it, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold, fontSize = 14.sp)
            Spacer(Modifier.height(6.dp))
        }

        Spacer(Modifier.height(12.dp))

        // 2) One calm settings section below: linking, missed-alert, daily summary, Ring-now consent & log
        Card(
            colors = CardDefaults.cardColors(containerColor = softSurface()),
            shape = RoundedCornerShape(20.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(Modifier.padding(16.dp)) {
                Text(
                    if (ar) "إعدادات العائلة والربط" else "Family & linking settings",
                    fontWeight = FontWeight.Bold,
                    fontSize = 17.sp,
                    color = MaterialTheme.colorScheme.primary
                )

                // Linking actions
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(
                        onClick = {
                            if (activeCode?.isExpired(System.currentTimeMillis()) == true) activeCode = null
                            showCreateDialog = true
                        },
                        modifier = Modifier.weight(1f).height(46.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = LocalTheme.current.primary)
                    ) {
                        Text(if (ar) "إنشاء كود" else "Create code", fontSize = 15.sp, maxLines = 1)
                    }
                    OutlinedButton(
                        onClick = { showEnterDialog = true },
                        modifier = Modifier.weight(1f).height(46.dp)
                    ) {
                        Text(if (ar) "إدخال كود" else "Enter code", fontSize = 15.sp, maxLines = 1)
                    }
                }
                Spacer(Modifier.height(10.dp))
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        if (ar) "إخفاء أسماء الأدوية (الجرعة 1، 2…)"
                        else "Hide med names (use Dose 1, 2…)",
                        fontSize = 13.sp,
                        color = Color.Gray,
                        modifier = Modifier.weight(1f)
                    )
                    Switch(
                        checked = genericLabels,
                        onCheckedChange = {
                            genericLabels = it
                            prefs.familyGenericLabels = it
                            scope.launch(Dispatchers.IO) {
                                FirebaseFamilySync.pushMyTodayStatus(ctx, meds, logs)
                            }
                        }
                    )
                }
                if (sharedCount > 0) {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            if (ar) "بتشارك حالة جرعات اليوم ✓" else "Sharing today's dose status ✓",
                            color = Color(0xFF2E8B6E),
                            fontWeight = FontWeight.Bold,
                            fontSize = 13.sp
                        )
                        TextButton(onClick = { confirmStopSharing = true }) {
                            Text(
                                if (ar) "إيقاف المشاركة" else "Stop sharing",
                                color = if (dark) Color(0xFFF28B82) else Color(0xFFB3261E),
                                fontSize = 13.sp
                            )
                        }
                    }
                }

                HorizontalDivider(Modifier.padding(vertical = 12.dp), color = Color.Gray.copy(alpha = 0.2f))

                // Missed-dose alert delay
                Text(
                    if (ar) "⏰ تنبيه لو جرعة فاتت" else "⏰ Missed-dose alert delay",
                    fontWeight = FontWeight.Bold,
                    fontSize = 15.sp,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(Modifier.height(8.dp))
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

                HorizontalDivider(Modifier.padding(vertical = 12.dp), color = Color.Gray.copy(alpha = 0.2f))

                // Daily family summary
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            if (ar) "🌙 ملخص العائلة اليومي" else "🌙 Daily family summary",
                            fontWeight = FontWeight.Bold,
                            fontSize = 15.sp,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            if (ar) "إشعار واحد هادئ يوميًا لكل فرد مرتبط"
                            else "One calm daily notification per linked member",
                            color = Color.Gray,
                            fontSize = 12.sp
                        )
                    }
                    Switch(
                        checked = summaryEnabled,
                        onCheckedChange = {
                            summaryEnabled = it
                            prefs.familyDailySummaryEnabled = it
                            scope.launch(Dispatchers.IO) { FamilyNotify.scheduleDailySummary(ctx) }
                        }
                    )
                }
                if (summaryEnabled) {
                    Spacer(Modifier.height(6.dp))
                    val h = summaryMinute / 60
                    val m = summaryMinute % 60
                    val suffix = if (ar) (if (h < 12) "ص" else "م") else (if (h < 12) "AM" else "PM")
                    val h12 = if (h % 12 == 0) 12 else h % 12
                    val timeLabel = "%d:%02d %s".format(h12, m, suffix)
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            if (ar) "ميعاد الملخص" else "Summary time",
                            color = Color.Gray,
                            fontSize = 13.sp
                        )
                        OutlinedButton(onClick = { pickingSummaryTime = true }) {
                            Text("🕐 $timeLabel", fontSize = 14.sp)
                        }
                    }
                }

                HorizontalDivider(Modifier.padding(vertical = 12.dp), color = Color.Gray.copy(alpha = 0.2f))

                // Ring-now consent & DND bypass (member side)
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            if (ar) "🔔 السماح بالرنين على موبايلي" else "🔔 Allow Ring-now on this phone",
                            fontWeight = FontWeight.Bold,
                            fontSize = 15.sp,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            if (ar) "يرن بصوت عالي لو فاتتني جرعة (حد أقصى $RING_DAILY_LIMIT/يوم، يتوقف بعد ${RING_AUTO_STOP_SECONDS}ث)"
                            else "Loud missed-dose ring (max $RING_DAILY_LIMIT/day, auto-stops after ${RING_AUTO_STOP_SECONDS}s)",
                            color = Color.Gray,
                            fontSize = 12.sp
                        )
                    }
                    Switch(
                        checked = ringConsent,
                        onCheckedChange = { wantOn ->
                            if (wantOn) {
                                showRingConsentDialog = true
                            } else {
                                ringConsent = false
                                scope.launch(Dispatchers.IO) {
                                    FirebaseFamilySync.updateRingConsent(ctx, false)
                                }
                            }
                        }
                    )
                }
                if (ringConsent) {
                    Spacer(Modifier.height(6.dp))
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            if (dndGranted) {
                                if (ar) "تجاوز وضع عدم الإزعاج مفعّل ✓" else "Do-Not-Disturb bypass granted ✓"
                            } else {
                                if (ar) "فعّل تجاوز «عدم الإزعاج» للرنين الصامت" else "Grant Do-Not-Disturb bypass for silent ring"
                            },
                            color = if (dndGranted) Color(0xFF2E8B6E) else Color.Gray,
                            fontSize = 12.sp,
                            modifier = Modifier.weight(1f)
                        )
                        if (!dndGranted) {
                            TextButton(onClick = {
                                runCatching {
                                    ctx.startActivity(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS))
                                }
                            }) {
                                Text(if (ar) "فتح الإعدادات" else "Open settings", fontSize = 13.sp)
                            }
                        }
                    }
                }

                // Compact Ring-now log (shown only when there are entries)
                if (ringLogs.isNotEmpty()) {
                    HorizontalDivider(Modifier.padding(vertical = 12.dp), color = Color.Gray.copy(alpha = 0.2f))
                    Text(
                        if (ar) "سجل الرنين" else "Ring log",
                        fontWeight = FontWeight.Bold,
                        fontSize = 14.sp,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Spacer(Modifier.height(6.dp))
                    ringLogs.take(5).forEach { entry ->
                        val t = Instant.ofEpochMilli(entry.at).atZone(zone).format(fmt)
                        val text = if (entry.direction == "SENT") {
                            if (ar) "رنّيت على ${entry.peerName} (${entry.label}) · $t"
                            else "Rang ${entry.peerName} (${entry.label}) · $t"
                        } else {
                            if (ar) "${entry.peerName} رنّ عليك (${entry.label}) · $t"
                            else "${entry.peerName} rang you (${entry.label}) · $t"
                        }
                        Text(
                            text,
                            color = Color.Gray,
                            fontSize = 12.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(vertical = 2.dp)
                        )
                    }
                }
            }
        }

        Spacer(Modifier.height(12.dp))
        TextButton(
            onClick = { confirmDisable = true },
            modifier = Modifier.align(Alignment.CenterHorizontally)
        ) {
            Text(
                if (ar) "إيقاف ميزة العائلة ومسح الروابط" else "Turn off Family & delete links",
                color = Color.Gray,
                fontSize = 13.sp
            )
        }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun CalmFamilyMemberCard(
    ar: Boolean,
    dark: Boolean,
    member: FamilyMember,
    statusLine: String,
    missedDose: FamilyDoseSlot?,
    ringing: Boolean,
    onRing: (FamilyDoseSlot) -> Unit,
    onUnlink: () -> Unit
) {
    val cardBg = if (missedDose != null) amberSurface() else MaterialTheme.colorScheme.surface
    val statusColor = if (missedDose != null) {
        if (dark) Color(0xFFFFB74D) else Color(0xFFB45309)
    } else {
        Color.Gray
    }

    Card(
        colors = CardDefaults.cardColors(containerColor = cardBg),
        shape = RoundedCornerShape(20.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(16.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    member.name,
                    fontWeight = FontWeight.Bold,
                    fontSize = 19.sp,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                TextButton(
                    onClick = onUnlink,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                ) {
                    Text(if (ar) "فك الربط" else "Unlink", color = Color.Gray, fontSize = 12.sp)
                }
            }
            Text(
                statusLine,
                color = statusColor,
                fontSize = 14.sp,
                fontWeight = if (missedDose != null) FontWeight.SemiBold else FontWeight.Normal,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            // Ring button appears ONLY when a dose is missed
            if (missedDose != null) {
                Spacer(Modifier.height(12.dp))
                Button(
                    enabled = !ringing,
                    onClick = { onRing(missedDose) },
                    modifier = Modifier.fillMaxWidth().height(46.dp),
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (dark) Color(0xFFD97706) else Color(0xFFB45309),
                        contentColor = Color.White
                    )
                ) {
                    Text(
                        if (ringing) (if (ar) "جاري الإرسال…" else "Ringing…")
                        else (if (ar) "🔔 رنّ الآن" else "🔔 Ring now"),
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }
    }
}

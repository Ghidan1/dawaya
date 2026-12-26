package com.ahmed.dawaya.ui

import android.app.NotificationManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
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
    var selectedPairId by remember { mutableStateOf<String?>(null) }
    var settingsExpanded by remember { mutableStateOf(false) }

    val members by FamilyStore.flow(ctx).collectAsState()
    val ringLogs by FamilyStore.ringLogsFlow(ctx).collectAsState()
    val dayDetailsMap by FamilyStore.dayDetailsFlow(ctx).collectAsState()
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
    var fullScreenGranted by remember {
        mutableStateOf(Build.VERSION.SDK_INT < 34 || nm?.canUseFullScreenIntent() == true)
    }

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
                fullScreenGranted = Build.VERSION.SDK_INT < 34 || nm?.canUseFullScreenIntent() == true
                sharedCount = prefs.familySharedPairIds.size
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val fmt = remember(ar) {
        DateTimeFormatter.ofPattern("h:mm a", if (ar) Locale("ar") else Locale.ENGLISH)
    }

    val triggerRing: (FamilyMember, FamilyDoseSlot) -> Unit = { member, dose ->
        if (!member.ringConsent) {
            banner = if (ar) "${member.name} لسه مفعّلش استقبال الرنين على موبايله"
            else "${member.name} hasn't enabled Ring-now consent on their phone yet"
        } else if (!canRingMemberToday(member, today)) {
            banner = if (ar) "وصلت للحد اليومي للرنين ($RING_DAILY_LIMIT مرات النهاردة)"
            else "Daily ring limit reached ($RING_DAILY_LIMIT/day)"
        } else {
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
        }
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
                                        val detail = res.reason.take(80)
                                        createError = if (ar) "تعذّر إنشاء الكود ($detail)"
                                        else "Could not create code ($detail)"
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
        var watcherNameDraft by remember { mutableStateOf(displayName) }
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
                    Spacer(Modifier.height(10.dp))
                    OutlinedTextField(
                        value = watcherNameDraft,
                        onValueChange = { watcherNameDraft = it.take(40) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp),
                        placeholder = {
                            Text(if (ar) "اسمك (اختياري، بيظهر لو رنّيت)" else "Your name (optional, shown if you ring)")
                        }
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
                        val cleanWatcher = watcherNameDraft.trim().take(40)
                        if (cleanWatcher.isNotEmpty()) {
                            displayName = cleanWatcher
                            prefs.familyDisplayName = cleanWatcher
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
                    if (selectedPairId == pairId) selectedPairId = null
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
                    selectedPairId = null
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

    // Member Profile Detail View (opened by tapping a member card)
    val selectedMember = remember(selectedPairId, members) {
        selectedPairId?.let { id -> members.firstOrNull { it.pairId == id } }
    }
    if (enabled && selectedMember != null) {
        BackHandler { selectedPairId = null }
        FamilyMemberProfileView(
            ar = ar,
            dark = dark,
            member = selectedMember,
            localDetails = dayDetailsMap[selectedMember.pairId].orEmpty(),
            now = now,
            missedMin = missedMin,
            zone = zone,
            fmt = fmt,
            banner = banner,
            ringing = ringingPairId == selectedMember.pairId,
            onBack = { selectedPairId = null },
            onRing = { dose -> triggerRing(selectedMember, dose) },
            onUnlink = { toUnlink = selectedMember }
        )
        return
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

        // 1) Linked members: one profile card per member (avatar initial, name, status chip, one status line)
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
                        if (ar) "افتح «إعدادات العائلة والربط» تحت لإنشاء أو إدخال كود."
                        else "Open \"Family & linking settings\" below to create or enter a code.",
                        color = Color.Gray,
                        fontSize = 13.sp
                    )
                }
            }
        } else {
            members.forEach { member ->
                val badge = familyMemberBadge(member, now, missedMin, zone)
                val missed = firstMissedDose(member, now, missedMin, zone)
                val nextDose = nextUpcomingOrDueDose(member, now, missedMin, zone)
                val nextTime = nextDose?.let { Instant.ofEpochMilli(it.effectiveAt).atZone(zone).format(fmt) }
                val statusLine = familyMemberOneLineStatus(member, now, missedMin, zone, ar, nextTime)
                FamilyMemberProfileCard(
                    ar = ar,
                    dark = dark,
                    member = member,
                    badge = badge,
                    statusLine = statusLine,
                    missedDose = missed,
                    ringing = ringingPairId == member.pairId,
                    onClick = { selectedPairId = member.pairId },
                    onRing = { dose -> triggerRing(member, dose) }
                )
                Spacer(Modifier.height(10.dp))
            }
        }

        banner?.let {
            Spacer(Modifier.height(6.dp))
            Text(it, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold, fontSize = 14.sp)
            Spacer(Modifier.height(6.dp))
        }

        Spacer(Modifier.height(10.dp))

        // 2) One collapsed calm settings section below the cards (closed by default)
        Card(
            colors = CardDefaults.cardColors(containerColor = softSurface()),
            shape = RoundedCornerShape(20.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(Modifier.padding(16.dp)) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickable { settingsExpanded = !settingsExpanded },
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            if (ar) "إعدادات العائلة والربط" else "Family & linking settings",
                            fontWeight = FontWeight.Bold,
                            fontSize = 16.sp,
                            color = MaterialTheme.colorScheme.primary
                        )
                        if (!settingsExpanded) {
                            Text(
                                if (ar) "الربط · تنبيهات الفائت · الملخص · الرنين"
                                else "Linking · Missed alerts · Daily summary · Ring-now",
                                color = Color.Gray,
                                fontSize = 12.sp
                            )
                        }
                    }
                    Text(
                        if (settingsExpanded) "▴" else "▾",
                        fontSize = 18.sp,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(start = 8.dp)
                    )
                }

                if (settingsExpanded) {
                    Spacer(Modifier.height(14.dp))
                    // Linking actions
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
                        if (Build.VERSION.SDK_INT >= 34) {
                            Spacer(Modifier.height(4.dp))
                            Row(
                                Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    if (fullScreenGranted) {
                                        if (ar) "إظهار شاشة الرنين على القفل مفعّل ✓" else "Full-screen lock-screen alert granted ✓"
                                    } else {
                                        if (ar) "اسمح بـ«إشعارات ملء الشاشة» لفتح الرنين والقفل شغال"
                                        else "Allow full-screen alerts so Ring opens on lock screen"
                                    },
                                    color = if (fullScreenGranted) Color(0xFF2E8B6E) else Color.Gray,
                                    fontSize = 12.sp,
                                    modifier = Modifier.weight(1f)
                                )
                                if (!fullScreenGranted) {
                                    TextButton(onClick = {
                                        runCatching {
                                            ctx.startActivity(
                                                Intent(
                                                    Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT,
                                                    Uri.parse("package:${ctx.packageName}")
                                                )
                                            )
                                        }
                                    }) {
                                        Text(if (ar) "السماح" else "Allow", fontSize = 13.sp)
                                    }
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

                    HorizontalDivider(Modifier.padding(vertical = 12.dp), color = Color.Gray.copy(alpha = 0.2f))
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
                }
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun MemberAvatarInitial(name: String, badge: FamilyMemberBadge, dark: Boolean) {
    val initial = name.trim().firstOrNull()?.uppercase() ?: "?"
    val bg = when (badge) {
        FamilyMemberBadge.MISSED -> if (dark) Color(0xFF4A2E14) else Color(0xFFFDE6C4)
        FamilyMemberBadge.DONE -> if (dark) Color(0xFF173A2F) else Color(0xFFD6F2E7)
        else -> softSurface()
    }
    val fg = when (badge) {
        FamilyMemberBadge.MISSED -> if (dark) Color(0xFFFFB74D) else Color(0xFFB45309)
        FamilyMemberBadge.DONE -> if (dark) Color(0xFF6EE7B7) else Color(0xFF1E6F56)
        else -> MaterialTheme.colorScheme.primary
    }
    Box(
        Modifier
            .size(44.dp)
            .clip(CircleShape)
            .background(bg),
        contentAlignment = Alignment.Center
    ) {
        Text(initial, fontSize = 19.sp, fontWeight = FontWeight.Bold, color = fg)
    }
}

@Composable
private fun MemberStatusChip(badge: FamilyMemberBadge, ar: Boolean, dark: Boolean) {
    val (label, bg, fg) = when (badge) {
        FamilyMemberBadge.MISSED -> Triple(
            if (ar) "فاتت جرعة" else "Missed",
            if (dark) Color(0xFF4A251B) else Color(0xFFFCE4D6),
            if (dark) Color(0xFFFFB74D) else Color(0xFFB45309)
        )
        FamilyMemberBadge.DONE -> Triple(
            if (ar) "تم اليوم" else "Done",
            if (dark) Color(0xFF173A2F) else Color(0xFFD6F2E7),
            if (dark) Color(0xFF6EE7B7) else Color(0xFF1E6F56)
        )
        FamilyMemberBadge.ON_TRACK -> Triple(
            if (ar) "في الميعاد" else "On track",
            softSurface(),
            MaterialTheme.colorScheme.primary
        )
        FamilyMemberBadge.NO_DOSES -> Triple(
            if (ar) "مفيش جرعات" else "No doses",
            if (dark) Color(0xFF2B2F33) else Color(0xFFECEFF1),
            Color.Gray
        )
        FamilyMemberBadge.STALE -> Triple(
            if (ar) "بانتظار التحديث" else "Waiting",
            if (dark) Color(0xFF2B2F33) else Color(0xFFECEFF1),
            Color.Gray
        )
    }
    Box(
        Modifier
            .background(bg, RoundedCornerShape(999.dp))
            .padding(horizontal = 10.dp, vertical = 4.dp)
    ) {
        Text(label, color = fg, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
}

@Composable
private fun FamilyMemberProfileCard(
    ar: Boolean,
    dark: Boolean,
    member: FamilyMember,
    badge: FamilyMemberBadge,
    statusLine: String,
    missedDose: FamilyDoseSlot?,
    ringing: Boolean,
    onClick: () -> Unit,
    onRing: (FamilyDoseSlot) -> Unit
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
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
    ) {
        Column(Modifier.padding(16.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                MemberAvatarInitial(member.name, badge, dark)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            member.name,
                            fontWeight = FontWeight.Bold,
                            fontSize = 18.sp,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        Spacer(Modifier.width(8.dp))
                        MemberStatusChip(badge, ar, dark)
                    }
                    Spacer(Modifier.height(4.dp))
                    Text(
                        statusLine,
                        color = statusColor,
                        fontSize = 13.sp,
                        fontWeight = if (missedDose != null) FontWeight.SemiBold else FontWeight.Normal,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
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

@Composable
private fun FamilyMemberProfileView(
    ar: Boolean,
    dark: Boolean,
    member: FamilyMember,
    localDetails: List<FamilyDayDetail>,
    now: Long,
    missedMin: Int,
    zone: ZoneId,
    fmt: DateTimeFormatter,
    banner: String?,
    ringing: Boolean,
    onBack: () -> Unit,
    onRing: (FamilyDoseSlot) -> Unit,
    onUnlink: () -> Unit
) {
    val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    val stale = isMemberTodayStale(member, today)
    val badge = familyMemberBadge(member, now, missedMin, zone)
    val missed = firstMissedDose(member, now, missedMin, zone)
    val effectiveDelay = if (missedMin > 0) missedMin else 30
    val updatedText = member.updatedAt?.let { ts ->
        val t = Instant.ofEpochMilli(ts).atZone(zone).format(fmt)
        if (ar) "آخر تحديث $t" else "Last updated $t"
    } ?: (if (ar) "آخر تحديث غير متاح" else "Last updated unavailable")

    Column(
        Modifier
            .fillMaxSize()
            .padding(16.dp)
            .verticalScroll(rememberScrollState())
    ) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            TextButton(
                onClick = onBack,
                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 4.dp)
            ) {
                Text(
                    if (ar) "→ رجوع للعائلة" else "← Back to Family",
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.primary
                )
            }
            TextButton(onClick = onUnlink) {
                Text(
                    if (ar) "فك الربط" else "Unlink",
                    color = if (dark) Color(0xFFF28B82) else Color(0xFFB3261E),
                    fontSize = 13.sp
                )
            }
        }

        Spacer(Modifier.height(8.dp))

        // Member profile header card
        Card(
            colors = CardDefaults.cardColors(containerColor = if (missed != null) amberSurface() else softSurface()),
            shape = RoundedCornerShape(20.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(Modifier.padding(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    MemberAvatarInitial(member.name, badge, dark)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                member.name,
                                fontWeight = FontWeight.Bold,
                                fontSize = 21.sp,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            Spacer(Modifier.width(8.dp))
                            MemberStatusChip(badge, ar, dark)
                        }
                        Spacer(Modifier.height(4.dp))
                        Text(updatedText, color = Color.Gray, fontSize = 13.sp)
                    }
                }
                // Ring button inside the profile ONLY when a dose is missed
                if (missed != null) {
                    Spacer(Modifier.height(14.dp))
                    Button(
                        enabled = !ringing,
                        onClick = { onRing(missed) },
                        modifier = Modifier.fillMaxWidth().height(48.dp),
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (dark) Color(0xFFD97706) else Color(0xFFB45309),
                            contentColor = Color.White
                        )
                    ) {
                        Text(
                            if (ringing) (if (ar) "جاري الإرسال…" else "Ringing…")
                            else (if (ar) "🔔 رنّ الآن (${missed.label})" else "🔔 Ring now (${missed.label})"),
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }

        banner?.let {
            Spacer(Modifier.height(10.dp))
            Text(it, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold, fontSize = 14.sp)
        }

        Spacer(Modifier.height(18.dp))
        Text(
            if (ar) "جرعات النهاردة" else "Today's medications & doses",
            fontSize = 18.sp,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.primary
        )
        Spacer(Modifier.height(10.dp))

        when {
            stale -> {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    shape = RoundedCornerShape(18.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        if (ar) "لسه موصلش تحديث اليوم (آخر تحديث ${member.todayDate})."
                        else "Waiting for today's update (last synced ${member.todayDate}).",
                        color = Color.Gray,
                        fontSize = 14.sp,
                        modifier = Modifier.padding(16.dp)
                    )
                }
            }
            member.doses.isEmpty() -> {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    shape = RoundedCornerShape(18.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        if (ar) "مفيش جرعات مجدولة النهاردة." else "No doses scheduled today.",
                        color = Color.Gray,
                        fontSize = 14.sp,
                        modifier = Modifier.padding(16.dp)
                    )
                }
            }
            else -> {
                val sortedDoses = remember(member.doses) { member.doses.sortedBy { it.effectiveAt } }
                sortedDoses.forEach { dose ->
                    val state = familyDoseState(dose, now, effectiveDelay)
                    val timeStr = Instant.ofEpochMilli(dose.effectiveAt).atZone(zone).format(fmt)
                    val (pillText, pillBg, pillFg) = when (state) {
                        FamilyDoseState.TAKEN -> Triple(
                            if (ar) "اتاخدت ✓" else "Taken ✓",
                            if (dark) Color(0xFF173A2F) else Color(0xFFD6F2E7),
                            if (dark) Color(0xFF6EE7B7) else Color(0xFF1E6F56)
                        )
                        FamilyDoseState.MISSED_OVERDUE -> Triple(
                            if (ar) "فاتت" else "Missed",
                            if (dark) Color(0xFF4A251B) else Color(0xFFFCE4D6),
                            if (dark) Color(0xFFFFB74D) else Color(0xFFB45309)
                        )
                        FamilyDoseState.DUE -> Triple(
                            if (ar) "دلوقتي" else "Due",
                            softSurface(),
                            MaterialTheme.colorScheme.primary
                        )
                        FamilyDoseState.UPCOMING -> Triple(
                            if (ar) "جاية" else "Upcoming",
                            if (dark) Color(0xFF2B2F33) else Color(0xFFECEFF1),
                            if (dark) Color(0xFFB0BEC5) else Color(0xFF455A64)
                        )
                        FamilyDoseState.SKIPPED -> Triple(
                            if (ar) "اتأجلت" else "Skipped",
                            if (dark) Color(0xFF2B2F33) else Color(0xFFECEFF1),
                            Color.Gray
                        )
                    }
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = if (state == FamilyDoseState.MISSED_OVERDUE) amberSurface()
                            else MaterialTheme.colorScheme.surface
                        ),
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    dose.label,
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 16.sp,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Spacer(Modifier.height(2.dp))
                                Text(timeStr, color = Color.Gray, fontSize = 13.sp)
                            }
                            Spacer(Modifier.width(10.dp))
                            Box(
                                Modifier
                                    .background(pillBg, RoundedCornerShape(999.dp))
                                    .padding(horizontal = 10.dp, vertical = 5.dp)
                            ) {
                                Text(
                                    pillText,
                                    color = pillFg,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                }
            }
        }

        Spacer(Modifier.height(14.dp))
        FamilyWeeklyAdherenceAccordion(
            ar = ar,
            dark = dark,
            member = member,
            localDetails = localDetails,
            today = today,
            missedMin = missedMin,
            now = now,
            zone = zone
        )
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun FamilyWeeklyAdherenceAccordion(
    ar: Boolean,
    dark: Boolean,
    member: FamilyMember,
    localDetails: List<FamilyDayDetail>,
    today: java.time.LocalDate,
    missedMin: Int,
    now: Long,
    zone: ZoneId
) {
    val days = remember(member, localDetails, today, missedMin, now) {
        mergeFamilyWeekDays(member, localDetails, today, missedMin, now, zone)
    }
    val totalWeek = days.sumOf { it.total }
    val takenWeek = days.sumOf { it.taken }
    val weekPct = if (totalWeek > 0) (takenWeek * 100 / totalWeek).coerceIn(0, 100) else null
    val patternTip = remember(days, ar) { detectRepeatedMissedPattern(days, ar) }

    var expanded by remember(member.pairId) { mutableStateOf(false) }
    var selectedIdx by remember(member.pairId) {
        val defaultIdx = days.indexOfFirst { it.total > 0 && it.taken < it.total }
            .takeIf { it >= 0 } ?: 0
        mutableIntStateOf(defaultIdx)
    }

    val dayFmt = remember(ar) {
        DateTimeFormatter.ofPattern("EEEE", if (ar) Locale("ar") else Locale.ENGLISH)
    }
    val ringColor = MaterialTheme.colorScheme.primary
    val trackColor = if (dark) Color(0xFF2B353C) else Color(0xFFC8DCD5)
    val fullBarColor = if (dark) Color(0xFF34A07B) else Color(0xFF268265)
    val partialBarColor = if (dark) Color(0xFFE09F3E) else Color(0xFFF6C667)
    val emptyBarColor = if (dark) Color(0xFF2C3236) else Color(0xFFE6E4DF)

    Card(
        colors = CardDefaults.cardColors(containerColor = softSurface()),
        shape = RoundedCornerShape(20.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(16.dp)) {
            // Collapsed/Expanded header row
            Row(
                Modifier
                    .fillMaxWidth()
                    .clickable { expanded = !expanded },
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(Modifier.size(54.dp), contentAlignment = Alignment.Center) {
                    Canvas(Modifier.fillMaxSize()) {
                        val stroke = Stroke(width = 6.dp.toPx(), cap = StrokeCap.Round)
                        drawArc(trackColor, 0f, 360f, false, style = stroke)
                        val sweep = ((weekPct ?: 0) / 100f) * 360f
                        if (sweep > 0f) {
                            drawArc(ringColor, -90f, sweep, false, style = stroke)
                        }
                    }
                    Text(
                        weekPct?.let { "$it%" } ?: "—",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        color = ringColor
                    )
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        if (ar) "التزام آخر 7 أيام" else "Last 7 days adherence",
                        fontWeight = FontWeight.Bold,
                        fontSize = 16.sp,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        when {
                            totalWeek == 0 -> if (ar) "لسه مفيش بيانات للأسبوع ده" else "No weekly data yet"
                            !expanded -> if (ar) "أخد $takenWeek من $totalWeek جرعة · اضغط للتفاصيل"
                                         else "$takenWeek of $totalWeek taken · Tap for details"
                            else -> if (ar) "أخد $takenWeek من $totalWeek جرعة الأسبوع ده"
                                    else "$takenWeek of $totalWeek doses taken this week"
                        },
                        color = Color.Gray,
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Text(
                    if (expanded) "▴" else "▾",
                    fontSize = 18.sp,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(start = 8.dp)
                )
            }

            if (expanded) {
                Spacer(Modifier.height(14.dp))
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(Modifier.padding(12.dp)) {
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            verticalAlignment = Alignment.Bottom
                        ) {
                            days.forEachIndexed { idx, d ->
                                val isSelected = idx == selectedIdx
                                val pct = d.pct
                                val barFraction = ((pct ?: 0) / 100f).coerceIn(0f, 1f)
                                val barColor = when {
                                    pct == null -> emptyBarColor
                                    pct >= 100 -> fullBarColor
                                    else -> partialBarColor
                                }
                                val dayLabel = dayFmt.format(d.date)
                                Column(
                                    modifier = Modifier
                                        .weight(1f)
                                        .clip(RoundedCornerShape(12.dp))
                                        .then(
                                            if (isSelected) Modifier
                                                .background(softSurface().copy(alpha = 0.55f))
                                                .border(1.dp, ringColor.copy(alpha = 0.5f), RoundedCornerShape(12.dp))
                                            else Modifier
                                        )
                                        .clickable { selectedIdx = idx }
                                        .padding(vertical = 6.dp, horizontal = 2.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally
                                ) {
                                    Text(
                                        pct?.let { "$it%" } ?: "—",
                                        fontSize = 10.sp,
                                        fontWeight = if (pct != null) FontWeight.Bold else FontWeight.Normal,
                                        color = if (pct != null) MaterialTheme.colorScheme.onSurface else Color.Gray,
                                        maxLines = 1
                                    )
                                    Spacer(Modifier.height(6.dp))
                                    Box(
                                        Modifier
                                            .height(72.dp)
                                            .fillMaxWidth(0.75f),
                                        contentAlignment = Alignment.BottomCenter
                                    ) {
                                        val h = if (pct == null) 10.dp else (14.dp + (58.dp * barFraction))
                                        Box(
                                            Modifier
                                                .fillMaxWidth()
                                                .height(h)
                                                .clip(RoundedCornerShape(8.dp))
                                                .background(barColor)
                                        )
                                    }
                                    Spacer(Modifier.height(6.dp))
                                    Text(
                                        dayLabel,
                                        fontSize = 10.sp,
                                        color = if (isSelected) ringColor else Color.Gray,
                                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                                        maxLines = 1,
                                        overflow = TextOverflow.Clip
                                    )
                                }
                            }
                        }

                        // Selected day details box
                        val sel = days.getOrNull(selectedIdx)
                        if (sel != null) {
                            HorizontalDivider(Modifier.padding(vertical = 10.dp), color = Color.Gray.copy(alpha = 0.2f))
                            val selDayName = dayFmt.format(sel.date)
                            Text(
                                if (sel.total == 0) {
                                    if (ar) "$selDayName · مفيش جرعات مسجلة" else "$selDayName · No doses recorded"
                                } else {
                                    if (ar) "$selDayName · أخد ${sel.taken} من ${sel.total}"
                                    else "$selDayName · ${sel.taken} of ${sel.total} taken"
                                },
                                fontWeight = FontWeight.Bold,
                                fontSize = 14.sp,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            if (sel.missedLabels.isNotEmpty()) {
                                Spacer(Modifier.height(4.dp))
                                sel.missedLabels.take(4).forEach { lbl ->
                                    Text(
                                        if (ar) "• فاتته جرعة: $lbl" else "• Missed: $lbl",
                                        color = if (dark) Color(0xFFFFB74D) else Color(0xFFB45309),
                                        fontSize = 12.sp
                                    )
                                }
                            } else if (sel.total > 0 && sel.taken < sel.total) {
                                Spacer(Modifier.height(4.dp))
                                val rem = sel.total - sel.taken
                                Text(
                                    if (ar) "• فاتت $rem جرعة في اليوم ده" else "• $rem dose(s) missed this day",
                                    color = if (dark) Color(0xFFFFB74D) else Color(0xFFB45309),
                                    fontSize = 12.sp
                                )
                            } else if (sel.total > 0) {
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    if (ar) "التزام كامل في اليوم ده ✓" else "Full adherence this day ✓",
                                    color = if (dark) Color(0xFF6EE7B7) else Color(0xFF1E6F56),
                                    fontSize = 12.sp
                                )
                            }
                        }

                        if (patternTip != null) {
                            Spacer(Modifier.height(10.dp))
                            Box(
                                Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(softSurface())
                                    .padding(horizontal = 10.dp, vertical = 8.dp)
                            ) {
                                Text(
                                    patternTip,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    fontSize = 12.sp
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

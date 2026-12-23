package com.ahmed.dawaya.ui

import android.content.ClipData
import android.content.ClipboardManager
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

    var enabled by remember { mutableStateOf(prefs.familyEnabled) }
    var busy by remember { mutableStateOf(false) }
    var banner by remember { mutableStateOf<String?>(null) }

    val members by FamilyStore.flow(ctx).collectAsState()
    var sharedCount by remember { mutableIntStateOf(prefs.familySharedPairIds.size) }
    var displayName by remember { mutableStateOf(prefs.familyDisplayName) }
    var genericLabels by remember { mutableStateOf(prefs.familyGenericLabels) }
    var missedMin by remember { mutableIntStateOf(prefs.familyMissedMinutes) }
    var summaryEnabled by remember { mutableStateOf(prefs.familyDailySummaryEnabled) }
    var summaryMinute by remember { mutableIntStateOf(prefs.familyDailySummaryMinute) }
    var pickingSummaryTime by remember { mutableStateOf(false) }

    var activeCode by remember { mutableStateOf<PairingCode?>(null) }
    var codeClock by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var showCreateDialog by remember { mutableStateOf(false) }
    var showEnterDialog by remember { mutableStateOf(false) }
    var toUnlink by remember { mutableStateOf<FamilyMember?>(null) }
    var confirmStopSharing by remember { mutableStateOf(false) }
    var confirmDisable by remember { mutableStateOf(false) }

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

    LaunchedEffect(enabled) {
        if (enabled) {
            FirebaseFamilySync.startWatchingAll(ctx)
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

        // 1) Pairing actions card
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
            }
        }

        banner?.let {
            Spacer(Modifier.height(10.dp))
            Text(it, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold, fontSize = 14.sp)
        }

        Spacer(Modifier.height(18.dp))

        // 2) Linked members today status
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
                        if (ar) "اعمل كود على موبايل فرد العائلة، واكتبه هنا في «إدخال كود»."
                        else "Create a code on your family member's phone, then tap \"Enter code\" here.",
                        color = Color.Gray,
                        fontSize = 13.sp
                    )
                }
            }
        } else {
            members.forEach { member ->
                FamilyMemberCard(
                    ar = ar,
                    dark = dark,
                    member = member,
                    now = now,
                    zone = zone,
                    fmt = fmt,
                    missedMin = missedMin,
                    onUnlink = { toUnlink = member }
                )
                Spacer(Modifier.height(10.dp))
            }
        }

        Spacer(Modifier.height(14.dp))

        // 3) Adjustable missed-dose alert delay (default 30 min)
        Card(
            colors = CardDefaults.cardColors(containerColor = softSurface()),
            shape = RoundedCornerShape(18.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(Modifier.padding(14.dp)) {
                Text(
                    if (ar) "⏰ تنبيه لو جرعة فاتت" else "⏰ Missed-dose alert delay",
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    if (ar) "ينبهك بعد المدة دي من ميعاد الجرعة لو متاخدتش"
                    else "Alerts you after this delay past due time if not taken",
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

        Spacer(Modifier.height(12.dp))

        // 4) Calm daily family summary (default ON, 21:00 local time)
        Card(
            colors = CardDefaults.cardColors(containerColor = softSurface()),
            shape = RoundedCornerShape(18.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(Modifier.padding(14.dp)) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            if (ar) "🌙 ملخص العائلة اليومي" else "🌙 Daily family summary",
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            if (ar) "إشعار واحد هادئ يوميًا لكل فرد مرتبط"
                            else "One calm daily notification per linked member",
                            color = Color.Gray,
                            fontSize = 13.sp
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
                    Spacer(Modifier.height(8.dp))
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
                            fontSize = 14.sp
                        )
                        OutlinedButton(onClick = { pickingSummaryTime = true }) {
                            Text("🕐 $timeLabel", fontSize = 15.sp)
                        }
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
private fun FamilyMemberCard(
    ar: Boolean,
    dark: Boolean,
    member: FamilyMember,
    now: Long,
    zone: ZoneId,
    fmt: DateTimeFormatter,
    missedMin: Int,
    onUnlink: () -> Unit
) {
    val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    val stale = isMemberTodayStale(member, today)
    val summary = summarizeMemberToday(member.doses, now, missedMin)
    val updatedText = when {
        stale -> if (ar) "آخر بيانات كانت ليوم ${member.todayDate}" else "Last synced for ${member.todayDate}"
        member.updatedAt != null -> {
            val t = Instant.ofEpochMilli(member.updatedAt).atZone(zone).format(fmt)
            if (ar) "آخر تحديث $t" else "Updated $t"
        }
        else -> if (ar) "في انتظار التحديث" else "Waiting for update"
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
                    Text(updatedText, color = Color.Gray, fontSize = 12.sp)
                }
                Box(
                    Modifier
                        .background(if (stale) amberSurface() else softSurface(), RoundedCornerShape(999.dp))
                        .padding(horizontal = 12.dp, vertical = 5.dp)
                ) {
                    Text(
                        when {
                            stale -> if (ar) "بانتظار اليوم" else "Awaiting today"
                            summary.total == 0 -> if (ar) "لا جرعات" else "No doses"
                            ar -> "${summary.taken} / ${summary.total} اتاخدت"
                            else -> "${summary.taken} / ${summary.total} taken"
                        },
                        color = if (stale) (if (dark) Amber else Color(0xFF9A6200)) else MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.Bold,
                        fontSize = 13.sp
                    )
                }
            }

            if (stale) {
                Spacer(Modifier.height(8.dp))
                Text(
                    if (ar) "لسه ما وصلش تحديث اليوم الجديد من موبايل ${member.name}."
                    else "Waiting for ${member.name}'s phone to sync today's doses.",
                    color = Color.Gray,
                    fontSize = 13.sp
                )
            } else if (member.doses.isNotEmpty()) {
                Spacer(Modifier.height(10.dp))
                member.doses.forEach { dose ->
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
                            dose.label,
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

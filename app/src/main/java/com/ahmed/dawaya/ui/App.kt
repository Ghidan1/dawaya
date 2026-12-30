package com.ahmed.dawaya.ui

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import com.ahmed.dawaya.DawayaWidget
import com.ahmed.dawaya.core.*
import com.ahmed.dawaya.data.DawayaDb
import com.ahmed.dawaya.data.MedicationEntity
import com.ahmed.dawaya.data.Prefs
import com.ahmed.dawaya.notify.DoseActions
import com.ahmed.dawaya.notify.Notify
import com.ahmed.dawaya.notify.Update
import com.ahmed.dawaya.notify.scheduleDailyUpdateCheck
import com.ahmed.dawaya.notify.scheduleFriendlyReminder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

// Themes (Ahmed asked for a picker like the reference app). Ocean is the default identity.
data class DawayaTheme(val id: String, val arName: String, val enName: String,
                       val primary: Color, val bright: Color, val soft: Color, val bg: Color)
val DawayaThemes = listOf(
    DawayaTheme("ocean", "المحيطي", "Ocean", Color(0xFF0A4D7A), Color(0xFF1283C4), Color(0xFFE1F0F8), Color(0xFFF7FAFC)),
    DawayaTheme("serenity", "سكينة", "Serenity", Color(0xFF1E5B4A), Color(0xFF2E8B6E), Color(0xFFDFF0E8), Color(0xFFF5F8F2)),
    DawayaTheme("rose", "الورد والصنوبر", "Rosé Pine", Color(0xFFB23A5B), Color(0xFFD45D7E), Color(0xFFF9E3EA), Color(0xFFFCF6F7)),
    DawayaTheme("violet", "صباح بنفسجي", "Violet Morning", Color(0xFF4B3F9E), Color(0xFF6C5CE7), Color(0xFFE6E2FA), Color(0xFFF7F6FC)),
    DawayaTheme("buddy", "رفيق", "Buddy", Color(0xFF9A6200), Color(0xFFF0A63C), Color(0xFFFFF0D6), Color(0xFFFCFAF3)),
    DawayaTheme("night", "ليل فلكي", "Night Sky", Color(0xFF23255E), Color(0xFF3D4099), Color(0xFFE0E1F2), Color(0xFFF4F5FA)),
    DawayaTheme("candy", "حلوى", "Candy", Color(0xFF6A4AE0), Color(0xFF9B7BFF), Color(0xFFEBE4FF), Color(0xFFFAF8FF)),
    DawayaTheme("breathe", "تنفّس", "Breathe", Color(0xFFC75B12), Color(0xFFF07818), Color(0xFFFBE7D6), Color(0xFFFCF8F3)),
)
val LocalTheme = compositionLocalOf { DawayaThemes[0] }
val LocalDark = compositionLocalOf { false }
val LocalSenior = compositionLocalOf { false }
val Amber = Color(0xFFF0A63C)
val AmberSoft = Color(0xFFFFF3DF)
val Ink = Color(0xFF1A2B36)

@Composable
internal fun softSurface(): Color =
    if (LocalDark.current) androidx.compose.ui.graphics.lerp(Color(0xFF16262F), LocalTheme.current.bright, 0.16f)
    else LocalTheme.current.soft

@Composable
internal fun amberSurface(): Color =
    if (LocalDark.current) Color(0xFF2B2416)
    else AmberSoft

private fun formLabel(form: DoseForm, ar: Boolean) = when (form) {
    DoseForm.TABLET -> if (ar) "قرص" else "tablet"
    DoseForm.HALF_TABLET -> if (ar) "نص قرص" else "half tablet"
    DoseForm.CAPSULE -> if (ar) "كبسولة" else "capsule"
    DoseForm.SPOON -> if (ar) "معلقة" else "spoon"
    DoseForm.DROPS -> if (ar) "نقط" else "drops"
    DoseForm.INJECTION -> if (ar) "حقنة" else "injection"
    DoseForm.INHALER -> if (ar) "بخاخ" else "inhaler"
}

private fun foodLabel(food: FoodRelation, ar: Boolean) = when (food) {
    FoodRelation.BEFORE_FOOD -> if (ar) "قبل الأكل" else "before food"
    FoodRelation.AFTER_FOOD -> if (ar) "بعد الأكل" else "after food"
    FoodRelation.BEDTIME -> if (ar) "قبل النوم" else "at bedtime"
    FoodRelation.NONE -> ""
}

private fun timeText(epoch: Long, ar: Boolean): String =
    Instant.ofEpochMilli(epoch).atZone(ZoneId.systemDefault())
        .format(DateTimeFormatter.ofPattern("h:mm a", if (ar) Locale("ar") else Locale.ENGLISH))

private fun minuteText(minute: Int, ar: Boolean): String {
    val h = minute / 60; val m = minute % 60
    val suffix = if (ar) (if (h < 12) "ص" else "م") else (if (h < 12) "AM" else "PM")
    val h12 = if (h % 12 == 0) 12 else h % 12
    return "%d:%02d %s".format(h12, m, suffix)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DawayaApp(
    requestedTab: kotlinx.coroutines.flow.StateFlow<Int?>? = null,
    onTabHandled: () -> Unit = {}
) {
    val ctx = LocalContext.current
    val prefs = remember { Prefs(ctx) }
    var lang by remember { mutableStateOf(prefs.lang) }
    var dark by remember { mutableStateOf(prefs.dark) }
    var senior by remember { mutableStateOf(prefs.seniorMode) }
    var themeId by remember { mutableStateOf(prefs.theme) }
    val theme = DawayaThemes.firstOrNull { it.id == themeId } ?: DawayaThemes[0]
    val ar = lang == "ar"
    val isDark = dark || isSystemInDarkTheme() && prefs.dark
    val scheme = if (isDark) darkColorScheme(
        primary = theme.bright, onPrimary = Color.White, background = Color(0xFF0E1A22),
        surface = Color(0xFF16262F), onBackground = Color(0xFFE6F0F5), onSurface = Color(0xFFE6F0F5)
    ) else lightColorScheme(
        primary = theme.primary, onPrimary = Color.White, background = theme.bg,
        surface = Color.White, onBackground = Ink, onSurface = Ink
    )
    MaterialTheme(colorScheme = scheme) {
        CompositionLocalProvider(
            LocalLayoutDirection provides if (ar) LayoutDirection.Rtl else LayoutDirection.Ltr,
            LocalTheme provides theme,
            LocalDark provides isDark,
            LocalSenior provides senior
        ) {
            Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                MainScreen(ar,
                    onLang = { lang = it; prefs.lang = it; DawayaWidget.refresh(ctx) },
                    dark = dark, onDark = { dark = it; prefs.dark = it },
                    senior = senior, onSenior = { senior = it; prefs.seniorMode = it },
                    themeId = themeId, onTheme = { themeId = it; prefs.theme = it },
                    requestedTab = requestedTab, onTabHandled = onTabHandled)
            }
        }
    }
}

@Composable
private fun MainScreen(ar: Boolean, onLang: (String) -> Unit, dark: Boolean, onDark: (Boolean) -> Unit,
                       senior: Boolean, onSenior: (Boolean) -> Unit,
                       themeId: String, onTheme: (String) -> Unit,
                       requestedTab: kotlinx.coroutines.flow.StateFlow<Int?>? = null,
                       onTabHandled: () -> Unit = {}) {
    val ctx = LocalContext.current
    val dao = remember { DawayaDb.get(ctx).dao() }
    val meds by dao.medsFlow().collectAsState(initial = emptyList())
    val logs by dao.logsFlow().collectAsState(initial = emptyList())
    val medItems = meds.map { it.toItem() }
    val logItems = logs.map { it.toItem() }
    var tab by remember { mutableIntStateOf(0) }
    LaunchedEffect(senior) {
        if (senior && tab == 3) tab = 0
    }
    val deepLinkTab = requestedTab?.collectAsState()?.value
    LaunchedEffect(deepLinkTab) {
        if (deepLinkTab != null && deepLinkTab in 0..4) {
            tab = if (senior && deepLinkTab == 3) 0 else deepLinkTab
            onTabHandled()
        }
    }
    var editing by remember { mutableStateOf<Medication?>(null) }
    var adding by remember { mutableStateOf(false) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { delay(30_000); now = System.currentTimeMillis() } }
    var updateRelease by remember { mutableStateOf<Update.Release?>(null) }
    var launchPopup by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) {
        scheduleDailyUpdateCheck(ctx)
        scheduleFriendlyReminder(ctx)
        com.ahmed.dawaya.notify.scheduleLowStockCheck(ctx)
        if (Prefs(ctx).autoUpdate) {
            val rel = Update.check(ctx, force = true)
            if (rel != null && launchPopup == null) {
                launchPopup = "update"
                updateRelease = rel
            }
        }
    }
    var downloading by remember { mutableStateOf<Int?>(null) }
    val scope = rememberCoroutineScope()
    // Low-stock top-up question on open (once per session per med; deferred if update popup won).
    var stockDismissed by remember { mutableStateOf(setOf<Long>()) }
    val lowMed = medItems.firstOrNull {
        !it.paused && (it.stockRemaining ?: 99.0) <= 3.0 && it.id !in stockDismissed }
    val showLowStock = lowMed != null && editing == null && !adding &&
        (launchPopup == null || launchPopup == "stock")
    if (showLowStock) {
        SideEffect { if (launchPopup == null) launchPopup = "stock" }
        var addText by remember(lowMed!!.id) { mutableStateOf("30") }
        AlertDialog(onDismissRequest = { stockDismissed = stockDismissed + lowMed.id },
            title = { Text(if (ar) "📦 مخزون ${lowMed.name} قرب يخلص"
                            else "📦 ${lowMed.name} is running low") },
            text = {
                Column {
                    Text(if (ar) "فاضل ${formatAmount(lowMed.stockRemaining ?: 0.0)} بس. جبت منه تاني؟ نزود المخزون؟"
                         else "Only ${formatAmount(lowMed.stockRemaining ?: 0.0)} left. Got more? Top up the stock?")
                    Spacer(Modifier.height(12.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf("10", "20", "30").forEach { q ->
                            FilterChip(selected = addText == q, onClick = { addText = q },
                                colors = chipColors(), label = { Text("+$q") })
                        }
                        OutlinedTextField(addText, { addText = it.filter { c -> c.isDigit() } },
                            Modifier.width(90.dp), singleLine = true,
                            shape = RoundedCornerShape(14.dp),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val add = addText.toDoubleOrNull() ?: 0.0
                    if (add > 0) scope.launch(Dispatchers.IO) {
                        dao.updateMed(MedicationEntity.of(lowMed.copy(
                            stockRemaining = (lowMed.stockRemaining ?: 0.0) + add)))
                    }
                    stockDismissed = stockDismissed + lowMed.id
                }) { Text(if (ar) "أيوه، زوّد" else "Yes, top up") }
            },
            dismissButton = {
                TextButton(onClick = { stockDismissed = stockDismissed + lowMed.id }) {
                    Text(if (ar) "لسه، فكرني بعدين" else "Not yet, remind me later") }
            })
    }
    if (downloading != null) {
        AlertDialog(onDismissRequest = { },
            title = { Text(if (ar) "بينزّل التحديث… ⬇" else "Downloading update… ⬇") },
            text = {
                Column {
                    LinearProgressIndicator(
                        progress = { (downloading ?: 0) / 100f },
                        modifier = Modifier.fillMaxWidth())
                    Spacer(Modifier.height(10.dp))
                    Text("${downloading ?: 0}%", fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary)
                    Text(if (ar) "استنى ثواني، وبعدها هيفتح التثبيت على طول"
                         else "A few seconds, then the installer opens", color = Color.Gray)
                }
            },
            confirmButton = { })
    }
    updateRelease?.let { rel ->
        AlertDialog(onDismissRequest = { updateRelease = null },
            title = { Text(if (ar) "في تحديث جديد 🎉" else "Update available 🎉") },
            text = { Text(if (ar) "نسخة دوايا ${rel.version} جاهزة. تنزلها وتثبتها فوق نسختك وبياناتك هتفضل زي ما هي."
                           else "Dawaya ${rel.version} is ready. Install it over your current version; your data stays.") },
            confirmButton = {
                TextButton(onClick = {
                    updateRelease = null
                    downloading = 0
                    scope.launch {
                        val ok = Update.downloadAndInstall(ctx, rel) { downloading = it }
                        downloading = null
                        if (!ok) ctx.startActivity(
                            Intent(Intent.ACTION_VIEW, Uri.parse(rel.downloadUrl)))
                    }
                }) { Text(if (ar) "نزّل التحديث" else "Download update") }
            },
            dismissButton = {
                TextButton(onClick = { updateRelease = null }) {
                    Text(if (ar) "بعدين" else "Later") }
            })
    }

    if (adding || editing != null) {
        BackHandler { adding = false; editing = null }
        MedEditor(ar, editing, onClose = { adding = false; editing = null })
        return
    }
    // Back from any tab returns to Today first; only Today exits the app.
    BackHandler(enabled = tab != 0) { tab = 0 }
    Scaffold(
        bottomBar = {
            NavigationBar {
                val tabs = if (senior) listOf(
                    Triple(0, "💊", if (ar) "النهاردة" else "Today"),
                    Triple(1, "📋", if (ar) "أدويتي" else "My meds"),
                    Triple(2, "👨‍👩‍👧", if (ar) "العائلة" else "Family"),
                    Triple(4, "⚙", if (ar) "الإعدادات" else "Settings")
                ) else listOf(
                    Triple(0, "💊", if (ar) "النهاردة" else "Today"),
                    Triple(1, "📋", if (ar) "أدويتي" else "My meds"),
                    Triple(2, "👨‍👩‍👧", if (ar) "العائلة" else "Family"),
                    Triple(3, "📈", if (ar) "السجل" else "Log"),
                    Triple(4, "⚙", if (ar) "الإعدادات" else "Settings")
                )
                tabs.forEach { (idx, icon, label) ->
                    NavigationBarItem(selected = tab == idx, onClick = { tab = idx },
                        icon = { Text(icon, fontSize = if (senior) 22.sp else 18.sp) },
                        label = { Text(label, maxLines = 1,
                            fontSize = if (senior) 14.sp else 12.sp,
                            fontWeight = if (senior) FontWeight.Bold else FontWeight.Normal) })
                }
            }
        },
        floatingActionButton = {
            if (tab <= 1) FloatingActionButton(onClick = { adding = true },
                containerColor = LocalTheme.current.primary, contentColor = Color.White) { Text("+", fontSize = 26.sp) }
        }
    ) { pad ->
        Box(Modifier.padding(pad)) {
            AnimatedContent(targetState = tab, label = "tab",
                transitionSpec = {
                    val dir = if (targetState > initialState) 1 else -1
                    (slideInHorizontally(tween(320)) { w -> dir * w / 6 } + fadeIn(tween(320)))
                        .togetherWith(
                            slideOutHorizontally(tween(320)) { w -> -dir * w / 6 } + fadeOut(tween(220)))
                }) { t ->
                when (t) {
                    0 -> TodayScreen(ar, medItems, logItems, now, onAdd = { adding = true })
                    1 -> MedsScreen(ar, medItems, onEdit = { editing = it }, onAdd = { adding = true })
                    2 -> FamilyScreen(ar, medItems, logItems, now)
                    3 -> LogScreen(ar, medItems, logItems, now)
                    else -> SettingsScreen(ar, onLang, dark, onDark, senior, onSenior, medItems, logItems, themeId, onTheme)
                }
            }
        }
    }
}

@Composable
private fun TodayScreen(ar: Boolean, meds: List<Medication>, logs: List<DoseLog>, now: Long, onAdd: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val senior = LocalSenior.current
    val zone = ZoneId.systemDefault()
    val today = LocalDate.now(zone)
    val doses = doseInstances(meds, logs, today, today, zone)
    val week = doseInstances(meds, logs, today.minusDays(6), today, zone)
    val adh = adherence(week, now)
    val next = doses.firstOrNull { !it.taken && !it.skipped && it.effectiveAt > now }
    val snoozeMin = Prefs(ctx).repeatMinutes.takeIf { it > 0 } ?: 15
    var zoomMed by remember { mutableStateOf<Medication?>(null) }
    zoomMed?.let { m ->
        MedPhotoZoomDialog(medName = m.name, medId = m.id, ar = ar, onDismiss = { zoomMed = null })
    }
    Column(Modifier.fillMaxSize().padding(16.dp)) {
        Text(if (ar) "جرعات النهاردة" else "Today's doses",
            fontSize = if (senior) 32.sp else 26.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
        Text(today.format(DateTimeFormatter.ofPattern("EEEE d MMMM",
            if (ar) Locale("ar") else Locale.ENGLISH)),
            fontSize = if (senior) 18.sp else 14.sp, color = Color.Gray)
        if (adh != null && !senior) {
            Spacer(Modifier.height(10.dp))
            Card(colors = CardDefaults.cardColors(containerColor = softSurface()),
                shape = RoundedCornerShape(16.dp)) {
                Row(Modifier.fillMaxWidth().padding(14.dp),
                    horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(if (ar) "التزامك الأسبوع ده" else "This week's adherence")
                    Text("${(adh * 100).toInt()}%", fontWeight = FontWeight.Bold,
                        fontSize = 20.sp, color = MaterialTheme.colorScheme.primary)
                }
            }
        }
        Spacer(Modifier.height(14.dp))
        if (meds.isEmpty()) {
            Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center) {
                Text("💊", fontSize = 52.sp)
                Spacer(Modifier.height(8.dp))
                Text(if (ar) "لسه مفيش أدوية" else "No medications yet", fontSize = if (senior) 24.sp else 20.sp,
                    fontWeight = FontWeight.Bold)
                Text(if (ar) "ضيف أول دوا وهنفكرك بكل جرعة في ميعادها"
                     else "Add your first medication and we'll remind you",
                    fontSize = if (senior) 17.sp else 14.sp, color = Color.Gray)
                Spacer(Modifier.height(16.dp))
                Button(onClick = onAdd, colors = ButtonDefaults.buttonColors(containerColor = LocalTheme.current.primary)) {
                    Text(if (ar) "ضيف أول دوا" else "Add first medication", fontSize = if (senior) 20.sp else 17.sp)
                }
            }
        } else if (doses.isEmpty()) {
            Text(if (ar) "مفيش جرعات النهاردة ✓" else "No doses today ✓",
                fontSize = if (senior) 22.sp else 18.sp, color = Color.Gray)
        } else {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(if (senior) 14.dp else 10.dp),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 96.dp)) {
                items(doses, key = { "${it.med.id}-${it.scheduledAt}" }) { dose ->
                    DoseCard(ar, dose, now, isNext = dose == next, snoozeMin = snoozeMin,
                        onPhotoClick = { zoomMed = dose.med },
                        onTaken = { scope.launch(Dispatchers.IO) { DoseActions.markTaken(ctx, dose) } },
                        onSnooze = { scope.launch(Dispatchers.IO) { DoseActions.snooze(ctx, dose, snoozeMin) } },
                        onSkip = { scope.launch(Dispatchers.IO) { DoseActions.markSkipped(ctx, dose) } },
                        onUndo = { scope.launch(Dispatchers.IO) { DoseActions.undoTaken(ctx, dose) } })
                }
            }
        }
    }
}

@Composable
private fun DoseCard(ar: Boolean, dose: DoseInstance, now: Long, isNext: Boolean, snoozeMin: Int,
                     onPhotoClick: () -> Unit,
                     onTaken: () -> Unit, onSnooze: () -> Unit, onSkip: () -> Unit, onUndo: () -> Unit) {
    val dark = LocalDark.current
    val senior = LocalSenior.current
    val missed = dose.isMissed(now)
    val bg = when {
        isNext -> amberSurface()
        missed -> if (dark) Color(0xFF2E1A1C) else Color(0xFFFDECEC)
        else -> MaterialTheme.colorScheme.surface
    }
    val food = foodLabel(dose.med.food, ar)
    val amountLine = "${formatAmount(dose.med.amount)} × ${formLabel(dose.med.form, ar)}" +
        if (food.isEmpty()) "" else "، $food"

    if (senior) {
        Card(colors = CardDefaults.cardColors(containerColor = bg),
            shape = RoundedCornerShape(24.dp),
            modifier = if (isNext) Modifier.border(2.dp, Amber, RoundedCornerShape(24.dp)) else Modifier) {
            Column(Modifier.fillMaxWidth().padding(18.dp)) {
                if (!dose.taken && !dose.skipped) {
                    if (isNext || missed) {
                        Box(Modifier.background(
                                if (missed) (if (dark) Color(0xFF4A251B) else Color(0xFFFCE4D6)) else Amber,
                                RoundedCornerShape(999.dp))
                            .padding(horizontal = 14.dp, vertical = 5.dp)) {
                            Text(
                                if (missed) (if (ar) "⚠ فاتت جرعة" else "⚠ Missed dose")
                                else (if (ar) "⏰ الجرعة الجاية" else "⏰ Next dose"),
                                color = if (missed) (if (dark) Color(0xFFFFB74D) else Color(0xFFB3261E)) else Color(0xFF092B44),
                                fontSize = 15.sp, fontWeight = FontWeight.Bold
                            )
                        }
                        Spacer(Modifier.height(12.dp))
                    }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        MedPhotoThumb(dose.med.id, size = 86.dp, corner = 20.dp, onClick = onPhotoClick)
                        if (com.ahmed.dawaya.data.MedPhotoStore.hasPhoto(LocalContext.current, dose.med.id)) {
                            Spacer(Modifier.width(14.dp))
                        }
                        Column(Modifier.weight(1f)) {
                            Text(dose.med.name, fontSize = 27.sp, fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurface)
                            Spacer(Modifier.height(4.dp))
                            Text(timeText(dose.effectiveAt, ar), fontSize = 21.sp,
                                fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                            Spacer(Modifier.height(2.dp))
                            Text(amountLine, fontSize = 17.sp, color = Color.Gray)
                        }
                    }
                    Spacer(Modifier.height(16.dp))
                    Button(onClick = onTaken, modifier = Modifier.fillMaxWidth().height(64.dp),
                        shape = RoundedCornerShape(999.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = LocalTheme.current.primary)) {
                        Text(if (ar) "✓  أخدتها" else "✓  Taken", fontSize = 22.sp, fontWeight = FontWeight.Bold)
                    }
                    Spacer(Modifier.height(10.dp))
                    OutlinedButton(onClick = onSnooze, modifier = Modifier.fillMaxWidth().height(52.dp),
                        shape = RoundedCornerShape(999.dp)) {
                        Text(if (ar) "⏰ أجّلها $snoozeMin دقيقة" else "⏰ Snooze $snoozeMin min",
                            fontSize = 17.sp, fontWeight = FontWeight.Bold)
                    }
                    if (missed) {
                        Spacer(Modifier.height(4.dp))
                        TextButton(onClick = onSkip, modifier = Modifier.align(Alignment.CenterHorizontally)) {
                            Text(if (ar) "تخطي الجرعة" else "Skip dose", fontSize = 16.sp, color = Color.Gray)
                        }
                    }
                } else {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        MedPhotoThumb(dose.med.id, size = 50.dp, corner = 14.dp, onClick = onPhotoClick)
                        if (com.ahmed.dawaya.data.MedPhotoStore.hasPhoto(LocalContext.current, dose.med.id)) {
                            Spacer(Modifier.width(12.dp))
                        }
                        Column(Modifier.weight(1f)) {
                            Text(dose.med.name, fontSize = 21.sp, fontWeight = FontWeight.Bold, color = Color.Gray)
                            Text(timeText(dose.effectiveAt, ar), fontSize = 16.sp, color = Color.Gray)
                        }
                        Box(Modifier.background(
                                if (dose.taken) (if (dark) Color(0xFF173A2F) else Color(0xFFD6F2E7))
                                else (if (dark) Color(0xFF2B2F33) else Color(0xFFECEFF1)),
                                RoundedCornerShape(999.dp))
                            .padding(horizontal = 14.dp, vertical = 6.dp)) {
                            Text(
                                if (dose.taken) (if (ar) "اتاخدت ✓" else "Taken ✓")
                                else (if (ar) "اتخطت" else "Skipped"),
                                color = if (dose.taken) (if (dark) Color(0xFF6EE7B7) else Color(0xFF1E6F56)) else Color.Gray,
                                fontSize = 15.sp, fontWeight = FontWeight.Bold
                            )
                        }
                    }
                    TextButton(onClick = onUndo) {
                        Text(if (ar) "↩ تراجع" else "↩ Undo",
                            color = if (dark) Color(0xFFF28B82) else Color(0xFFD32F2F),
                            fontWeight = FontWeight.Bold, fontSize = 17.sp)
                    }
                }
            }
        }
        return
    }

    Card(colors = CardDefaults.cardColors(containerColor = bg),
        shape = RoundedCornerShape(18.dp),
        modifier = if (isNext) Modifier.border(1.5.dp, Amber, RoundedCornerShape(18.dp)) else Modifier) {
        Column(Modifier.fillMaxWidth().padding(14.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                MedPhotoThumb(dose.med.id, size = 50.dp, corner = 13.dp, onClick = onPhotoClick)
                if (com.ahmed.dawaya.data.MedPhotoStore.hasPhoto(LocalContext.current, dose.med.id)) {
                    Spacer(Modifier.width(10.dp))
                }
                Column(Modifier.weight(1f)) {
                    Text(dose.med.name, fontSize = 19.sp, fontWeight = FontWeight.Bold,
                        color = if (dose.taken) Color.Gray else MaterialTheme.colorScheme.onSurface)
                    Text(amountLine, color = Color.Gray)
                }
                Spacer(Modifier.width(8.dp))
                Column(horizontalAlignment = Alignment.End) {
                    Text(timeText(dose.effectiveAt, ar), fontSize = 18.sp,
                        fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                    when {
                        dose.taken -> Text(if (ar) "اتاخدت ✓" else "Taken ✓", color = MaterialTheme.colorScheme.primary)
                        dose.skipped -> Text(if (ar) "اتخطت" else "Skipped", color = Color.Gray)
                        isNext -> Text(if (ar) "الجرعة الجاية" else "Next dose",
                            color = if (dark) Amber else Color(0xFF9A6200), fontWeight = FontWeight.Bold)
                        missed -> Text(if (ar) "فاتت" else "Missed",
                            color = if (dark) Color(0xFFF28B82) else Color(0xFFB3261E),
                            fontWeight = FontWeight.Bold)
                    }
                }
            }
            if (!dose.taken && !dose.skipped) {
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(onClick = onTaken, modifier = Modifier.weight(1f).height(50.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = LocalTheme.current.primary)) {
                        Text(if (ar) "أخدتها" else "Taken", fontSize = 17.sp)
                    }
                    OutlinedButton(onClick = onSnooze, modifier = Modifier.weight(1f).height(50.dp)) {
                        Text(if (ar) "أجلها ${snoozeMin}د" else "Snooze ${snoozeMin}m", fontSize = 16.sp, maxLines = 1)
                    }
                    if (missed) OutlinedButton(onClick = onSkip, modifier = Modifier.height(50.dp)) {
                        Text(if (ar) "تخطي" else "Skip")
                    }
                }
            } else {
                TextButton(onClick = onUndo) {
                    Text(if (ar) "↩ تراجع" else "↩ Undo",
                        color = if (dark) Color(0xFFF28B82) else Color(0xFFD32F2F), fontWeight = FontWeight.Bold, fontSize = 16.sp)
                }
            }
        }
    }
}

@Composable
private fun MedsScreen(ar: Boolean, meds: List<Medication>, onEdit: (Medication) -> Unit, onAdd: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val dark = LocalDark.current
    val senior = LocalSenior.current
    var toDelete by remember { mutableStateOf<Medication?>(null) }
    var zoomMed by remember { mutableStateOf<Medication?>(null) }
    zoomMed?.let { m ->
        MedPhotoZoomDialog(medName = m.name, medId = m.id, ar = ar, onDismiss = { zoomMed = null })
    }
    toDelete?.let { med ->
        AlertDialog(onDismissRequest = { toDelete = null },
            title = { Text(if (ar) "تمسح «${med.name}» نهائيًا؟" else "Delete ${med.name}?") },
            text = { Text(if (ar) "هيتمسح الدوا وسجل جرعاته وتنبيهاته، ومفيش تراجع"
                           else "The medication, its history and reminders will be deleted") },
            confirmButton = {
                TextButton(onClick = {
                    scope.launch(Dispatchers.IO) {
                        val dao = DawayaDb.get(ctx).dao()
                        dao.deleteLogsOfMed(med.id); dao.deleteMed(med.id)
                        com.ahmed.dawaya.data.MedPhotoStore.delete(ctx, med.id)
                        Notify.cancelFor(ctx, med.id)
                        Notify.rescheduleAll(ctx)
                        DawayaWidget.refresh(ctx)
                    }
                    toDelete = null
                }) { Text(if (ar) "حذف" else "Delete",
                        color = if (dark) Color(0xFFF28B82) else Color(0xFFB3261E),
                        fontWeight = FontWeight.Bold) }
            },
            dismissButton = {
                TextButton(onClick = { toDelete = null }) {
                    Text(if (ar) "إلغاء" else "Cancel") }
            })
    }
    Column(Modifier.fillMaxSize().padding(16.dp)) {
        Text(if (ar) "أدويتي" else "My medications", fontSize = if (senior) 32.sp else 26.sp,
            fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.height(12.dp))
        if (meds.isEmpty()) {
            Text(if (ar) "مفيش أدوية لسه، دوس + وضيف أول دوا" else "No medications yet — tap +",
                fontSize = if (senior) 18.sp else 15.sp, color = Color.Gray)
        }
        LazyColumn(verticalArrangement = Arrangement.spacedBy(if (senior) 12.dp else 10.dp),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 96.dp)) {
            items(meds, key = { it.id }) { med ->
                Card(shape = RoundedCornerShape(18.dp),
                    modifier = Modifier.clickable { onEdit(med) }) {
                    Row(Modifier.fillMaxWidth().padding(if (senior) 16.dp else 14.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                    MedPhotoThumb(med.id, size = if (senior) 60.dp else 48.dp, corner = 14.dp,
                        onClick = { zoomMed = med })
                    if (com.ahmed.dawaya.data.MedPhotoStore.hasPhoto(ctx, med.id)) {
                        Spacer(Modifier.width(12.dp))
                    }
                    Column(Modifier.weight(1f)) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text(med.name, fontSize = if (senior) 23.sp else 19.sp, fontWeight = FontWeight.Bold)
                            if (med.paused) Text(if (ar) "موقوف مؤقتًا" else "Paused",
                                color = if (dark) Amber else Color(0xFF9A6200), fontWeight = FontWeight.Bold)
                        }
                        val schedule = if (med.scheduleType == ScheduleType.TIMES)
                            med.timesMinutes.sorted().joinToString(" · ") { minuteText(it, ar) }
                        else if (ar) "كل ${med.intervalHours} ساعات من ${minuteText(med.intervalStartMinute, ar)}"
                        else "every ${med.intervalHours}h from ${minuteText(med.intervalStartMinute, ar)}"
                        Text("${formatAmount(med.amount)} × ${formLabel(med.form, ar)} — $schedule",
                            fontSize = if (senior) 16.sp else 14.sp, color = Color.Gray)
                        stockDaysDisplay(med)?.let { days ->
                            Text(if (ar) "المتبقي يكفي حوالي $days يوم" else "Stock lasts ~$days days",
                                fontSize = if (senior) 15.sp else 14.sp,
                                color = if (stockWarning(med)) (if (dark) Color(0xFFF28B82) else Color(0xFFB3261E)) else Color.Gray,
                                fontWeight = if (stockWarning(med)) FontWeight.Bold else FontWeight.Normal)
                        }
                    }
                    Spacer(Modifier.width(10.dp))
                    // Small red round delete tab (option A)
                    Box(Modifier.size(44.dp)
                            .background(Color(0xFFD32F2F), CircleShape)
                            .clickable { toDelete = med },
                        contentAlignment = Alignment.Center) {
                        Text("🗑", fontSize = 19.sp, color = Color.White)
                    }
                    }
                }
            }
        }
    }
}

@Composable
private fun LogScreen(ar: Boolean, meds: List<Medication>, logs: List<DoseLog>, now: Long) {
    val dark = LocalDark.current
    val zone = ZoneId.systemDefault()
    val today = LocalDate.now(zone)
    val week = doseInstances(meds, logs, today.minusDays(6), today, zone)
    val adh = adherence(week, now)
    val dueWeek = week.filter { it.effectiveAt <= now }
    val takenWeek = dueWeek.count { it.taken }
    val streak = adherenceStreak(meds, logs, today, now, zone)
    Column(Modifier.fillMaxSize().padding(16.dp).verticalScroll(rememberScrollState())) {
        Text(if (ar) "سجل الالتزام" else "Adherence log", fontSize = 26.sp,
            fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
        Text(if (ar) "آخر 7 أيام" else "Last 7 days", color = Color.Gray)
        Spacer(Modifier.height(14.dp))
        // Hero card: ring + encouragement + streak
        Card(colors = CardDefaults.cardColors(containerColor = softSurface()),
            shape = RoundedCornerShape(22.dp)) {
            Row(Modifier.fillMaxWidth().padding(18.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(104.dp), contentAlignment = Alignment.Center) {
                    val ringColor = MaterialTheme.colorScheme.primary
                    val trackColor = ringColor.copy(alpha = if (dark) 0.25f else 0.18f)
                    Canvas(Modifier.fillMaxSize()) {
                        drawArc(trackColor, -90f, 360f, false,
                            style = androidx.compose.ui.graphics.drawscope.Stroke(26f))
                        drawArc(ringColor, -90f, ((adh ?: 0.0) * 360).toFloat(), false,
                            style = androidx.compose.ui.graphics.drawscope.Stroke(
                                26f, cap = androidx.compose.ui.graphics.StrokeCap.Round))
                    }
                    Text(if (adh == null) "—" else "${(adh * 100).toInt()}%",
                        fontSize = 24.sp, fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary)
                }
                Spacer(Modifier.width(18.dp))
                Column(Modifier.weight(1f)) {
                    Text(when {
                        adh == null -> if (ar) "لسه بنبدأ 🌱" else "Just getting started 🌱"
                        adh >= 0.9 -> if (ar) "برافو عليك! 🎉" else "Great job! 🎉"
                        adh >= 0.7 -> if (ar) "قربت تكملها 💪" else "Almost there 💪"
                        else -> if (ar) "خطوة خطوة وهتظبط 🌿" else "One step at a time 🌿"
                    }, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(4.dp))
                    Text(if (ar) "أخدت $takenWeek من ${dueWeek.size} جرعة الأسبوع ده"
                         else "$takenWeek of ${dueWeek.size} doses taken this week",
                        color = Color.Gray)
                    if (streak > 0) {
                        Spacer(Modifier.height(10.dp))
                        Box(Modifier.background(
                                if (dark) MaterialTheme.colorScheme.surface.copy(alpha = 0.85f)
                                else Color.White.copy(alpha = 0.75f),
                                RoundedCornerShape(999.dp))
                            .padding(horizontal = 14.dp, vertical = 6.dp)) {
                            Text(if (ar) "🔥 سلسلة $streak يوم" else "🔥 $streak-day streak",
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.primary)
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(20.dp))
        Text(if (ar) "الأسبوع ده" else "This week", fontSize = 19.sp,
            fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.height(12.dp))
        // 7-day bars
        Row(Modifier.fillMaxWidth().height(170.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.Bottom) {
            for (offset in 6 downTo 0) {
                val date = today.minusDays(offset.toLong())
                val due = doseInstances(meds, logs, date, date, zone)
                    .filter { it.effectiveAt <= now }
                val pct = if (due.isEmpty()) null
                          else due.count { it.taken }.toDouble() / due.size
                val barColor = when {
                    pct == null -> if (dark) Color(0xFF2A3B46) else Color(0xFFE3DDD5)
                    pct >= 0.999 -> Color(0xFF2E8B6E)
                    pct >= 0.7 -> LocalTheme.current.bright
                    else -> if (dark) Color(0xFFE57373) else Color(0xFFD32F2F)
                }
                Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Bottom) {
                    Text(if (pct == null) "—" else "${(pct * 100).toInt()}%",
                        fontSize = 13.sp, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(6.dp))
                    Box(Modifier.fillMaxWidth()
                        .height((14 + (pct ?: 0.0) * 96).dp)
                        .background(barColor, RoundedCornerShape(10.dp)))
                    Spacer(Modifier.height(6.dp))
                    Text(date.format(DateTimeFormatter.ofPattern("EEE",
                        if (ar) Locale("ar") else Locale.ENGLISH)),
                        fontSize = 13.sp, color = Color.Gray, maxLines = 1)
                }
            }
        }
        Spacer(Modifier.height(20.dp))
        Text(if (ar) "حسب الدوا" else "By medication", fontSize = 19.sp,
            fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.height(10.dp))
        meds.forEach { med ->
            val due = dueWeek.filter { it.med.id == med.id }
            val pct = if (due.isEmpty()) null
                      else due.count { it.taken }.toDouble() / due.size
            val barColor = when {
                pct == null -> if (dark) Color(0xFF566B78) else Color(0xFFE3DDD5)
                pct >= 0.999 -> Color(0xFF2E8B6E)
                pct >= 0.7 -> LocalTheme.current.bright
                else -> if (dark) Color(0xFFE57373) else Color(0xFFD32F2F)
            }
            Row(Modifier.fillMaxWidth().padding(vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Text(med.name, Modifier.width(110.dp), maxLines = 1)
                Box(Modifier.weight(1f).height(14.dp)
                    .background(if (dark) Color(0xFF233440) else Color(0xFFEEE8E1), RoundedCornerShape(999.dp))) {
                    if (pct != null && pct > 0)
                        Box(Modifier.fillMaxWidth(pct.toFloat()).height(14.dp)
                            .background(barColor, RoundedCornerShape(999.dp)))
                }
                Spacer(Modifier.width(10.dp))
                Text(if (pct == null) "—" else "${(pct * 100).toInt()}%",
                    fontWeight = FontWeight.Bold, color = barColor)
            }
        }
        val warnings = meds.filter { stockWarning(it) }
        if (warnings.isNotEmpty()) {
            Spacer(Modifier.height(16.dp))
            warnings.forEach { med ->
                Card(colors = CardDefaults.cardColors(containerColor = amberSurface()),
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
                    Text("⚠ " + (if (ar)
                        "${med.name} هيخلص بعد حوالي ${stockDaysDisplay(med)} يوم، جدد الروشتة"
                        else "${med.name} runs out in ~${stockDaysDisplay(med)} days"),
                        Modifier.padding(14.dp), fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun MedEditor(ar: Boolean, existing: Medication?, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf(existing?.name ?: "") }
    var form by remember { mutableStateOf(existing?.form ?: DoseForm.TABLET) }
    var amountText by remember { mutableStateOf(formatAmount(existing?.amount ?: 1.0)) }
    var scheduleType by remember { mutableStateOf(existing?.scheduleType ?: ScheduleType.TIMES) }
    var times by remember { mutableStateOf(existing?.timesMinutes ?: listOf(8 * 60)) }
    var intervalHours by remember { mutableIntStateOf(existing?.intervalHours ?: 8) }
    var intervalStart by remember { mutableIntStateOf(existing?.intervalStartMinute ?: 6 * 60) }
    var daysMask by remember { mutableIntStateOf(existing?.daysMask ?: 0) }
    var food by remember { mutableStateOf(existing?.food ?: FoodRelation.NONE) }
    var courseText by remember { mutableStateOf(
        if ((existing?.courseDays ?: 0) > 0) existing!!.courseDays.toString() else "") }
    var stockText by remember { mutableStateOf(
        existing?.stockRemaining?.let { formatAmount(it) } ?: "") }
    var note by remember { mutableStateOf(existing?.note ?: "") }
    var paused by remember { mutableStateOf(existing?.paused ?: false) }
    var pickingTimeFor by remember { mutableStateOf<Int?>(null) } // index, -1 = interval start, -2 = add
    var confirmDelete by remember { mutableStateOf(false) }
    var openSection by remember { mutableStateOf(if (existing == null) "med" else "") }
    var photoDraftFile by remember { mutableStateOf<File?>(null) }
    var photoRemoved by remember { mutableStateOf(false) }
    var pendingCamFile by remember { mutableStateOf<File?>(null) }
    val hasExistingPhoto = remember(existing?.id) {
        existing != null && com.ahmed.dawaya.data.MedPhotoStore.hasPhoto(ctx, existing.id)
    }
    val hasActivePhoto = !photoRemoved && (photoDraftFile != null || hasExistingPhoto)

    val galleryLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val file = withContext(Dispatchers.IO) {
                com.ahmed.dawaya.data.MedPhotoStore.compressUriToTemp(ctx, uri)
            }
            if (file != null) {
                photoDraftFile = file
                photoRemoved = false
            }
        }
    }
    val cameraLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.TakePicture()
    ) { ok: Boolean ->
        val raw = pendingCamFile
        pendingCamFile = null
        if (!ok || raw == null || !raw.exists()) return@rememberLauncherForActivityResult
        scope.launch {
            val file = withContext(Dispatchers.IO) {
                val uri = FileProvider.getUriForFile(ctx, "com.ahmed.dawaya.files", raw)
                val out = com.ahmed.dawaya.data.MedPhotoStore.compressUriToTemp(ctx, uri)
                runCatching { raw.delete() }
                out
            }
            if (file != null) {
                photoDraftFile = file
                photoRemoved = false
            }
        }
    }

    if (pickingTimeFor != null) {
        val initial = when (pickingTimeFor) {
            -1 -> intervalStart; -2 -> 12 * 60; else -> times.getOrElse(pickingTimeFor!!) { 8 * 60 }
        }
        val state = rememberTimePickerState(initial / 60, initial % 60, is24Hour = false)
        AlertDialog(onDismissRequest = { pickingTimeFor = null },
            confirmButton = {
                TextButton(onClick = {
                    val minute = state.hour * 60 + state.minute
                    when (pickingTimeFor) {
                        -1 -> intervalStart = minute
                        -2 -> times = (times + minute).distinct().sorted()
                        else -> times = times.mapIndexed { i, t -> if (i == pickingTimeFor) minute else t }
                            .distinct().sorted()
                    }
                    pickingTimeFor = null
                }) { Text(if (ar) "تمام" else "OK") }
            },
            dismissButton = {
                TextButton(onClick = { pickingTimeFor = null }) {
                    Text(if (ar) "إلغاء" else "Cancel") }
            },
            text = { TimePicker(state) })
    }
    if (confirmDelete && existing != null) {
        AlertDialog(onDismissRequest = { confirmDelete = false },
            title = { Text(if (ar) "حذف ${existing.name}؟" else "Delete ${existing.name}?") },
            text = { Text(if (ar) "هيتمسح الدوا وسجل جرعاته نهائيًا"
                           else "The medication and its dose history will be deleted") },
            confirmButton = {
                TextButton(onClick = {
                    scope.launch(Dispatchers.IO) {
                        val dao = DawayaDb.get(ctx).dao()
                        dao.deleteLogsOfMed(existing.id); dao.deleteMed(existing.id)
                        com.ahmed.dawaya.data.MedPhotoStore.delete(ctx, existing.id)
                        Notify.cancelFor(ctx, existing.id)
                        Notify.rescheduleAll(ctx)
                    }
                    onClose()
                }) { Text(if (ar) "احذف" else "Delete",
                        color = if (LocalDark.current) Color(0xFFF28B82) else Color(0xFFB3261E)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = false }) {
                    Text(if (ar) "إلغاء" else "Cancel") }
            })
    }

    Column(Modifier.fillMaxSize().padding(16.dp).verticalScroll(rememberScrollState())) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically) {
            Text(if (existing == null) (if (ar) "إضافة دوا" else "Add medication")
                 else (if (ar) "تعديل دوا" else "Edit medication"),
                fontSize = 26.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
            TextButton(onClick = onClose) { Text(if (ar) "إلغاء" else "Cancel") }
        }
        Text(if (ar) "خطوات بسيطة وخلاص" else "Simple steps, that's it", color = Color.Gray)
        Spacer(Modifier.height(14.dp))
        Card(shape = RoundedCornerShape(20.dp), modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = LocalTheme.current.primary)) {
            Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                if (hasActivePhoto) {
                    MedPhotoThumb(
                        medId = existing?.id ?: 0L,
                        size = 52.dp,
                        corner = 14.dp,
                        draftFile = photoDraftFile,
                        removed = photoRemoved
                    )
                    Spacer(Modifier.width(12.dp))
                }
                Column(Modifier.weight(1f)) {
                    Text("💊 " + name.ifBlank { if (ar) "اسم الدوا" else "Medication" },
                        color = Color.White, fontWeight = FontWeight.Bold, fontSize = 20.sp)
                    Text(listOf(
                        formLabel(form, ar),
                        if (scheduleType == ScheduleType.TIMES)
                            times.joinToString(" · ") { minuteText(it, ar) }
                        else if (ar) "كل $intervalHours ساعات" else "Every ${intervalHours}h",
                        if (food == FoodRelation.NONE) (if (ar) "من غير شرط" else "No condition")
                        else foodLabel(food, ar),
                        if (courseText.isBlank()) (if (ar) "مستمر" else "Continuous")
                        else (if (ar) "كورس $courseText يوم" else "$courseText-day course")
                    ).joinToString(" · "), color = Color.White.copy(alpha = 0.85f))
                }
            }
        }

        SectionCard("💊", if (ar) "الدوا وصورة العلبة" else "Medication & photo",
            name.ifBlank { if (ar) "لسه مفيش اسم" else "No name yet" } + " · " + formLabel(form, ar) +
                if (hasActivePhoto) (if (ar) " · 📷" else " · 📷") else "",
            openSection == "med", { openSection = if (openSection == "med") "" else "med" }) {
        OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(),
            placeholder = { Text(if (ar) "مثال: دوا الضغط" else "e.g. Blood pressure med") },
            singleLine = true, shape = RoundedCornerShape(14.dp))

        Spacer(Modifier.height(12.dp))
        Card(
            colors = CardDefaults.cardColors(containerColor = softSurface()),
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                if (hasActivePhoto) {
                    MedPhotoThumb(
                        medId = existing?.id ?: 0L,
                        size = 64.dp,
                        corner = 14.dp,
                        draftFile = photoDraftFile,
                        removed = photoRemoved
                    )
                    Spacer(Modifier.width(12.dp))
                }
                Column(Modifier.weight(1f)) {
                    Text(
                        if (ar) "📷 صورة العلبة أو الشريط (اختياري)" else "📷 Box or strip photo (optional)",
                        fontWeight = FontWeight.Bold,
                        fontSize = 14.sp,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        if (ar) "تتحفظ على موبايلك بس — أوفلاين 100%" else "Stored on your phone only — 100% offline",
                        fontSize = 12.sp,
                        color = Color.Gray
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = {
                                runCatching {
                                    val (f, uri) = com.ahmed.dawaya.data.MedPhotoStore.createCameraCaptureTarget(ctx)
                                    pendingCamFile = f
                                    cameraLauncher.launch(uri)
                                }
                            },
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = LocalTheme.current.primary)
                        ) {
                            Text(if (ar) "📷 تصوير" else "📷 Camera", fontSize = 13.sp)
                        }
                        OutlinedButton(
                            onClick = { runCatching { galleryLauncher.launch("image/*") } },
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                        ) {
                            Text(if (ar) "🖼️ المعرض" else "🖼️ Gallery", fontSize = 13.sp)
                        }
                        if (hasActivePhoto) {
                            TextButton(
                                onClick = { photoDraftFile = null; photoRemoved = true },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp)
                            ) {
                                Text(
                                    if (ar) "حذف" else "Remove",
                                    fontSize = 13.sp,
                                    color = if (LocalDark.current) Color(0xFFF28B82) else Color(0xFFB3261E)
                                )
                            }
                        }
                    }
                }
            }
        }

            Spacer(Modifier.height(10.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            DoseForm.entries.forEach { f ->
                FilterChip(selected = form == f, onClick = { form = f }, colors = chipColors(),
                    label = { Text(formLabel(f, ar)) })
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(if (ar) "العدد في الجرعة:" else "Amount per dose:")
            Spacer(Modifier.width(10.dp))
            OutlinedTextField(amountText, { amountText = it }, Modifier.width(110.dp),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                singleLine = true, shape = RoundedCornerShape(14.dp))
        }

        }
        SectionCard("⏰", if (ar) "المواعيد" else "Schedule",
            if (scheduleType == ScheduleType.TIMES) times.joinToString(" · ") { minuteText(it, ar) }
            else if (ar) "كل $intervalHours ساعات" else "Every ${intervalHours}h",
            openSection == "time", { openSection = if (openSection == "time") "" else "time" }) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = scheduleType == ScheduleType.TIMES,
                onClick = { scheduleType = ScheduleType.TIMES }, colors = chipColors(),
                label = { Text(if (ar) "مواعيد ثابتة" else "Fixed times") })
            FilterChip(selected = scheduleType == ScheduleType.INTERVAL,
                onClick = { scheduleType = ScheduleType.INTERVAL }, colors = chipColors(),
                label = { Text(if (ar) "كل كام ساعة" else "Every N hours") })
        }
        if (scheduleType == ScheduleType.TIMES) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(1, 2, 3).forEach { count ->
                    FilterChip(selected = times.size == count, onClick = {
                        times = when (count) {
                            1 -> listOf(8 * 60); 2 -> listOf(8 * 60, 20 * 60)
                            else -> listOf(8 * 60, 14 * 60, 22 * 60)
                        }
                    }, colors = chipColors(), label = { Text(when (count) {
                        1 -> if (ar) "مرة" else "Once"
                        2 -> if (ar) "مرتين" else "Twice"
                        else -> if (ar) "٣ مرات" else "3 times" }) })
                }
            }
            times.forEachIndexed { i, minute ->
                Row(Modifier.fillMaxWidth().padding(vertical = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically) {
                    OutlinedButton(onClick = { pickingTimeFor = i }) {
                        Text("🕐 ${minuteText(minute, ar)}", fontSize = 17.sp)
                    }
                    if (times.size > 1) TextButton(onClick = {
                        times = times.filterIndexed { j, _ -> j != i }
                    }) { Text(if (ar) "شيل" else "Remove",
                            color = if (LocalDark.current) Color(0xFFF28B82) else Color(0xFFB3261E)) }
                }
            }
            TextButton(onClick = { pickingTimeFor = -2 }) {
                Text(if (ar) "+ ضيف ميعاد" else "+ Add a time")
            }
        } else {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(4, 6, 8, 12, 24).forEach { h ->
                    FilterChip(selected = intervalHours == h, onClick = { intervalHours = h }, colors = chipColors(),
                        label = { Text(if (ar) "كل $h ساعات" else "Every ${h}h") })
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(if (ar) "أول جرعة:" else "First dose:")
                Spacer(Modifier.width(10.dp))
                OutlinedButton(onClick = { pickingTimeFor = -1 }) {
                    Text("🕐 ${minuteText(intervalStart, ar)}", fontSize = 17.sp)
                }
            }
        }

            Spacer(Modifier.height(12.dp))
            Text(if (ar) "أيام الأسبوع" else "Days of week", fontWeight = FontWeight.Bold)
        val dayNames = if (ar) listOf("اتنين", "تلات", "أربع", "خميس", "جمعة", "سبت", "أحد")
                       else listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FilterChip(selected = daysMask == 0, onClick = { daysMask = 0 }, colors = chipColors(),
                label = { Text(if (ar) "كل يوم" else "Every day") })
            dayNames.forEachIndexed { i, label ->
                val bit = 1 shl i
                FilterChip(selected = daysMask != 0 && daysMask and bit != 0, onClick = {
                    daysMask = if (daysMask == 0) bit else daysMask xor bit
                }, colors = chipColors(), label = { Text(label) })
            }
        }

        }
        SectionCard("📌", if (ar) "الشرط" else "Condition",
            if (food == FoodRelation.NONE) (if (ar) "من غير شرط" else "No condition") else foodLabel(food, ar),
            openSection == "cond", { openSection = if (openSection == "cond") "" else "cond" }) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(FoodRelation.BEFORE_FOOD, FoodRelation.AFTER_FOOD,
                   FoodRelation.BEDTIME, FoodRelation.NONE).forEach { f ->
                FilterChip(selected = food == f, onClick = { food = f }, colors = chipColors(),
                    label = { Text(if (f == FoodRelation.NONE)
                        (if (ar) "من غير شرط" else "No condition") else foodLabel(f, ar)) })
            }
        }

        }
        SectionCard("📅", if (ar) "مدة العلاج" else "Duration",
            if (courseText.isBlank()) (if (ar) "مستمر" else "Continuous")
            else (if (ar) "كورس $courseText يوم" else "$courseText-day course"),
            openSection == "dur", { openSection = if (openSection == "dur") "" else "dur" }) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            FilterChip(selected = courseText.isEmpty(), onClick = { courseText = "" }, colors = chipColors(),
                label = { Text(if (ar) "مستمر" else "Continuous") })
            Spacer(Modifier.width(10.dp))
            OutlinedTextField(courseText, { courseText = it.filter { c -> c.isDigit() } },
                Modifier.width(110.dp), singleLine = true, shape = RoundedCornerShape(14.dp),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                placeholder = { Text(if (ar) "أيام" else "days") })
            Spacer(Modifier.width(8.dp))
            Text(if (ar) "يوم (كورس)" else "day course", color = Color.Gray)
        }

        }
        SectionCard("📦", if (ar) "المخزون والملحوظة" else "Stock & note",
            if (stockText.isBlank()) (if (ar) "اختياري" else "Optional")
            else (if (ar) "المخزون $stockText" else "Stock $stockText"),
            openSection == "opt", { openSection = if (openSection == "opt") "" else "opt" }) {
            Text(if (ar) "الأقراص اللي عندك" else "Stock on hand", fontWeight = FontWeight.Bold)
        OutlinedTextField(stockText, { stockText = it }, Modifier.fillMaxWidth(),
            singleLine = true, shape = RoundedCornerShape(14.dp),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            placeholder = { Text(if (ar) "هننبهك قبل ما تخلص" else "We'll warn you before it runs out") })

            Spacer(Modifier.height(10.dp))
            Text(if (ar) "ملحوظة" else "Note", fontWeight = FontWeight.Bold)
        OutlinedTextField(note, { note = it }, Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(14.dp))

        }
        if (existing != null) {
            Row(Modifier.fillMaxWidth().padding(top = 14.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically) {
                Text(if (ar) "إيقاف مؤقت" else "Pause reminders")
                Switch(checked = paused, onCheckedChange = { paused = it })
            }
        }
        Spacer(Modifier.height(22.dp))
        Button(onClick = {
            val med = Medication(
                id = existing?.id ?: 0, name = name.trim(), form = form,
                amount = amountText.toDoubleOrNull()?.coerceIn(0.25, 100.0) ?: 1.0,
                scheduleType = scheduleType, timesMinutes = times.ifEmpty { listOf(480) },
                intervalHours = intervalHours, intervalStartMinute = intervalStart,
                daysMask = daysMask, food = food,
                startEpochDay = existing?.startEpochDay ?: LocalDate.now().toEpochDay(),
                courseDays = courseText.toIntOrNull()?.coerceIn(0, 3650) ?: 0,
                stockRemaining = stockText.toDoubleOrNull()?.takeIf { it >= 0 },
                note = note.trim(), paused = paused,
                createdAt = existing?.createdAt ?: System.currentTimeMillis())
            val draftToSave = photoDraftFile
            val shouldRemovePhoto = photoRemoved
            scope.launch(Dispatchers.IO) {
                val dao = DawayaDb.get(ctx).dao()
                val insertedId = dao.upsertMed(MedicationEntity.of(med))
                val finalId = if (med.id > 0L) med.id else insertedId
                if (shouldRemovePhoto) {
                    com.ahmed.dawaya.data.MedPhotoStore.delete(ctx, finalId)
                } else if (draftToSave != null) {
                    com.ahmed.dawaya.data.MedPhotoStore.saveFromFile(ctx, finalId, draftToSave)
                }
                Notify.rescheduleAll(ctx)
            }
            onClose()
        }, enabled = name.isNotBlank(), modifier = Modifier.fillMaxWidth().height(56.dp),
            colors = ButtonDefaults.buttonColors(containerColor = LocalTheme.current.primary),
            shape = RoundedCornerShape(16.dp)) {
            Text(if (ar) "حفظ الدوا" else "Save medication", fontSize = 18.sp)
        }
        if (existing != null) {
            Spacer(Modifier.height(10.dp))
            OutlinedButton(onClick = { confirmDelete = true },
                modifier = Modifier.fillMaxWidth().height(50.dp)) {
                Text(if (ar) "حذف الدوا" else "Delete medication",
                    color = if (LocalDark.current) Color(0xFFF28B82) else Color(0xFFB3261E))
            }
        }
        Spacer(Modifier.height(30.dp))
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun chipColors() = FilterChipDefaults.filterChipColors(
    selectedContainerColor = softSurface(), selectedLabelColor = MaterialTheme.colorScheme.primary)

@Composable
private fun SectionCard(icon: String, title: String, summary: String,
                        open: Boolean, onToggle: () -> Unit,
                        content: @Composable () -> Unit) {
    Card(shape = RoundedCornerShape(22.dp),
        modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = if (open) androidx.compose.foundation.BorderStroke(1.5.dp, LocalTheme.current.bright) else null) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) {
            Row(Modifier.fillMaxWidth().clickable { onToggle() },
                verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(46.dp).background(softSurface(), RoundedCornerShape(15.dp)),
                    contentAlignment = Alignment.Center) { Text(icon, fontSize = 22.sp) }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(title, fontWeight = FontWeight.Bold, fontSize = 17.sp)
                    Text(summary, color = Color.Gray, fontSize = 14.sp, maxLines = 1)
                }
                Text(if (open) "−" else "+", fontSize = 26.sp,
                    color = LocalTheme.current.bright, fontWeight = FontWeight.Bold)
            }
            androidx.compose.animation.AnimatedVisibility(open) {
                Column(Modifier.padding(top = 14.dp)) { content() }
            }
        }
    }
}

@Composable
private fun Label(text: String) {
    Spacer(Modifier.height(18.dp))
    Text(text, fontWeight = FontWeight.Bold, fontSize = 17.sp, color = MaterialTheme.colorScheme.primary)
    Spacer(Modifier.height(8.dp))
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SettingsScreen(ar: Boolean, onLang: (String) -> Unit, dark: Boolean,
                           onDark: (Boolean) -> Unit,
                           senior: Boolean, onSenior: (Boolean) -> Unit,
                           meds: List<Medication>, logs: List<DoseLog>,
                           themeId: String, onTheme: (String) -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefs = remember { Prefs(ctx) }
    var preMin by remember { mutableStateOf(prefs.preMinutes) }
    var repMin by remember { mutableStateOf(prefs.repeatMinutes) }
    var repCount by remember { mutableStateOf(prefs.repeatCount) }
    var message by remember { mutableStateOf<String?>(null) }
    var pendingImport by remember { mutableStateOf<Pair<List<Medication>, List<DoseLog>>?>(null) }

    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            try {
                val text = withContext(Dispatchers.IO) {
                    ctx.contentResolver.openInputStream(uri)?.bufferedReader()?.readText()
                        ?: throw IllegalArgumentException("empty")
                }
                pendingImport = backupFromJson(text)
            } catch (e: Exception) {
                message = if (ar) "الملف ده مش نسخة احتياطية صالحة من دوايا"
                          else "That file is not a valid Dawaya backup"
            }
        }
    }
    var savedBackupUri by remember { mutableStateOf<Uri?>(null) }
    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    ctx.contentResolver.openOutputStream(uri)?.use {
                        it.write(backupToJson(meds, logs).toByteArray())
                    } ?: throw IllegalStateException("no stream")
                }
                savedBackupUri = uri
            } catch (e: Exception) {
                message = if (ar) "معرفناش نحفظ النسخة، جرب مكان تاني"
                          else "Could not save the backup, try another location"
            }
        }
    }
    if (savedBackupUri != null) {
        AlertDialog(onDismissRequest = { savedBackupUri = null },
            title = { Text(if (ar) "✓ اتحفظت النسخة بنجاح" else "✓ Backup saved") },
            text = { Text(if (ar) "تحب تبعت نسخة كمان واتساب أو إيميل؟"
                           else "Want to send a copy too, e.g. WhatsApp or email?") },
            confirmButton = {
                TextButton(onClick = {
                    val uri = savedBackupUri; savedBackupUri = null
                    ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                        type = "application/json"
                        putExtra(Intent.EXTRA_STREAM, uri)
                        clipData = android.content.ClipData.newUri(ctx.contentResolver, "dawaya-backup", uri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }, if (ar) "مشاركة النسخة الاحتياطية" else "Share backup"))
                }) { Text(if (ar) "مشاركة" else "Share") }
            },
            dismissButton = {
                TextButton(onClick = { savedBackupUri = null }) {
                    Text(if (ar) "لا شكرًا" else "No thanks") }
            })
    }
    if (pendingImport != null) {
        val (importedMeds, importedLogs) = pendingImport!!
        AlertDialog(onDismissRequest = { pendingImport = null },
            title = { Text(if (ar) "استبدال البيانات؟" else "Replace data?") },
            text = { Text(if (ar)
                "النسخة فيها ${importedMeds.size} دوا و${importedLogs.size} سجل جرعة. بياناتك الحالية هتتمسح وتتستبدل."
                else "Backup has ${importedMeds.size} meds and ${importedLogs.size} dose logs. Current data will be replaced.") },
            confirmButton = {
                TextButton(onClick = {
                    val medsToImport = importedMeds
                    val logsToImport = importedLogs
                    pendingImport = null
                    scope.launch {
                        val ok = withContext(Dispatchers.IO) {
                            try {
                                val dao = DawayaDb.get(ctx).dao()
                                val oldMedIds = dao.allMeds().map { it.id }
                                dao.replaceAll(
                                    medsToImport.map { MedicationEntity.of(it) },
                                    logsToImport.map { com.ahmed.dawaya.data.DoseLogEntity.of(it) })
                                oldMedIds.forEach { Notify.cancelFor(ctx, it) }
                                Notify.rescheduleAll(ctx)
                                true
                            } catch (e: Throwable) {
                                android.util.Log.e("DawayaBackup", "Restore failed", e)
                                false
                            }
                        }
                        message = if (ok) {
                            if (ar) "تم الاستيراد ✓" else "Imported ✓"
                        } else {
                            if (ar) "الملف ده مش نسخة احتياطية صالحة من دوايا"
                            else "That file is not a valid Dawaya backup"
                        }
                    }
                }) { Text(if (ar) "استبدل" else "Replace") }
            },
            dismissButton = {
                TextButton(onClick = { pendingImport = null }) {
                    Text(if (ar) "إلغاء" else "Cancel") }
            })
    }

    var showThemes by remember { mutableStateOf(false) }
    var showReminders by remember { mutableStateOf(false) }
    var showReliability by remember { mutableStateOf(false) }
    var friendly by remember { mutableStateOf(prefs.friendlyReminder) }
    var autoUpd by remember { mutableStateOf(prefs.autoUpdate) }
    val currentTheme = DawayaThemes.firstOrNull { it.id == themeId } ?: DawayaThemes[0]
    val dividerColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)

    if (showThemes) {
        AlertDialog(onDismissRequest = { showThemes = false },
            title = { Text(if (ar) "اختر السمة" else "Choose theme") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    DawayaThemes.forEach { t ->
                        Row(Modifier.fillMaxWidth()
                                .clickable { onTheme(t.id); showThemes = false }
                                .padding(vertical = 12.dp, horizontal = 4.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            Box {
                                Box(Modifier.size(22.dp).offset(x = 30.dp)
                                    .background(t.soft, CircleShape)
                                    .border(1.5.dp, Color.White, CircleShape))
                                Box(Modifier.size(22.dp).offset(x = 15.dp)
                                    .background(t.bright, CircleShape)
                                    .border(1.5.dp, Color.White, CircleShape))
                                Box(Modifier.size(22.dp)
                                    .background(t.primary, CircleShape)
                                    .border(1.5.dp, Color.White, CircleShape))
                            }
                            Spacer(Modifier.width(60.dp))
                            Column(Modifier.weight(1f)) {
                                Text(if (ar) t.arName else t.enName, fontWeight = FontWeight.Bold)
                                Text(t.enName, color = Color.Gray, fontSize = 13.sp)
                            }
                            if (t.id == themeId)
                                Text("✓", color = if (LocalDark.current) t.bright else t.primary,
                                    fontWeight = FontWeight.Bold, fontSize = 20.sp)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showThemes = false }) {
                    Text(if (ar) "إغلاق" else "Close") }
            })
    }

    if (showReminders) {
        ModalBottomSheet(onDismissRequest = { showReminders = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp)
                .verticalScroll(rememberScrollState())) {
                Text(if (ar) "🔔 التنبيهات" else "🔔 Reminders", fontSize = 22.sp,
                    fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.height(18.dp))
                @Composable
                fun ChoiceRow(title: String, options: List<Pair<Int, String>>, selected: Int,
                              onPick: (Int) -> Unit) {
                    Text(title, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.height(8.dp))
                    Row(Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        options.forEach { (value, label) ->
                            val on = value == selected
                            Box(Modifier.weight(1f).background(
                                    if (on) LocalTheme.current.primary else MaterialTheme.colorScheme.surface,
                                    RoundedCornerShape(999.dp))
                                .clickable { onPick(value) }
                                .padding(horizontal = 2.dp, vertical = 8.dp), contentAlignment = Alignment.Center) {
                                Text(label,
                                    color = if (on) Color.White else if (LocalDark.current) MaterialTheme.colorScheme.onSurface else Color(0xFF33454F),
                                    fontSize = 14.sp, maxLines = 1,
                                    fontWeight = if (on) FontWeight.Bold else FontWeight.Normal)
                            }
                        }
                    }
                    Spacer(Modifier.height(16.dp))
                }
                val minLabel = { m: Int ->
                    when {
                        m == 0 -> if (ar) "بدون" else "Off"
                        m == 60 -> if (ar) "ساعة" else "1 hour"
                        else -> if (ar) "$m دقيقة" else "$m min"
                    }
                }
                ChoiceRow(if (ar) "🔔 تنبيه قبل الجرعة" else "🔔 Remind before dose",
                    listOf(0, 5, 10, 15, 30).map { it to minLabel(it) }, preMin) {
                    preMin = it; prefs.preMinutes = it
                    scope.launch(Dispatchers.IO) { Notify.rescheduleAll(ctx) }
                }
                ChoiceRow(if (ar) "🔁 إعادة التذكير لو مردتش" else "🔁 Repeat if no response",
                    listOf(0, 10, 15, 30, 60).map { it to minLabel(it) }, repMin) {
                    repMin = it; prefs.repeatMinutes = it
                }
                if (repMin > 0) {
                    ChoiceRow(if (ar) "عدد مرات الإعادة" else "Repeat count",
                        listOf(1, 2, 3, 5).map { it to
                            if (ar) when (it) { 1 -> "مرة"; 2 -> "مرتين"; else -> "$it مرات" }
                            else "$it×" }, repCount) {
                        repCount = it; prefs.repeatCount = it
                    }
                    Card(colors = CardDefaults.cardColors(containerColor = softSurface()),
                        shape = RoundedCornerShape(16.dp)) {
                        Text(if (ar)
                            "مثال: جرعة 10:00" +
                            (if (preMin > 0) "، تنبيه قبلها بـ$preMin دقيقة" else "") +
                            "، ولو مردتش نكرر كل $repMin دقيقة " +
                            (if (repCount == 1) "مرة واحدة" else "$repCount مرات") +
                            " وبعدين نسكت. زرار «أجلها» بيأجل $repMin دقيقة."
                            else "Example: 10:00 dose" +
                            (if (preMin > 0) ", reminded $preMin min before" else "") +
                            ", repeated every $repMin min ×$repCount if no response. " +
                            "Snooze postpones $repMin min.",
                            Modifier.padding(14.dp),
                            color = if (LocalDark.current) MaterialTheme.colorScheme.onSurface else Color(0xFF33454F))
                    }
                    Spacer(Modifier.height(16.dp))
                }
                Button(onClick = { showReminders = false },
                    modifier = Modifier.fillMaxWidth().height(54.dp),
                    shape = RoundedCornerShape(999.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = LocalTheme.current.primary)) {
                    Text(if (ar) "تمام" else "Done", fontSize = 18.sp,
                        fontWeight = FontWeight.Bold, color = Color.White)
                }
                Spacer(Modifier.height(28.dp))
            }
        }
    }

    val reminderSummary = if (ar)
        (if (preMin > 0) "قبل بـ$preMin د" else "بدون مبكر") +
        (if (repMin > 0) " · إعادة كل $repMin د " +
            (if (repCount == 1) "مرة" else if (repCount == 2) "مرتين" else "$repCount مرات")
         else " · بدون إعادة")
    else
        (if (preMin > 0) "$preMin min before" else "No early") +
        (if (repMin > 0) " · repeat ${repMin}m ×$repCount" else " · no repeat")

    @Composable
    fun GroupLabel(text: String) {
        Text(
            text,
            fontSize = 13.sp,
            fontWeight = FontWeight.Bold,
            color = Color.Gray,
            modifier = Modifier.padding(start = 8.dp, bottom = 6.dp)
        )
    }

    @Composable
    fun RowIcon(emoji: String) {
        Box(
            Modifier.size(36.dp).background(softSurface(), RoundedCornerShape(11.dp)),
            contentAlignment = Alignment.Center
        ) { Text(emoji, fontSize = 17.sp) }
    }

    @Composable
    fun MiniPill(text: String, onClick: () -> Unit) {
        Box(
            Modifier
                .background(softSurface(), RoundedCornerShape(999.dp))
                .clickable(onClick = onClick)
                .padding(horizontal = 12.dp, vertical = 6.dp)
        ) {
            Text(text, fontSize = 12.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
        }
    }

    Column(Modifier.fillMaxSize().padding(16.dp).verticalScroll(rememberScrollState())) {
        Text(if (ar) "الإعدادات" else "Settings", fontSize = 26.sp,
            fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.height(14.dp))

        // Group 1: Appearance & Comfort
        GroupLabel(if (ar) "المظهر والراحة" else "Appearance & comfort")
        Card(
            shape = RoundedCornerShape(20.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(Modifier.padding(horizontal = 14.dp, vertical = 4.dp)) {
                // Language
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    RowIcon("🌐")
                    Spacer(Modifier.width(12.dp))
                    Text(if (ar) "اللغة" else "Language", fontWeight = FontWeight.Bold, fontSize = 15.sp,
                        modifier = Modifier.weight(1f))
                    Row(
                        Modifier.background(softSurface(), RoundedCornerShape(10.dp)).padding(2.dp),
                        horizontalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Box(
                            Modifier
                                .background(
                                    if (ar) MaterialTheme.colorScheme.surface else Color.Transparent,
                                    RoundedCornerShape(8.dp)
                                )
                                .clickable { onLang("ar") }
                                .padding(horizontal = 12.dp, vertical = 5.dp)
                        ) {
                            Text("العربية", fontSize = 13.sp,
                                fontWeight = if (ar) FontWeight.Bold else FontWeight.Normal,
                                color = if (ar) MaterialTheme.colorScheme.primary else Color.Gray)
                        }
                        Box(
                            Modifier
                                .background(
                                    if (!ar) MaterialTheme.colorScheme.surface else Color.Transparent,
                                    RoundedCornerShape(8.dp)
                                )
                                .clickable { onLang("en") }
                                .padding(horizontal = 12.dp, vertical = 5.dp)
                        ) {
                            Text("EN", fontSize = 13.sp,
                                fontWeight = if (!ar) FontWeight.Bold else FontWeight.Normal,
                                color = if (!ar) MaterialTheme.colorScheme.primary else Color.Gray)
                        }
                    }
                }
                HorizontalDivider(color = dividerColor)
                // Dark mode
                Row(
                    Modifier.fillMaxWidth().clickable { onDark(!dark) }.padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    RowIcon("🌙")
                    Spacer(Modifier.width(12.dp))
                    Text(if (ar) "الوضع الليلي" else "Dark mode", fontWeight = FontWeight.Bold, fontSize = 15.sp,
                        modifier = Modifier.weight(1f))
                    Switch(checked = dark, onCheckedChange = onDark)
                }
                HorizontalDivider(color = dividerColor)
                // Senior mode
                Row(
                    Modifier.fillMaxWidth().clickable { onSenior(!senior) }.padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    RowIcon("👓")
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(if (ar) "وضع كبار السن" else "Senior mode", fontWeight = FontWeight.Bold, fontSize = 15.sp)
                        Text(
                            if (ar) "خطوط وأزرار أكبر وتبسيط شاشة اليوم"
                            else "Larger text & buttons with simpler Today screen",
                            color = Color.Gray, fontSize = 12.sp
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    Switch(checked = senior, onCheckedChange = onSenior)
                }
                HorizontalDivider(color = dividerColor)
                // Theme
                Row(
                    Modifier.fillMaxWidth().clickable { showThemes = true }.padding(vertical = 11.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    RowIcon("🎨")
                    Spacer(Modifier.width(12.dp))
                    Text(if (ar) "السمة" else "Theme", fontWeight = FontWeight.Bold, fontSize = 15.sp,
                        modifier = Modifier.weight(1f))
                    Box(Modifier.size(16.dp).background(currentTheme.primary, CircleShape)
                        .border(1.5.dp, MaterialTheme.colorScheme.surface, CircleShape))
                    Spacer(Modifier.width(4.dp))
                    Box(Modifier.size(16.dp).background(currentTheme.bright, CircleShape)
                        .border(1.5.dp, MaterialTheme.colorScheme.surface, CircleShape))
                    Spacer(Modifier.width(8.dp))
                    Text(if (ar) currentTheme.arName else currentTheme.enName, color = Color.Gray, fontSize = 13.sp)
                    Spacer(Modifier.width(6.dp))
                    Text(if (ar) "‹" else "›", color = Color.Gray, fontSize = 20.sp)
                }
            }
        }

        Spacer(Modifier.height(16.dp))

        // Group 2: Reminders
        GroupLabel(if (ar) "التنبيهات" else "Reminders")
        Card(
            shape = RoundedCornerShape(20.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(Modifier.padding(horizontal = 14.dp, vertical = 4.dp)) {
                Row(
                    Modifier.fillMaxWidth().clickable { showReminders = true }.padding(vertical = 11.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    RowIcon("🔔")
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(if (ar) "تنبيهات الجرعات" else "Dose reminders", fontWeight = FontWeight.Bold, fontSize = 15.sp)
                        Text(reminderSummary, color = Color.Gray, fontSize = 12.sp)
                    }
                    Text(if (ar) "‹" else "›", color = Color.Gray, fontSize = 20.sp)
                }
                HorizontalDivider(color = dividerColor)
                Row(
                    Modifier.fillMaxWidth().clickable {
                        friendly = !friendly; prefs.friendlyReminder = friendly; scheduleFriendlyReminder(ctx)
                    }.padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    RowIcon("💊")
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(if (ar) "تذكير لطيف" else "Friendly check-in", fontWeight = FontWeight.Bold, fontSize = 15.sp)
                        Text(if (ar) "11 ص · 5 ع · 11 م" else "11 AM · 5 PM · 11 PM", color = Color.Gray, fontSize = 12.sp)
                    }
                    Switch(checked = friendly, onCheckedChange = {
                        friendly = it; prefs.friendlyReminder = it; scheduleFriendlyReminder(ctx)
                    })
                }
                HorizontalDivider(color = dividerColor)
                // Collapsible reliability row
                Row(
                    Modifier.fillMaxWidth().clickable { showReliability = !showReliability }.padding(vertical = 11.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    RowIcon("⚙️")
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(if (ar) "ضمان وصول التنبيهات" else "Reminder reliability", fontWeight = FontWeight.Bold, fontSize = 15.sp)
                        Text(if (ar) "إعدادات النظام · التنبيهات الدقيقة" else "System settings · Exact alarms",
                            color = Color.Gray, fontSize = 12.sp)
                    }
                    Text(if (showReliability) "▴" else "▾", color = Color.Gray, fontSize = 18.sp)
                }
                androidx.compose.animation.AnimatedVisibility(showReliability) {
                    Column(Modifier.padding(bottom = 12.dp)) {
                        Text(
                            if (ar) "فعّل «التشغيل التلقائي» وخلي البطارية «بدون قيود» واسمح بالتنبيهات الدقيقة عشان التنبيهات توصل في ميعادها."
                            else "Allow auto-start, set battery to unrestricted, and allow exact alarms so reminders arrive on time.",
                            color = Color.Gray, fontSize = 12.5.sp
                        )
                        Spacer(Modifier.height(10.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            MiniPill(if (ar) "⚙️ إعدادات النظام" else "⚙️ System settings") {
                                ctx.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                    Uri.parse("package:" + ctx.packageName)))
                            }
                            MiniPill(if (ar) "⏰ التنبيهات الدقيقة" else "⏰ Exact alarms") {
                                try {
                                    ctx.startActivity(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                                        Uri.parse("package:" + ctx.packageName)))
                                } catch (e: Exception) {
                                    ctx.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                        Uri.parse("package:" + ctx.packageName)))
                                }
                            }
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(16.dp))

        // Group 3: Data & Updates
        GroupLabel(if (ar) "البيانات والتحديث" else "Data & updates")
        Card(
            shape = RoundedCornerShape(20.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(Modifier.padding(horizontal = 14.dp, vertical = 4.dp)) {
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    RowIcon("📦")
                    Spacer(Modifier.width(12.dp))
                    Text(if (ar) "النسخ الاحتياطي" else "Backup", fontWeight = FontWeight.Bold, fontSize = 15.sp,
                        modifier = Modifier.weight(1f))
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        MiniPill(if (ar) "تصدير" else "Export") {
                            exportLauncher.launch("dawaya-backup.json")
                        }
                        MiniPill(if (ar) "استيراد" else "Import") {
                            importLauncher.launch(arrayOf("application/json", "text/plain"))
                        }
                    }
                }
                HorizontalDivider(color = dividerColor)
                Row(
                    Modifier.fillMaxWidth().clickable {
                        autoUpd = !autoUpd; prefs.autoUpdate = autoUpd
                    }.padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    RowIcon("🔄")
                    Spacer(Modifier.width(12.dp))
                    Text(if (ar) "التحديث التلقائي" else "Auto-update", fontWeight = FontWeight.Bold, fontSize = 15.sp,
                        modifier = Modifier.weight(1f))
                    Switch(checked = autoUpd, onCheckedChange = { autoUpd = it; prefs.autoUpdate = it })
                }
                HorizontalDivider(color = dividerColor)
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    RowIcon("🌐")
                    Spacer(Modifier.width(12.dp))
                    Text(if (ar) "حول دوايا" else "About Dawaya", fontWeight = FontWeight.Bold, fontSize = 15.sp,
                        modifier = Modifier.weight(1f))
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        MiniPill(if (ar) "تحقق من تحديث" else "Check update") {
                            message = if (ar) "بنبص على تحديث…" else "Checking…"
                            scope.launch {
                                val rel = Update.check(ctx, force = true)
                                message = when {
                                    rel == null -> if (ar) "انت على أحدث نسخة ✓" else "You're up to date ✓"
                                    else -> if (ar) "في تحديث ${rel.version}، اقفل وافتح التطبيق هيظهرلك"
                                            else "Update ${rel.version} available; reopen the app"
                                }
                            }
                        }
                        MiniPill(if (ar) "الصفحة" else "Web") {
                            ctx.startActivity(Intent(Intent.ACTION_VIEW,
                                Uri.parse("https://ghidan1.github.io/dawaya/")))
                        }
                    }
                }
            }
        }

        message?.let {
            Spacer(Modifier.height(12.dp))
            Text(it, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
        }
        Spacer(Modifier.height(18.dp))
        Text(if (ar)
            "دوايا متابع ومساعد تذكير بس، مش بديل عن إرشادات الطبيب أو الصيدلي. كل بياناتك على موبايلك، والإنترنت للتحقق من التحديثات فقط — وميزة العائلة اختيارية وتُرسل حالة جرعات اليوم فقط عند تفعيلها."
            else "Dawaya is a reminder tracker only, not a substitute for your doctor or pharmacist. All data stays on your phone and internet is for update checks only — optional Family sync sends today's minimal dose status only if you turn it on.",
            color = Color.Gray, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 4.dp))
        Spacer(Modifier.height(20.dp))
    }
}

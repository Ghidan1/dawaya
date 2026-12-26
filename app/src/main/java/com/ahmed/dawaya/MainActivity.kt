package com.ahmed.dawaya

import android.Manifest
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.BroadcastReceiver
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.widget.RemoteViews
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.ahmed.dawaya.core.doseInstances
import java.time.LocalDate
import com.ahmed.dawaya.data.DawayaDb
import com.ahmed.dawaya.data.Prefs
import com.ahmed.dawaya.core.DoseInstance
import com.ahmed.dawaya.data.FirebaseFamilySync
import com.ahmed.dawaya.notify.DoseActions
import com.ahmed.dawaya.notify.FamilyNotify
import com.ahmed.dawaya.notify.Notify
import com.ahmed.dawaya.notify.RingAlarmActivity
import com.ahmed.dawaya.notify.RingListenerService
import com.ahmed.dawaya.ui.DawayaApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

class MainActivity : ComponentActivity() {
    private val requestedTab = kotlinx.coroutines.flow.MutableStateFlow<Int?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handleTabIntent(intent)
        Notify.ensureChannel(this)
        if (Prefs(this).familyEnabled) {
            FamilyNotify.ensureChannel(this)
            FamilyNotify.ensureSummaryChannel(this)
            RingAlarmActivity.ensureRingChannel(this)
            RingListenerService.syncState(applicationContext)
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.POST_NOTIFICATIONS), 7)
        }
        CoroutineScope(Dispatchers.IO).launch {
            try {
                Notify.rescheduleAll(applicationContext)
                if (Prefs(applicationContext).familyEnabled) {
                    FamilyNotify.rescheduleAll(applicationContext)
                    FirebaseFamilySync.startWatchingAll(applicationContext)
                    FirebaseFamilySync.startListeningForRings(applicationContext)
                }
            }
            catch (e: Throwable) { Log.e("MainActivity", "Failed to reschedule alarms", e) }
        }
        setContent {
            DawayaApp(
                requestedTab = requestedTab,
                onTabHandled = { requestedTab.value = null }
            )
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleTabIntent(intent)
    }

    private fun handleTabIntent(intent: Intent?) {
        val t = intent?.getIntExtra(EXTRA_OPEN_TAB, -1) ?: -1
        if (t in 0..4) requestedTab.value = t
    }

    companion object {
        const val EXTRA_OPEN_TAB = "open_tab"
    }
}

class DawayaWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val dao = DawayaDb.get(context).dao()
                val meds = dao.allMeds().map { it.toItem() }
                val logs = dao.allLogs().map { it.toItem() }
                val ar = Prefs(context).lang == "ar"
                val zone = ZoneId.systemDefault()
                val today = LocalDate.now(zone)
                val allDoses = doseInstances(meds, logs, today, today, zone)
                val nowMs = System.currentTimeMillis()
                // Compact: remaining doses + ones taken within the last hour
                // (so undo is still possible), then taken doses disappear.
                val doses = allDoses.filter { dose ->
                    !dose.skipped && (!dose.taken ||
                        (dose.log?.takenAt ?: dose.scheduledAt) > nowMs - 3600_000L)
                }
                val remaining = doses.count { !it.taken }
                val fmt = DateTimeFormatter.ofPattern("h:mm a", if (ar) Locale("ar") else Locale.ENGLISH)
                val title = if (ar) "دوايا 💊  جرعات النهاردة" else "Dawaya 💊  Today's doses"
                val body = when {
                    meds.isEmpty() -> if (ar) "ضيف أول دوا من التطبيق" else "Add your first medication"
                    allDoses.isEmpty() -> if (ar) "مفيش جرعات النهاردة" else "No doses today"
                    remaining == 0 -> if (ar) "خلصت جرعات النهاردة كلها ✓" else "All today's doses done ✓"
                    doses.size > 4 -> if (ar) "و${doses.size - 4} جرعات كمان في التطبيق…"
                                       else "and ${doses.size - 4} more in the app…"
                    else -> ""
                }
                ids.forEach { id ->
                    val views = RemoteViews(context.packageName, R.layout.widget_layout)
                    views.setTextViewText(R.id.widget_title, title)
                    views.setTextViewText(R.id.widget_body, body)
                    views.removeAllViews(R.id.widget_rows)
                    doses.take(4).forEach { dose ->
                        val row = RemoteViews(context.packageName, R.layout.widget_row)
                        row.setTextViewText(R.id.widget_check, if (dose.taken) "✓" else "")
                        row.setInt(R.id.widget_check, "setBackgroundResource",
                            if (dose.taken) R.drawable.widget_check_on else R.drawable.widget_check_off)
                        row.setTextViewText(R.id.widget_med_name, dose.med.name)
                        row.setTextColor(R.id.widget_med_name,
                            if (dose.taken) 0x99FFFFFF.toInt() else 0xFFFFFFFF.toInt())
                        val time = Instant.ofEpochMilli(dose.effectiveAt).atZone(zone).format(fmt)
                        row.setTextViewText(R.id.widget_med_time, time)
                        val toggle = Intent(context, WidgetToggleReceiver::class.java)
                            .setAction(WidgetToggleReceiver.ACTION_TOGGLE)
                            .putExtra(WidgetToggleReceiver.EXTRA_MED, dose.med.id)
                            .putExtra(WidgetToggleReceiver.EXTRA_AT, dose.scheduledAt)
                        val code = (dose.med.id * 100000 + dose.scheduledAt / 60000 % 90000).toInt()
                        val pi = PendingIntent.getBroadcast(context, code, toggle,
                            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
                        row.setOnClickPendingIntent(R.id.widget_row_root, pi)
                        views.addView(R.id.widget_rows, row)
                    }
                    val open = PendingIntent.getActivity(
                        context, id, Intent(context, MainActivity::class.java),
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
                    views.setOnClickPendingIntent(R.id.widget_title, open)
                    manager.updateAppWidget(id, views)
                }
            } catch (e: Throwable) {
                Log.e("DawayaWidget", "Widget update failed", e)
            } finally { pending.finish() }
        }
    }

    companion object {
        fun refresh(ctx: Context) {
            DawayaWidgets.refreshAll(ctx)
        }
    }
}

/** Tapping a dose row in the widget toggles taken/undo, synced with the app. */
class WidgetToggleReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_TOGGLE) return
        val medId = intent.getLongExtra(EXTRA_MED, -1)
        val at = intent.getLongExtra(EXTRA_AT, 0)
        if (medId < 0) return
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val dao = DawayaDb.get(context).dao()
                val med = dao.med(medId)?.toItem() ?: return@launch
                val log = dao.logFor(medId, at)?.toItem()
                val dose = DoseInstance(med, at, log)
                if (dose.taken) DoseActions.undoTaken(context, dose)
                else DoseActions.markTaken(context, dose)
                DawayaWidget.refresh(context)
            } catch (e: Throwable) {
                Log.e("WidgetToggleReceiver", "Widget toggle failed", e)
            } finally { pending.finish() }
        }
    }
    companion object {
        const val ACTION_TOGGLE = "com.ahmed.dawaya.WIDGET_TOGGLE"
        const val EXTRA_MED = "med_id"
        const val EXTRA_AT = "scheduled_at"
    }
}

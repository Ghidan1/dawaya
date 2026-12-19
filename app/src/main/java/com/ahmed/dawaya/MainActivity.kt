package com.ahmed.dawaya

import android.Manifest
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.widget.RemoteViews
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.ahmed.dawaya.core.doseInstances
import java.time.LocalDate
import com.ahmed.dawaya.data.DawayaDb
import com.ahmed.dawaya.data.Prefs
import com.ahmed.dawaya.notify.Notify
import com.ahmed.dawaya.ui.DawayaApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Notify.ensureChannel(this)
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.POST_NOTIFICATIONS), 7)
        }
        CoroutineScope(Dispatchers.IO).launch { Notify.rescheduleAll(applicationContext) }
        setContent { DawayaApp() }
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
                val remaining = doseInstances(meds, logs, today, today, zone)
                    .filter { !it.taken && !it.skipped }
                val fmt = DateTimeFormatter.ofPattern("h:mm a", if (ar) Locale("ar") else Locale.ENGLISH)
                val body = when {
                    meds.isEmpty() -> if (ar) "ضيف أول دوا من التطبيق" else "Add your first medication"
                    remaining.isEmpty() -> if (ar) "خلصت جرعات النهاردة كلها ✓" else "All today's doses done ✓"
                    else -> remaining.take(6).joinToString("\n") { dose ->
                        val time = Instant.ofEpochMilli(dose.effectiveAt).atZone(zone).format(fmt)
                        "• ${dose.med.name} — $time"
                    } + if (remaining.size > 6)
                        "\n" + (if (ar) "و${remaining.size - 6} جرعات كمان…" else "and ${remaining.size - 6} more…")
                    else ""
                }
                ids.forEach { id ->
                    val views = RemoteViews(context.packageName, R.layout.widget_layout)
                    views.setTextViewText(R.id.widget_body, body)
                    val open = PendingIntent.getActivity(
                        context, id, Intent(context, MainActivity::class.java),
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
                    views.setOnClickPendingIntent(R.id.widget_root, open)
                    manager.updateAppWidget(id, views)
                }
            } finally { pending.finish() }
        }
    }

    companion object {
        fun refresh(ctx: Context) {
            val mgr = AppWidgetManager.getInstance(ctx)
            val ids = mgr.getAppWidgetIds(ComponentName(ctx, DawayaWidget::class.java))
            if (ids.isNotEmpty()) ctx.sendBroadcast(
                Intent(ctx, DawayaWidget::class.java).setAction(AppWidgetManager.ACTION_APPWIDGET_UPDATE)
                    .putExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS, ids))
        }
    }
}

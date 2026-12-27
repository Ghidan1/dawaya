package com.ahmed.dawaya

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.util.Log
import android.view.View
import android.widget.RemoteViews
import com.ahmed.dawaya.core.*
import com.ahmed.dawaya.data.DawayaDb
import com.ahmed.dawaya.data.FamilyStore
import com.ahmed.dawaya.data.Prefs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private fun openAppTabPendingIntent(ctx: Context, reqCode: Int, tab: Int): PendingIntent {
    val intent = Intent(ctx, MainActivity::class.java)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        .putExtra(MainActivity.EXTRA_OPEN_TAB, tab)
    return PendingIntent.getActivity(
        ctx,
        reqCode,
        intent,
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )
}

private fun foodShortLabel(food: FoodRelation, ar: Boolean): String = when (food) {
    FoodRelation.BEFORE_FOOD -> if (ar) "قبل الأكل" else "before food"
    FoodRelation.AFTER_FOOD -> if (ar) "بعد الأكل" else "after food"
    FoodRelation.BEDTIME -> if (ar) "قبل النوم" else "at bedtime"
    FoodRelation.NONE -> ""
}

private fun widgetFormLabel(form: DoseForm, ar: Boolean): String = when (form) {
    DoseForm.TABLET -> if (ar) "قرص" else "tablet"
    DoseForm.HALF_TABLET -> if (ar) "نص قرص" else "half tablet"
    DoseForm.CAPSULE -> if (ar) "كبسولة" else "capsule"
    DoseForm.SPOON -> if (ar) "معلقة" else "spoon"
    DoseForm.DROPS -> if (ar) "نقط" else "drops"
    DoseForm.INJECTION -> if (ar) "حقنة" else "injection"
    DoseForm.INHALER -> if (ar) "بخاخ" else "inhaler"
}

/** Compact widget showing the single next (or overdue) dose with time badge, food pill, and one large Taken button. */
class NextDoseWidget : AppWidgetProvider() {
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
                val now = System.currentTimeMillis()
                val focus = focusDoseForToday(meds, logs, today, now, zone)
                val fmt = DateTimeFormatter.ofPattern("h:mm a", if (ar) Locale("ar") else Locale.ENGLISH)

                ids.forEach { id ->
                    val views = RemoteViews(context.packageName, R.layout.widget_next_dose)
                    val openPi = openAppTabPendingIntent(context, 8100 + id, 0)
                    views.setOnClickPendingIntent(R.id.next_widget_root, openPi)

                    if (focus == null) {
                        views.setInt(R.id.next_widget_root, "setBackgroundResource", R.drawable.widget_bg)
                        views.setTextViewText(
                            R.id.next_widget_header,
                            if (ar) "دوايا 💊" else "Dawaya 💊"
                        )
                        views.setViewVisibility(R.id.next_widget_food_pill, View.GONE)
                        views.setViewVisibility(R.id.next_widget_time, View.GONE)
                        views.setTextViewText(
                            R.id.next_widget_name,
                            when {
                                meds.isEmpty() -> if (ar) "ضيف أول دوا" else "Add first med"
                                else -> if (ar) "خلصت النهاردة ✓" else "All done ✓"
                            }
                        )
                        views.setTextViewText(
                            R.id.next_widget_meta,
                            when {
                                meds.isEmpty() -> if (ar) "اضغط لفتح التطبيق" else "Tap to open app"
                                else -> if (ar) "مفيش جرعات متبقية اليوم" else "No doses remaining today"
                            }
                        )
                        views.setViewVisibility(R.id.next_widget_action, View.GONE)
                    } else {
                        val overdue = focus.isMissed(now)
                        views.setInt(
                            R.id.next_widget_root,
                            "setBackgroundResource",
                            if (overdue) R.drawable.widget_bg_alert else R.drawable.widget_bg
                        )
                        views.setTextViewText(
                            R.id.next_widget_header,
                            if (overdue) {
                                if (ar) "⚠ فاتت جرعة" else "⚠ Missed dose"
                            } else {
                                if (ar) "⏰ الجرعة الجاية" else "⏰ Next dose"
                            }
                        )
                        val food = foodShortLabel(focus.med.food, ar)
                        if (food.isNotEmpty()) {
                            views.setViewVisibility(R.id.next_widget_food_pill, View.VISIBLE)
                            views.setTextViewText(R.id.next_widget_food_pill, food)
                        } else {
                            views.setViewVisibility(R.id.next_widget_food_pill, View.GONE)
                        }
                        views.setTextViewText(R.id.next_widget_name, focus.med.name)
                        val doseMeta = "${formatAmount(focus.med.amount)} × ${widgetFormLabel(focus.med.form, ar)}"
                        views.setTextViewText(R.id.next_widget_meta, doseMeta)
                        val time = Instant.ofEpochMilli(focus.effectiveAt).atZone(zone).format(fmt)
                        views.setViewVisibility(R.id.next_widget_time, View.VISIBLE)
                        views.setTextViewText(R.id.next_widget_time, time)
                        views.setViewVisibility(R.id.next_widget_action, View.VISIBLE)
                        views.setTextViewText(
                            R.id.next_widget_action,
                            if (ar) "✓  أخدتها" else "✓  Taken"
                        )
                        val toggle = Intent(context, WidgetToggleReceiver::class.java)
                            .setAction(WidgetToggleReceiver.ACTION_TOGGLE)
                            .putExtra(WidgetToggleReceiver.EXTRA_MED, focus.med.id)
                            .putExtra(WidgetToggleReceiver.EXTRA_AT, focus.scheduledAt)
                        val code = (820_000 + (focus.med.id * 100 + focus.scheduledAt / 60000 % 900)).toInt()
                        val takenPi = PendingIntent.getBroadcast(
                            context,
                            code,
                            toggle,
                            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                        )
                        views.setOnClickPendingIntent(R.id.next_widget_action, takenPi)
                    }
                    manager.updateAppWidget(id, views)
                }
            } catch (e: Throwable) {
                Log.e("NextDoseWidget", "Widget update failed", e)
            } finally {
                pending.finish()
            }
        }
    }
}

/** Home-screen widget showing linked family members' today dose status inside frosted avatar cards. */
class FamilyStatusWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val prefs = Prefs(context)
                val ar = prefs.lang == "ar"
                val enabled = prefs.familyEnabled
                val missedMin = prefs.familyMissedMinutes
                val members = if (enabled) FamilyStore.all(context) else emptyList()
                val zone = ZoneId.systemDefault()
                val now = System.currentTimeMillis()
                val fmt = DateTimeFormatter.ofPattern("h:mm a", if (ar) Locale("ar") else Locale.ENGLISH)
                val anyMissed = members.any { firstMissedDose(it, now, missedMin, zone) != null }

                ids.forEach { id ->
                    val views = RemoteViews(context.packageName, R.layout.widget_family)
                    views.setInt(
                        R.id.family_widget_root,
                        "setBackgroundResource",
                        if (anyMissed) R.drawable.widget_bg_alert else R.drawable.widget_bg
                    )
                    views.setTextViewText(
                        R.id.family_widget_title,
                        if (ar) "👨‍👩‍👧 اطمئن على العيلة" else "👨‍👩‍👧 Family"
                    )
                    views.setTextViewText(
                        R.id.family_widget_brand,
                        if (ar) "دوايا" else "Dawaya"
                    )
                    val openFamilyPi = openAppTabPendingIntent(context, 8300 + id, 2)
                    views.setOnClickPendingIntent(R.id.family_widget_root, openFamilyPi)
                    views.removeAllViews(R.id.family_widget_rows)

                    if (!enabled || members.isEmpty()) {
                        views.setViewVisibility(R.id.family_widget_empty, View.VISIBLE)
                        views.setTextViewText(
                            R.id.family_widget_empty,
                            if (!enabled) {
                                if (ar) "فعّل ميزة العائلة من التطبيق للاطمئنان على أهلك"
                                else "Enable Family in Dawaya to check on loved ones"
                            } else {
                                if (ar) "مفيش أفراد مرتبطين لسه — اضغط للربط بكود سريع"
                                else "No linked family members yet — tap to link"
                            }
                        )
                    } else {
                        views.setViewVisibility(R.id.family_widget_empty, View.GONE)
                        members.take(3).forEach { member ->
                            val badge = familyMemberBadge(member, now, missedMin, zone)
                            val nextDose = nextUpcomingOrDueDose(member, now, missedMin, zone)
                            val nextTime = nextDose?.let {
                                Instant.ofEpochMilli(it.effectiveAt).atZone(zone).format(fmt)
                            }
                            val statusLine = familyMemberOneLineStatus(
                                member, now, missedMin, zone, ar, nextTime
                            )
                            val (pillText, pillBg) = when (badge) {
                                FamilyMemberBadge.MISSED ->
                                    (if (ar) "🔔 فاتت" else "🔔 Missed") to R.drawable.widget_pill_missed
                                FamilyMemberBadge.DONE ->
                                    (if (ar) "تم ✓" else "Done ✓") to R.drawable.widget_pill_done
                                FamilyMemberBadge.ON_TRACK ->
                                    (if (ar) "في الميعاد" else "On track") to R.drawable.widget_pill_neutral
                                FamilyMemberBadge.NO_DOSES ->
                                    (if (ar) "لا جرعات" else "None") to R.drawable.widget_pill_neutral
                                FamilyMemberBadge.STALE ->
                                    (if (ar) "بانتظار" else "Waiting") to R.drawable.widget_pill_neutral
                            }
                            val initial = member.name.trim().firstOrNull()?.uppercase() ?: "?"
                            val avatarBg = if (badge == FamilyMemberBadge.MISSED) {
                                R.drawable.widget_avatar_missed_bg
                            } else {
                                R.drawable.widget_avatar_bg
                            }
                            val row = RemoteViews(context.packageName, R.layout.widget_family_row)
                            row.setTextViewText(R.id.family_row_avatar, initial)
                            row.setInt(R.id.family_row_avatar, "setBackgroundResource", avatarBg)
                            row.setTextViewText(R.id.family_row_name, member.name)
                            row.setTextViewText(R.id.family_row_status, statusLine)
                            row.setTextViewText(R.id.family_row_badge, pillText)
                            row.setInt(R.id.family_row_badge, "setBackgroundResource", pillBg)
                            row.setOnClickPendingIntent(R.id.family_row_root, openFamilyPi)
                            views.addView(R.id.family_widget_rows, row)
                        }
                    }
                    manager.updateAppWidget(id, views)
                }
            } catch (e: Throwable) {
                Log.e("FamilyStatusWidget", "Widget update failed", e)
            } finally {
                pending.finish()
            }
        }
    }
}

/** Home-screen widget showing weekly adherence %, horizontal progress bar, streak pill, and low-stock warning. */
class AdherenceStockWidget : AppWidgetProvider() {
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
                val now = System.currentTimeMillis()
                val week = doseInstances(meds, logs, today.minusDays(6), today, zone)
                val adh = adherence(week, now)
                val pctInt = ((adh ?: 0.0) * 100).toInt().coerceIn(0, 100)
                val dueWeek = week.filter { it.effectiveAt <= now }
                val takenWeek = dueWeek.count { it.taken }
                val streak = adherenceStreak(meds, logs, today, now, zone)
                val lowMed = meds.firstOrNull { stockWarning(it) }

                ids.forEach { id ->
                    val views = RemoteViews(context.packageName, R.layout.widget_adherence_stock)
                    val openLogPi = openAppTabPendingIntent(context, 8400 + id, 3)
                    views.setOnClickPendingIntent(R.id.adh_widget_root, openLogPi)
                    views.setTextViewText(
                        R.id.adh_widget_title,
                        if (ar) "📈 التزام الأسبوع" else "📈 Weekly adherence"
                    )
                    views.setTextViewText(
                        R.id.adh_widget_pct,
                        if (adh == null) "—" else "$pctInt%"
                    )
                    views.setProgressBar(R.id.adh_widget_progress, 100, if (adh == null) 0 else pctInt, false)
                    if (streak > 0) {
                        views.setViewVisibility(R.id.adh_widget_streak, View.VISIBLE)
                        views.setTextViewText(
                            R.id.adh_widget_streak,
                            if (ar) "🔥 سلسلة $streak يوم" else "🔥 $streak-day streak"
                        )
                    } else {
                        views.setViewVisibility(R.id.adh_widget_streak, View.GONE)
                    }
                    if (lowMed != null) {
                        val days = stockDaysDisplay(lowMed) ?: 0
                        views.setTextViewText(
                            R.id.adh_widget_stock,
                            if (ar) "📦 ${lowMed.name}: يكفي ~$days يوم"
                            else "📦 ${lowMed.name}: ~$days days left"
                        )
                        views.setTextColor(R.id.adh_widget_stock, 0xFFFFE0A3.toInt())
                    } else {
                        views.setTextViewText(
                            R.id.adh_widget_stock,
                            if (dueWeek.isEmpty()) {
                                if (ar) "لسه مفيش جرعات الأسبوع ده" else "No doses due this week"
                            } else {
                                if (ar) "$takenWeek من ${dueWeek.size} جرعة الأسبوع ده"
                                else "$takenWeek of ${dueWeek.size} doses this week"
                            }
                        )
                        views.setTextColor(R.id.adh_widget_stock, 0xFFD9EBF8.toInt())
                    }
                    manager.updateAppWidget(id, views)
                }
            } catch (e: Throwable) {
                Log.e("AdherenceStockWidget", "Widget update failed", e)
            } finally {
                pending.finish()
            }
        }
    }
}

object DawayaWidgets {
    private fun refreshProvider(ctx: Context, cls: Class<out AppWidgetProvider>) {
        val mgr = AppWidgetManager.getInstance(ctx)
        val ids = mgr.getAppWidgetIds(ComponentName(ctx, cls))
        if (ids.isNotEmpty()) {
            ctx.sendBroadcast(
                Intent(ctx, cls)
                    .setAction(AppWidgetManager.ACTION_APPWIDGET_UPDATE)
                    .putExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS, ids)
            )
        }
    }

    fun refreshFamily(ctx: Context) {
        runCatching { refreshProvider(ctx, FamilyStatusWidget::class.java) }
    }

    fun refreshAll(ctx: Context) {
        runCatching { refreshProvider(ctx, DawayaWidget::class.java) }
        runCatching { refreshProvider(ctx, NextDoseWidget::class.java) }
        runCatching { refreshProvider(ctx, FamilyStatusWidget::class.java) }
        runCatching { refreshProvider(ctx, AdherenceStockWidget::class.java) }
    }
}

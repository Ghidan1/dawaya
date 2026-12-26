package com.ahmed.dawaya.notify

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.ahmed.dawaya.MainActivity
import com.ahmed.dawaya.R
import com.ahmed.dawaya.core.FamilyMember
import com.ahmed.dawaya.core.isFamilyDoseStillMissed
import com.ahmed.dawaya.core.nextFamilyMissedAlert
import com.ahmed.dawaya.data.FamilyStore
import com.ahmed.dawaya.data.FirebaseFamilySync
import com.ahmed.dawaya.data.Prefs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Schedules missed-dose watcher alerts for linked family members (only when Family is enabled). */
object FamilyNotify {
    const val CHANNEL = "dawaya_family"
    const val ACTION_MISSED = "com.ahmed.dawaya.FAMILY_MISSED"
    const val EXTRA_PAIR = "pair_id"
    const val EXTRA_SLOT = "dose_slot"
    const val EXTRA_AT = "scheduled_at"
    const val EXTRA_ALERT_AT = "alert_at"
    private const val TAG = "FamilyNotify"

    fun ensureChannel(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, "دوايا — العائلة", NotificationManager.IMPORTANCE_HIGH).apply {
                    description = "Missed-dose alerts for linked family members"
                }
            )
        }
    }

    private fun requestCodeFor(pairId: String): Int =
        700_000 + (pairId.hashCode() and 0x7FFF)

    private fun notifIdFor(pairId: String, scheduledAt: Long): Int =
        750_000 + ((pairId.hashCode() * 31 + (scheduledAt / 60_000L).toInt()) and 0x7FFF)

    private fun pending(
        ctx: Context,
        pairId: String,
        slot: Int = 0,
        scheduledAt: Long = 0L,
        alertAt: Long = 0L
    ): PendingIntent {
        val intent = Intent(ctx, FamilyAlertReceiver::class.java)
            .setAction(ACTION_MISSED)
            .putExtra(EXTRA_PAIR, pairId)
            .putExtra(EXTRA_SLOT, slot)
            .putExtra(EXTRA_AT, scheduledAt)
            .putExtra(EXTRA_ALERT_AT, alertAt)
        return PendingIntent.getBroadcast(
            ctx,
            requestCodeFor(pairId),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    fun cancelForMember(ctx: Context, pairId: String) {
        val am = ctx.getSystemService(AlarmManager::class.java) ?: return
        am.cancel(pending(ctx, pairId))
    }

    fun scheduleForMember(
        ctx: Context,
        member: FamilyMember,
        afterMs: Long = System.currentTimeMillis()
    ) {
        cancelForMember(ctx, member.pairId)
        val prefs = Prefs(ctx)
        if (!prefs.familyEnabled) return
        val delayMin = prefs.familyMissedMinutes
        if (delayMin <= 0) return
        val next = nextFamilyMissedAlert(member, afterMs, delayMin) ?: return
        val am = ctx.getSystemService(AlarmManager::class.java) ?: return
        val pi = pending(ctx, member.pairId, next.dose.slot, next.dose.scheduledAt, next.alertAt)
        // Use AlarmClock so ColorOS/Xiaomi/Samsung never defer missed-dose family alerts.
        try {
            val show = PendingIntent.getActivity(
                ctx,
                4243,
                Intent(ctx, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            am.setAlarmClock(AlarmManager.AlarmClockInfo(next.alertAt, show), pi)
        } catch (e: Exception) {
            try {
                if (Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()) {
                    am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next.alertAt, pi)
                } else {
                    am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next.alertAt, pi)
                }
            } catch (e2: SecurityException) {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next.alertAt, pi)
            }
        }
    }

    private const val ROLLOVER_REQ_CODE = 709_999
    private const val ACTION_ROLLOVER = "com.ahmed.dawaya.FAMILY_ROLLOVER"
    private const val SUMMARY_REQ_CODE = 710_000
    const val CHANNEL_SUMMARY = "dawaya_family_summary"
    const val ACTION_DAILY_SUMMARY = "com.ahmed.dawaya.FAMILY_DAILY_SUMMARY"

    private fun summaryNotifIdFor(pairId: String): Int =
        790_000 + (pairId.hashCode() and 0x7FFF)

    private fun summaryPending(ctx: Context): PendingIntent =
        PendingIntent.getBroadcast(
            ctx,
            SUMMARY_REQ_CODE,
            Intent(ctx, FamilySummaryReceiver::class.java).setAction(ACTION_DAILY_SUMMARY),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

    fun ensureSummaryChannel(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL_SUMMARY) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_SUMMARY, "دوايا — ملخص العائلة", NotificationManager.IMPORTANCE_DEFAULT).apply {
                    description = "Calm daily dose summary for linked family members"
                }
            )
        }
    }

    fun cancelDailySummary(ctx: Context) {
        val am = ctx.getSystemService(AlarmManager::class.java) ?: return
        am.cancel(summaryPending(ctx))
    }

    /** Schedule one daily summary alarm at the user's chosen local time (default 21:00). */
    fun scheduleDailySummary(ctx: Context) {
        val prefs = Prefs(ctx)
        if (!prefs.familyEnabled || !prefs.familyDailySummaryEnabled || FamilyStore.all(ctx).isEmpty()) {
            cancelDailySummary(ctx)
            return
        }
        val am = ctx.getSystemService(AlarmManager::class.java) ?: return
        val minute = prefs.familyDailySummaryMinute
        val zone = ZoneId.systemDefault()
        val now = java.time.ZonedDateTime.now(zone)
        var next = now.toLocalDate().atTime(minute / 60, minute % 60).atZone(zone)
        if (!next.isAfter(now.plusMinutes(1))) next = next.plusDays(1)
        val triggerAt = next.toInstant().toEpochMilli()
        val pi = summaryPending(ctx)
        try {
            if (Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()) {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi)
            } else {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi)
            }
        } catch (e: SecurityException) {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi)
        }
    }

    fun showDailySummary(ctx: Context, member: FamilyMember, body: String) {
        ensureSummaryChannel(ctx)
        val ar = Prefs(ctx).lang == "ar"
        val title = if (ar) "ملخص العائلة اليومي" else "Daily family summary"
        val open = PendingIntent.getActivity(
            ctx,
            summaryNotifIdFor(member.pairId),
            Intent(ctx, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notif = NotificationCompat.Builder(ctx, CHANNEL_SUMMARY)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setAutoCancel(true)
            .setContentIntent(open)
            .build()
        try {
            NotificationManagerCompat.from(ctx).notify(summaryNotifIdFor(member.pairId), notif)
        } catch (e: SecurityException) {
            Log.w(TAG, "Missing POST_NOTIFICATIONS permission for daily family summary")
        }
    }

    private fun rolloverPending(ctx: Context): PendingIntent =
        PendingIntent.getBroadcast(
            ctx,
            ROLLOVER_REQ_CODE,
            Intent(ctx, FamilyRolloverReceiver::class.java).setAction(ACTION_ROLLOVER),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

    fun cancelDailyRollover(ctx: Context) {
        val am = ctx.getSystemService(AlarmManager::class.java) ?: return
        am.cancel(rolloverPending(ctx))
    }

    /** Schedule a 00:05 local-time push so linked watchers see the new day even if owner doesn't open the app. */
    fun scheduleDailyRollover(ctx: Context) {
        val prefs = Prefs(ctx)
        if (!prefs.familyEnabled || prefs.familySharedPairIds.isEmpty()) {
            cancelDailyRollover(ctx)
            return
        }
        val am = ctx.getSystemService(AlarmManager::class.java) ?: return
        val zone = ZoneId.systemDefault()
        val now = java.time.ZonedDateTime.now(zone)
        var next = now.toLocalDate().atTime(0, 5).atZone(zone)
        if (!next.isAfter(now.plusMinutes(1))) next = next.plusDays(1)
        val triggerAt = next.toInstant().toEpochMilli()
        val pi = rolloverPending(ctx)
        try {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi)
        } catch (e: SecurityException) {
            Log.w(TAG, "Could not schedule family daily rollover", e)
        }
    }

    fun rescheduleAll(ctx: Context) {
        if (!Prefs(ctx).familyEnabled) return
        val now = System.currentTimeMillis()
        FamilyStore.all(ctx).forEach { member ->
            try {
                scheduleForMember(ctx, member, now)
            } catch (e: Throwable) {
                Log.e(TAG, "Failed to schedule family alert for ${member.pairId}", e)
            }
        }
        scheduleDailyRollover(ctx)
        scheduleDailySummary(ctx)
    }

    fun showMissedAlert(ctx: Context, member: FamilyMember, label: String, scheduledAt: Long, delayMin: Int) {
        ensureChannel(ctx)
        val ar = Prefs(ctx).lang == "ar"
        val zone = ZoneId.systemDefault()
        val fmt = DateTimeFormatter.ofPattern("h:mm a", if (ar) Locale("ar") else Locale.ENGLISH)
        val time = Instant.ofEpochMilli(scheduledAt).atZone(zone).format(fmt)
        val title = if (ar) "تذكير العائلة: ${member.name}" else "Family check-in: ${member.name}"
        val body = if (ar)
            "مر $delayMin دقيقة على ميعاد «$label» ($time) ولم يُسجَّل أخذها بعد."
        else
            "$delayMin min past $label ($time) with no taken update yet."
        val open = PendingIntent.getActivity(
            ctx,
            requestCodeFor(member.pairId),
            Intent(ctx, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notif = NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setAutoCancel(true)
            .setContentIntent(open)
            .build()
        try {
            NotificationManagerCompat.from(ctx).notify(notifIdFor(member.pairId, scheduledAt), notif)
        } catch (e: SecurityException) {
            Log.w(TAG, "Missing POST_NOTIFICATIONS permission for family alert")
        }
    }
}

class FamilyAlertReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != FamilyNotify.ACTION_MISSED) return
        if (!Prefs(context).familyEnabled) return
        val pairId = intent.getStringExtra(FamilyNotify.EXTRA_PAIR) ?: return
        val slot = intent.getIntExtra(FamilyNotify.EXTRA_SLOT, -1)
        val scheduledAt = intent.getLongExtra(FamilyNotify.EXTRA_AT, 0L)
        val alertAt = intent.getLongExtra(FamilyNotify.EXTRA_ALERT_AT, 0L)
        if (slot < 0 || scheduledAt <= 0L) return
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val delayMin = Prefs(context).familyMissedMinutes
                if (delayMin <= 0) return@launch
                // Refresh from Firestore first so doses already taken while asleep don't false-alert.
                val member = FirebaseFamilySync.refreshMemberForAlert(context, pairId) ?: return@launch
                val now = System.currentTimeMillis()
                if (isFamilyDoseStillMissed(member, slot, scheduledAt, now, delayMin)) {
                    val label = member.doses.firstOrNull { it.slot == slot && it.scheduledAt == scheduledAt }?.label
                        ?: member.doses.firstOrNull { it.scheduledAt == scheduledAt }?.label
                        ?: return@launch
                    FamilyNotify.showMissedAlert(context, member, label, scheduledAt, delayMin)
                }
                FamilyNotify.scheduleForMember(context, member, maxOf(now, alertAt + 1))
            } catch (e: Throwable) {
                Log.e("FamilyAlertReceiver", "FamilyAlertReceiver failed for pair=$pairId", e)
            } finally {
                pending.finish()
            }
        }
    }
}

/** Pushes the new day's minimal dose slots at 00:05 even if the owner never opens the app. */
class FamilyRolloverReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val prefs = Prefs(context)
        if (!prefs.familyEnabled || prefs.familySharedPairIds.isEmpty()) return
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                FirebaseFamilySync.pushMyTodayStatusFromDb(context)
                FamilyNotify.scheduleDailyRollover(context)
            } catch (e: Throwable) {
                Log.e("FamilyRolloverReceiver", "Daily rollover failed", e)
            } finally {
                pending.finish()
            }
        }
    }
}

/** Sends one calm daily summary notification per linked member from fresh Firestore status. */
class FamilySummaryReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val prefs = Prefs(context)
        if (!prefs.familyEnabled || !prefs.familyDailySummaryEnabled) return
        FamilyNotify.scheduleDailySummary(context)
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val ar = prefs.lang == "ar"
                val today = java.time.LocalDate.now(ZoneId.systemDefault())
                val linked = FamilyStore.all(context)
                for (member in linked) {
                    try {
                        val fresh = FirebaseFamilySync.refreshMemberForAlert(context, member.pairId) ?: continue
                        val text = com.ahmed.dawaya.core.buildFamilyDailySummaryText(fresh, today, ar)
                        if (text != null) {
                            FamilyNotify.showDailySummary(context, fresh, text)
                        }
                    } catch (e: Throwable) {
                        Log.e("FamilySummaryReceiver", "Summary failed for pair=${member.pairId}", e)
                    }
                }
            } catch (e: Throwable) {
                Log.e("FamilySummaryReceiver", "FamilySummaryReceiver failed", e)
            } finally {
                pending.finish()
            }
        }
    }
}

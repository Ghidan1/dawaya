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
import com.ahmed.dawaya.data.Prefs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Schedules missed-dose check alerts for linked family members (on-device, no server). */
object FamilyNotify {
    const val CHANNEL = "dawaya_family"
    const val ACTION_MISSED = "com.ahmed.dawaya.FAMILY_MISSED"
    const val EXTRA_MEMBER = "member_id"
    const val EXTRA_MED = "med_id"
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

    private fun requestCodeFor(memberId: String): Int =
        700_000 + (memberId.hashCode() and 0x7FFF)

    private fun notifIdFor(memberId: String, scheduledAt: Long): Int =
        750_000 + ((memberId.hashCode() * 31 + (scheduledAt / 60_000L).toInt()) and 0x7FFF)

    private fun pending(
        ctx: Context,
        memberId: String,
        medId: Long = 0,
        scheduledAt: Long = 0,
        alertAt: Long = 0
    ): PendingIntent {
        val intent = Intent(ctx, FamilyAlertReceiver::class.java)
            .setAction(ACTION_MISSED)
            .putExtra(EXTRA_MEMBER, memberId)
            .putExtra(EXTRA_MED, medId)
            .putExtra(EXTRA_AT, scheduledAt)
            .putExtra(EXTRA_ALERT_AT, alertAt)
        return PendingIntent.getBroadcast(
            ctx,
            requestCodeFor(memberId),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    fun cancelForMember(ctx: Context, memberId: String) {
        val am = ctx.getSystemService(AlarmManager::class.java) ?: return
        am.cancel(pending(ctx, memberId))
    }

    fun scheduleForMember(
        ctx: Context,
        member: FamilyMember,
        afterMs: Long = System.currentTimeMillis()
    ) {
        cancelForMember(ctx, member.memberId)
        val delayMin = Prefs(ctx).familyMissedMinutes
        if (delayMin <= 0) return
        val next = nextFamilyMissedAlert(member, afterMs, delayMin, ZoneId.systemDefault()) ?: return
        val am = ctx.getSystemService(AlarmManager::class.java) ?: return
        val pi = pending(ctx, member.memberId, next.dose.med.id, next.dose.scheduledAt, next.alertAt)
        try {
            if (Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()) {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next.alertAt, pi)
            } else {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next.alertAt, pi)
            }
        } catch (e: SecurityException) {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next.alertAt, pi)
        }
    }

    fun rescheduleAll(ctx: Context, minAfterByMember: Map<String, Long> = emptyMap()) {
        val now = System.currentTimeMillis()
        FamilyStore.all(ctx).forEach { member ->
            try {
                val after = maxOf(now, minAfterByMember[member.memberId] ?: now)
                scheduleForMember(ctx, member, after)
            } catch (e: Throwable) {
                Log.e(TAG, "Failed to schedule family alert for ${member.memberId}", e)
            }
        }
    }

    fun showMissedAlert(ctx: Context, member: FamilyMember, medName: String, scheduledAt: Long, delayMin: Int) {
        ensureChannel(ctx)
        val ar = Prefs(ctx).lang == "ar"
        val zone = ZoneId.systemDefault()
        val fmt = DateTimeFormatter.ofPattern("h:mm a", if (ar) Locale("ar") else Locale.ENGLISH)
        val time = Instant.ofEpochMilli(scheduledAt).atZone(zone).format(fmt)
        val title = if (ar) "تذكير العائلة: ${member.name}" else "Family check-in: ${member.name}"
        val body = if (ar)
            "مر $delayMin دقيقة على ميعاد «$medName» ($time) ولم يُسجَّل أخذها بعد."
        else
            "$delayMin min past $medName ($time) with no taken update yet."
        val open = PendingIntent.getActivity(
            ctx,
            requestCodeFor(member.memberId),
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
            NotificationManagerCompat.from(ctx).notify(notifIdFor(member.memberId, scheduledAt), notif)
        } catch (e: SecurityException) {
            Log.w(TAG, "Missing POST_NOTIFICATIONS permission for family alert")
        }
    }
}

class FamilyAlertReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != FamilyNotify.ACTION_MISSED) return
        val memberId = intent.getStringExtra(FamilyNotify.EXTRA_MEMBER) ?: return
        val medId = intent.getLongExtra(FamilyNotify.EXTRA_MED, -1L)
        val scheduledAt = intent.getLongExtra(FamilyNotify.EXTRA_AT, 0L)
        val alertAt = intent.getLongExtra(FamilyNotify.EXTRA_ALERT_AT, 0L)
        if (medId < 0L || scheduledAt <= 0L) return
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val delayMin = Prefs(context).familyMissedMinutes
                val member = FamilyStore.get(context, memberId) ?: return@launch
                val now = System.currentTimeMillis()
                if (delayMin > 0 && isFamilyDoseStillMissed(member, medId, scheduledAt, now, delayMin)) {
                    val medName = member.meds.firstOrNull { it.id == medId }?.name ?: return@launch
                    FamilyNotify.showMissedAlert(context, member, medName, scheduledAt, delayMin)
                }
                val after = maxOf(now, alertAt + 1)
                FamilyNotify.scheduleForMember(context, member, after)
            } catch (e: Throwable) {
                Log.e("FamilyAlertReceiver", "FamilyAlertReceiver failed for member=$memberId", e)
            } finally {
                pending.finish()
            }
        }
    }
}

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
import com.ahmed.dawaya.DawayaWidget
import com.ahmed.dawaya.MainActivity
import com.ahmed.dawaya.R
import com.ahmed.dawaya.core.DoseInstance
import com.ahmed.dawaya.core.DoseLog
import com.ahmed.dawaya.core.DoseStatus
import com.ahmed.dawaya.core.Medication
import com.ahmed.dawaya.core.formatAmount
import com.ahmed.dawaya.core.nextDoseOf
import com.ahmed.dawaya.core.snoozedUntil
import com.ahmed.dawaya.core.stockAfterTaken
import com.ahmed.dawaya.data.DawayaDb
import com.ahmed.dawaya.data.DoseLogEntity
import com.ahmed.dawaya.data.MedicationEntity
import com.ahmed.dawaya.data.Prefs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.time.ZoneId

object Notify {
    const val CHANNEL = "dawaya_doses"
    const val ACTION_FIRE = "com.ahmed.dawaya.FIRE"
    const val ACTION_PRE = "com.ahmed.dawaya.PRE"
    const val ACTION_REPEAT = "com.ahmed.dawaya.REPEAT"
    const val ACTION_TAKEN = "com.ahmed.dawaya.TAKEN"
    const val ACTION_SNOOZE = "com.ahmed.dawaya.SNOOZE"
    const val EXTRA_MED = "med_id"
    const val EXTRA_AT = "scheduled_at"
    const val EXTRA_LEFT = "repeats_left"

    // Alarm slots per medication (unique request codes avoid PendingIntent collisions)
    private const val SLOT_MAIN = 0
    private const val SLOT_PRE = 1
    private const val SLOT_REPEAT = 2

    fun ensureChannel(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, "دوايا — الجرعات", NotificationManager.IMPORTANCE_HIGH).apply {
                    description = "Medication dose reminders"
                })
        }
    }

    private fun pending(ctx: Context, action: String, medId: Long, at: Long, slot: Int,
                        left: Int = 0): PendingIntent {
        val intent = Intent(ctx, AlarmReceiver::class.java).setAction(action)
            .putExtra(EXTRA_MED, medId).putExtra(EXTRA_AT, at).putExtra(EXTRA_LEFT, left)
        val code = (medId * 100 + slot).toInt()
        return PendingIntent.getBroadcast(
            ctx, code, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun setAlarm(ctx: Context, at: Long, pi: PendingIntent) {
        if (at <= System.currentTimeMillis()) return
        val am = ctx.getSystemService(AlarmManager::class.java)
        // Alarm-clock alarms are never deferred by battery saving, so dose
        // reminders land on the exact second (Ahmed hit 2-5 min delays).
        try {
            val show = PendingIntent.getActivity(ctx, 4242,
                Intent(ctx, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            am.setAlarmClock(AlarmManager.AlarmClockInfo(at, show), pi)
        } catch (e: Exception) {
            try {
                if (Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()) {
                    am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
                } else {
                    am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
                }
            } catch (e2: SecurityException) {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
            }
        }
    }

    private const val TAG = "DawayaNotify"

    fun cancelRepeat(ctx: Context, medId: Long) {
        val am = ctx.getSystemService(AlarmManager::class.java)
        am.cancel(pending(ctx, ACTION_REPEAT, medId, 0, SLOT_REPEAT))
    }

    fun cancelFor(ctx: Context, medId: Long) {
        val am = ctx.getSystemService(AlarmManager::class.java)
        am.cancel(pending(ctx, ACTION_FIRE, medId, 0, SLOT_MAIN))
        am.cancel(pending(ctx, ACTION_PRE, medId, 0, SLOT_PRE))
        cancelRepeat(ctx, medId)
    }

    /** Schedule the next dose alarm (+ optional -5min pre-reminder) for one medication. */
    fun scheduleMed(ctx: Context, med: Medication, logs: List<DoseLog>,
                    afterMs: Long = System.currentTimeMillis()) {
        ensureChannel(ctx)
        val am = ctx.getSystemService(AlarmManager::class.java)
        am.cancel(pending(ctx, ACTION_FIRE, med.id, 0, SLOT_MAIN))
        am.cancel(pending(ctx, ACTION_PRE, med.id, 0, SLOT_PRE))
        if (med.paused) {
            cancelRepeat(ctx, med.id)
            return
        }
        val next = nextDoseOf(med, logs, afterMs, ZoneId.systemDefault()) ?: return
        setAlarm(ctx, next.effectiveAt, pending(ctx, ACTION_FIRE, med.id, next.scheduledAt, SLOT_MAIN))
        val preMin = Prefs(ctx).preMinutes
        if (preMin > 0) {
            val preAt = next.effectiveAt - preMin * 60_000L
            if (preAt > System.currentTimeMillis()) {
                setAlarm(ctx, preAt, pending(ctx, ACTION_PRE, med.id, next.scheduledAt, SLOT_PRE))
            }
        }
    }

    suspend fun rescheduleAll(ctx: Context, minAfterByMed: Map<Long, Long> = emptyMap()) {
        val dao = DawayaDb.get(ctx).dao()
        val logs = dao.allLogs().map { it.toItem() }
        val meds = dao.allMeds().map { it.toItem() }
        val now = System.currentTimeMillis()
        meds.forEach { med ->
            try {
                val after = maxOf(now, minAfterByMed[med.id] ?: now)
                scheduleMed(ctx, med, logs, after)
            } catch (e: Throwable) {
                Log.e(TAG, "Failed to schedule med ${med.id}", e)
            }
        }
        DawayaWidget.refresh(ctx)
        val prefs = Prefs(ctx)
        if (prefs.familyEnabled && prefs.familySharedPairIds.isNotEmpty()) {
            com.ahmed.dawaya.data.FirebaseFamilySync.pushMyTodayStatus(ctx, meds, logs)
        }
    }

    private fun notifId(medId: Long, at: Long, kind: Int = 0): Int =
        (medId * 10000 + (at / 60_000L % 900) * 10 + kind).toInt()

    fun showDose(ctx: Context, med: Medication, scheduledAt: Long, pre: Boolean = false, repeat: Boolean = false, repeatsLeft: Int = 1) {
        ensureChannel(ctx)
        val ar = Prefs(ctx).lang == "ar"
        val open = PendingIntent.getActivity(
            ctx, (med.id * 100 + 9).toInt(),
            Intent(ctx, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val doseText = "${formatAmount(med.amount)} × ${formLabel(med, ar)}"
        val title = when {
            pre -> if (ar) "بعد ${Prefs(ctx).preMinutes} دقايق: ${med.name}" else "In ${Prefs(ctx).preMinutes} minutes: ${med.name}"
            repeat -> if (ar) "لسه ما أخدتش ${med.name}" else "Still not taken: ${med.name}"
            else -> if (ar) "ميعاد ${med.name}" else "Time for ${med.name}"
        }
        val builder = NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(title)
            .setContentText(doseText + foodSuffix(med, ar))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setAutoCancel(true)
            .setContentIntent(open)
        if (!pre) {
            builder.addAction(0, if (ar) "أخدتها ✓" else "Taken",
                pending(ctx, ACTION_TAKEN, med.id, scheduledAt, 3))
            val snoozeMin = Prefs(ctx).repeatMinutes.takeIf { it > 0 } ?: 15
            builder.addAction(0, if (ar) "أجلها $snoozeMin دقيقة" else "Snooze ${snoozeMin}m",
                pending(ctx, ACTION_SNOOZE, med.id, scheduledAt, 4))
        }
        try {
            // Repeat intervals (10/15/30/60) are all multiples of 5 minutes, so a
            // time-based kind collided and each repeat replaced the previous one.
            // repeatsLeft (5..1) gives every repeat its own stable kind 2..6.
            val kind = when { pre -> 1; repeat -> 2 + (5 - repeatsLeft.coerceIn(1, 5)); else -> 0 }
            NotificationManagerCompat.from(ctx).notify(notifId(med.id, scheduledAt, kind), builder.build())
        } catch (e: SecurityException) { }
    }

    fun cancelNotification(ctx: Context, medId: Long, at: Long) {
        // Clear pre + main + every repeat variant for this dose at once.
        for (kind in 0..7) NotificationManagerCompat.from(ctx).cancel(notifId(medId, at, kind))
    }

    fun scheduleRepeat(ctx: Context, medId: Long, scheduledAt: Long,
                       left: Int = Prefs(ctx).repeatCount) {
        val mins = Prefs(ctx).repeatMinutes
        if (mins <= 0 || left <= 0) return
        setAlarm(ctx, System.currentTimeMillis() + mins * 60_000L,
            pending(ctx, ACTION_REPEAT, medId, scheduledAt, SLOT_REPEAT, left))
    }

    private fun formLabel(med: Medication, ar: Boolean): String = when (med.form.name) {
        "TABLET" -> if (ar) "قرص" else "tablet"
        "HALF_TABLET" -> if (ar) "نص قرص" else "half tablet"
        "CAPSULE" -> if (ar) "كبسولة" else "capsule"
        "SPOON" -> if (ar) "معلقة" else "spoon"
        "DROPS" -> if (ar) "نقط" else "drops"
        "INJECTION" -> if (ar) "حقنة" else "injection"
        else -> if (ar) "بخاخ" else "inhaler"
    }

    private fun foodSuffix(med: Medication, ar: Boolean): String = when (med.food.name) {
        "BEFORE_FOOD" -> if (ar) "، قبل الأكل" else ", before food"
        "AFTER_FOOD" -> if (ar) "، بعد الأكل" else ", after food"
        "BEDTIME" -> if (ar) "، قبل النوم" else ", at bedtime"
        else -> ""
    }
}

class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        val medId = intent.getLongExtra(Notify.EXTRA_MED, -1)
        val at = intent.getLongExtra(Notify.EXTRA_AT, 0)
        if (medId < 0) return
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val dao = DawayaDb.get(context).dao()
                val med = dao.med(medId)?.toItem() ?: return@launch
                val existing = dao.logFor(medId, at)?.toItem()
                when (action) {
                    Notify.ACTION_PRE -> {
                        if (existing?.status != DoseStatus.TAKEN && existing?.status != DoseStatus.SKIPPED && !med.paused)
                            Notify.showDose(context, med, at, pre = true)
                    }
                    Notify.ACTION_FIRE -> {
                        if (existing?.status != DoseStatus.TAKEN && existing?.status != DoseStatus.SKIPPED && !med.paused) {
                            Notify.showDose(context, med, at)
                            Notify.scheduleRepeat(context, medId, at)
                        }
                        val firedAt = existing?.snoozedUntil ?: at
                        Notify.rescheduleAll(context, mapOf(medId to maxOf(System.currentTimeMillis(), firedAt + 1)))
                    }
                    Notify.ACTION_REPEAT -> {
                        val snoozeActive = (existing?.snoozedUntil ?: 0) > System.currentTimeMillis()
                        if (existing?.status != DoseStatus.TAKEN && existing?.status != DoseStatus.SKIPPED
                            && !snoozeActive && !med.paused) {
                            val left = intent.getIntExtra(Notify.EXTRA_LEFT, 1)
                            Notify.showDose(context, med, at, repeat = true, repeatsLeft = left)
                            if (left > 1) Notify.scheduleRepeat(context, medId, at, left - 1)
                        }
                    }
                    Notify.ACTION_TAKEN -> {
                        val now = System.currentTimeMillis()
                        val log = DoseLog(existing?.id ?: 0, medId, at, DoseStatus.TAKEN, takenAt = now)
                        dao.upsertLogUnique(DoseLogEntity.of(log))
                        if (existing?.status != DoseStatus.TAKEN) {
                            stockAfterTaken(med)?.let { dao.updateMed(MedicationEntity.of(med.copy(stockRemaining = it))) }
                        }
                        Notify.cancelRepeat(context, medId)
                        Notify.cancelNotification(context, medId, at)
                        Notify.rescheduleAll(context)
                    }
                    Notify.ACTION_SNOOZE -> {
                        val until = snoozedUntil(at, System.currentTimeMillis(),
                            Prefs(context).repeatMinutes.takeIf { it > 0 } ?: 15)
                        val log = DoseLog(existing?.id ?: 0, medId, at, DoseStatus.SNOOZED, snoozedUntil = until)
                        dao.upsertLogUnique(DoseLogEntity.of(log))
                        Notify.cancelRepeat(context, medId)
                        Notify.cancelNotification(context, medId, at)
                        Notify.rescheduleAll(context)
                    }
                }
            } catch (e: Throwable) {
                Log.e("AlarmReceiver", "AlarmReceiver failed for action=$action medId=$medId", e)
            } finally { pending.finish() }
        }
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                Notify.rescheduleAll(context)
                FamilyNotify.rescheduleAll(context)
                if (Prefs(context).familyEnabled) {
                    com.ahmed.dawaya.data.FirebaseFamilySync.startWatchingAll(context)
                    com.ahmed.dawaya.data.FirebaseFamilySync.startListeningForRings(context)
                    RingListenerService.syncState(context)
                }
                scheduleDailyUpdateCheck(context)
                scheduleFriendlyReminder(context)
                scheduleLowStockCheck(context)
            } catch (e: Throwable) {
                Log.e("BootReceiver", "BootReceiver failed for action=${intent.action}", e)
            } finally { pending.finish() }
        }
    }
}

/** Shared dose actions used by the UI (keeps stock + alarms consistent). */
object DoseActions {
    suspend fun markTaken(ctx: Context, dose: DoseInstance) {
        val dao = DawayaDb.get(ctx).dao()
        val now = System.currentTimeMillis()
        dao.upsertLogUnique(DoseLogEntity.of(
            DoseLog(dose.log?.id ?: 0, dose.med.id, dose.scheduledAt, DoseStatus.TAKEN, takenAt = now)))
        if (!dose.taken) {
            stockAfterTaken(dose.med)?.let {
                dao.updateMed(MedicationEntity.of(dose.med.copy(stockRemaining = it)))
            }
        }
        Notify.cancelRepeat(ctx, dose.med.id)
        Notify.cancelNotification(ctx, dose.med.id, dose.scheduledAt)
        Notify.rescheduleAll(ctx)
    }

    suspend fun undoTaken(ctx: Context, dose: DoseInstance) {
        val dao = DawayaDb.get(ctx).dao()
        dose.log?.let { dao.deleteLog(it.id) }
        com.ahmed.dawaya.core.stockAfterUndo(dose.med)?.let {
            dao.updateMed(MedicationEntity.of(dose.med.copy(stockRemaining = it)))
        }
        Notify.rescheduleAll(ctx)
    }

    suspend fun markSkipped(ctx: Context, dose: DoseInstance) {
        val dao = DawayaDb.get(ctx).dao()
        dao.upsertLogUnique(DoseLogEntity.of(
            DoseLog(dose.log?.id ?: 0, dose.med.id, dose.scheduledAt, DoseStatus.SKIPPED)))
        Notify.cancelRepeat(ctx, dose.med.id)
        Notify.cancelNotification(ctx, dose.med.id, dose.scheduledAt)
        Notify.rescheduleAll(ctx)
    }

    suspend fun snooze(ctx: Context, dose: DoseInstance, minutes: Int = 15) {
        val dao = DawayaDb.get(ctx).dao()
        val until = snoozedUntil(dose.scheduledAt, System.currentTimeMillis(), minutes)
        dao.upsertLogUnique(DoseLogEntity.of(
            DoseLog(dose.log?.id ?: 0, dose.med.id, dose.scheduledAt, DoseStatus.SNOOZED, snoozedUntil = until)))
        Notify.cancelRepeat(ctx, dose.med.id)
        Notify.cancelNotification(ctx, dose.med.id, dose.scheduledAt)
        Notify.rescheduleAll(ctx)
    }
}

/** Friendly colloquial reminder every 6 hours (Ahmed's request). */
class FriendlyReminderReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent?) {
        val prefs = Prefs(ctx)
        if (!prefs.friendlyReminder) return
        scheduleFriendlyReminder(ctx)
        val hour = java.time.LocalTime.now().hour
        if (hour < 8) return   // quiet overnight; 23:00 reminder is allowed
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val dao = DawayaDb.get(ctx).dao()
                val meds = dao.allMeds().map { it.toItem() }
                val logs = dao.allLogs().map { it.toItem() }
                val zone = ZoneId.systemDefault()
                val today = java.time.LocalDate.now(zone)
                val doses = com.ahmed.dawaya.core.doseInstances(meds, logs, today, today, zone)
                val remaining = doses.count { !it.taken && !it.skipped }
                val ar = prefs.lang == "ar"
                val phrasesAr = listOf(
                    "صحتك أمانة يا بطل، متنساش دواك 💊",
                    "جرعة صغيرة النهاردة، راحة كبيرة بكرة 🌿",
                    "دواك بيحبك ومستنيك في ميعاده ❤️",
                    "خطوة صغيرة لصحتك، خد جرعتك وارتاح 😊",
                    "إحنا معاك، فاكر دواك النهاردة؟ 💪",
                    "صحتك تستاهل دقيقة من وقتك 🌸")
                val phrasesEn = listOf(
                    "Your health matters — don't forget your meds 💊",
                    "A small dose today, a better tomorrow 🌿",
                    "Your medicine is waiting for you ❤️",
                    "One small step for your health 😊")
                val idx = ((System.currentTimeMillis() / (6 * 3600_000L)) %
                    (if (ar) phrasesAr.size else phrasesEn.size)).toInt()
                val body = when {
                    remaining > 0 && ar -> "${phrasesAr[idx]} لسه عندك $remaining جرعة النهاردة."
                    remaining > 0 -> "${phrasesEn[idx]} $remaining dose(s) left today."
                    ar -> "برافو، خلصت جرعات النهاردة كلها 🎉 ارتاح بقى."
                    else -> "All done for today 🎉 Rest well."
                }
                val nm = ctx.getSystemService(NotificationManager::class.java)
                val channel = "dawaya_friendly"
                if (nm.getNotificationChannel(channel) == null) {
                    nm.createNotificationChannel(NotificationChannel(
                        channel, "دوايا — تذكير لطيف", NotificationManager.IMPORTANCE_DEFAULT))
                }
                val open = PendingIntent.getActivity(ctx, 5151,
                    Intent(ctx, MainActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
                val notif = NotificationCompat.Builder(ctx, channel)
                    .setSmallIcon(R.mipmap.ic_launcher)
                    .setContentTitle(if (ar) "دوايا بيطمن عليك 💊" else "Dawaya checking in 💊")
                    .setContentText(body)
                    .setStyle(NotificationCompat.BigTextStyle().bigText(body))
                    .setAutoCancel(true).setContentIntent(open).build()
                try { NotificationManagerCompat.from(ctx).notify(5151, notif) }
                catch (e: SecurityException) { }
            } catch (e: Throwable) {
                Log.e("FriendlyReminder", "FriendlyReminderReceiver failed", e)
            } finally { pending.finish() }
        }
    }
}

/** Fixed friendly-reminder times chosen by Ahmed: 11:00, 17:00, 23:00. */
fun scheduleFriendlyReminder(ctx: Context) {
    val am = ctx.getSystemService(AlarmManager::class.java) ?: return
    val pi = PendingIntent.getBroadcast(ctx, 5150,
        Intent(ctx, FriendlyReminderReceiver::class.java),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    if (!Prefs(ctx).friendlyReminder) { am.cancel(pi); return }
    val zone = ZoneId.systemDefault()
    val now = java.time.ZonedDateTime.now(zone)
    val hours = listOf(11, 17, 23)
    var next = hours.map { now.toLocalDate().atTime(it, 0).atZone(zone) }
        .firstOrNull { it.isAfter(now.plusMinutes(1)) }
    if (next == null) next = now.toLocalDate().plusDays(1).atTime(11, 0).atZone(zone)
    val triggerAt = next.toInstant().toEpochMilli()
    try {
        am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi)
    } catch (e: SecurityException) {
        am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi)
    }
}

/** Low-stock alert: twice daily when 3 or fewer remain (Ahmed's request). */
class LowStockReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent?) {
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val ar = Prefs(ctx).lang == "ar"
                val low = DawayaDb.get(ctx).dao().allMeds().map { it.toItem() }
                    .filter { !it.paused && (it.stockRemaining ?: 99.0) <= 3.0 }
                if (low.isEmpty()) return@launch
                val nm = ctx.getSystemService(NotificationManager::class.java)
                val channel = "dawaya_stock"
                if (nm.getNotificationChannel(channel) == null) {
                    nm.createNotificationChannel(NotificationChannel(
                        channel, "دوايا — المخزون", NotificationManager.IMPORTANCE_DEFAULT))
                }
                val open = PendingIntent.getActivity(ctx, 6161,
                    Intent(ctx, MainActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
                low.forEachIndexed { i, med ->
                    val left = med.stockRemaining ?: 0.0
                    val leftText = if (left % 1.0 == 0.0) left.toInt().toString() else left.toString()
                    val title = if (ar) "مخزون «${med.name}» قرب يخلص 💊"
                                else "«${med.name}» is running low 💊"
                    val body = if (ar) "فاضل $leftText بس، جبت منه تاني؟ نزود المخزون؟"
                               else "Only $leftText left. Got more? Shall we top up the stock?"
                    val notif = NotificationCompat.Builder(ctx, channel)
                        .setSmallIcon(R.mipmap.ic_launcher)
                        .setContentTitle(title).setContentText(body)
                        .setStyle(NotificationCompat.BigTextStyle().bigText(body))
                        .setAutoCancel(true).setContentIntent(open).build()
                    try { NotificationManagerCompat.from(ctx).notify(6161 + i, notif) }
                    catch (e: SecurityException) { }
                }
            } catch (e: Throwable) {
                Log.e("LowStockReceiver", "LowStockReceiver failed", e)
            } finally { pending.finish() }
        }
    }
}

fun scheduleLowStockCheck(ctx: Context) {
    val am = ctx.getSystemService(AlarmManager::class.java) ?: return
    val pi = PendingIntent.getBroadcast(ctx, 6160,
        Intent(ctx, LowStockReceiver::class.java),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    // Twice daily: every 12 hours starting ~10:00.
    val now = java.time.LocalDateTime.now()
    var first = now.toLocalDate().atTime(10, 0)
    if (first.isBefore(now)) first = first.plusHours(12)
    if (first.isBefore(now)) first = first.plusHours(12)
    val trigger = first.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
    am.setInexactRepeating(AlarmManager.RTC_WAKEUP, trigger, 12 * 3600_000L, pi)
}

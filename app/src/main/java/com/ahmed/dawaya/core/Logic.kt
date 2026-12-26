package com.ahmed.dawaya.core

import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import kotlin.math.ceil

enum class DoseForm { TABLET, HALF_TABLET, CAPSULE, SPOON, DROPS, INJECTION, INHALER }
enum class FoodRelation { BEFORE_FOOD, AFTER_FOOD, BEDTIME, NONE }
enum class ScheduleType { TIMES, INTERVAL }
enum class DoseStatus { TAKEN, SKIPPED, SNOOZED }

data class Medication(
    val id: Long = 0,
    val name: String,
    val form: DoseForm = DoseForm.TABLET,
    val amount: Double = 1.0,
    val scheduleType: ScheduleType = ScheduleType.TIMES,
    val timesMinutes: List<Int> = listOf(8 * 60),
    val intervalHours: Int = 8,
    val intervalStartMinute: Int = 6 * 60,
    /** bit 0 = Monday .. bit 6 = Sunday (DayOfWeek.value - 1). 0 = every day. */
    val daysMask: Int = 0,
    val food: FoodRelation = FoodRelation.NONE,
    val startEpochDay: Long = LocalDate.now().toEpochDay(),
    /** 0 = continuous, otherwise course length in days from start date. */
    val courseDays: Int = 0,
    val stockRemaining: Double? = null,
    val note: String = "",
    val paused: Boolean = false,
    val createdAt: Long = System.currentTimeMillis()
)

data class DoseLog(
    val id: Long = 0,
    val medId: Long,
    val scheduledAt: Long,
    val status: DoseStatus,
    val takenAt: Long? = null,
    val snoozedUntil: Long? = null
)

/** One concrete dose generated from a medication schedule, with its log if any. */
data class DoseInstance(
    val med: Medication,
    val scheduledAt: Long,
    val log: DoseLog? = null
) {
    val effectiveAt: Long get() = log?.snoozedUntil ?: scheduledAt
    val taken: Boolean get() = log?.status == DoseStatus.TAKEN
    val skipped: Boolean get() = log?.status == DoseStatus.SKIPPED
    fun isMissed(now: Long): Boolean = !taken && !skipped && effectiveAt < now
}

fun Medication.activeOn(date: LocalDate): Boolean {
    val start = LocalDate.ofEpochDay(startEpochDay)
    if (date.isBefore(start)) return false
    if (courseDays > 0 && !date.isBefore(start.plusDays(courseDays.toLong()))) return false
    if (daysMask != 0) {
        val bit = 1 shl (date.dayOfWeek.value - 1)
        if (daysMask and bit == 0) return false
    }
    return true
}

/** Scheduled dose times (epoch millis) of [med] on [date]. Paused meds generate nothing. */
fun dosesForDate(med: Medication, date: LocalDate, zone: ZoneId): List<Long> {
    if (med.paused || !med.activeOn(date)) return emptyList()
    return when (med.scheduleType) {
        ScheduleType.TIMES -> med.timesMinutes.distinct().sorted().map { minute ->
            date.atTime(LocalTime.of(minute / 60, minute % 60)).atZone(zone).toInstant().toEpochMilli()
        }
        ScheduleType.INTERVAL -> {
            val step = med.intervalHours.coerceIn(1, 24).toLong()
            val anchor = LocalDate.ofEpochDay(med.startEpochDay)
                .atTime(LocalTime.of(med.intervalStartMinute / 60, med.intervalStartMinute % 60))
            val dayStart = date.atStartOfDay()
            val dayEnd = date.plusDays(1).atStartOfDay()
            // First k with anchor + k*step >= dayStart (approx then adjust).
            var k = if (anchor.isBefore(dayStart)) {
                val hours = java.time.Duration.between(anchor, dayStart).toHours()
                (hours / step).coerceAtLeast(0)
            } else 0L
            while (anchor.plusHours(k * step).isBefore(dayStart)) k++
            while (k > 0 && !anchor.plusHours((k - 1) * step).isBefore(dayStart)) k--
            val out = mutableListOf<Long>()
            var t: LocalDateTime = anchor.plusHours(k * step)
            while (t.isBefore(dayEnd)) {
                if (!t.isBefore(dayStart)) out += t.atZone(zone).toInstant().toEpochMilli()
                k++; t = anchor.plusHours(k * step)
            }
            out
        }
    }
}

fun doseInstances(
    meds: List<Medication>, logs: List<DoseLog>,
    from: LocalDate, toInclusive: LocalDate, zone: ZoneId
): List<DoseInstance> {
    val byKey = logs.associateBy { it.medId to it.scheduledAt }
    val out = mutableListOf<DoseInstance>()
    var date = from
    while (!date.isAfter(toInclusive)) {
        for (med in meds) for (at in dosesForDate(med, date, zone)) {
            out += DoseInstance(med, at, byKey[med.id to at])
        }
        date = date.plusDays(1)
    }
    return out.sortedBy { it.effectiveAt }
}

/** Adherence over doses already due: taken / due. Null when nothing was due yet. */
fun adherence(instances: List<DoseInstance>, now: Long): Double? {
    val due = instances.filter { it.effectiveAt <= now }
    if (due.isEmpty()) return null
    return due.count { it.taken }.toDouble() / due.size
}

/** Average doses per day (accounts for selected weekdays). */
fun dosesPerDay(med: Medication): Double {
    val dayFactor = if (med.daysMask == 0) 1.0
        else Integer.bitCount(med.daysMask).toDouble() / 7.0
    val perDay = when (med.scheduleType) {
        ScheduleType.TIMES -> med.timesMinutes.distinct().size.toDouble()
        ScheduleType.INTERVAL -> 24.0 / med.intervalHours.coerceIn(1, 24)
    }
    return perDay * dayFactor
}

/** Days of stock left, or null when stock is not tracked. */
fun stockDaysLeft(med: Medication): Double? {
    val stock = med.stockRemaining ?: return null
    val dailyUse = dosesPerDay(med) * med.amount
    if (dailyUse <= 0) return null
    return stock / dailyUse
}

/** Warn when stock runs out within 2 days. */
fun stockWarning(med: Medication): Boolean {
    val days = stockDaysLeft(med) ?: return false
    return !med.paused && days <= 2.0
}

fun stockAfterTaken(med: Medication): Double? =
    med.stockRemaining?.let { (it - med.amount).coerceAtLeast(0.0) }

fun stockAfterUndo(med: Medication): Double? =
    med.stockRemaining?.let { it + med.amount }

/** Snooze: 15 minutes after the later of (due time, now). */
fun snoozedUntil(scheduledAt: Long, now: Long, minutes: Int = 15): Long =
    maxOf(scheduledAt, now) + minutes * 60_000L

/** Next upcoming dose (not taken/skipped, effective time in the future). */
fun nextDose(meds: List<Medication>, logs: List<DoseLog>, now: Long, zone: ZoneId): DoseInstance? {
    val today = java.time.Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    return doseInstances(meds, logs, today.minusDays(1), today.plusDays(14), zone)
        .filter { !it.taken && !it.skipped && it.effectiveAt > now }
        .minByOrNull { it.effectiveAt }
}

/** Next dose of one medication, for alarm scheduling. */
fun nextDoseOf(med: Medication, logs: List<DoseLog>, now: Long, zone: ZoneId): DoseInstance? =
    nextDose(listOf(med), logs.filter { it.medId == med.id }, now, zone)

fun formatAmount(amount: Double): String =
    if (amount == amount.toLong().toDouble()) amount.toLong().toString()
    else amount.toString().trimEnd('0').trimEnd('.')

// ---------- Backup JSON (strict) ----------

fun backupToJson(meds: List<Medication>, logs: List<DoseLog>): String {
    val root = JSONObject()
    root.put("app", "dawaya"); root.put("version", 1)
    val medsArr = JSONArray()
    for (m in meds) medsArr.put(JSONObject().apply {
        put("id", m.id); put("name", m.name); put("form", m.form.name)
        put("amount", m.amount); put("scheduleType", m.scheduleType.name)
        put("timesMinutes", JSONArray(m.timesMinutes)); put("intervalHours", m.intervalHours)
        put("intervalStartMinute", m.intervalStartMinute); put("daysMask", m.daysMask)
        put("food", m.food.name); put("startEpochDay", m.startEpochDay)
        put("courseDays", m.courseDays)
        if (m.stockRemaining != null) put("stockRemaining", m.stockRemaining)
        put("note", m.note); put("paused", m.paused); put("createdAt", m.createdAt)
    })
    root.put("medications", medsArr)
    val logsArr = JSONArray()
    for (l in logs) logsArr.put(JSONObject().apply {
        put("id", l.id); put("medId", l.medId); put("scheduledAt", l.scheduledAt)
        put("status", l.status.name)
        if (l.takenAt != null) put("takenAt", l.takenAt)
        if (l.snoozedUntil != null) put("snoozedUntil", l.snoozedUntil)
    })
    root.put("logs", logsArr)
    return root.toString(2)
}

/** Throws IllegalArgumentException on anything invalid; never partially imports. */
fun backupFromJson(text: String): Pair<List<Medication>, List<DoseLog>> {
    val root = try { JSONObject(text) } catch (e: Exception) {
        throw IllegalArgumentException("not json")
    }
    require(root.optString("app") == "dawaya") { "not a Dawaya backup" }
    require(root.optInt("version", -1) == 1) { "unsupported version" }
    val medsArr = root.optJSONArray("medications") ?: throw IllegalArgumentException("no medications")
    val logsArr = root.optJSONArray("logs") ?: throw IllegalArgumentException("no logs")
    val meds = mutableListOf<Medication>()
    for (i in 0 until medsArr.length()) {
        val o = medsArr.optJSONObject(i) ?: throw IllegalArgumentException("bad medication")
        val name = o.optString("name").trim()
        require(name.isNotEmpty()) { "medication without name" }
        val timesArr = o.optJSONArray("timesMinutes") ?: JSONArray()
        val times = (0 until timesArr.length()).map { timesArr.optInt(it, -1) }
        require(times.all { it in 0..1439 }) { "bad time" }
        val amount = o.optDouble("amount", 1.0)
        require(amount > 0 && amount <= 100) { "bad amount" }
        meds += Medication(
            id = o.optLong("id", 0), name = name,
            form = runCatching { DoseForm.valueOf(o.optString("form")) }.getOrDefault(DoseForm.TABLET),
            amount = amount,
            scheduleType = runCatching { ScheduleType.valueOf(o.optString("scheduleType")) }
                .getOrDefault(ScheduleType.TIMES),
            timesMinutes = times.ifEmpty { listOf(8 * 60) },
            intervalHours = o.optInt("intervalHours", 8).coerceIn(1, 24),
            intervalStartMinute = o.optInt("intervalStartMinute", 360).coerceIn(0, 1439),
            daysMask = o.optInt("daysMask", 0) and 0x7F,
            food = runCatching { FoodRelation.valueOf(o.optString("food")) }.getOrDefault(FoodRelation.NONE),
            startEpochDay = o.optLong("startEpochDay", LocalDate.now().toEpochDay()),
            courseDays = o.optInt("courseDays", 0).coerceIn(0, 3650),
            stockRemaining = if (o.has("stockRemaining") && !o.isNull("stockRemaining"))
                o.optDouble("stockRemaining").takeIf { it >= 0 } else null,
            note = o.optString("note"), paused = o.optBoolean("paused", false),
            createdAt = o.optLong("createdAt", System.currentTimeMillis())
        )
    }
    val medIds = meds.map { it.id }.toSet()
    val logs = mutableListOf<DoseLog>()
    for (i in 0 until logsArr.length()) {
        val o = logsArr.optJSONObject(i) ?: throw IllegalArgumentException("bad log")
        val medId = o.optLong("medId", -1)
        require(medId in medIds) { "log for unknown medication" }
        val status = runCatching { DoseStatus.valueOf(o.optString("status")) }.getOrNull()
            ?: throw IllegalArgumentException("bad status")
        logs += DoseLog(
            id = o.optLong("id", 0), medId = medId,
            scheduledAt = o.optLong("scheduledAt", 0), status = status,
            takenAt = if (o.has("takenAt") && !o.isNull("takenAt")) o.optLong("takenAt") else null,
            snoozedUntil = if (o.has("snoozedUntil") && !o.isNull("snoozedUntil"))
                o.optLong("snoozedUntil") else null
        )
    }
    return meds to logs
}

/** Whole days until stock ends, rounded up, for display. */
fun stockDaysDisplay(med: Medication): Int? = stockDaysLeft(med)?.let { ceil(it).toInt() }

/** Compare dotted versions: >0 if [a] newer than [b]. */
fun compareVersions(a: String, b: String): Int {
    val pa = a.trim().removePrefix("v").split(".").map { it.filter { c -> c.isDigit() }.toIntOrNull() ?: 0 }
    val pb = b.trim().removePrefix("v").split(".").map { it.filter { c -> c.isDigit() }.toIntOrNull() ?: 0 }
    for (i in 0 until maxOf(pa.size, pb.size)) {
        val d = pa.getOrElse(i) { 0 } - pb.getOrElse(i) { 0 }
        if (d != 0) return d
    }
    return 0
}

/** Consecutive days (ending today or yesterday) with all due doses taken. */
fun adherenceStreak(
    meds: List<Medication>,
    logs: List<DoseLog>,
    today: LocalDate,
    now: Long,
    zone: ZoneId
): Int {
    var streak = 0
    for (offset in 0..30) {
        val date = today.minusDays(offset.toLong())
        val due = doseInstances(meds, logs, date, date, zone).filter { it.effectiveAt <= now }
        if (due.isEmpty()) {
            if (offset == 0) continue else break
        }
        if (due.all { it.taken }) streak++ else break
    }
    return streak
}

/**
 * Single focus dose for the compact Next Dose widget:
 * prefers the earliest missed/overdue dose today, otherwise the earliest upcoming dose today.
 */
fun focusDoseForToday(
    meds: List<Medication>,
    logs: List<DoseLog>,
    today: LocalDate,
    now: Long,
    zone: ZoneId
): DoseInstance? {
    val remaining = doseInstances(meds, logs, today, today, zone)
        .filter { !it.taken && !it.skipped }
    if (remaining.isEmpty()) return null
    val overdue = remaining.filter { it.effectiveAt <= now }.minByOrNull { it.effectiveAt }
    return overdue ?: remaining.minByOrNull { it.effectiveAt }
}

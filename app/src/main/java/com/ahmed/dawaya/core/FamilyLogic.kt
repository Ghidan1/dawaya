package com.ahmed.dawaya.core

import org.json.JSONArray
import org.json.JSONObject
import java.security.SecureRandom
import java.time.LocalDate
import java.time.ZoneId
import java.util.Random

const val PAIRING_CODE_TTL_MS = 10 * 60_000L
const val RING_DAILY_LIMIT = 3
const val RING_AUTO_STOP_SECONDS = 30
const val RING_MAX_AGE_MS = 5 * 60_000L
private const val CODE_ALPHABET = "23456789ABCDEFGHJKMNPQRSTUVWXYZ"

enum class FamilyConnectionState { CONNECTED, NOT_CONNECTED }
enum class FamilyDoseState { TAKEN, SKIPPED, UPCOMING, DUE, MISSED_OVERDUE }

/** Short-lived 6-char pairing code (e.g. "K7M-492") with explicit expiry. */
data class PairingCode(
    val code: String,
    val pairId: String,
    val createdAt: Long,
    val expiresAt: Long
) {
    fun isExpired(now: Long): Boolean = now >= expiresAt
    fun remainingSeconds(now: Long): Long = ((expiresAt - now).coerceAtLeast(0L)) / 1000L
}

/**
 * Minimal today-only dose status shared with a linked watcher.
 * Never includes notes, stock counts, full history, phone numbers, emails, or accounts.
 */
data class FamilyDoseSlot(
    val slot: Int,
    val label: String,
    val scheduledAt: Long,
    val effectiveAt: Long,
    val status: String // "PENDING", "TAKEN", "SKIPPED", "SNOOZED"
) {
    val taken: Boolean get() = status == "TAKEN"
    val skipped: Boolean get() = status == "SKIPPED"
}

data class FamilyDayStats(
    val date: String, // "YYYY-MM-DD"
    val taken: Int,
    val total: Int
)

data class FamilyDayDetail(
    val date: String,
    val taken: Int,
    val total: Int,
    val missedLabels: List<String> = emptyList()
)

data class FamilyWeekDayView(
    val date: LocalDate,
    val taken: Int,
    val total: Int,
    val missedLabels: List<String> = emptyList()
) {
    val pct: Int? get() = if (total > 0) (taken * 100 / total).coerceIn(0, 100) else null
}

data class FamilyMember(
    val pairId: String,
    val ownerUid: String,
    val name: String,
    val todayDate: String,
    val doses: List<FamilyDoseSlot>,
    val updatedAt: Long? = null,
    val state: FamilyConnectionState = FamilyConnectionState.CONNECTED,
    val ringConsent: Boolean = false,
    val ringDate: String = "",
    val ringCount: Int = 0,
    val weekStats: List<FamilyDayStats> = emptyList()
)

data class RingLogEntry(
    val id: String,
    val pairId: String,
    val peerName: String,
    val label: String,
    val at: Long,
    val direction: String // "SENT" or "RECEIVED"
)

data class FamilyTodaySummary(
    val total: Int,
    val taken: Int,
    val skipped: Int,
    val missedOverdue: Int
)

data class FamilyMissedAlert(
    val member: FamilyMember,
    val dose: FamilyDoseSlot,
    val alertAt: Long
)

sealed class FamilySyncResult<out T> {
    data class Ok<T>(val value: T) : FamilySyncResult<T>()
    data object NotEnabled : FamilySyncResult<Nothing>()
    data class Error(val reason: String) : FamilySyncResult<Nothing>()
}

/** Generate a short-lived 6-char pairing code without ambiguous characters (0/O/1/I/L). */
fun generatePairingCode(
    pairId: String,
    now: Long = System.currentTimeMillis(),
    ttlMs: Long = PAIRING_CODE_TTL_MS,
    random: Random = SecureRandom()
): PairingCode {
    val chars = CharArray(6) { CODE_ALPHABET[random.nextInt(CODE_ALPHABET.length)] }
    val code = "${chars[0]}${chars[1]}${chars[2]}-${chars[3]}${chars[4]}${chars[5]}"
    return PairingCode(code = code, pairId = pairId, createdAt = now, expiresAt = now + ttlMs)
}

/** Normalize user-typed pairing code to "XXX-XXX", or return null if invalid. */
fun normalizePairingCode(raw: String): String? {
    val clean = raw.uppercase().filter { it.isLetterOrDigit() }
    if (clean.length != 6) return null
    if (!clean.all { it in CODE_ALPHABET }) return null
    return "${clean.substring(0, 3)}-${clean.substring(3, 6)}"
}

/**
 * Build today's minimal dose slots for remote sync.
 * Strips notes, stock, full history, and (when [genericLabels] is true) medication names.
 */
fun buildMinimalTodayDoses(
    meds: List<Medication>,
    logs: List<DoseLog>,
    today: LocalDate,
    zone: ZoneId,
    genericLabels: Boolean,
    ar: Boolean
): List<FamilyDoseSlot> {
    val instances = doseInstances(meds, logs, today, today, zone)
    return instances.take(24).mapIndexed { idx, dose ->
        val slot = idx + 1
        val label = if (genericLabels) {
            if (ar) "الجرعة $slot" else "Dose $slot"
        } else {
            dose.med.name.trim().take(40).ifEmpty { if (ar) "الجرعة $slot" else "Dose $slot" }
        }
        val status = when (dose.log?.status) {
            DoseStatus.TAKEN -> "TAKEN"
            DoseStatus.SKIPPED -> "SKIPPED"
            DoseStatus.SNOOZED -> "SNOOZED"
            null -> "PENDING"
        }
        FamilyDoseSlot(
            slot = slot,
            label = label,
            scheduledAt = dose.scheduledAt,
            effectiveAt = dose.effectiveAt,
            status = status
        )
    }
}

/** True when the synced snapshot is from a previous date (midnight rollover hasn't synced yet). */
fun isMemberTodayStale(member: FamilyMember, today: LocalDate): Boolean =
    member.todayDate.isNotBlank() && member.todayDate != today.toString()

/**
 * Calm daily summary text for one linked member, or null if skipped (no doses today or stale date).
 */
fun buildFamilyDailySummaryText(member: FamilyMember, today: LocalDate, ar: Boolean): String? {
    if (isMemberTodayStale(member, today)) return null
    val total = member.doses.size
    if (total == 0) return null
    val taken = member.doses.count { it.taken }
    return if (ar) {
        if (taken == total) "${member.name} خد كل جرعات النهاردة ($taken من $total) ✓"
        else "${member.name} خد $taken من $total جرعات النهاردة"
    } else {
        if (taken == total) "${member.name} took all $taken of $total doses today ✓"
        else "${member.name} took $taken of $total doses today"
    }
}

fun familyDoseState(dose: FamilyDoseSlot, now: Long, missedDelayMinutes: Int): FamilyDoseState {
    if (dose.taken) return FamilyDoseState.TAKEN
    if (dose.skipped) return FamilyDoseState.SKIPPED
    if (now < dose.effectiveAt) return FamilyDoseState.UPCOMING
    val delayMs = missedDelayMinutes.coerceAtLeast(0) * 60_000L
    return if (delayMs > 0L && now >= dose.effectiveAt + delayMs) {
        FamilyDoseState.MISSED_OVERDUE
    } else {
        FamilyDoseState.DUE
    }
}

fun summarizeMemberToday(
    doses: List<FamilyDoseSlot>,
    now: Long,
    missedDelayMinutes: Int
): FamilyTodaySummary {
    var taken = 0
    var skipped = 0
    var missedOverdue = 0
    for (d in doses) {
        when (familyDoseState(d, now, missedDelayMinutes)) {
            FamilyDoseState.TAKEN -> taken++
            FamilyDoseState.SKIPPED -> skipped++
            FamilyDoseState.MISSED_OVERDUE -> missedOverdue++
            else -> {}
        }
    }
    return FamilyTodaySummary(doses.size, taken, skipped, missedOverdue)
}

/** Returns the earliest missed-overdue dose for [member] today, or null if none or stale. */
fun firstMissedDose(
    member: FamilyMember,
    now: Long,
    missedDelayMinutes: Int,
    zone: ZoneId = ZoneId.systemDefault()
): FamilyDoseSlot? {
    val today = java.time.Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    if (isMemberTodayStale(member, today)) return null
    val effectiveDelay = if (missedDelayMinutes > 0) missedDelayMinutes else 30
    return member.doses.firstOrNull { familyDoseState(it, now, effectiveDelay) == FamilyDoseState.MISSED_OVERDUE }
}

fun ringsUsedToday(member: FamilyMember, today: LocalDate): Int =
    if (member.ringDate == today.toString()) member.ringCount.coerceAtLeast(0) else 0

fun canRingMemberToday(member: FamilyMember, today: LocalDate): Boolean =
    member.ringConsent && ringsUsedToday(member, today) < RING_DAILY_LIMIT

/** Guard incoming ring requests on the member phone (consent, dedupe, freshness, daily limit). */
fun shouldTriggerIncomingRing(
    consentEnabled: Boolean,
    reqId: String,
    lastHandledId: String,
    reqAt: Long,
    now: Long,
    receivedTodayCount: Int
): Boolean {
    if (!consentEnabled) return false
    if (reqId.isBlank() || reqId == lastHandledId) return false
    if (receivedTodayCount >= RING_DAILY_LIMIT) return false
    val age = now - reqAt
    return age in -60_000L..RING_MAX_AGE_MS
}

enum class FamilyMemberBadge { MISSED, ON_TRACK, DONE, NO_DOSES, STALE }

/** Status chip classification for a linked member's profile card. */
fun familyMemberBadge(
    member: FamilyMember,
    now: Long,
    missedDelayMinutes: Int,
    zone: ZoneId = ZoneId.systemDefault()
): FamilyMemberBadge {
    val today = java.time.Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    if (isMemberTodayStale(member, today)) return FamilyMemberBadge.STALE
    if (member.doses.isEmpty()) return FamilyMemberBadge.NO_DOSES
    if (firstMissedDose(member, now, missedDelayMinutes, zone) != null) return FamilyMemberBadge.MISSED
    val effectiveDelay = if (missedDelayMinutes > 0) missedDelayMinutes else 30
    val summary = summarizeMemberToday(member.doses, now, effectiveDelay)
    return if (summary.taken + summary.skipped >= summary.total) FamilyMemberBadge.DONE
    else FamilyMemberBadge.ON_TRACK
}

/** Earliest remaining (due or upcoming) dose for [member] today, or null if none or stale. */
fun nextUpcomingOrDueDose(
    member: FamilyMember,
    now: Long,
    missedDelayMinutes: Int,
    zone: ZoneId = ZoneId.systemDefault()
): FamilyDoseSlot? {
    val today = java.time.Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    if (isMemberTodayStale(member, today)) return null
    val effectiveDelay = if (missedDelayMinutes > 0) missedDelayMinutes else 30
    return member.doses
        .filter {
            val st = familyDoseState(it, now, effectiveDelay)
            st == FamilyDoseState.DUE || st == FamilyDoseState.UPCOMING
        }
        .minByOrNull { it.effectiveAt }
}

/** Calm single-line status for one linked member profile card (taken count + next dose time). */
fun familyMemberOneLineStatus(
    member: FamilyMember,
    now: Long,
    missedDelayMinutes: Int,
    zone: ZoneId,
    ar: Boolean,
    nextTimeFormatted: String? = null
): String {
    val today = java.time.Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    if (isMemberTodayStale(member, today)) {
        return if (ar) "بانتظار تحديث اليوم (آخر تحديث ${member.todayDate})"
        else "Waiting for today's update (last ${member.todayDate})"
    }
    if (member.doses.isEmpty()) {
        return if (ar) "مفيش جرعات النهاردة" else "No doses today"
    }
    val missed = firstMissedDose(member, now, missedDelayMinutes, zone)
    val summary = summarizeMemberToday(member.doses, now, if (missedDelayMinutes > 0) missedDelayMinutes else 30)
    return when {
        missed != null -> if (ar) "فاتت جرعة «${missed.label}» · ${summary.taken} من ${summary.total} اتاخدت"
                          else "Missed ${missed.label} · ${summary.taken}/${summary.total} taken"
        summary.taken + summary.skipped >= summary.total ->
            if (ar) "خلص ${summary.taken} من ${summary.total} النهاردة ✓"
            else "All ${summary.taken} of ${summary.total} taken today ✓"
        !nextTimeFormatted.isNullOrBlank() ->
            if (ar) "خد ${summary.taken} من ${summary.total} · الجاية $nextTimeFormatted"
            else "${summary.taken} of ${summary.total} taken · Next $nextTimeFormatted"
        else -> if (ar) "خد ${summary.taken} من ${summary.total} جرعات النهاردة"
                else "${summary.taken} of ${summary.total} doses taken today"
    }
}

/**
 * Earliest upcoming missed-dose alert for [member] strictly after [now].
 * Returns null when [delayMinutes] <= 0, member data is stale from another day, or no dose remains.
 */
fun nextFamilyMissedAlert(
    member: FamilyMember,
    now: Long,
    delayMinutes: Int,
    zone: ZoneId = ZoneId.systemDefault()
): FamilyMissedAlert? {
    if (delayMinutes <= 0) return null
    val today = java.time.Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    if (isMemberTodayStale(member, today)) return null
    val delayMs = delayMinutes * 60_000L
    return member.doses
        .filter { !it.taken && !it.skipped }
        .map { FamilyMissedAlert(member, it, it.effectiveAt + delayMs) }
        .filter { it.alertAt > now }
        .minByOrNull { it.alertAt }
}

fun isFamilyDoseStillMissed(
    member: FamilyMember,
    slot: Int,
    scheduledAt: Long,
    now: Long,
    delayMinutes: Int,
    zone: ZoneId = ZoneId.systemDefault()
): Boolean {
    if (delayMinutes <= 0) return false
    val today = java.time.Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    if (isMemberTodayStale(member, today)) return false
    val dose = member.doses.firstOrNull { it.slot == slot && it.scheduledAt == scheduledAt }
        ?: member.doses.firstOrNull { it.scheduledAt == scheduledAt }
        ?: return false
    if (dose.taken || dose.skipped) return false
    return now >= dose.effectiveAt + delayMinutes * 60_000L - 1000L
}

fun familyMembersToJson(members: List<FamilyMember>): String {
    val root = JSONObject().put("version", 3)
    val arr = JSONArray()
    for (m in members) {
        arr.put(JSONObject().apply {
            put("pairId", m.pairId)
            put("ownerUid", m.ownerUid)
            put("name", m.name)
            put("todayDate", m.todayDate)
            if (m.updatedAt != null) put("updatedAt", m.updatedAt)
            put("state", m.state.name)
            put("ringConsent", m.ringConsent)
            put("ringDate", m.ringDate)
            put("ringCount", m.ringCount)
            val dosesArr = JSONArray()
            for (d in m.doses) dosesArr.put(JSONObject().apply {
                put("slot", d.slot)
                put("label", d.label)
                put("scheduledAt", d.scheduledAt)
                put("effectiveAt", d.effectiveAt)
                put("status", d.status)
            })
            put("doses", dosesArr)
            val weekArr = JSONArray()
            for (w in m.weekStats.take(7)) weekArr.put(JSONObject().apply {
                put("date", w.date)
                put("taken", w.taken)
                put("total", w.total)
            })
            put("week", weekArr)
        })
    }
    root.put("members", arr)
    return root.toString()
}

fun familyMembersFromJson(text: String): List<FamilyMember> {
    if (text.isBlank()) return emptyList()
    val root = try { JSONObject(text) } catch (e: Exception) { return emptyList() }
    val arr = root.optJSONArray("members") ?: return emptyList()
    val out = mutableListOf<FamilyMember>()
    for (i in 0 until arr.length()) {
        val o = arr.optJSONObject(i) ?: continue
        val pairId = o.optString("pairId").trim()
        val name = o.optString("name").trim()
        if (pairId.isEmpty() || name.isEmpty()) continue
        val ownerUid = o.optString("ownerUid").trim()
        val todayDate = o.optString("todayDate").trim()
        val updatedAt = if (o.has("updatedAt") && !o.isNull("updatedAt")) o.optLong("updatedAt") else null
        val state = runCatching { FamilyConnectionState.valueOf(o.optString("state")) }
            .getOrDefault(FamilyConnectionState.CONNECTED)
        val ringConsent = o.optBoolean("ringConsent", false)
        val ringDate = o.optString("ringDate", "")
        val ringCount = o.optInt("ringCount", 0).coerceAtLeast(0)
        val dosesArr = o.optJSONArray("doses") ?: JSONArray()
        val doses = mutableListOf<FamilyDoseSlot>()
        for (j in 0 until dosesArr.length()) {
            val d = dosesArr.optJSONObject(j) ?: continue
            val label = d.optString("label").trim()
            if (label.isEmpty()) continue
            doses += FamilyDoseSlot(
                slot = d.optInt("slot", j + 1),
                label = label,
                scheduledAt = d.optLong("scheduledAt", 0L),
                effectiveAt = d.optLong("effectiveAt", d.optLong("scheduledAt", 0L)),
                status = d.optString("status", "PENDING")
            )
        }
        val weekArr = o.optJSONArray("week") ?: JSONArray()
        val weekStats = mutableListOf<FamilyDayStats>()
        for (j in 0 until weekArr.length()) {
            val w = weekArr.optJSONObject(j) ?: continue
            val dt = w.optString("date").trim()
            if (dt.isEmpty()) continue
            val total = w.optInt("total", 0).coerceIn(0, 24)
            val taken = w.optInt("taken", 0).coerceIn(0, total)
            weekStats += FamilyDayStats(dt, taken, total)
        }
        out += FamilyMember(pairId, ownerUid, name, todayDate, doses, updatedAt, state, ringConsent, ringDate, ringCount, weekStats)
    }
    return out
}

/** Build minimal 7-day adherence counts (date, taken, total) from the owner's local DB. */
fun buildLast7DaysStats(
    meds: List<Medication>,
    logs: List<DoseLog>,
    today: LocalDate,
    zone: ZoneId
): List<FamilyDayStats> {
    return (0L..6L).map { offset ->
        val day = today.minusDays(offset)
        val instances = doseInstances(meds, logs, day, day, zone).take(24)
        val total = instances.count { !it.skipped }.coerceIn(0, 24)
        val taken = instances.count { it.taken }.coerceIn(0, total)
        FamilyDayStats(day.toString(), taken, total)
    }
}

/**
 * Combine synced 7-day counts + today's live doses + locally cached missed-dose details
 * into 7 day items ordered from today back 6 days (matching Dawaya's Log screen).
 */
fun mergeFamilyWeekDays(
    member: FamilyMember,
    localDetails: List<FamilyDayDetail>,
    today: LocalDate,
    missedDelayMinutes: Int,
    now: Long,
    zone: ZoneId
): List<FamilyWeekDayView> {
    val syncedByDate = member.weekStats.associateBy { it.date }
    val localByDate = localDetails.associateBy { it.date }
    val effectiveDelay = if (missedDelayMinutes > 0) missedDelayMinutes else 30
    return (0L..6L).map { offset ->
        val day = today.minusDays(offset)
        val key = day.toString()
        val synced = syncedByDate[key]
        val local = localByDate[key]
        if (offset == 0L && !isMemberTodayStale(member, today)) {
            val total = member.doses.count { !it.skipped }
            val taken = member.doses.count { it.taken }.coerceAtMost(total)
            val missed = member.doses
                .filter { familyDoseState(it, now, effectiveDelay) == FamilyDoseState.MISSED_OVERDUE }
                .map { it.label }
            FamilyWeekDayView(day, taken, total, local?.missedLabels?.ifEmpty { missed } ?: missed)
        } else {
            val total = synced?.total ?: local?.total ?: 0
            val taken = (synced?.taken ?: local?.taken ?: 0).coerceAtMost(total)
            val missed = if (taken < total) (local?.missedLabels ?: emptyList()) else emptyList()
            FamilyWeekDayView(day, taken, total, missed)
        }
    }
}

/** Detect if the same dose label was missed 2+ times in the last 7 days. */
fun detectRepeatedMissedPattern(days: List<FamilyWeekDayView>, ar: Boolean): String? {
    val counts = mutableMapOf<String, Int>()
    for (d in days) {
        for (raw in d.missedLabels) {
            val base = raw.substringBefore(" (").trim()
            if (base.isNotEmpty()) counts[base] = (counts[base] ?: 0) + 1
        }
    }
    val top = counts.entries.maxByOrNull { it.value } ?: return null
    if (top.value < 2) return null
    return if (ar) {
        val times = if (top.value == 2) "مرتين" else "${top.value} مرات"
        "💡 أكتر جرعة بتفوت: «${top.key}» ($times الأسبوع ده)"
    } else {
        "💡 Most missed: ${top.key} (${top.value} times this week)"
    }
}

fun familyDayDetailsToJson(map: Map<String, List<FamilyDayDetail>>): String {
    val root = JSONObject().put("version", 1)
    val pairsObj = JSONObject()
    for ((pairId, list) in map) {
        val arr = JSONArray()
        list.take(7).forEach { d ->
            arr.put(JSONObject().apply {
                put("date", d.date)
                put("taken", d.taken)
                put("total", d.total)
                val labels = JSONArray()
                d.missedLabels.take(10).forEach { labels.put(it) }
                put("missed", labels)
            })
        }
        pairsObj.put(pairId, arr)
    }
    root.put("pairs", pairsObj)
    return root.toString()
}

fun familyDayDetailsFromJson(text: String): Map<String, List<FamilyDayDetail>> {
    if (text.isBlank()) return emptyMap()
    val root = try { JSONObject(text) } catch (e: Exception) { return emptyMap() }
    val pairsObj = root.optJSONObject("pairs") ?: return emptyMap()
    val out = mutableMapOf<String, List<FamilyDayDetail>>()
    val keys = pairsObj.keys()
    while (keys.hasNext()) {
        val pairId = keys.next()
        val arr = pairsObj.optJSONArray(pairId) ?: continue
        val list = mutableListOf<FamilyDayDetail>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val dt = o.optString("date").trim()
            if (dt.isEmpty()) continue
            val total = o.optInt("total", 0).coerceAtLeast(0)
            val taken = o.optInt("taken", 0).coerceIn(0, total)
            val mArr = o.optJSONArray("missed") ?: JSONArray()
            val missed = mutableListOf<String>()
            for (j in 0 until mArr.length()) {
                val s = mArr.optString(j).trim()
                if (s.isNotEmpty()) missed += s
            }
            list += FamilyDayDetail(dt, taken, total, missed)
        }
        if (list.isNotEmpty()) out[pairId] = list
    }
    return out
}

fun ringLogsToJson(logs: List<RingLogEntry>): String {
    val root = JSONObject().put("version", 1)
    val arr = JSONArray()
    logs.take(30).forEach { e ->
        arr.put(JSONObject().apply {
            put("id", e.id); put("pairId", e.pairId); put("peerName", e.peerName)
            put("label", e.label); put("at", e.at); put("direction", e.direction)
        })
    }
    root.put("logs", arr)
    return root.toString()
}

fun ringLogsFromJson(text: String): List<RingLogEntry> {
    if (text.isBlank()) return emptyList()
    val root = try { JSONObject(text) } catch (e: Exception) { return emptyList() }
    val arr = root.optJSONArray("logs") ?: return emptyList()
    val out = mutableListOf<RingLogEntry>()
    for (i in 0 until arr.length()) {
        val o = arr.optJSONObject(i) ?: continue
        val id = o.optString("id").trim()
        val peerName = o.optString("peerName").trim()
        if (id.isEmpty() || peerName.isEmpty()) continue
        out += RingLogEntry(
            id = id,
            pairId = o.optString("pairId"),
            peerName = peerName,
            label = o.optString("label"),
            at = o.optLong("at", 0L),
            direction = o.optString("direction", "RECEIVED")
        )
    }
    return out
}

package com.ahmed.dawaya.core

import org.json.JSONArray
import org.json.JSONObject
import java.security.SecureRandom
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Random

const val PAIRING_CODE_TTL_MS = 10 * 60_000L
private const val CODE_ALPHABET = "23456789ABCDEFGHJKMNPQRSTUVWXYZ"

enum class FamilyConnectionState { NOT_CONNECTED, LOCAL_PREVIEW }
enum class FamilyDoseState { TAKEN, SKIPPED, UPCOMING, DUE, MISSED_OVERDUE }

/** Short-lived 6-char pairing code (e.g. "K7M-492") with explicit expiry. */
data class PairingCode(
    val code: String,
    val createdAt: Long,
    val expiresAt: Long
) {
    fun isExpired(now: Long): Boolean = now >= expiresAt
    fun remainingSeconds(now: Long): Long = ((expiresAt - now).coerceAtLeast(0L)) / 1000L
}

data class FamilyMember(
    val memberId: String,
    val name: String,
    val meds: List<Medication>,
    val logs: List<DoseLog>,
    val lastSyncedAt: Long? = null,
    val state: FamilyConnectionState = FamilyConnectionState.NOT_CONNECTED
)

data class FamilyTodaySummary(
    val total: Int,
    val taken: Int,
    val skipped: Int,
    val missedOverdue: Int
)

data class FamilyMissedAlert(
    val member: FamilyMember,
    val dose: DoseInstance,
    val alertAt: Long
)

/** Transport boundary for future Phase 1 remote sync backend (not connected yet). */
sealed class FamilySyncResult<out T> {
    data class Ok<T>(val value: T) : FamilySyncResult<T>()
    data object NotConnected : FamilySyncResult<Nothing>()
    data class Error(val reason: String) : FamilySyncResult<Nothing>()
}

interface FamilySyncTransport {
    val isConnected: Boolean
    suspend fun createPairingCode(displayName: String): FamilySyncResult<PairingCode>
    suspend fun redeemPairingCode(normalizedCode: String): FamilySyncResult<FamilyMember>
    suspend fun unlinkMember(memberId: String): FamilySyncResult<Unit>
}

/** Honest default transport while no remote backend is connected: zero network calls. */
object LocalOnlyFamilyTransport : FamilySyncTransport {
    override val isConnected: Boolean = false
    override suspend fun createPairingCode(displayName: String) = FamilySyncResult.NotConnected
    override suspend fun redeemPairingCode(normalizedCode: String) = FamilySyncResult.NotConnected
    override suspend fun unlinkMember(memberId: String) = FamilySyncResult.NotConnected
}

/** Generate a short-lived 6-char pairing code without ambiguous characters (0/O/1/I/L). */
fun generatePairingCode(
    now: Long = System.currentTimeMillis(),
    ttlMs: Long = PAIRING_CODE_TTL_MS,
    random: Random = SecureRandom()
): PairingCode {
    val chars = CharArray(6) { CODE_ALPHABET[random.nextInt(CODE_ALPHABET.length)] }
    val code = "${chars[0]}${chars[1]}${chars[2]}-${chars[3]}${chars[4]}${chars[5]}"
    return PairingCode(code = code, createdAt = now, expiresAt = now + ttlMs)
}

/** Normalize user-typed pairing code to "XXX-XXX", or return null if invalid. */
fun normalizePairingCode(raw: String): String? {
    val clean = raw.uppercase().filter { it.isLetterOrDigit() }
    if (clean.length != 6) return null
    if (!clean.all { it in CODE_ALPHABET }) return null
    return "${clean.substring(0, 3)}-${clean.substring(3, 6)}"
}

fun memberTodayDoses(member: FamilyMember, today: LocalDate, zone: ZoneId): List<DoseInstance> =
    doseInstances(member.meds, member.logs, today, today, zone)

fun familyDoseState(dose: DoseInstance, now: Long, missedDelayMinutes: Int): FamilyDoseState {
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
    doses: List<DoseInstance>,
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

/**
 * Earliest upcoming missed-dose alert for [member] strictly after [now].
 * Returns null when [delayMinutes] <= 0 or no untaken/unskipped dose remains.
 */
fun nextFamilyMissedAlert(
    member: FamilyMember,
    now: Long,
    delayMinutes: Int,
    zone: ZoneId
): FamilyMissedAlert? {
    if (delayMinutes <= 0) return null
    val delayMs = delayMinutes * 60_000L
    val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    return doseInstances(member.meds, member.logs, today.minusDays(1), today.plusDays(14), zone)
        .filter { !it.taken && !it.skipped }
        .map { FamilyMissedAlert(member, it, it.effectiveAt + delayMs) }
        .filter { it.alertAt > now }
        .minByOrNull { it.alertAt }
}

fun isFamilyDoseStillMissed(
    member: FamilyMember,
    medId: Long,
    scheduledAt: Long,
    now: Long,
    delayMinutes: Int
): Boolean {
    if (delayMinutes <= 0) return false
    val med = member.meds.firstOrNull { it.id == medId && !it.paused } ?: return false
    val log = member.logs.firstOrNull { it.medId == med.id && it.scheduledAt == scheduledAt }
    if (log?.status == DoseStatus.TAKEN || log?.status == DoseStatus.SKIPPED) return false
    val effectiveAt = log?.snoozedUntil ?: scheduledAt
    return now >= effectiveAt + delayMinutes * 60_000L - 1000L
}

/** Sample local-only member for UI previewing before any remote backend is connected. */
fun buildLocalPreviewMember(now: Long, zone: ZoneId, ar: Boolean): FamilyMember {
    val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    val startDay = today.toEpochDay()
    val m1 = Medication(
        id = 1L,
        name = if (ar) "دوا الضغط" else "Blood pressure med",
        amount = 1.0,
        scheduleType = ScheduleType.TIMES,
        timesMinutes = listOf(8 * 60, 20 * 60),
        startEpochDay = startDay
    )
    val m2 = Medication(
        id = 2L,
        name = if (ar) "فيتامين د" else "Vitamin D",
        amount = 1.0,
        scheduleType = ScheduleType.TIMES,
        timesMinutes = listOf(14 * 60),
        startEpochDay = startDay
    )
    val d1 = dosesForDate(m1, today, zone)
    val logs = if (d1.isNotEmpty()) {
        listOf(DoseLog(1L, m1.id, d1[0], DoseStatus.TAKEN, takenAt = d1[0]))
    } else emptyList()
    return FamilyMember(
        memberId = "local-preview",
        name = if (ar) "معاينة (ماما)" else "Preview (Mom)",
        meds = listOf(m1, m2),
        logs = logs,
        lastSyncedAt = null,
        state = FamilyConnectionState.LOCAL_PREVIEW
    )
}

fun familyMembersToJson(members: List<FamilyMember>): String {
    val root = JSONObject().put("version", 1)
    val arr = JSONArray()
    for (m in members) {
        arr.put(JSONObject().apply {
            put("id", m.memberId)
            put("name", m.name)
            if (m.lastSyncedAt != null) put("lastSyncedAt", m.lastSyncedAt)
            put("state", m.state.name)
            val medsArr = JSONArray()
            for (med in m.meds) medsArr.put(JSONObject().apply {
                put("id", med.id); put("name", med.name); put("form", med.form.name)
                put("amount", med.amount); put("scheduleType", med.scheduleType.name)
                put("timesMinutes", JSONArray(med.timesMinutes))
                put("intervalHours", med.intervalHours)
                put("intervalStartMinute", med.intervalStartMinute)
                put("daysMask", med.daysMask); put("food", med.food.name)
                put("startEpochDay", med.startEpochDay); put("courseDays", med.courseDays)
                put("paused", med.paused)
            })
            put("meds", medsArr)
            val logsArr = JSONArray()
            for (log in m.logs) logsArr.put(JSONObject().apply {
                put("id", log.id); put("medId", log.medId); put("scheduledAt", log.scheduledAt)
                put("status", log.status.name)
                if (log.takenAt != null) put("takenAt", log.takenAt)
                if (log.snoozedUntil != null) put("snoozedUntil", log.snoozedUntil)
            })
            put("logs", logsArr)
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
    val minDay = LocalDate.of(2000, 1, 1).toEpochDay()
    val maxDay = LocalDate.of(2100, 1, 1).toEpochDay()
    for (i in 0 until arr.length()) {
        val o = arr.optJSONObject(i) ?: continue
        val memberId = o.optString("id").trim()
        val name = o.optString("name").trim()
        if (memberId.isEmpty() || name.isEmpty()) continue
        val state = runCatching { FamilyConnectionState.valueOf(o.optString("state")) }
            .getOrDefault(FamilyConnectionState.NOT_CONNECTED)
        val lastSyncedAt = if (o.has("lastSyncedAt") && !o.isNull("lastSyncedAt")) o.optLong("lastSyncedAt") else null
        val medsArr = o.optJSONArray("meds") ?: JSONArray()
        val meds = mutableListOf<Medication>()
        for (j in 0 until medsArr.length()) {
            val mo = medsArr.optJSONObject(j) ?: continue
            val medName = mo.optString("name").trim()
            if (medName.isEmpty()) continue
            val tmArr = mo.optJSONArray("timesMinutes") ?: JSONArray()
            val times = (0 until tmArr.length()).map { tmArr.optInt(it, -1) }.filter { it in 0..1439 }
            val amount = mo.optDouble("amount", 1.0).takeIf { it > 0 && it <= 100 } ?: 1.0
            meds += Medication(
                id = mo.optLong("id", (j + 1).toLong()),
                name = medName,
                form = runCatching { DoseForm.valueOf(mo.optString("form")) }.getOrDefault(DoseForm.TABLET),
                amount = amount,
                scheduleType = runCatching { ScheduleType.valueOf(mo.optString("scheduleType")) }
                    .getOrDefault(ScheduleType.TIMES),
                timesMinutes = times.ifEmpty { listOf(8 * 60) },
                intervalHours = mo.optInt("intervalHours", 8).coerceIn(1, 24),
                intervalStartMinute = mo.optInt("intervalStartMinute", 360).coerceIn(0, 1439),
                daysMask = mo.optInt("daysMask", 0) and 0x7F,
                food = runCatching { FoodRelation.valueOf(mo.optString("food")) }.getOrDefault(FoodRelation.NONE),
                startEpochDay = mo.optLong("startEpochDay", LocalDate.now().toEpochDay()).coerceIn(minDay, maxDay),
                courseDays = mo.optInt("courseDays", 0).coerceIn(0, 3650),
                paused = mo.optBoolean("paused", false)
            )
        }
        val medIds = meds.map { it.id }.toSet()
        val logsArr = o.optJSONArray("logs") ?: JSONArray()
        val logs = mutableListOf<DoseLog>()
        for (j in 0 until logsArr.length()) {
            val lo = logsArr.optJSONObject(j) ?: continue
            val medId = lo.optLong("medId", -1L)
            if (medId !in medIds) continue
            val status = runCatching { DoseStatus.valueOf(lo.optString("status")) }.getOrNull() ?: continue
            logs += DoseLog(
                id = lo.optLong("id", (j + 1).toLong()),
                medId = medId,
                scheduledAt = lo.optLong("scheduledAt", 0L),
                status = status,
                takenAt = if (lo.has("takenAt") && !lo.isNull("takenAt")) lo.optLong("takenAt") else null,
                snoozedUntil = if (lo.has("snoozedUntil") && !lo.isNull("snoozedUntil")) lo.optLong("snoozedUntil") else null
            )
        }
        out += FamilyMember(memberId, name, meds, logs, lastSyncedAt, state)
    }
    return out
}

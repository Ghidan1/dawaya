package com.ahmed.dawaya.core

import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.security.SecureRandom
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Base64
import java.util.Random
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

const val FAMILY_CODE_PREFIX = "DAWAYA-F1:"
private const val MAX_DECOMPRESSED_BYTES = 128 * 1024
private val CODE_ALPHABET = "23456789ABCDEFGHJKMNPQRSTUVWXYZ"
private val TOKEN_REGEX = Regex("""DAWAYA-F1:([A-Za-z0-9_-]+)""")

data class FamilyMember(
    val memberId: String,
    val linkCode: String,
    val name: String,
    val meds: List<Medication>,
    val logs: List<DoseLog>,
    val updatedAt: Long
)

data class FamilyMissedAlert(
    val member: FamilyMember,
    val dose: DoseInstance,
    val alertAt: Long
)

/** Generate a readable 6-char pairing code like "K7M-492" without ambiguous characters. */
fun generateLinkCode(random: Random = SecureRandom()): String {
    val chars = CharArray(6) { CODE_ALPHABET[random.nextInt(CODE_ALPHABET.length)] }
    return "${chars[0]}${chars[1]}${chars[2]}-${chars[3]}${chars[4]}${chars[5]}"
}

/** Build a compact snapshot of this phone's active schedule and recent logs for sharing. */
fun buildLocalFamilySnapshot(
    memberId: String,
    linkCode: String,
    name: String,
    meds: List<Medication>,
    logs: List<DoseLog>,
    now: Long = System.currentTimeMillis(),
    zone: ZoneId = ZoneId.systemDefault()
): FamilyMember {
    val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    val windowStart = today.minusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
    val windowEnd = today.plusDays(2).atStartOfDay(zone).toInstant().toEpochMilli()
    // Share active meds only and strip personal notes for privacy.
    val sharedMeds = meds.filter { !it.paused }.map { it.copy(note = "", stockRemaining = null) }
    val activeIds = sharedMeds.map { it.id }.toSet()
    val sharedLogs = logs.filter { it.medId in activeIds && it.scheduledAt in windowStart..windowEnd }
    return FamilyMember(
        memberId = memberId.trim(),
        linkCode = linkCode.trim().uppercase(),
        name = name.trim().ifEmpty { linkCode.trim().uppercase() },
        meds = sharedMeds,
        logs = sharedLogs,
        updatedAt = now
    )
}

/** Encode a [FamilyMember] snapshot into a compact, shareable DAWAYA-F1 code. */
fun encodeFamilyCode(member: FamilyMember): String {
    val json = memberToJsonObject(member).put("v", 1).toString()
    val baos = ByteArrayOutputStream()
    GZIPOutputStream(baos).use { it.write(json.toByteArray(Charsets.UTF_8)) }
    val b64 = Base64.getUrlEncoder().withoutPadding().encodeToString(baos.toByteArray())
    return FAMILY_CODE_PREFIX + b64
}

/**
 * Decode a DAWAYA-F1 code (even if pasted inside a larger WhatsApp/SMS message).
 * Throws [IllegalArgumentException] if the code is missing, corrupt, or invalid.
 */
fun decodeFamilyCode(rawText: String): FamilyMember {
    val match = TOKEN_REGEX.find(rawText.trim())
        ?: throw IllegalArgumentException("no Dawaya family code found")
    val compressed = try {
        Base64.getUrlDecoder().decode(match.groupValues[1])
    } catch (e: Exception) {
        throw IllegalArgumentException("invalid base64")
    }
    val jsonText = try {
        GZIPInputStream(ByteArrayInputStream(compressed)).use { gz ->
            val out = ByteArrayOutputStream()
            val buf = ByteArray(2048)
            var total = 0
            var n: Int
            while (gz.read(buf).also { n = it } > 0) {
                total += n
                if (total > MAX_DECOMPRESSED_BYTES) throw IllegalArgumentException("code too large")
                out.write(buf, 0, n)
            }
            out.toString(Charsets.UTF_8.name())
        }
    } catch (e: IllegalArgumentException) {
        throw e
    } catch (e: Exception) {
        throw IllegalArgumentException("corrupt family code")
    }
    val obj = try { JSONObject(jsonText) } catch (e: Exception) {
        throw IllegalArgumentException("invalid json")
    }
    require(obj.optInt("v", -1) == 1) { "unsupported family code version" }
    return memberFromJsonObject(obj)
}

fun formatFamilyShareMessage(member: FamilyMember, ar: Boolean): String {
    val code = encodeFamilyCode(member)
    return if (ar) {
        "دوايا — كود العائلة (${member.name} · ${member.linkCode})\n$code"
    } else {
        "Dawaya — Family code (${member.name} · ${member.linkCode})\n$code"
    }
}

fun familyMembersToJson(members: List<FamilyMember>): String {
    val root = JSONObject().put("version", 1)
    val arr = JSONArray()
    members.forEach { arr.put(memberToJsonObject(it)) }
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
        runCatching { memberFromJsonObject(o) }.getOrNull()?.let { out += it }
    }
    return out
}

/** Link a new member or update an existing member in-place when memberId or linkCode matches. */
fun upsertFamilyMember(existing: List<FamilyMember>, incoming: FamilyMember): List<FamilyMember> {
    val idx = existing.indexOfFirst {
        it.memberId == incoming.memberId || it.linkCode.equals(incoming.linkCode, ignoreCase = true)
    }
    return if (idx >= 0) {
        existing.toMutableList().apply { this[idx] = incoming }
    } else {
        existing + incoming
    }
}

/** Today's doses for a linked family member in [zone]. */
fun memberTodayDoses(member: FamilyMember, today: LocalDate, zone: ZoneId): List<DoseInstance> =
    doseInstances(member.meds, member.logs, today, today, zone)

/**
 * Next missed-dose alert for [member] that will fire strictly after [now].
 * Returns null if [delayMinutes] <= 0 or no upcoming untaken/unskipped dose exists.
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

/** True if the specific dose is still untaken/unskipped and overdue by at least [delayMinutes]. */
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

private fun memberToJsonObject(m: FamilyMember): JSONObject = JSONObject().apply {
    put("id", m.memberId)
    put("code", m.linkCode)
    put("name", m.name)
    put("ts", m.updatedAt)
    val medsArr = JSONArray()
    for (med in m.meds) medsArr.put(JSONObject().apply {
        put("id", med.id)
        put("n", med.name)
        put("f", med.form.name)
        put("a", med.amount)
        put("st", med.scheduleType.name)
        put("tm", JSONArray(med.timesMinutes))
        put("ih", med.intervalHours)
        put("is", med.intervalStartMinute)
        put("dm", med.daysMask)
        put("fd", med.food.name)
        put("sd", med.startEpochDay)
        put("cd", med.courseDays)
        put("p", med.paused)
    })
    put("meds", medsArr)
    val logsArr = JSONArray()
    for (log in m.logs) logsArr.put(JSONObject().apply {
        put("m", log.medId)
        put("at", log.scheduledAt)
        put("s", log.status.name)
        if (log.takenAt != null) put("ta", log.takenAt)
        if (log.snoozedUntil != null) put("su", log.snoozedUntil)
    })
    put("logs", logsArr)
}

private fun memberFromJsonObject(o: JSONObject): FamilyMember {
    val memberId = o.optString("id").trim()
    val linkCode = o.optString("code").trim().uppercase()
    val name = o.optString("name").trim()
    require(memberId.isNotEmpty()) { "missing member id" }
    require(linkCode.isNotEmpty()) { "missing link code" }
    require(name.isNotEmpty()) { "missing member name" }
    val updatedAt = o.optLong("ts", System.currentTimeMillis())
    val medsArr = o.optJSONArray("meds") ?: JSONArray()
    val meds = mutableListOf<Medication>()
    for (i in 0 until medsArr.length()) {
        val mo = medsArr.optJSONObject(i) ?: throw IllegalArgumentException("bad med")
        val medName = mo.optString("n").trim()
        require(medName.isNotEmpty()) { "med without name" }
        val tmArr = mo.optJSONArray("tm") ?: JSONArray()
        val times = (0 until tmArr.length()).map { tmArr.optInt(it, -1) }
        require(times.all { it in 0..1439 }) { "bad dose time" }
        val amount = mo.optDouble("a", 1.0)
        require(amount > 0 && amount <= 100) { "bad dose amount" }
        val minDay = LocalDate.of(2000, 1, 1).toEpochDay()
        val maxDay = LocalDate.of(2100, 1, 1).toEpochDay()
        val startDay = mo.optLong("sd", LocalDate.now().toEpochDay()).coerceIn(minDay, maxDay)
        meds += Medication(
            id = mo.optLong("id", (i + 1).toLong()),
            name = medName,
            form = runCatching { DoseForm.valueOf(mo.optString("f")) }.getOrDefault(DoseForm.TABLET),
            amount = amount,
            scheduleType = runCatching { ScheduleType.valueOf(mo.optString("st")) }
                .getOrDefault(ScheduleType.TIMES),
            timesMinutes = times.ifEmpty { listOf(8 * 60) },
            intervalHours = mo.optInt("ih", 8).coerceIn(1, 24),
            intervalStartMinute = mo.optInt("is", 360).coerceIn(0, 1439),
            daysMask = mo.optInt("dm", 0) and 0x7F,
            food = runCatching { FoodRelation.valueOf(mo.optString("fd")) }.getOrDefault(FoodRelation.NONE),
            startEpochDay = startDay,
            courseDays = mo.optInt("cd", 0).coerceIn(0, 3650),
            paused = mo.optBoolean("p", false)
        )
    }
    val medIds = meds.map { it.id }.toSet()
    val logsArr = o.optJSONArray("logs") ?: JSONArray()
    val logs = mutableListOf<DoseLog>()
    for (i in 0 until logsArr.length()) {
        val lo = logsArr.optJSONObject(i) ?: throw IllegalArgumentException("bad log")
        val medId = lo.optLong("m", -1)
        if (medId !in medIds) continue
        val status = runCatching { DoseStatus.valueOf(lo.optString("s")) }.getOrNull() ?: continue
        logs += DoseLog(
            id = (i + 1).toLong(),
            medId = medId,
            scheduledAt = lo.optLong("at", 0),
            status = status,
            takenAt = if (lo.has("ta") && !lo.isNull("ta")) lo.optLong("ta") else null,
            snoozedUntil = if (lo.has("su") && !lo.isNull("su")) lo.optLong("su") else null
        )
    }
    return FamilyMember(memberId, linkCode, name, meds, logs, updatedAt)
}

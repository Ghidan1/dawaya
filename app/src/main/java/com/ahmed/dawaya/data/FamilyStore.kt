package com.ahmed.dawaya.data

import android.content.Context
import android.util.Log
import com.ahmed.dawaya.core.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** On-device cache for linked family members, ring logs, and 7-day local details (leaves Room DB untouched). */
object FamilyStore {
    private const val FILE_NAME = "family_members.json"
    private const val RING_LOG_FILE = "family_ring_logs.json"
    private const val DAY_DETAILS_FILE = "family_day_details.json"
    private const val TAG = "FamilyStore"
    private val lock = Any()
    @Volatile private var loaded = false
    @Volatile private var logsLoaded = false
    @Volatile private var detailsLoaded = false
    private val state = MutableStateFlow<List<FamilyMember>>(emptyList())
    private val ringLogState = MutableStateFlow<List<RingLogEntry>>(emptyList())
    private val dayDetailsState = MutableStateFlow<Map<String, List<FamilyDayDetail>>>(emptyMap())

    private fun fileOf(ctx: Context): File = File(ctx.applicationContext.filesDir, FILE_NAME)
    private fun ringLogFileOf(ctx: Context): File = File(ctx.applicationContext.filesDir, RING_LOG_FILE)
    private fun dayDetailsFileOf(ctx: Context): File = File(ctx.applicationContext.filesDir, DAY_DETAILS_FILE)

    private fun ensureLoaded(ctx: Context): List<FamilyMember> {
        if (loaded) return state.value
        synchronized(lock) {
            if (!loaded) {
                val list = try {
                    val f = fileOf(ctx)
                    if (f.exists()) familyMembersFromJson(f.readText()) else emptyList()
                } catch (e: Throwable) {
                    Log.e(TAG, "Failed to load local family state", e)
                    emptyList()
                }
                state.value = list
                loaded = true
            }
            return state.value
        }
    }

    private fun ensureRingLogsLoaded(ctx: Context): List<RingLogEntry> {
        if (logsLoaded) return ringLogState.value
        synchronized(lock) {
            if (!logsLoaded) {
                val list = try {
                    val f = ringLogFileOf(ctx)
                    if (f.exists()) ringLogsFromJson(f.readText()) else emptyList()
                } catch (e: Throwable) {
                    Log.e(TAG, "Failed to load ring logs", e)
                    emptyList()
                }
                ringLogState.value = list
                logsLoaded = true
            }
            return ringLogState.value
        }
    }

    private fun ensureDayDetailsLoaded(ctx: Context): Map<String, List<FamilyDayDetail>> {
        if (detailsLoaded) return dayDetailsState.value
        synchronized(lock) {
            if (!detailsLoaded) {
                val map = try {
                    val f = dayDetailsFileOf(ctx)
                    if (f.exists()) familyDayDetailsFromJson(f.readText()) else emptyMap()
                } catch (e: Throwable) {
                    Log.e(TAG, "Failed to load family day details", e)
                    emptyMap()
                }
                dayDetailsState.value = map
                detailsLoaded = true
            }
            return dayDetailsState.value
        }
    }

    private fun writeTextAtomic(ctx: Context, fileName: String, json: String) {
        val target = File(ctx.applicationContext.filesDir, fileName)
        val tmp = File(ctx.applicationContext.filesDir, "$fileName.tmp")
        tmp.writeText(json)
        if (!tmp.renameTo(target)) {
            target.writeText(json)
            tmp.delete()
        }
    }

    fun flow(ctx: Context): StateFlow<List<FamilyMember>> {
        ensureLoaded(ctx)
        return state.asStateFlow()
    }

    fun ringLogsFlow(ctx: Context): StateFlow<List<RingLogEntry>> {
        ensureRingLogsLoaded(ctx)
        return ringLogState.asStateFlow()
    }

    fun dayDetailsFlow(ctx: Context): StateFlow<Map<String, List<FamilyDayDetail>>> {
        ensureDayDetailsLoaded(ctx)
        return dayDetailsState.asStateFlow()
    }

    fun all(ctx: Context): List<FamilyMember> = ensureLoaded(ctx)

    fun get(ctx: Context, pairId: String): FamilyMember? =
        ensureLoaded(ctx).firstOrNull { it.pairId == pairId }

    fun upsert(ctx: Context, member: FamilyMember): List<FamilyMember> = synchronized(lock) {
        val cur = ensureLoaded(ctx)
        val idx = cur.indexOfFirst { it.pairId == member.pairId }
        val next = if (idx >= 0) cur.toMutableList().apply { this[idx] = member } else cur + member
        writeTextAtomic(ctx, FILE_NAME, familyMembersToJson(next))
        state.value = next
        recordDayDetailLocked(ctx, member)
        com.ahmed.dawaya.DawayaWidgets.refreshFamily(ctx)
        next
    }

    private fun recordDayDetailLocked(ctx: Context, member: FamilyMember) {
        if (member.todayDate.isBlank()) return
        val zone = ZoneId.systemDefault()
        val now = System.currentTimeMillis()
        val prefs = Prefs(ctx)
        val ar = prefs.lang == "ar"
        val delayMin = prefs.familyMissedMinutes.takeIf { it > 0 } ?: 30
        val fmt = DateTimeFormatter.ofPattern("h:mm a", if (ar) Locale("ar") else Locale.ENGLISH)
        val total = member.doses.count { !it.skipped }
        val taken = member.doses.count { it.taken }.coerceAtMost(total)
        val missed = member.doses
            .filter { !it.taken && !it.skipped && now >= it.effectiveAt + delayMin * 60_000L }
            .map { d ->
                val t = Instant.ofEpochMilli(d.effectiveAt).atZone(zone).format(fmt)
                "${d.label} ($t)"
            }
        val curMap = ensureDayDetailsLoaded(ctx).toMutableMap()
        val list = (curMap[member.pairId] ?: emptyList())
            .filterNot { it.date == member.todayDate }
            .toMutableList()
        list.add(0, FamilyDayDetail(member.todayDate, taken, total, missed))
        val cutoff = LocalDate.now(zone).minusDays(7).toString()
        val trimmed = list.filter { it.date >= cutoff }.sortedByDescending { it.date }.take(7)
        curMap[member.pairId] = trimmed
        writeTextAtomic(ctx, DAY_DETAILS_FILE, familyDayDetailsToJson(curMap))
        dayDetailsState.value = curMap
    }

    fun remove(ctx: Context, pairId: String): List<FamilyMember> = synchronized(lock) {
        val next = ensureLoaded(ctx).filterNot { it.pairId == pairId }
        writeTextAtomic(ctx, FILE_NAME, familyMembersToJson(next))
        state.value = next
        val curMap = ensureDayDetailsLoaded(ctx)
        if (curMap.containsKey(pairId)) {
            val nextMap = curMap - pairId
            writeTextAtomic(ctx, DAY_DETAILS_FILE, familyDayDetailsToJson(nextMap))
            dayDetailsState.value = nextMap
        }
        com.ahmed.dawaya.DawayaWidgets.refreshFamily(ctx)
        next
    }

    fun appendRingLog(ctx: Context, entry: RingLogEntry) = synchronized(lock) {
        val cur = ensureRingLogsLoaded(ctx)
        if (cur.any { it.id == entry.id && it.direction == entry.direction }) return@synchronized
        val next = (listOf(entry) + cur).take(30)
        writeTextAtomic(ctx, RING_LOG_FILE, ringLogsToJson(next))
        ringLogState.value = next
    }

    fun receivedRingsToday(ctx: Context, today: LocalDate, zone: ZoneId): Int =
        ensureRingLogsLoaded(ctx).count {
            it.direction == "RECEIVED" &&
                Instant.ofEpochMilli(it.at).atZone(zone).toLocalDate() == today
        }

    fun clearAll(ctx: Context) = synchronized(lock) {
        writeTextAtomic(ctx, FILE_NAME, familyMembersToJson(emptyList()))
        state.value = emptyList()
        writeTextAtomic(ctx, RING_LOG_FILE, ringLogsToJson(emptyList()))
        ringLogState.value = emptyList()
        writeTextAtomic(ctx, DAY_DETAILS_FILE, familyDayDetailsToJson(emptyMap()))
        dayDetailsState.value = emptyMap()
        com.ahmed.dawaya.DawayaWidgets.refreshFamily(ctx)
    }
}

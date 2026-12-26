package com.ahmed.dawaya.data

import android.content.Context
import android.util.Log
import com.ahmed.dawaya.core.FamilyMember
import com.ahmed.dawaya.core.RingLogEntry
import com.ahmed.dawaya.core.familyMembersFromJson
import com.ahmed.dawaya.core.familyMembersToJson
import com.ahmed.dawaya.core.ringLogsFromJson
import com.ahmed.dawaya.core.ringLogsToJson
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** On-device cache for linked family members and ring logs (leaves Room DB untouched). */
object FamilyStore {
    private const val FILE_NAME = "family_members.json"
    private const val RING_LOG_FILE = "family_ring_logs.json"
    private const val TAG = "FamilyStore"
    private val lock = Any()
    @Volatile private var loaded = false
    @Volatile private var logsLoaded = false
    private val state = MutableStateFlow<List<FamilyMember>>(emptyList())
    private val ringLogState = MutableStateFlow<List<RingLogEntry>>(emptyList())

    private fun fileOf(ctx: Context): File = File(ctx.applicationContext.filesDir, FILE_NAME)
    private fun ringLogFileOf(ctx: Context): File = File(ctx.applicationContext.filesDir, RING_LOG_FILE)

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

    private fun writeAtomic(ctx: Context, list: List<FamilyMember>) {
        val target = fileOf(ctx)
        val tmp = File(ctx.applicationContext.filesDir, "$FILE_NAME.tmp")
        val json = familyMembersToJson(list)
        tmp.writeText(json)
        if (!tmp.renameTo(target)) {
            target.writeText(json)
            tmp.delete()
        }
    }

    private fun writeRingLogsAtomic(ctx: Context, list: List<RingLogEntry>) {
        val target = ringLogFileOf(ctx)
        val tmp = File(ctx.applicationContext.filesDir, "$RING_LOG_FILE.tmp")
        val json = ringLogsToJson(list)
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

    fun all(ctx: Context): List<FamilyMember> = ensureLoaded(ctx)

    fun get(ctx: Context, pairId: String): FamilyMember? =
        ensureLoaded(ctx).firstOrNull { it.pairId == pairId }

    fun upsert(ctx: Context, member: FamilyMember): List<FamilyMember> = synchronized(lock) {
        val cur = ensureLoaded(ctx)
        val idx = cur.indexOfFirst { it.pairId == member.pairId }
        val next = if (idx >= 0) cur.toMutableList().apply { this[idx] = member } else cur + member
        writeAtomic(ctx, next)
        state.value = next
        next
    }

    fun remove(ctx: Context, pairId: String): List<FamilyMember> = synchronized(lock) {
        val next = ensureLoaded(ctx).filterNot { it.pairId == pairId }
        writeAtomic(ctx, next)
        state.value = next
        next
    }

    fun appendRingLog(ctx: Context, entry: RingLogEntry) = synchronized(lock) {
        val cur = ensureRingLogsLoaded(ctx)
        if (cur.any { it.id == entry.id && it.direction == entry.direction }) return@synchronized
        val next = (listOf(entry) + cur).take(30)
        writeRingLogsAtomic(ctx, next)
        ringLogState.value = next
    }

    fun receivedRingsToday(ctx: Context, today: LocalDate, zone: ZoneId): Int =
        ensureRingLogsLoaded(ctx).count {
            it.direction == "RECEIVED" &&
                Instant.ofEpochMilli(it.at).atZone(zone).toLocalDate() == today
        }

    fun clearAll(ctx: Context) = synchronized(lock) {
        writeAtomic(ctx, emptyList())
        state.value = emptyList()
        writeRingLogsAtomic(ctx, emptyList())
        ringLogState.value = emptyList()
    }
}

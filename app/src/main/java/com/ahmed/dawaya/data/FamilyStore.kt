package com.ahmed.dawaya.data

import android.content.Context
import android.util.Log
import com.ahmed.dawaya.core.FamilyMember
import com.ahmed.dawaya.core.familyMembersFromJson
import com.ahmed.dawaya.core.familyMembersToJson
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

/** On-device cache for linked family members (leaves Room DB untouched). */
object FamilyStore {
    private const val FILE_NAME = "family_members.json"
    private const val TAG = "FamilyStore"
    private val lock = Any()
    @Volatile private var loaded = false
    private val state = MutableStateFlow<List<FamilyMember>>(emptyList())

    private fun fileOf(ctx: Context): File = File(ctx.applicationContext.filesDir, FILE_NAME)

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

    fun flow(ctx: Context): StateFlow<List<FamilyMember>> {
        ensureLoaded(ctx)
        return state.asStateFlow()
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

    fun clearAll(ctx: Context) = synchronized(lock) {
        writeAtomic(ctx, emptyList())
        state.value = emptyList()
    }
}

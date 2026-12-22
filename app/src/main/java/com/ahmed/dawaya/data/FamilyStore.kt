package com.ahmed.dawaya.data

import android.content.Context
import android.util.Log
import com.ahmed.dawaya.core.FamilyMember
import com.ahmed.dawaya.core.familyMembersFromJson
import com.ahmed.dawaya.core.familyMembersToJson
import com.ahmed.dawaya.core.upsertFamilyMember
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

/** On-device persistence for linked family members (never leaves the phone). */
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
                    Log.e(TAG, "Failed to read family members", e)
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
        val tmp = File(target.parentFile, "$FILE_NAME.tmp")
        tmp.writeText(familyMembersToJson(list))
        if (!tmp.renameTo(target)) {
            target.writeText(familyMembersToJson(list))
            tmp.delete()
        }
    }

    fun flow(ctx: Context): StateFlow<List<FamilyMember>> {
        ensureLoaded(ctx)
        return state.asStateFlow()
    }

    fun all(ctx: Context): List<FamilyMember> = ensureLoaded(ctx)

    fun get(ctx: Context, memberId: String): FamilyMember? =
        ensureLoaded(ctx).firstOrNull { it.memberId == memberId }

    fun upsert(ctx: Context, member: FamilyMember): List<FamilyMember> = synchronized(lock) {
        val next = upsertFamilyMember(ensureLoaded(ctx), member)
        writeAtomic(ctx, next)
        state.value = next
        next
    }

    fun remove(ctx: Context, memberId: String): List<FamilyMember> = synchronized(lock) {
        val next = ensureLoaded(ctx).filterNot { it.memberId == memberId }
        writeAtomic(ctx, next)
        state.value = next
        next
    }
}

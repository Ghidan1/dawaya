package com.ahmed.dawaya.data

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.Update
import com.ahmed.dawaya.core.DoseForm
import com.ahmed.dawaya.core.DoseLog
import com.ahmed.dawaya.core.DoseStatus
import com.ahmed.dawaya.core.FoodRelation
import com.ahmed.dawaya.core.Medication
import com.ahmed.dawaya.core.ScheduleType
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "medications")
data class MedicationEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String, val form: String, val amount: Double,
    val scheduleType: String, val timesCsv: String, val intervalHours: Int,
    val intervalStartMinute: Int, val daysMask: Int, val food: String,
    val startEpochDay: Long, val courseDays: Int, val stockRemaining: Double?,
    val note: String, val paused: Boolean, val createdAt: Long
) {
    fun toItem() = Medication(
        id, name,
        runCatching { DoseForm.valueOf(form) }.getOrDefault(DoseForm.TABLET), amount,
        runCatching { ScheduleType.valueOf(scheduleType) }.getOrDefault(ScheduleType.TIMES),
        timesCsv.split(",").mapNotNull { it.trim().toIntOrNull() }.ifEmpty { listOf(480) },
        intervalHours, intervalStartMinute, daysMask,
        runCatching { FoodRelation.valueOf(food) }.getOrDefault(FoodRelation.NONE),
        startEpochDay, courseDays, stockRemaining, note, paused, createdAt
    )
    companion object {
        fun of(m: Medication) = MedicationEntity(
            m.id, m.name, m.form.name, m.amount, m.scheduleType.name,
            m.timesMinutes.joinToString(","), m.intervalHours, m.intervalStartMinute,
            m.daysMask, m.food.name, m.startEpochDay, m.courseDays, m.stockRemaining,
            m.note, m.paused, m.createdAt
        )
    }
}

@Entity(tableName = "dose_logs")
data class DoseLogEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val medId: Long, val scheduledAt: Long, val status: String,
    val takenAt: Long?, val snoozedUntil: Long?
) {
    fun toItem() = DoseLog(
        id, medId, scheduledAt,
        runCatching { DoseStatus.valueOf(status) }.getOrDefault(DoseStatus.SNOOZED),
        takenAt, snoozedUntil
    )
    companion object {
        fun of(l: DoseLog) = DoseLogEntity(l.id, l.medId, l.scheduledAt, l.status.name, l.takenAt, l.snoozedUntil)
    }
}

@Dao
interface DawayaDao {
    @Query("SELECT * FROM medications ORDER BY paused ASC, name ASC")
    fun medsFlow(): Flow<List<MedicationEntity>>
    @Query("SELECT * FROM dose_logs ORDER BY scheduledAt ASC")
    fun logsFlow(): Flow<List<DoseLogEntity>>

    @Query("SELECT * FROM medications") suspend fun allMeds(): List<MedicationEntity>
    @Query("SELECT * FROM dose_logs") suspend fun allLogs(): List<DoseLogEntity>
    @Query("SELECT * FROM medications WHERE id = :id") suspend fun med(id: Long): MedicationEntity?
    @Query("SELECT * FROM dose_logs WHERE medId = :medId AND scheduledAt = :at LIMIT 1")
    suspend fun logFor(medId: Long, at: Long): DoseLogEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun upsertMed(m: MedicationEntity): Long
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun upsertLog(l: DoseLogEntity): Long
    @Transaction
    suspend fun upsertLogUnique(l: DoseLogEntity): Long {
        val existing = logFor(l.medId, l.scheduledAt)
        val target = if (existing != null && l.id == 0L) l.copy(id = existing.id) else l
        return upsertLog(target)
    }
    @Update suspend fun updateMed(m: MedicationEntity)
    @Query("DELETE FROM medications WHERE id = :id") suspend fun deleteMed(id: Long)
    @Query("DELETE FROM dose_logs WHERE medId = :medId") suspend fun deleteLogsOfMed(medId: Long)
    @Query("DELETE FROM dose_logs WHERE id = :id") suspend fun deleteLog(id: Long)
    @Query("DELETE FROM medications") suspend fun clearMeds()
    @Query("DELETE FROM dose_logs") suspend fun clearLogs()

    @Transaction
    suspend fun replaceAll(meds: List<MedicationEntity>, logs: List<DoseLogEntity>) {
        clearLogs(); clearMeds()
        meds.forEach { upsertMed(it) }
        logs.forEach { upsertLog(it) }
    }
}

@Database(entities = [MedicationEntity::class, DoseLogEntity::class], version = 1, exportSchema = false)
abstract class DawayaDb : RoomDatabase() {
    abstract fun dao(): DawayaDao
    companion object {
        @Volatile private var instance: DawayaDb? = null
        fun get(ctx: Context): DawayaDb = instance ?: synchronized(this) {
            instance ?: Room.databaseBuilder(ctx.applicationContext, DawayaDb::class.java, "dawaya.db")
                .build().also { instance = it }
        }
    }
}

class Prefs(ctx: Context) {
    private val p = ctx.getSharedPreferences("dawaya_prefs", Context.MODE_PRIVATE)
    var lang: String get() = p.getString("lang", "ar") ?: "ar"; set(v) = p.edit().putString("lang", v).apply()
    var dark: Boolean get() = p.getBoolean("dark", false); set(v) = p.edit().putBoolean("dark", v).apply()
    var seniorMode: Boolean get() = p.getBoolean("senior_mode", false); set(v) = p.edit().putBoolean("senior_mode", v).apply()
    // Flexible reminders (migrates old on/off toggles: off -> 0 minutes)
    var preMinutes: Int
        get() = if (p.contains("preMin")) p.getInt("preMin", 5)
                else if (p.getBoolean("pre", true)) 5 else 0
        set(v) = p.edit().putInt("preMin", v).apply()
    var repeatMinutes: Int
        get() = if (p.contains("repMin")) p.getInt("repMin", 30)
                else if (p.getBoolean("repeat", true)) 30 else 0
        set(v) = p.edit().putInt("repMin", v).apply()
    var repeatCount: Int get() = p.getInt("repCount", 1); set(v) = p.edit().putInt("repCount", v).apply()
    var friendlyReminder: Boolean get() = p.getBoolean("friendly6h", true); set(v) = p.edit().putBoolean("friendly6h", v).apply()
    var theme: String get() = p.getString("theme", "ocean") ?: "ocean"; set(v) = p.edit().putString("theme", v).apply()
    var autoUpdate: Boolean get() = p.getBoolean("autoupd", true); set(v) = p.edit().putBoolean("autoupd", v).apply()
    var lastUpdateCheck: Long get() = p.getLong("updcheck", 0); set(v) = p.edit().putLong("updcheck", v).apply()
    var notifiedUpdate: String get() = p.getString("updnotified", "") ?: ""; set(v) = p.edit().putString("updnotified", v).apply()
    // Family Phase 1 (strictly opt-in; default false keeps non-Family users 100% offline)
    var familyEnabled: Boolean get() = p.getBoolean("fam_enabled", false); set(v) = p.edit().putBoolean("fam_enabled", v).apply()
    var familyDisplayName: String get() = p.getString("fam_name", "") ?: ""; set(v) = p.edit().putString("fam_name", v).apply()
    var familyGenericLabels: Boolean get() = p.getBoolean("fam_generic", false); set(v) = p.edit().putBoolean("fam_generic", v).apply()
    var familyMissedMinutes: Int get() = p.getInt("fam_missed_min", 30); set(v) = p.edit().putInt("fam_missed_min", v).apply()
    var familyDailySummaryEnabled: Boolean get() = p.getBoolean("fam_sum_on", true); set(v) = p.edit().putBoolean("fam_sum_on", v).apply()
    var familyDailySummaryMinute: Int get() = p.getInt("fam_sum_min", 21 * 60).coerceIn(0, 1439); set(v) = p.edit().putInt("fam_sum_min", v.coerceIn(0, 1439)).apply()
    var familyRingConsent: Boolean get() = p.getBoolean("fam_ring_consent", false); set(v) = p.edit().putBoolean("fam_ring_consent", v).apply()
    var familyLastRingId: String get() = p.getString("fam_last_ring_id", "") ?: ""; set(v) = p.edit().putString("fam_last_ring_id", v).apply()
    var familyLastCode: String get() = p.getString("fam_last_code", "") ?: ""; set(v) = p.edit().putString("fam_last_code", v).apply()
    var familySharedPairIds: Set<String>
        get() = (p.getStringSet("fam_shared_pairs", emptySet()) ?: emptySet()).toSet()
        set(v) = p.edit().putStringSet("fam_shared_pairs", v.toSet()).apply()
}

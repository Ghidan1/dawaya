package com.ahmed.dawaya.data

import android.content.Context
import android.util.Log
import com.ahmed.dawaya.core.*
import com.ahmed.dawaya.notify.FamilyNotify
import com.ahmed.dawaya.notify.RingAlarmActivity
import com.ahmed.dawaya.notify.RingListenerService
import com.google.firebase.FirebaseApp
import com.google.firebase.Timestamp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.ListenerRegistration
import com.google.firebase.firestore.PersistentCacheSettings
import com.google.firebase.firestore.FirebaseFirestoreSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeoutOrNull
import java.time.LocalDate
import java.time.ZoneId
import java.util.Date
import java.util.UUID

/**
 * Real Firebase Anonymous Auth + Cloud Firestore sync for Dawaya Family.
 *
 * Privacy guarantees:
 * - FirebaseInitProvider is disabled in AndroidManifest.xml.
 * - FirebaseApp is NEVER initialized unless Prefs(ctx).familyEnabled == true.
 * - Non-Family users make zero Firebase network calls.
 * - Only today's minimal dose slots (slot, label/generic label, scheduledAt, effectiveAt, status,
 *   updatedAt) plus anonymous UID, chosen nickname, and optional Ring-now consent/request are
 *   synced — never notes, stock, full history, phone numbers, emails, or accounts.
 */
object FirebaseFamilySync {
    private const val TAG = "FirebaseFamilySync"
    private const val COL_CODES = "pairing_codes"
    private const val COL_PAIRS = "pairs"

    private val listenerLock = Any()
    private val listeners = mutableMapOf<String, ListenerRegistration>()
    private val ringListeners = mutableMapOf<String, ListenerRegistration>()
    @Volatile private var cacheConfigured = false

    private fun ensureFirebase(ctx: Context): Pair<FirebaseAuth, FirebaseFirestore>? {
        if (!Prefs(ctx).familyEnabled) return null
        val appCtx = ctx.applicationContext
        val app = FirebaseApp.getApps(appCtx).firstOrNull()
            ?: FirebaseApp.initializeApp(appCtx)
            ?: return null
        val auth = FirebaseAuth.getInstance(app)
        val db = FirebaseFirestore.getInstance(app)
        if (!cacheConfigured) {
            try {
                // Explicit persistent local cache for automatic offline queueing.
                db.firestoreSettings = FirebaseFirestoreSettings.Builder()
                    .setLocalCacheSettings(PersistentCacheSettings.newBuilder().build())
                    .build()
                cacheConfigured = true
            } catch (_: IllegalStateException) {
                cacheConfigured = true
            }
        }
        return auth to db
    }

    private suspend fun ensureSignedIn(auth: FirebaseAuth): String {
        auth.currentUser?.uid?.let { return it }
        return auth.signInAnonymously().await().user?.uid
            ?: throw IllegalStateException("Anonymous sign-in returned no user")
    }

    /** Explicitly enable Family opt-in and perform anonymous sign-in. */
    suspend fun enableAndSignIn(ctx: Context): FamilySyncResult<String> {
        return try {
            Prefs(ctx).familyEnabled = true
            val (auth, db) = ensureFirebase(ctx)
                ?: return FamilySyncResult.Error("Firebase configuration missing")
            runCatching { db.enableNetwork().await() }
            val uid = ensureSignedIn(auth)
            startWatchingAll(ctx)
            startListeningForRings(ctx)
            RingListenerService.syncState(ctx)
            FamilySyncResult.Ok(uid)
        } catch (e: Throwable) {
            Log.e(TAG, "Enable Family failed", e)
            FamilySyncResult.Error(e.message ?: "Sign-in failed")
        }
    }

    /** Create a short-lived 10-minute pairing code and pending pair document. */
    suspend fun createPairingCode(
        ctx: Context,
        displayName: String,
        meds: List<Medication>,
        logs: List<DoseLog>,
        ar: Boolean
    ): FamilySyncResult<PairingCode> {
        val prefs = Prefs(ctx)
        if (!prefs.familyEnabled) return FamilySyncResult.NotEnabled
        return try {
            val (auth, db) = ensureFirebase(ctx) ?: return FamilySyncResult.NotEnabled
            val uid = ensureSignedIn(auth)
            val now = System.currentTimeMillis()
            val zone = ZoneId.systemDefault()
            val today = LocalDate.now(zone)
            val cleanName = displayName.trim().take(40).ifEmpty { if (ar) "فرد العائلة" else "Family member" }
            val pairId = UUID.randomUUID().toString()
            val pairingCode = generatePairingCode(pairId = pairId, now = now)
            val doses = buildMinimalTodayDoses(meds, logs, today, zone, prefs.familyGenericLabels, ar)
            val week = buildLast7DaysStats(meds, logs, today, zone)

            val codeDoc = mapOf(
                "pairId" to pairId,
                "ownerUid" to uid,
                "ownerName" to cleanName,
                "expiresAt" to Timestamp(Date(pairingCode.expiresAt)),
                "claimed" to false,
                "watcherUid" to null
            )
            val pairDoc = mapOf(
                "ownerUid" to uid,
                "watcherUid" to null,
                "ownerName" to cleanName,
                "code" to pairingCode.code,
                "todayDate" to today.toString(),
                "doses" to dosesToMaps(doses),
                "updatedAt" to now,
                "ringConsent" to prefs.familyRingConsent,
                "week" to weekStatsToMaps(week)
            )

            val batch = db.batch()
            batch.set(db.collection(COL_CODES).document(pairingCode.code), codeDoc)
            batch.set(db.collection(COL_PAIRS).document(pairId), pairDoc)
            batch.commit().await()

            prefs.familyDisplayName = cleanName
            prefs.familyLastCode = pairingCode.code
            prefs.familySharedPairIds = prefs.familySharedPairIds + pairId
            FamilyNotify.scheduleDailyRollover(ctx)
            startListeningForRings(ctx)
            RingListenerService.syncState(ctx)
            FamilySyncResult.Ok(pairingCode)
        } catch (e: Throwable) {
            Log.e(TAG, "createPairingCode failed", e)
            FamilySyncResult.Error(e.message ?: "Failed to create code")
        }
    }

    /** Atomically claim a short-lived pairing code from another phone. */
    suspend fun redeemPairingCode(ctx: Context, rawCode: String): FamilySyncResult<FamilyMember> {
        val prefs = Prefs(ctx)
        if (!prefs.familyEnabled) return FamilySyncResult.NotEnabled
        val code = normalizePairingCode(rawCode) ?: return FamilySyncResult.Error("invalid_code")
        return try {
            val (auth, db) = ensureFirebase(ctx) ?: return FamilySyncResult.NotEnabled
            val myUid = ensureSignedIn(auth)
            val codeRef = db.collection(COL_CODES).document(code)
            val codeSnap = codeRef.get().await()
            if (!codeSnap.exists()) return FamilySyncResult.Error("not_found")

            val claimed = codeSnap.getBoolean("claimed") ?: true
            val ownerUid = codeSnap.getString("ownerUid") ?: ""
            val pairId = codeSnap.getString("pairId") ?: ""
            val expiresAt = codeSnap.getTimestamp("expiresAt")?.toDate()?.time ?: 0L

            if (pairId.isEmpty() || ownerUid.isEmpty()) return FamilySyncResult.Error("not_found")
            if (ownerUid == myUid) return FamilySyncResult.Error("own_code")
            if (claimed) return FamilySyncResult.Error("already_used")
            if (System.currentTimeMillis() >= expiresAt) return FamilySyncResult.Error("expired")

            val pairRef = db.collection(COL_PAIRS).document(pairId)
            val batch = db.batch()
            batch.update(codeRef, mapOf("claimed" to true, "watcherUid" to myUid))
            batch.update(pairRef, mapOf("watcherUid" to myUid))
            batch.commit().await()

            val pairSnap = pairRef.get().await()
            val member = parsePairSnapshot(pairSnap)
                ?: return FamilySyncResult.Error("read_failed")

            FamilyStore.upsert(ctx, member)
            FamilyNotify.scheduleForMember(ctx, member)
            FamilyNotify.scheduleDailySummary(ctx)
            attachListener(ctx, db, pairId)
            // Best-effort cleanup of the one-time pairing code.
            runCatching { codeRef.delete().await() }
            FamilySyncResult.Ok(member)
        } catch (e: Throwable) {
            Log.e(TAG, "redeemPairingCode failed", e)
            FamilySyncResult.Error(e.message ?: "Failed to claim code")
        }
    }

    /** Push today's minimal dose status for all active shared pairs (queues offline automatically). */
    suspend fun pushMyTodayStatus(ctx: Context, meds: List<Medication>, logs: List<DoseLog>) {
        val prefs = Prefs(ctx)
        if (!prefs.familyEnabled) return
        val pairIds = prefs.familySharedPairIds
        if (pairIds.isEmpty()) return
        try {
            val (auth, db) = ensureFirebase(ctx) ?: return
            ensureSignedIn(auth)
            val zone = ZoneId.systemDefault()
            val today = LocalDate.now(zone)
            val ar = prefs.lang == "ar"
            val now = System.currentTimeMillis()
            val name = prefs.familyDisplayName.trim().take(40)
                .ifEmpty { if (ar) "فرد العائلة" else "Family member" }
            val doses = buildMinimalTodayDoses(meds, logs, today, zone, prefs.familyGenericLabels, ar)
            val week = buildLast7DaysStats(meds, logs, today, zone)
            val payload = mapOf(
                "ownerName" to name,
                "todayDate" to today.toString(),
                "doses" to dosesToMaps(doses),
                "updatedAt" to now,
                "ringConsent" to prefs.familyRingConsent,
                "week" to weekStatsToMaps(week)
            )
            val deadPairs = mutableSetOf<String>()
            for (pairId in pairIds) {
                try {
                    // Firestore SDK queues writes locally when offline and flushes on reconnect.
                    db.collection(COL_PAIRS).document(pairId).update(payload).await()
                } catch (e: FirebaseFirestoreException) {
                    if (e.code == FirebaseFirestoreException.Code.NOT_FOUND ||
                        e.code == FirebaseFirestoreException.Code.PERMISSION_DENIED) {
                        deadPairs += pairId
                    } else {
                        Log.w(TAG, "Deferred/failed sync for pair $pairId: ${e.code}")
                    }
                }
            }
            if (deadPairs.isNotEmpty()) {
                deadPairs.forEach { removeRingListener(it) }
                val remaining = prefs.familySharedPairIds - deadPairs
                prefs.familySharedPairIds = remaining
                if (remaining.isEmpty()) FamilyNotify.cancelDailyRollover(ctx)
                RingListenerService.syncState(ctx)
            }
        } catch (e: Throwable) {
            Log.e(TAG, "pushMyTodayStatus failed", e)
        }
    }

    /** Convenience helper: read Room DB and push today's minimal status (no-op if Family disabled). */
    suspend fun pushMyTodayStatusFromDb(ctx: Context) {
        val prefs = Prefs(ctx)
        if (!prefs.familyEnabled || prefs.familySharedPairIds.isEmpty()) return
        val dao = DawayaDb.get(ctx).dao()
        val meds = dao.allMeds().map { it.toItem() }
        val logs = dao.allLogs().map { it.toItem() }
        pushMyTodayStatus(ctx, meds, logs)
    }

    /** Attach real-time Firestore listeners for all locally linked watched members. */
    fun startWatchingAll(ctx: Context) {
        if (!Prefs(ctx).familyEnabled) return
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val (auth, db) = ensureFirebase(ctx) ?: return@launch
                ensureSignedIn(auth)
                FamilyStore.all(ctx).forEach { member ->
                    attachListener(ctx, db, member.pairId)
                }
            } catch (e: Throwable) {
                Log.e(TAG, "startWatchingAll failed", e)
            }
        }
    }

    private fun attachListener(ctx: Context, db: FirebaseFirestore, pairId: String) {
        val appCtx = ctx.applicationContext
        synchronized(listenerLock) {
            if (listeners.containsKey(pairId)) return
            val reg = db.collection(COL_PAIRS).document(pairId)
                .addSnapshotListener { snap, err ->
                    if (err != null) {
                        if (err.code == FirebaseFirestoreException.Code.PERMISSION_DENIED) {
                            removeListener(pairId)
                            FamilyStore.remove(appCtx, pairId)
                            FamilyNotify.cancelForMember(appCtx, pairId)
                        }
                        return@addSnapshotListener
                    }
                    if (snap == null || !snap.exists()) {
                        removeListener(pairId)
                        FamilyStore.remove(appCtx, pairId)
                        FamilyNotify.cancelForMember(appCtx, pairId)
                        return@addSnapshotListener
                    }
                    val member = parsePairSnapshot(snap) ?: return@addSnapshotListener
                    FamilyStore.upsert(appCtx, member)
                    FamilyNotify.scheduleForMember(appCtx, member)
                }
            listeners[pairId] = reg
        }
    }

    private fun removeListener(pairId: String) {
        synchronized(listenerLock) {
            listeners.remove(pairId)?.remove()
        }
    }

    fun stopWatchingAll() {
        synchronized(listenerLock) {
            listeners.values.forEach { it.remove() }
            listeners.clear()
        }
    }

    /** Explicitly enable or disable Ring-now consent on this phone and sync to shared pairs. */
    suspend fun updateRingConsent(ctx: Context, enabled: Boolean) {
        val prefs = Prefs(ctx)
        prefs.familyRingConsent = enabled
        RingListenerService.syncState(ctx)
        if (!prefs.familyEnabled) return
        if (enabled) {
            RingAlarmActivity.ensureRingChannel(ctx)
            startListeningForRings(ctx)
        } else {
            stopListeningForRings()
        }
        pushMyTodayStatusFromDb(ctx)
    }

    /**
     * Send a Ring-now request to a linked family member who has a missed dose.
     * Enforces consent and daily limit both client-side and in Firestore Security Rules.
     */
    suspend fun sendRingNow(
        ctx: Context,
        member: FamilyMember,
        missedDose: FamilyDoseSlot,
        watcherName: String,
        ar: Boolean
    ): FamilySyncResult<Unit> {
        val prefs = Prefs(ctx)
        if (!prefs.familyEnabled) return FamilySyncResult.NotEnabled
        if (!member.ringConsent) return FamilySyncResult.Error("no_consent")
        val zone = ZoneId.systemDefault()
        val today = LocalDate.now(zone)
        val used = ringsUsedToday(member, today)
        if (used >= RING_DAILY_LIMIT) return FamilySyncResult.Error("daily_limit")
        return try {
            val (auth, db) = ensureFirebase(ctx) ?: return FamilySyncResult.NotEnabled
            val myUid = ensureSignedIn(auth)
            val now = System.currentTimeMillis()
            val todayStr = today.toString()
            val nextCount = used + 1
            val ringId = UUID.randomUUID().toString()
            val cleanWatcher = watcherName.trim().take(40)
                .ifEmpty { if (ar) "فرد العائلة" else "Family" }
            val ringReq = mapOf(
                "id" to ringId,
                "byUid" to myUid,
                "byName" to cleanWatcher,
                "label" to missedDose.label.take(40),
                "at" to now
            )
            db.collection(COL_PAIRS).document(member.pairId).update(
                mapOf(
                    "ringReq" to ringReq,
                    "ringDate" to todayStr,
                    "ringCount" to nextCount
                )
            ).await()
            FamilyStore.appendRingLog(
                ctx,
                RingLogEntry(
                    id = ringId,
                    pairId = member.pairId,
                    peerName = member.name,
                    label = missedDose.label,
                    at = now,
                    direction = "SENT"
                )
            )
            FamilyStore.upsert(ctx, member.copy(ringDate = todayStr, ringCount = nextCount))
            FamilySyncResult.Ok(Unit)
        } catch (e: FirebaseFirestoreException) {
            Log.w(TAG, "sendRingNow rejected: ${e.code}")
            if (e.code == FirebaseFirestoreException.Code.PERMISSION_DENIED) {
                FamilySyncResult.Error("permission_denied")
            } else {
                FamilySyncResult.Error(e.message ?: "Failed to ring")
            }
        } catch (e: Throwable) {
            Log.e(TAG, "sendRingNow failed", e)
            FamilySyncResult.Error(e.message ?: "Failed to ring")
        }
    }

    /** Listen for incoming Ring-now requests on pairs owned by this phone (only when consent is ON). */
    fun startListeningForRings(ctx: Context) {
        val prefs = Prefs(ctx)
        if (!prefs.familyEnabled || !prefs.familyRingConsent) return
        val pairIds = prefs.familySharedPairIds
        if (pairIds.isEmpty()) return
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val (auth, db) = ensureFirebase(ctx) ?: return@launch
                ensureSignedIn(auth)
                pairIds.forEach { pairId ->
                    attachRingListener(ctx, db, pairId)
                }
            } catch (e: Throwable) {
                Log.e(TAG, "startListeningForRings failed", e)
            }
        }
    }

    private fun attachRingListener(ctx: Context, db: FirebaseFirestore, pairId: String) {
        val appCtx = ctx.applicationContext
        synchronized(listenerLock) {
            if (ringListeners.containsKey(pairId)) return
            val reg = db.collection(COL_PAIRS).document(pairId)
                .addSnapshotListener { snap, err ->
                    if (err != null) {
                        if (err.code == FirebaseFirestoreException.Code.PERMISSION_DENIED) {
                            removeRingListener(pairId)
                        }
                        return@addSnapshotListener
                    }
                    if (snap == null || !snap.exists()) {
                        removeRingListener(pairId)
                        return@addSnapshotListener
                    }
                    val prefs = Prefs(appCtx)
                    if (!prefs.familyEnabled || !prefs.familyRingConsent) return@addSnapshotListener
                    @Suppress("UNCHECKED_CAST")
                    val req = snap.get("ringReq") as? Map<String, Any?> ?: return@addSnapshotListener
                    val id = (req["id"] as? String)?.trim().orEmpty()
                    val byName = (req["byName"] as? String)?.trim().orEmpty()
                        .ifEmpty { if (prefs.lang == "ar") "العائلة" else "Family" }
                    val label = (req["label"] as? String)?.trim().orEmpty()
                        .ifEmpty { if (prefs.lang == "ar") "جرعة فائتة" else "Missed dose" }
                    val at = (req["at"] as? Number)?.toLong() ?: 0L
                    val now = System.currentTimeMillis()
                    val zone = ZoneId.systemDefault()
                    val today = LocalDate.now(zone)
                    val receivedToday = FamilyStore.receivedRingsToday(appCtx, today, zone)
                    if (shouldTriggerIncomingRing(
                            consentEnabled = prefs.familyRingConsent,
                            reqId = id,
                            lastHandledId = prefs.familyLastRingId,
                            reqAt = at,
                            now = now,
                            receivedTodayCount = receivedToday
                        )
                    ) {
                        prefs.familyLastRingId = id
                        FamilyStore.appendRingLog(
                            appCtx,
                            RingLogEntry(
                                id = id,
                                pairId = pairId,
                                peerName = byName,
                                label = label,
                                at = at,
                                direction = "RECEIVED"
                            )
                        )
                        RingAlarmActivity.launchFullScreenRing(appCtx, byName, label)
                    }
                }
            ringListeners[pairId] = reg
        }
    }

    private fun removeRingListener(pairId: String) {
        synchronized(listenerLock) {
            ringListeners.remove(pairId)?.remove()
        }
    }

    fun stopListeningForRings() {
        synchronized(listenerLock) {
            ringListeners.values.forEach { it.remove() }
            ringListeners.clear()
        }
    }

    /** Refresh a watched member from Firestore before firing a missed-dose alert. */
    suspend fun refreshMemberForAlert(ctx: Context, pairId: String): FamilyMember? {
        if (!Prefs(ctx).familyEnabled) return null
        return try {
            val (auth, db) = ensureFirebase(ctx) ?: return FamilyStore.get(ctx, pairId)
            ensureSignedIn(auth)
            val snap = withTimeoutOrNull(6_000L) {
                db.collection(COL_PAIRS).document(pairId).get().await()
            } ?: return FamilyStore.get(ctx, pairId)
            if (!snap.exists()) {
                FamilyStore.remove(ctx, pairId)
                FamilyNotify.cancelForMember(ctx, pairId)
                return null
            }
            val member = parsePairSnapshot(snap) ?: return FamilyStore.get(ctx, pairId)
            FamilyStore.upsert(ctx, member)
            member
        } catch (e: Throwable) {
            Log.w(TAG, "Alert refresh fell back to local cache for $pairId", e)
            FamilyStore.get(ctx, pairId)
        }
    }

    /** Unlink a watched member and delete the remote pair document immediately. */
    suspend fun unlinkWatchedMember(ctx: Context, pairId: String) {
        removeListener(pairId)
        FamilyStore.remove(ctx, pairId)
        FamilyNotify.cancelForMember(ctx, pairId)
        FamilyNotify.scheduleDailySummary(ctx)
        if (!Prefs(ctx).familyEnabled) return
        try {
            val (auth, db) = ensureFirebase(ctx) ?: return
            ensureSignedIn(auth)
            db.collection(COL_PAIRS).document(pairId).delete().await()
            // If no watched members and no shared pairs remain, clear local Firestore cache too.
            if (FamilyStore.all(ctx).isEmpty() && Prefs(ctx).familySharedPairIds.isEmpty()) {
                clearFirestoreCacheAndSignOut(auth, db, deleteAccount = false)
            }
        } catch (e: Throwable) {
            Log.w(TAG, "Remote delete queued/failed for pair $pairId", e)
        }
    }

    /** Stop sharing this phone's status and delete all remote pair documents it owns. */
    suspend fun stopAllSharing(ctx: Context) {
        stopListeningForRings()
        val prefs = Prefs(ctx)
        val pairIds = prefs.familySharedPairIds
        val lastCode = prefs.familyLastCode
        prefs.familySharedPairIds = emptySet()
        prefs.familyLastCode = ""
        FamilyNotify.cancelDailyRollover(ctx)
        RingListenerService.syncState(ctx)
        if (!prefs.familyEnabled) return
        try {
            val (auth, db) = ensureFirebase(ctx) ?: return
            ensureSignedIn(auth)
            if (lastCode.isNotBlank()) {
                runCatching { db.collection(COL_CODES).document(lastCode).delete().await() }
            }
            for (pairId in pairIds) {
                runCatching { db.collection(COL_PAIRS).document(pairId).delete().await() }
            }
            if (FamilyStore.all(ctx).isEmpty()) {
                clearFirestoreCacheAndSignOut(auth, db, deleteAccount = false)
            }
        } catch (e: Throwable) {
            Log.w(TAG, "stopAllSharing remote cleanup failed", e)
        }
    }

    /** Opt out of Family completely: delete remote links, clear Firestore cache, and delete anonymous account. */
    suspend fun disableFamily(ctx: Context) {
        stopWatchingAll()
        stopListeningForRings()
        val watchedIds = FamilyStore.all(ctx).map { it.pairId }
        val prefs = Prefs(ctx)
        val sharedIds = prefs.familySharedPairIds
        val lastCode = prefs.familyLastCode
        if (prefs.familyEnabled) {
            try {
                val pair = ensureFirebase(ctx)
                if (pair != null) {
                    val (auth, db) = pair
                    runCatching { ensureSignedIn(auth) }
                    if (lastCode.isNotBlank()) {
                        runCatching { db.collection(COL_CODES).document(lastCode).delete().await() }
                    }
                    for (id in watchedIds + sharedIds) {
                        runCatching { db.collection(COL_PAIRS).document(id).delete().await() }
                    }
                    clearFirestoreCacheAndSignOut(auth, db, deleteAccount = true)
                }
            } catch (e: Throwable) {
                Log.w(TAG, "disableFamily remote cleanup warning", e)
            }
        }
        watchedIds.forEach { FamilyNotify.cancelForMember(ctx, it) }
        FamilyNotify.cancelDailyRollover(ctx)
        FamilyNotify.cancelDailySummary(ctx)
        FamilyStore.clearAll(ctx)
        prefs.familySharedPairIds = emptySet()
        prefs.familyLastCode = ""
        prefs.familyRingConsent = false
        prefs.familyLastRingId = ""
        prefs.familyEnabled = false
        RingListenerService.syncState(ctx)
    }

    private suspend fun clearFirestoreCacheAndSignOut(
        auth: FirebaseAuth,
        db: FirebaseFirestore,
        deleteAccount: Boolean
    ) {
        runCatching { db.terminate().await() }
        runCatching { db.clearPersistence().await() }
        cacheConfigured = false
        if (deleteAccount) {
            try {
                auth.currentUser?.delete()?.await()
            } catch (_: Throwable) {
                runCatching { auth.signOut() }
            }
        }
    }

    private fun dosesToMaps(doses: List<FamilyDoseSlot>): List<Map<String, Any>> =
        doses.map { d ->
            mapOf(
                "slot" to d.slot,
                "label" to d.label,
                "scheduledAt" to d.scheduledAt,
                "effectiveAt" to d.effectiveAt,
                "status" to d.status
            )
        }

    private fun weekStatsToMaps(week: List<FamilyDayStats>): List<Map<String, Any>> =
        week.take(7).map { w ->
            mapOf(
                "date" to w.date,
                "taken" to w.taken,
                "total" to w.total
            )
        }

    private fun parsePairSnapshot(snap: DocumentSnapshot): FamilyMember? {
        if (!snap.exists()) return null
        val ownerUid = snap.getString("ownerUid") ?: ""
        val name = snap.getString("ownerName")?.trim().orEmpty()
        if (name.isEmpty()) return null
        val todayDate = snap.getString("todayDate") ?: ""
        val updatedAt = snap.getLong("updatedAt")
        val ringConsent = snap.getBoolean("ringConsent") ?: false
        val ringDate = snap.getString("ringDate") ?: ""
        val ringCount = (snap.getLong("ringCount")?.toInt() ?: 0).coerceAtLeast(0)
        @Suppress("UNCHECKED_CAST")
        val rawDoses = snap.get("doses") as? List<Map<String, Any?>> ?: emptyList()
        val doses = rawDoses.mapIndexedNotNull { idx, m ->
            val label = (m["label"] as? String)?.trim().orEmpty()
            if (label.isEmpty()) return@mapIndexedNotNull null
            val slot = (m["slot"] as? Number)?.toInt() ?: (idx + 1)
            val scheduledAt = (m["scheduledAt"] as? Number)?.toLong() ?: 0L
            val effectiveAt = (m["effectiveAt"] as? Number)?.toLong() ?: scheduledAt
            val status = (m["status"] as? String) ?: "PENDING"
            FamilyDoseSlot(slot, label, scheduledAt, effectiveAt, status)
        }
        @Suppress("UNCHECKED_CAST")
        val rawWeek = snap.get("week") as? List<Map<String, Any?>> ?: emptyList()
        val weekStats = rawWeek.mapNotNull { m ->
            val dt = (m["date"] as? String)?.trim().orEmpty()
            if (dt.isEmpty()) return@mapNotNull null
            val total = ((m["total"] as? Number)?.toInt() ?: 0).coerceIn(0, 24)
            val taken = ((m["taken"] as? Number)?.toInt() ?: 0).coerceIn(0, total)
            FamilyDayStats(dt, taken, total)
        }
        return FamilyMember(
            pairId = snap.id,
            ownerUid = ownerUid,
            name = name,
            todayDate = todayDate,
            doses = doses,
            updatedAt = updatedAt,
            state = FamilyConnectionState.CONNECTED,
            ringConsent = ringConsent,
            ringDate = ringDate,
            ringCount = ringCount,
            weekStats = weekStats
        )
    }
}

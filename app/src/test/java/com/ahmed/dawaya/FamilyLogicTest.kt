package com.ahmed.dawaya

import com.ahmed.dawaya.core.*
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import java.util.Random

class FamilyLogicTest {
    private val zone = ZoneId.of("Africa/Cairo")
    private val start = LocalDate.of(2026, 12, 22)

    private fun sampleMed(id: Long = 1) = Medication(
        id = id,
        name = "Blood Pressure",
        amount = 1.0,
        scheduleType = ScheduleType.TIMES,
        timesMinutes = listOf(8 * 60, 20 * 60),
        startEpochDay = start.toEpochDay(),
        note = "private doctor note",
        stockRemaining = 10.0
    )

    @Test fun pairingCodeFormatExpiryAndNormalization() {
        val t0 = 1_000_000L
        val code = generatePairingCode(pairId = "pair-1", now = t0, random = Random(7))
        assertTrue(code.code.matches(Regex("[2-9A-HJ-NP-Z]{3}-[2-9A-HJ-NP-Z]{3}")))
        assertFalse(code.isExpired(t0 + PAIRING_CODE_TTL_MS - 1))
        assertTrue(code.isExpired(t0 + PAIRING_CODE_TTL_MS))
        assertEquals(600L, code.remainingSeconds(t0))
        assertEquals(0L, code.remainingSeconds(t0 + PAIRING_CODE_TTL_MS + 5000))

        assertEquals(code.code, normalizePairingCode(code.code.lowercase().replace("-", " ")))
        assertNull(normalizePairingCode("ABC-12"))
        assertNull(normalizePairingCode("000-OOO"))
    }

    @Test fun minimalTodayDosesRespectsGenericLabelsAndStripsPrivateData() {
        val med = sampleMed()
        val doses = dosesForDate(med, start, zone)
        val logs = listOf(DoseLog(1, med.id, doses[0], DoseStatus.TAKEN, takenAt = doses[0]))

        val named = buildMinimalTodayDoses(listOf(med), logs, start, zone, genericLabels = false, ar = false)
        assertEquals(2, named.size)
        assertEquals("Blood Pressure", named[0].label)
        assertEquals("TAKEN", named[0].status)
        assertEquals("PENDING", named[1].status)

        val genericAr = buildMinimalTodayDoses(listOf(med), logs, start, zone, genericLabels = true, ar = true)
        assertEquals("الجرعة 1", genericAr[0].label)
        assertEquals("الجرعة 2", genericAr[1].label)

        val genericEn = buildMinimalTodayDoses(listOf(med), logs, start, zone, genericLabels = true, ar = false)
        assertEquals("Dose 1", genericEn[0].label)
        assertEquals("Dose 2", genericEn[1].label)
    }

    @Test fun todayStatusClassificationAndSummary() {
        val med = sampleMed()
        val doses = dosesForDate(med, start, zone)
        val logs = listOf(DoseLog(1, med.id, doses[0], DoseStatus.TAKEN, takenAt = doses[0]))
        val slots = buildMinimalTodayDoses(listOf(med), logs, start, zone, genericLabels = false, ar = false)

        // 10 minutes after doses[1]: DUE (not yet missed for 30m delay)
        assertEquals(FamilyDoseState.TAKEN, familyDoseState(slots[0], doses[1] + 10 * 60_000L, 30))
        assertEquals(FamilyDoseState.DUE, familyDoseState(slots[1], doses[1] + 10 * 60_000L, 30))

        // 30 minutes after doses[1]: MISSED_OVERDUE
        val at30 = doses[1] + 30 * 60_000L
        assertEquals(FamilyDoseState.MISSED_OVERDUE, familyDoseState(slots[1], at30, 30))
        val summary = summarizeMemberToday(slots, at30, 30)
        assertEquals(2, summary.total)
        assertEquals(1, summary.taken)
        assertEquals(1, summary.missedOverdue)
    }

    @Test fun missedDoseAlertRespectsAdjustableDelay() {
        val med = sampleMed()
        val doses = dosesForDate(med, start, zone)
        val slots = buildMinimalTodayDoses(listOf(med), emptyList(), start, zone, genericLabels = false, ar = false)
        val member = FamilyMember("pair-1", "uid-1", "Mom", start.toString(), slots, updatedAt = doses[0])

        val alert30 = nextFamilyMissedAlert(member, doses[0], delayMinutes = 30, zone = zone)
        assertEquals(doses[0] + 30 * 60_000L, alert30!!.alertAt)

        val alert15 = nextFamilyMissedAlert(member, doses[0], delayMinutes = 15, zone = zone)
        assertEquals(doses[0] + 15 * 60_000L, alert15!!.alertAt)

        assertNull(nextFamilyMissedAlert(member, doses[0], delayMinutes = 0, zone = zone))
        assertTrue(isFamilyDoseStillMissed(member, slots[0].slot, doses[0], doses[0] + 30 * 60_000L, 30, zone))

        val takenSlots = slots.mapIndexed { i, d -> if (i == 0) d.copy(status = "TAKEN") else d }
        val takenMember = member.copy(doses = takenSlots)
        assertFalse(isFamilyDoseStillMissed(takenMember, slots[0].slot, doses[0], doses[0] + 30 * 60_000L, 30, zone))
    }

    @Test fun staleTodayDateSuppressesAlerts() {
        val med = sampleMed()
        val doses = dosesForDate(med, start, zone)
        val slots = buildMinimalTodayDoses(listOf(med), emptyList(), start, zone, genericLabels = false, ar = false)
        val yesterdayMember = FamilyMember("pair-1", "uid-1", "Mom", start.minusDays(1).toString(), slots, doses[0])
        assertTrue(isMemberTodayStale(yesterdayMember, start))
        assertFalse(isMemberTodayStale(yesterdayMember.copy(todayDate = start.toString()), start))
        assertNull(nextFamilyMissedAlert(yesterdayMember, doses[0], delayMinutes = 30, zone = zone))
        assertFalse(isFamilyDoseStillMissed(yesterdayMember, slots[0].slot, doses[0], doses[0] + 30 * 60_000L, 30, zone))
    }

    @Test fun dailySummaryTextFormattingAndSkipRules() {
        val slots = listOf(
            FamilyDoseSlot(1, "Med A", 1000L, 1000L, "TAKEN"),
            FamilyDoseSlot(2, "Med B", 2000L, 2000L, "TAKEN"),
            FamilyDoseSlot(3, "Med C", 3000L, 3000L, "TAKEN"),
            FamilyDoseSlot(4, "Med D", 4000L, 4000L, "PENDING")
        )
        val omar = FamilyMember("pair-1", "uid-1", "عمر", start.toString(), slots, 4000L)
        assertEquals("عمر خد 3 من 4 جرعات النهاردة", buildFamilyDailySummaryText(omar, start, ar = true))
        assertEquals("عمر took 3 of 4 doses today", buildFamilyDailySummaryText(omar, start, ar = false))

        // All taken
        val allTaken = omar.copy(doses = slots.map { it.copy(status = "TAKEN") })
        assertTrue(buildFamilyDailySummaryText(allTaken, start, ar = true)!!.contains("4 من 4"))
        assertTrue(buildFamilyDailySummaryText(allTaken, start, ar = false)!!.contains("all 4 of 4"))

        // Skipped when member has no doses today
        val emptyToday = omar.copy(doses = emptyList())
        assertNull(buildFamilyDailySummaryText(emptyToday, start, ar = true))

        // Skipped when snapshot is stale from a previous day
        val stale = omar.copy(todayDate = start.minusDays(1).toString())
        assertNull(buildFamilyDailySummaryText(stale, start, ar = true))
    }

    @Test fun persistenceRoundTrip() {
        val med = sampleMed()
        val slots = buildMinimalTodayDoses(listOf(med), emptyList(), start, zone, genericLabels = true, ar = false)
        val m = FamilyMember(
            "pair-1", "uid-1", "Mom", start.toString(), slots,
            updatedAt = 12345L, ringConsent = true, ringDate = start.toString(), ringCount = 2
        )
        val restored = familyMembersFromJson(familyMembersToJson(listOf(m)))
        assertEquals(1, restored.size)
        assertEquals("pair-1", restored[0].pairId)
        assertEquals("Mom", restored[0].name)
        assertEquals(2, restored[0].doses.size)
        assertEquals("Dose 1", restored[0].doses[0].label)
        assertTrue(restored[0].ringConsent)
        assertEquals(start.toString(), restored[0].ringDate)
        assertEquals(2, restored[0].ringCount)
    }

    @Test fun ringNowMissedDoseAndDailyLimit() {
        val med = sampleMed()
        val doses = dosesForDate(med, start, zone)
        val slots = buildMinimalTodayDoses(listOf(med), emptyList(), start, zone, genericLabels = false, ar = false)
        val member = FamilyMember(
            "pair-1", "uid-1", "Mom", start.toString(), slots,
            updatedAt = doses[0], ringConsent = true, ringDate = start.toString(), ringCount = 2
        )

        // Before missed delay: no missed dose -> Ring button hidden
        assertNull(firstMissedDose(member, doses[0] + 10 * 60_000L, 30, zone))
        // At missed delay: returns missed dose -> Ring button shown
        val missed = firstMissedDose(member, doses[0] + 30 * 60_000L, 30, zone)
        assertNotNull(missed)
        assertEquals("Blood Pressure", missed!!.label)

        // Daily limit enforcement
        assertEquals(2, ringsUsedToday(member, start))
        assertTrue(canRingMemberToday(member, start))
        val atLimit = member.copy(ringCount = RING_DAILY_LIMIT)
        assertFalse(canRingMemberToday(atLimit, start))
        // Resets next day
        assertEquals(0, ringsUsedToday(atLimit, start.plusDays(1)))
        assertTrue(canRingMemberToday(atLimit, start.plusDays(1)))
        // Blocked without consent
        assertFalse(canRingMemberToday(member.copy(ringConsent = false), start))
    }

    @Test fun incomingRingGuardChecksConsentDedupeFreshnessAndLimit() {
        val now = 1_700_000_000_000L
        assertTrue(shouldTriggerIncomingRing(true, "req-1", "", now - 5_000L, now, 0))
        // Consent off -> never ring
        assertFalse(shouldTriggerIncomingRing(false, "req-1", "", now - 5_000L, now, 0))
        // Duplicate ID -> never re-ring
        assertFalse(shouldTriggerIncomingRing(true, "req-1", "req-1", now - 5_000L, now, 0))
        // Stale request older than RING_MAX_AGE_MS -> ignore
        assertFalse(shouldTriggerIncomingRing(true, "req-2", "req-1", now - RING_MAX_AGE_MS - 1_000L, now, 0))
        // Daily limit reached -> block
        assertFalse(shouldTriggerIncomingRing(true, "req-3", "req-1", now - 5_000L, now, RING_DAILY_LIMIT))
    }

    @Test fun oneLineMemberStatusAndRingLogsRoundTrip() {
        val med = sampleMed()
        val doses = dosesForDate(med, start, zone)
        val logs = listOf(DoseLog(1, med.id, doses[0], DoseStatus.TAKEN, takenAt = doses[0]))
        val slots = buildMinimalTodayDoses(listOf(med), logs, start, zone, genericLabels = false, ar = false)
        val member = FamilyMember("pair-1", "uid-1", "عمر", start.toString(), slots, updatedAt = doses[0])

        val okAr = familyMemberOneLineStatus(member, doses[0] + 60_000L, 30, zone, ar = true)
        assertEquals("خد 1 من 2 جرعات النهاردة", okAr)

        val okWithNextAr = familyMemberOneLineStatus(member, doses[0] + 60_000L, 30, zone, ar = true, nextTimeFormatted = "8:00 م")
        assertEquals("خد 1 من 2 · الجاية 8:00 م", okWithNextAr)
        assertEquals(FamilyMemberBadge.ON_TRACK, familyMemberBadge(member, doses[0] + 60_000L, 30, zone))
        assertEquals(slots[1], nextUpcomingOrDueDose(member, doses[0] + 60_000L, 30, zone))

        val missedAr = familyMemberOneLineStatus(member, doses[1] + 30 * 60_000L, 30, zone, ar = true)
        assertTrue(missedAr.contains("فاتت جرعة"))
        assertEquals(FamilyMemberBadge.MISSED, familyMemberBadge(member, doses[1] + 30 * 60_000L, 30, zone))

        val allTaken = member.copy(doses = slots.map { it.copy(status = "TAKEN") })
        assertEquals(FamilyMemberBadge.DONE, familyMemberBadge(allTaken, doses[1], 30, zone))
        assertNull(nextUpcomingOrDueDose(allTaken, doses[1], 30, zone))

        val noDoses = member.copy(doses = emptyList())
        assertEquals(FamilyMemberBadge.NO_DOSES, familyMemberBadge(noDoses, doses[0], 30, zone))
        assertEquals("مفيش جرعات النهاردة", familyMemberOneLineStatus(noDoses, doses[0], 30, zone, ar = true))

        val ringLog = listOf(
            RingLogEntry("r1", "pair-1", "عمر", "Blood Pressure", 123456L, "SENT"),
            RingLogEntry("r2", "pair-2", "أحمد", "الجرعة 1", 123999L, "RECEIVED")
        )
        val restoredLogs = ringLogsFromJson(ringLogsToJson(ringLog))
        assertEquals(2, restoredLogs.size)
        assertEquals("SENT", restoredLogs[0].direction)
        assertEquals("RECEIVED", restoredLogs[1].direction)
        assertEquals("أحمد", restoredLogs[1].peerName)
    }

    @Test fun weeklyAdherenceMergePatternAndPersistence() {
        val med = sampleMed()
        val today = start.plusDays(2)
        val day0Doses = dosesForDate(med, today, zone)
        val day1Doses = dosesForDate(med, today.minusDays(1), zone)
        val logs = listOf(
            DoseLog(1, med.id, day0Doses[0], DoseStatus.TAKEN, takenAt = day0Doses[0]),
            DoseLog(2, med.id, day1Doses[0], DoseStatus.TAKEN, takenAt = day1Doses[0]),
            DoseLog(3, med.id, day1Doses[1], DoseStatus.TAKEN, takenAt = day1Doses[1])
        )
        val week = buildLast7DaysStats(listOf(med), logs, today, zone)
        assertEquals(7, week.size)
        assertEquals(today.toString(), week[0].date)
        assertEquals(1, week[0].taken)
        assertEquals(2, week[0].total)
        assertEquals(2, week[1].taken)
        assertEquals(2, week[1].total)

        val todaySlots = buildMinimalTodayDoses(listOf(med), logs, today, zone, genericLabels = false, ar = false)
        val member = FamilyMember("pair-1", "uid-1", "عمر", today.toString(), todaySlots, weekStats = week)
        val localDetails = listOf(
            FamilyDayDetail(today.minusDays(2).toString(), 1, 2, listOf("بخاخة الانف (9:00 م)")),
            FamilyDayDetail(today.minusDays(3).toString(), 1, 2, listOf("بخاخة الانف (9:00 م)"))
        )
        val merged = mergeFamilyWeekDays(member, localDetails, today, 30, day0Doses[0] + 60_000L, zone)
        assertEquals(7, merged.size)
        assertEquals(50, merged[0].pct)
        assertEquals(100, merged[1].pct)
        assertEquals(listOf("بخاخة الانف (9:00 م)"), merged[2].missedLabels)

        val tipAr = detectRepeatedMissedPattern(merged, ar = true)
        assertNotNull(tipAr)
        assertTrue(tipAr!!.contains("بخاخة الانف"))
        assertTrue(tipAr.contains("مرتين"))

        val restoredDetails = familyDayDetailsFromJson(familyDayDetailsToJson(mapOf("pair-1" to localDetails)))
        assertEquals(2, restoredDetails["pair-1"]?.size)
        assertEquals("بخاخة الانف (9:00 م)", restoredDetails["pair-1"]?.get(0)?.missedLabels?.firstOrNull())
    }
}

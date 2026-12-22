package com.ahmed.dawaya

import com.ahmed.dawaya.core.*
import kotlinx.coroutines.runBlocking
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
        startEpochDay = start.toEpochDay()
    )

    @Test fun pairingCodeFormatExpiryAndNormalization() {
        val t0 = 1_000_000L
        val code = generatePairingCode(now = t0, random = Random(7))
        assertTrue(code.code.matches(Regex("[2-9A-HJ-NP-Z]{3}-[2-9A-HJ-NP-Z]{3}")))
        assertFalse(code.isExpired(t0 + PAIRING_CODE_TTL_MS - 1))
        assertTrue(code.isExpired(t0 + PAIRING_CODE_TTL_MS))
        assertEquals(600L, code.remainingSeconds(t0))
        assertEquals(0L, code.remainingSeconds(t0 + PAIRING_CODE_TTL_MS + 5000))

        assertEquals(code.code, normalizePairingCode(code.code.lowercase().replace("-", " ")))
        assertNull(normalizePairingCode("ABC-12"))      // too short
        assertNull(normalizePairingCode("000-OOO"))     // ambiguous chars rejected
    }

    @Test fun todayStatusClassificationAndSummary() {
        val med = sampleMed()
        val doses = dosesForDate(med, start, zone)
        val logs = listOf(DoseLog(1, med.id, doses[0], DoseStatus.TAKEN, takenAt = doses[0]))
        val member = FamilyMember("m1", "Mom", listOf(med), logs, state = FamilyConnectionState.LOCAL_PREVIEW)
        val todayDoses = memberTodayDoses(member, start, zone)

        // 10 minutes after doses[1]: DUE (not yet missed for 30m delay)
        assertEquals(FamilyDoseState.TAKEN, familyDoseState(todayDoses[0], doses[1] + 10 * 60_000L, 30))
        assertEquals(FamilyDoseState.DUE, familyDoseState(todayDoses[1], doses[1] + 10 * 60_000L, 30))

        // 30 minutes after doses[1]: MISSED_OVERDUE
        val at30 = doses[1] + 30 * 60_000L
        assertEquals(FamilyDoseState.MISSED_OVERDUE, familyDoseState(todayDoses[1], at30, 30))
        val summary = summarizeMemberToday(todayDoses, at30, 30)
        assertEquals(2, summary.total)
        assertEquals(1, summary.taken)
        assertEquals(1, summary.missedOverdue)
    }

    @Test fun missedDoseAlertRespectsAdjustableDelay() {
        val med = sampleMed()
        val doses = dosesForDate(med, start, zone)
        val member = FamilyMember("m1", "Mom", listOf(med), emptyList())

        val alert30 = nextFamilyMissedAlert(member, doses[0], delayMinutes = 30, zone = zone)
        assertEquals(doses[0] + 30 * 60_000L, alert30!!.alertAt)

        val alert15 = nextFamilyMissedAlert(member, doses[0], delayMinutes = 15, zone = zone)
        assertEquals(doses[0] + 15 * 60_000L, alert15!!.alertAt)

        assertNull(nextFamilyMissedAlert(member, doses[0], delayMinutes = 0, zone = zone))
        assertTrue(isFamilyDoseStillMissed(member, med.id, doses[0], doses[0] + 30 * 60_000L, 30))

        val taken = member.copy(logs = listOf(DoseLog(1, med.id, doses[0], DoseStatus.TAKEN, doses[0])))
        assertFalse(isFamilyDoseStillMissed(taken, med.id, doses[0], doses[0] + 30 * 60_000L, 30))
    }

    @Test fun localOnlyTransportReportsNotConnected() = runBlocking {
        assertFalse(LocalOnlyFamilyTransport.isConnected)
        assertEquals(FamilySyncResult.NotConnected, LocalOnlyFamilyTransport.createPairingCode("Mom"))
        assertEquals(FamilySyncResult.NotConnected, LocalOnlyFamilyTransport.redeemPairingCode("K7M-492"))
        assertEquals(FamilySyncResult.NotConnected, LocalOnlyFamilyTransport.unlinkMember("m1"))
    }

    @Test fun persistenceRoundTrip() {
        val preview = buildLocalPreviewMember(
            now = start.atTime(12, 0).atZone(zone).toInstant().toEpochMilli(),
            zone = zone,
            ar = false
        )
        val restored = familyMembersFromJson(familyMembersToJson(listOf(preview)))
        assertEquals(1, restored.size)
        assertEquals(preview.memberId, restored[0].memberId)
        assertEquals(FamilyConnectionState.LOCAL_PREVIEW, restored[0].state)
        assertEquals(preview.meds.size, restored[0].meds.size)
        assertEquals(preview.logs.size, restored[0].logs.size)
    }
}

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

    private fun sampleMed(id: Long = 1, paused: Boolean = false) = Medication(
        id = id,
        name = "Blood Pressure",
        amount = 1.0,
        scheduleType = ScheduleType.TIMES,
        timesMinutes = listOf(8 * 60, 20 * 60),
        startEpochDay = start.toEpochDay(),
        note = "private note",
        stockRemaining = 12.0,
        paused = paused
    )

    @Test fun generateLinkCodeFormat() {
        val code = generateLinkCode(Random(42))
        assertTrue(code.matches(Regex("[2-9A-HJ-NP-Z]{3}-[2-9A-HJ-NP-Z]{3}")))
    }

    @Test fun encodeDecodeRoundTripInsideWhatsAppMessage() {
        val med = sampleMed()
        val doses = dosesForDate(med, start, zone)
        val log = DoseLog(1, med.id, doses[0], DoseStatus.TAKEN, takenAt = doses[0] + 60_000L)
        val snap = buildLocalFamilySnapshot(
            memberId = "m-123",
            linkCode = "K7M-492",
            name = "Mom",
            meds = listOf(med, sampleMed(id = 2, paused = true)),
            logs = listOf(log),
            now = doses[0] + 120_000L,
            zone = zone
        )
        // Paused med and private note/stock are excluded from shared snapshot.
        assertEquals(1, snap.meds.size)
        assertEquals("", snap.meds[0].note)
        assertNull(snap.meds[0].stockRemaining)

        val sharedMsg = formatFamilyShareMessage(snap, ar = true)
        val decoded = decodeFamilyCode(sharedMsg)
        assertEquals("m-123", decoded.memberId)
        assertEquals("K7M-492", decoded.linkCode)
        assertEquals("Mom", decoded.name)
        assertEquals(1, decoded.meds.size)
        assertEquals(1, decoded.logs.size)
        assertEquals(DoseStatus.TAKEN, decoded.logs[0].status)
    }

    @Test fun decodeRejectsGarbage() {
        assertThrows(IllegalArgumentException::class.java) { decodeFamilyCode("hello world") }
        assertThrows(IllegalArgumentException::class.java) { decodeFamilyCode("DAWAYA-F1:not_valid_gzip") }
    }

    @Test fun upsertUpdatesExistingMemberInPlace() {
        val med = sampleMed()
        val m1 = FamilyMember("id-1", "AAA-111", "Mom", listOf(med), emptyList(), 1000L)
        val m2 = FamilyMember("id-2", "BBB-222", "Dad", listOf(med), emptyList(), 1000L)
        val updated = m1.copy(name = "Mama", updatedAt = 2000L)
        val list = upsertFamilyMember(listOf(m1, m2), updated)
        assertEquals(2, list.size)
        assertEquals("Mama", list[0].name)
        assertEquals(2000L, list[0].updatedAt)
    }

    @Test fun missedAlertRespectsAdjustableDelayAndTakenStatus() {
        val med = sampleMed()
        val doses = dosesForDate(med, start, zone)
        val member = FamilyMember("id-1", "K7M-492", "Mom", listOf(med), emptyList(), doses[0] - 3600_000L)

        // Default 30 min delay: alert is scheduled at doses[0] + 30 min
        val alert30 = nextFamilyMissedAlert(member, doses[0], delayMinutes = 30, zone = zone)
        assertNotNull(alert30)
        assertEquals(doses[0] + 30 * 60_000L, alert30!!.alertAt)

        // Adjustable 45 min delay: alert shifts to doses[0] + 45 min
        val alert45 = nextFamilyMissedAlert(member, doses[0], delayMinutes = 45, zone = zone)
        assertEquals(doses[0] + 45 * 60_000L, alert45!!.alertAt)

        // Disabled (0 min): no alert
        assertNull(nextFamilyMissedAlert(member, doses[0], delayMinutes = 0, zone = zone))

        // Still missed at +30m when untaken; NOT missed once taken
        assertTrue(isFamilyDoseStillMissed(member, med.id, doses[0], doses[0] + 30 * 60_000L, 30))
        val takenMember = member.copy(logs = listOf(DoseLog(1, med.id, doses[0], DoseStatus.TAKEN, doses[0])))
        assertFalse(isFamilyDoseStillMissed(takenMember, med.id, doses[0], doses[0] + 30 * 60_000L, 30))
        // Next alert advances to doses[1] + 30m once doses[0] is taken
        val nextAfterTaken = nextFamilyMissedAlert(takenMember, doses[0], delayMinutes = 30, zone = zone)
        assertEquals(doses[1] + 30 * 60_000L, nextAfterTaken!!.alertAt)
    }

    @Test fun persistenceRoundTrip() {
        val med = sampleMed()
        val m = FamilyMember("id-1", "K7M-492", "Mom", listOf(med), emptyList(), 12345L)
        val restored = familyMembersFromJson(familyMembersToJson(listOf(m)))
        assertEquals(1, restored.size)
        assertEquals("Mom", restored[0].name)
        assertEquals("K7M-492", restored[0].linkCode)
    }
}

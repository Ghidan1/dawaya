package com.ahmed.dawaya

import com.ahmed.dawaya.core.*
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class DawayaLogicTest {
    private val zone = ZoneId.of("Africa/Cairo")
    private val start = LocalDate.of(2026, 12, 20) // Sunday

    private fun med(
        times: List<Int> = listOf(480, 1200), type: ScheduleType = ScheduleType.TIMES,
        interval: Int = 8, intervalStart: Int = 360, daysMask: Int = 0,
        course: Int = 0, stock: Double? = null, amount: Double = 1.0, paused: Boolean = false
    ) = Medication(id = 1, name = "Test", amount = amount, scheduleType = type,
        timesMinutes = times, intervalHours = interval, intervalStartMinute = intervalStart,
        daysMask = daysMask, startEpochDay = start.toEpochDay(), courseDays = course,
        stockRemaining = stock, paused = paused)

    @Test fun twiceDailyGeneratesTwoDoses() {
        assertEquals(2, dosesForDate(med(), start, zone).size)
        assertEquals(1, dosesForDate(med(times = listOf(480)), start, zone).size)
        assertEquals(3, dosesForDate(med(times = listOf(480, 840, 1320)), start, zone).size)
    }

    @Test fun intervalEvery8Hours() {
        val doses = dosesForDate(med(type = ScheduleType.INTERVAL), start, zone)
        assertEquals(3, doses.size) // 6:00, 14:00, 22:00
        val nextDay = dosesForDate(med(type = ScheduleType.INTERVAL), start.plusDays(1), zone)
        assertEquals(3, nextDay.size)
    }

    @Test fun selectedWeekdaysOnly() {
        // Sunday = DayOfWeek 7 -> bit 6
        val sundayOnly = med(daysMask = 1 shl 6)
        assertEquals(2, dosesForDate(sundayOnly, start, zone).size)
        assertEquals(0, dosesForDate(sundayOnly, start.plusDays(1), zone).size)
    }

    @Test fun courseEndsAfterDays() {
        val course = med(course = 7)
        assertEquals(2, dosesForDate(course, start.plusDays(6), zone).size)
        assertEquals(0, dosesForDate(course, start.plusDays(7), zone).size)
        assertEquals(0, dosesForDate(course, start.minusDays(1), zone).size)
    }

    @Test fun pausedGeneratesNothing() {
        assertTrue(dosesForDate(med(paused = true), start, zone).isEmpty())
    }

    @Test fun adherenceCountsDueOnly() {
        val m = med()
        val doses = dosesForDate(m, start, zone)
        val logs = listOf(DoseLog(1, 1, doses[0], DoseStatus.TAKEN, takenAt = doses[0]))
        val instances = doseInstances(listOf(m), logs, start, start, zone)
        // Before second dose: 1/1 = 100%
        assertEquals(1.0, adherence(instances, doses[0] + 1000)!!, 0.001)
        // After both due: 1/2 = 50%
        assertEquals(0.5, adherence(instances, doses[1] + 1000)!!, 0.001)
        assertNull(adherence(instances, doses[0] - 1000))
    }

    @Test fun stockDaysAndWarning() {
        assertEquals(7.0, stockDaysLeft(med(stock = 14.0))!!, 0.001) // 2/day
        assertTrue(stockWarning(med(stock = 4.0)))
        assertFalse(stockWarning(med(stock = 14.0)))
        assertNull(stockDaysLeft(med(stock = null)))
        assertEquals(13.0, stockAfterTaken(med(stock = 14.0))!!, 0.001)
        assertEquals(15.0, stockAfterUndo(med(stock = 14.0))!!, 0.001)
    }

    @Test fun snoozeIs15AfterLaterOfDueAndNow() {
        assertEquals(1000L + 15 * 60_000L, snoozedUntil(1000L, 500L))
        assertEquals(2000L + 15 * 60_000L, snoozedUntil(1000L, 2000L))
    }

    @Test fun nextDoseSkipsTaken() {
        val m = med()
        val doses = dosesForDate(m, start, zone)
        val logs = listOf(DoseLog(1, 1, doses[0], DoseStatus.TAKEN, takenAt = doses[0]))
        val next = nextDose(listOf(m), logs, doses[0], zone)
        assertEquals(doses[1], next!!.scheduledAt)
    }

    @Test fun nextDoseAdvancesPastFiredDose() {
        val m = med()
        val doses = dosesForDate(m, start, zone)
        // Simulate AlarmManager firing 50ms early: without guard, doses[0] would be picked again.
        val earlyNow = doses[0] - 50L
        assertEquals(doses[0], nextDoseOf(m, emptyList(), earlyNow, zone)!!.scheduledAt)
        val guardedAfter = maxOf(earlyNow, doses[0] + 1)
        assertEquals(doses[1], nextDoseOf(m, emptyList(), guardedAfter, zone)!!.scheduledAt)
    }

    @Test fun backupRoundTripAndRejectsGarbage() {
        val m = med(stock = 14.0)
        val logs = listOf(DoseLog(5, 1, 123456L, DoseStatus.TAKEN, takenAt = 123999L))
        val (meds, restoredLogs) = backupFromJson(backupToJson(listOf(m), logs))
        assertEquals(1, meds.size); assertEquals("Test", meds[0].name)
        assertEquals(14.0, meds[0].stockRemaining!!, 0.001)
        assertEquals(1, restoredLogs.size); assertEquals(DoseStatus.TAKEN, restoredLogs[0].status)
        assertThrows(IllegalArgumentException::class.java) { backupFromJson("not json") }
        assertThrows(IllegalArgumentException::class.java) {
            backupFromJson("""{"app":"other","version":1,"medications":[],"logs":[]}""") }
    }

    @Test fun versionComparison() {
        assertTrue(compareVersions("1.1.0", "1.0.3") > 0)
        assertTrue(compareVersions("v1.0.3", "1.0.3") == 0)
        assertTrue(compareVersions("1.0.2", "1.0.3") < 0)
        assertTrue(compareVersions("2.0", "1.9.9") > 0)
    }

    @Test fun widgetFocusDoseAndAdherenceStreak() {
        val m = med(times = listOf(8 * 60, 20 * 60))
        val today = start.plusDays(2)
        val todayDoses = dosesForDate(m, today, zone)
        // Before 8:00 -> upcoming 8:00 dose
        val morning = todayDoses[0] - 30 * 60_000L
        assertEquals(todayDoses[0], focusDoseForToday(listOf(m), emptyList(), today, morning, zone)!!.scheduledAt)
        // At 10:00 (8:00 overdue, 20:00 upcoming) -> prefers overdue 8:00 dose
        val midMorning = todayDoses[0] + 2 * 3600_000L
        assertEquals(todayDoses[0], focusDoseForToday(listOf(m), emptyList(), today, midMorning, zone)!!.scheduledAt)
        // Once 8:00 is taken -> picks upcoming 20:00 dose
        val logsTakenFirst = listOf(DoseLog(1, 1, todayDoses[0], DoseStatus.TAKEN, takenAt = midMorning))
        assertEquals(todayDoses[1], focusDoseForToday(listOf(m), logsTakenFirst, today, midMorning, zone)!!.scheduledAt)
        // Once both are taken -> null (all done)
        val logsAllToday = logsTakenFirst + DoseLog(2, 1, todayDoses[1], DoseStatus.TAKEN, takenAt = midMorning)
        assertNull(focusDoseForToday(listOf(m), logsAllToday, today, midMorning, zone))

        // Streak: 3 consecutive days (start, start+1, today) all taken -> streak = 3
        val all3DaysLogs = (0L..2L).flatMap { d ->
            dosesForDate(m, start.plusDays(d), zone).map { at ->
                DoseLog(0, 1, at, DoseStatus.TAKEN, takenAt = at)
            }
        }
        val endOfToday = todayDoses[1] + 60_000L
        assertEquals(3, adherenceStreak(listOf(m), all3DaysLogs, today, endOfToday, zone))
    }
}

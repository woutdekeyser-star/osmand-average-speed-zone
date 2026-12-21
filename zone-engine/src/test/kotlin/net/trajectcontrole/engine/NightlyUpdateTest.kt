package net.trajectcontrole.engine

import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.TimeZone
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class NightlyUpdateTest {
    private val brussels = ZoneId.of("Europe/Brussels")

    private fun next(y: Int, m: Int, d: Int, h: Int, min: Int, offset: Int = 20): ZonedDateTime {
        val now = ZonedDateTime.of(y, m, d, h, min, 0, 0, brussels)
        val delay = NightlyUpdate.delayMillis(now.toInstant().toEpochMilli(), offset, TimeZone.getTimeZone(brussels))
        assertTrue(delay > 0)
        return now.plusNanos(delay * 1_000_000)
    }

    @Test
    fun picksTheComingNight() {
        assertEquals(ZonedDateTime.of(2026, 12, 22, 3, 20, 0, 0, brussels), next(2026, 12, 21, 22, 0))
        assertEquals(ZonedDateTime.of(2026, 12, 21, 3, 20, 0, 0, brussels), next(2026, 12, 21, 1, 0))
        // Right after a download at 03:20, the next one is a day later.
        assertEquals(ZonedDateTime.of(2026, 12, 22, 3, 20, 0, 0, brussels), next(2026, 12, 21, 3, 20))
    }

    @Test
    fun keepsLocalTimeWhenTheClockChanges() {
        assertEquals(ZonedDateTime.of(2026, 10, 25, 3, 20, 0, 0, brussels), next(2026, 10, 24, 22, 0))
    }

    @Test
    fun downloadsAtOnceAfterInstallOrUpdate() {
        assertTrue(NightlyUpdate.isDueNow(null, 100))
        assertTrue(NightlyUpdate.isDueNow(50, 100))
        assertFalse(NightlyUpdate.isDueNow(150, 100))
    }
}

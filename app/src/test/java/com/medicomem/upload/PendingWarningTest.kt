package com.medicomem.upload

import com.medicomem.storage.RecordingMeta
import org.junit.Assert.assertEquals
import org.junit.Test

class PendingWarningTest {
    private val hour = 3_600_000L
    private fun rec(startedAt: Long) = RecordingMeta("a", startedAt, 600, 50, "Mamá")

    @Test fun waitingForCoverageIsNotAWarning() =
        assertEquals(0, PendingWarning.stuck(listOf(rec(0)), rejected = false, now = 5 * hour))

    @Test fun afterADayItIs() =
        assertEquals(1, PendingWarning.stuck(listOf(rec(0), rec(30 * hour)), rejected = false, now = 31 * hour))

    @Test fun rejectionWarnsAtOnce() =
        assertEquals(2, PendingWarning.stuck(listOf(rec(0), rec(0)), rejected = true, now = 1))

    @Test fun nothingPendingNothingToSay() =
        assertEquals(0, PendingWarning.stuck(emptyList(), rejected = true, now = 1))
}

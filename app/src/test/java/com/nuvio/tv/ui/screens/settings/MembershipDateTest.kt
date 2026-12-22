package com.nuvio.tv.ui.screens.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Locale

class MembershipDateTest {
    @Test
    fun `formats supporter timestamps using the membership calendar date`() {
        for (value in listOf(
            "2026-08-20T18:30:43.559+00:00",
            "2026-08-20T00:15:00.123456+05:30",
            "2026-08-20T23:59:59Z",
            "2026-08-20"
        )) {
            assertEquals("Aug 20, 2026", formatMembershipDate(value, Locale.US))
        }
    }

    @Test
    fun `missing or invalid dates never show the raw value`() {
        for (value in listOf(null, " ", "invalid", "2026-02-30", "2026-08-20Tbad")) {
            assertNull(formatMembershipDate(value))
        }
    }
}

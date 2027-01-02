package org.ao3reader.platform

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Checks the three-state export result mapping (R19). */
class ExportOutcomeTest {

    @Test
    fun completionFlagMapsAllOutcomes() {
        assertEquals(true, ExportOutcome.COMPLETED.toCompletionFlag())
        assertNull(ExportOutcome.CANCELLED.toCompletionFlag())
        assertEquals(false, ExportOutcome.FAILED.toCompletionFlag())
    }

    @Test
    fun enumHasExactlyThreeOutcomes() {
        assertEquals(listOf("COMPLETED", "CANCELLED", "FAILED"), ExportOutcome.entries.map { it.name })
    }
}

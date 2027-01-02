package org.ao3reader.ui.reader

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Table-driven checks for `PageTurnEffect.NONE` commit rules (Android `onFling` semantics, R13). */
class PageTurnFlingTest {

    private val density = 3f
    private val minVelocityPx = NONE_FLING_MIN_VELOCITY_DP * density

    @Test
    fun fastHorizontalSwipeCommits() {
        assertTrue(shouldCommitNonePageTurn(dx = -160f, dy = 10f, velocityX = -900f, minFlingVelocityPx = minVelocityPx))
        assertTrue(shouldCommitNonePageTurn(dx = 160f, dy = -10f, velocityX = 900f, minFlingVelocityPx = minVelocityPx))
    }

    @Test
    fun slowDragPastOneThirdScreenDoesNotCommitInNoneMode() {
        // 40% of a 1080px screen = 432px travel, but very slow finger release.
        assertFalse(shouldCommitNonePageTurn(dx = -432f, dy = 0f, velocityX = -80f, minFlingVelocityPx = minVelocityPx))
        assertFalse(shouldCommitNonePageTurn(dx = -432f, dy = 0f, velocityX = 0f, minFlingVelocityPx = minVelocityPx))
    }

    @Test
    fun exactThresholdsAreExclusiveForDistanceAndInclusiveForVelocity() {
        assertFalse(shouldCommitNonePageTurn(dx = 48f, dy = 0f, velocityX = 900f, minFlingVelocityPx = minVelocityPx))
        assertTrue(shouldCommitNonePageTurn(dx = 48.5f, dy = 0f, velocityX = minVelocityPx, minFlingVelocityPx = minVelocityPx))
        assertFalse(shouldCommitNonePageTurn(dx = 49f, dy = 0f, velocityX = minVelocityPx - 1f, minFlingVelocityPx = minVelocityPx))
    }

    @Test
    fun verticalDominanceNeverTriggersHorizontalTurn() {
        assertFalse(shouldCommitNonePageTurn(dx = 120f, dy = -120f, velocityX = -1200f, minFlingVelocityPx = minVelocityPx))
        assertFalse(shouldCommitNonePageTurn(dx = -80f, dy = 200f, velocityX = 1200f, minFlingVelocityPx = minVelocityPx))
    }
}

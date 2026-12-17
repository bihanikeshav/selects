package app.selects.mobile

import androidx.work.WorkInfo.State
import app.selects.mobile.Work.Fix
import app.selects.mobile.Work.Queued
import org.junit.Assert.assertEquals
import org.junit.Test

/** When "Only work while charging" changes, queued work follows it; running work and face repairs are left alone. */
class ChargingFixTest {
    @Test
    fun workUnderTheOtherRuleIsQueuedAgain() {
        assertEquals(Fix.REPLACE, Work.chargingFix(listOf(Queued(State.ENQUEUED, charging = true)), charging = false))
        assertEquals(Fix.NONE, Work.chargingFix(listOf(Queued(State.ENQUEUED, charging = false)), charging = false))
        assertEquals(Fix.NONE, Work.chargingFix(listOf(Queued(State.SUCCEEDED, charging = true)), charging = false))
    }

    @Test
    fun aRunningPassKeepsGoingAndWhatWaitsBehindItFollowsTheRule() {
        assertEquals(Fix.NONE, Work.chargingFix(listOf(Queued(State.RUNNING, charging = true)), charging = false))
        assertEquals(Fix.AFTER, Work.chargingFix(listOf(Queued(State.RUNNING, charging = true), Queued(State.BLOCKED, charging = true)), charging = false))
    }

    @Test
    fun aFaceRepairNeverWaitsForTheCharger() {
        // The repair waits for nothing: that alone is no mismatch.
        assertEquals(Fix.NONE, Work.chargingFix(listOf(Queued(State.ENQUEUED, charging = false, again = true), Queued(State.BLOCKED, charging = true)), charging = true))
        // The pass after it changes rule: both are queued again, the repair still without the charger.
        assertEquals(Fix.AGAIN, Work.chargingFix(listOf(Queued(State.ENQUEUED, charging = false, again = true), Queued(State.BLOCKED, charging = true)), charging = false))
        // The repair is running: only the pass after it is queued again.
        assertEquals(Fix.AFTER, Work.chargingFix(listOf(Queued(State.RUNNING, charging = false, again = true), Queued(State.BLOCKED, charging = false)), charging = true))
    }
}

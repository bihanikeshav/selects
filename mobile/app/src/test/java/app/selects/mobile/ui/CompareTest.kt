package app.selects.mobile.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class CompareTest {
    @Test
    fun theCopyIsPulledBackInStepWithItsOriginal() {
        assertEquals(Nudge.NONE, nudge(0))
        assertEquals(Nudge.NONE, nudge(-35))
        assertEquals(Nudge.SLOWER, nudge(120))
        assertEquals(Nudge.FASTER, nudge(-120))
        assertEquals(Nudge.JUMP, nudge(900))
        assertEquals(Nudge.JUMP, nudge(-900))
    }
}

package app.selects.mobile

import app.selects.mobile.ui.OnboardingStep
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** First run never strands the owner on a button that does nothing. */
class OnboardingStepTest {
    @Test
    fun grantedMovesOn() {
        // Full access, or Android 14's "Select photos" (MediaAccess.any is true for both).
        assertNull(OnboardingStep.after(granted = true, rationale = false))
        assertNull(OnboardingStep.after(granted = true, rationale = true))
    }

    @Test
    fun deniedOnceAsksAgain() {
        assertEquals(OnboardingStep.Ask, OnboardingStep.after(granted = false, rationale = true))
    }

    @Test
    fun deniedForGoodSendsToSettings() {
        // No rationale after a denial: Android will not show its dialog again.
        assertEquals(OnboardingStep.Settings, OnboardingStep.after(granted = false, rationale = false))
    }
}

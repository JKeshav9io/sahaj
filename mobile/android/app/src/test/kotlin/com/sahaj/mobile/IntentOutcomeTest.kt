package com.sahaj.mobile

import com.sahaj.mobile.assistance.FontOutcome
import com.sahaj.mobile.assistance.IntentGuard
import com.sahaj.mobile.assistance.IntentMismatch
import com.sahaj.mobile.assistance.OutcomeVerifier
import org.junit.Assert.*
import org.junit.Test

class IntentOutcomeTest {
    @Test fun verifiedFontOutcomesRequireFreshNativeChange() {
        for (baseline in listOf(0.9f, 1f, 1.3f)) {
            assertEquals(FontOutcome.UNCHANGED, OutcomeVerifier.fontScale(baseline, baseline))
            assertEquals(FontOutcome.DECREASED, OutcomeVerifier.fontScale(baseline, baseline - .1f))
            assertEquals(FontOutcome.INCREASED, OutcomeVerifier.fontScale(baseline, baseline + .1f))
            assertEquals(FontOutcome.UNAVAILABLE, OutcomeVerifier.fontScale(baseline, baseline + .1f, false))
        }
        assertEquals(FontOutcome.UNAVAILABLE, OutcomeVerifier.fontScale(null, 1.1f))
        assertEquals(FontOutcome.UNAVAILABLE, OutcomeVerifier.fontScale(1f, Float.NaN))
    }

    @Test fun sameReadingDoesNotConsumeRecoveryBudgetAndThirdMismatchHandsOff() {
        val guard = IntentGuard()
        repeat(20) { assertTrue(guard.observe(IntentMismatch.DISPLAY_SIZE, 420)) }
        assertTrue(guard.observe(null, 360))
        repeat(20) { assertTrue(guard.observe(IntentMismatch.FONT_DECREASE, .9f)) }
        assertFalse(guard.observe(IntentMismatch.FONT_DECREASE, .8f))
        assertTrue(guard.handedOff)
        assertFalse(guard.observe(null, 360))
        guard.reset()
        assertTrue(guard.observe(IntentMismatch.DISPLAY_SIZE, 420))
    }
}

package com.sahaj.mobile

import org.junit.Assert.*
import org.junit.Test

class VoicePressOwnerTest {
    @Test fun distinguishesControlsAndOriginsAndRevokesEarlyRelease() {
        val control = Any()
        val owner = VoicePressOwner(VoiceOrigin.OVERLAY, control)
        assertTrue(owner.matches(VoiceOrigin.OVERLAY, control))
        assertFalse(owner.matches(VoiceOrigin.ACTIVITY, control))
        assertFalse(owner.matches(VoiceOrigin.OVERLAY, Any()))
        assertFalse(owner.admitsCapture(false))
        assertTrue(owner.admitsCapture(true))
        owner.release()
        assertFalse(owner.admitsCapture(true))
    }
}

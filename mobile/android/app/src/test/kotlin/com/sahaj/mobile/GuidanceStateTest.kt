package com.sahaj.mobile

import java.util.Properties
import org.junit.Assert.*
import org.junit.Test

class GuidanceStateTest {
    private val fixture = Properties().apply {
        checkNotNull(GuidanceStateTest::class.java.getResourceAsStream("/settings-guidance-v1.properties")).use(::load)
    }
    private val evidence = FontSizeEvidence(10, fixture.getProperty("baseline_font_scale").toFloat(),
        fixture.getProperty("font_scale").toFloat(), 360, true)
    private var revision = 0L
    private val flow = GuidanceState(fixture.getProperty("session_id")) { ++revision }

    private fun acceptGoal(turn: Long = 1L) {
        flow.beginTurn(turn)
        assertTrue(flow.acceptIntent(flow.requestIntent(), fixture.getProperty("intent")))
        assertTrue(flow.goalAccepted)
    }

    @Test fun staleReplyCannotRenderAfterLeavingAndReturningToSameTarget() {
        revision = fixture.getProperty("screen_revision").toLong() - 1
        acceptGoal(fixture.getProperty("turn_id").toLong())
        assertTrue(flow.observe(evidence))
        val old = checkNotNull(flow.requestGuide())
        assertEquals(fixture.getProperty("screen_revision").toLong(), old.screenRevision)
        assertFalse(flow.observe(evidence))
        assertTrue(flow.observe(null))
        flow.retire()
        assertTrue(flow.observe(evidence))
        val fresh = checkNotNull(flow.requestGuide())
        assertTrue(fresh.screenRevision > old.screenRevision)
        assertFalse(flow.acceptGuide(old, fixture.getProperty("instruction")))
        assertNull(flow.caption)
        assertTrue(flow.acceptGuide(fresh, fixture.getProperty("instruction")))
        assertEquals("Increase Font size one step.", flow.caption)
        assertEquals(fresh, flow.confirmOverlay())
        assertNull(flow.confirmOverlay())
    }

    @Test fun explicitNextLegacyGoalKeepsMonotonicScreenRevision() {
        acceptGoal()
        flow.observe(evidence)
        val old = checkNotNull(flow.requestGuide())
        flow.complete()
        flow.observe(null)
        assertFalse(flow.goalAccepted)
        assertFalse(flow.acceptGuide(old, fixture.getProperty("instruction")))
        assertNull(flow.requestGuide())
        flow.beginTurn(2)
        val next = flow.requestIntent()
        assertTrue(next.screenRevision > old.screenRevision)
        assertTrue(flow.acceptIntent(next, "INCREASE_FONT_SIZE"))
        assertFalse(flow.intentPending)
        flow.observe(evidence.copy(baseline = 1.2f, scale = 1.2f))
        assertNotNull(flow.requestGuide())
    }

    @Test fun stopInvalidatesPendingGuideAndExistingTarget() {
        acceptGoal()
        val life = ProbeLifecycle { flow.observe(null); flow.retire() }
        assertTrue(life.start(0))
        life.ready()
        assertTrue(life.open(100))
        assertTrue(life.identify(Screen.FONT, 200))
        flow.observe(evidence)
        val binding = checkNotNull(flow.requestGuide())
        assertTrue(life.notificationStop(life.generation))
        assertFalse(flow.acceptGuide(binding, fixture.getProperty("instruction")))
        assertNull(flow.caption)
        assertNull(flow.confirmOverlay())
    }

    @Test fun occlusionAndNewTurnRejectLateReplies() {
        acceptGoal()
        flow.observe(evidence)
        val binding = checkNotNull(flow.requestGuide())
        flow.observe(evidence.copy(visible = false))
        assertFalse(flow.acceptGuide(binding, fixture.getProperty("instruction")))
        assertNull(flow.requestGuide())
        assertNull(flow.caption)
        flow.beginTurn(2)
        val old = flow.requestIntent()
        flow.beginTurn(3)
        assertFalse(flow.acceptIntent(old, "INCREASE_FONT_SIZE"))
        assertFalse(flow.goalAccepted)
    }

    @Test fun clarificationAndOutOfScopeKeepTheGoalLocked() {
        for ((index, decision) in listOf("ASK_CLARIFICATION", "OUT_OF_SCOPE").withIndex()) {
            flow.beginTurn(index.toLong() + 1)
            assertTrue(flow.acceptIntent(flow.requestIntent(), decision))
            assertFalse(flow.goalAccepted)
        }
    }

    @Test fun displayNavigationNeedsConnectedGuidanceAndAnAcceptedGoal() {
        val life = ProbeLifecycle {}
        fun canOpen(connected: Boolean) = ProbeMode.GUIDANCE.allowsDisplayNavigation(
            life.phase, guidanceConnected = connected, goalAccepted = flow.goalAccepted,
        )

        assertTrue(life.start(0))
        assertFalse(canOpen(false))
        life.ready()
        assertFalse(canOpen(false)) // Invite exchange or WebSocket authentication.
        assertFalse(canOpen(true)) // Connected, with no request yet.
        flow.beginTurn(1)
        val ambiguous = flow.requestIntent()
        assertFalse(canOpen(true)) // Intent pending.
        assertTrue(flow.acceptIntent(ambiguous, "ASK_CLARIFICATION"))
        assertFalse(canOpen(true))

        acceptGoal(2)
        assertFalse(canOpen(false))
        assertTrue(canOpen(true))
        assertTrue(life.open(100))
        assertTrue(life.identify(Screen.FONT, 200))
        flow.observe(evidence)
        assertNotNull(flow.requestGuide())
        assertFalse(canOpen(true)) // Guidance pending on the target screen.
    }

    @Test fun existingUsbModesKeepTheirNavigationRules() {
        assertTrue(ProbeMode.DIAGNOSTIC.allowsDisplayNavigation(Phase.READY))
        assertFalse(ProbeMode.TEXT.allowsDisplayNavigation(Phase.READY))
        assertTrue(ProbeMode.TEXT.allowsDisplayNavigation(Phase.READY, sampleAccepted = true))
        assertFalse(ProbeMode.SAARAS.allowsDisplayNavigation(Phase.READY))
    }

    @Test fun displaySizeDoesNotCompleteGoalAndGuidanceCannotRecordInSettings() {
        acceptGoal()
        flow.observe(evidence)
        flow.observe(evidence.copy(density = 400))
        assertEquals(FontSizeProgress.DISPLAY_SIZE_CHANGED, flow.progress)
        flow.observe(evidence.copy(density = 400, scale = 1.15f))
        assertEquals(FontSizeProgress.COMPLETE, flow.progress)
        assertTrue(ProbeMode.GUIDANCE.allowsCapture(true, Phase.READY))
        for (phase in listOf(Phase.LAUNCHING, Phase.NAVIGATING, Phase.VERIFIED_TARGET)) {
            assertFalse(ProbeMode.GUIDANCE.allowsCapture(true, phase))
            assertFalse(ProbeMode.GUIDANCE.allowsCapture(false, phase))
        }
        assertTrue(ProbeMode.DIAGNOSTIC.allowsCapture(false, Phase.VERIFIED_TARGET))
    }
}

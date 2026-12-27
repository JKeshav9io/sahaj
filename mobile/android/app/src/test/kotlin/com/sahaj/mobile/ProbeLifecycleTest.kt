package com.sahaj.mobile

import org.junit.Assert.*
import org.junit.Test

class ProbeLifecycleTest {
    private var invalidations = 0
    private val life = ProbeLifecycle { invalidations++ }
    private val app = WindowFacts(3, true, true, true, false, false, true)
    private val modal = WindowFacts(4, false, false, false, true, false, true)

    private fun launch() {
        assertTrue(life.start(0))
        assertFalse(life.start(1))
        life.ready()
        assertTrue(life.open(2))
        assertFalse(life.open(3))
        assertFalse(life.identify(Screen.SELF, 4))
        assertEquals(Phase.LAUNCHING, life.phase)
        assertFalse(life.identify(Screen.DISPLAY, 5))
        assertEquals(Phase.NAVIGATING, life.phase)
    }

    private fun higherSystemOverlap(now: Long) {
        assertEquals(Selection.UNKNOWN, selectWindow(listOf(app, modal)))
        assertFalse(life.identify(Screen.UNKNOWN, now))
        assertEquals(Phase.RECOVERING, life.phase)
        assertFalse(life.target(life.generation, true))
    }

    @Test fun transientSystemOverlapAndMissingRootPermitLateVerifiedFont() {
        launch()
        higherSystemOverlap(100)
        assertEquals(Selection.APPLICATION, selectWindow(listOf(app)))
        val missing = SettingsProbe.classifyRoot(null, "self", false, null)
        assertEquals(Screen.UNKNOWN, missing)
        assertFalse(life.identify(missing, 500))
        assertFalse(life.target(life.generation, true))
        assertNull(life.failure(1099, true, true, true, true))
        val font = SettingsProbe.classifyRoot("com.android.settings", "self", true, "Display size and text")
        assertTrue(life.identify(font, 1099))
        assertTrue(life.target(life.generation, true))
        assertEquals(Phase.VERIFIED_TARGET, life.phase)
    }

    @Test fun persistentHigherSystemOverlapExpiresWithoutExtendingRecovery() {
        launch()
        val token = life.generation
        for (now in listOf(100L, 350L, 600L, 850L, 1099L)) {
            higherSystemOverlap(now)
            assertNull(life.failure(now, true, true, true, true))
        }
        assertEquals("Window recovery expired.", life.failure(1100, true, true, true, true))
        life.stop()
        assertFalse(life.identify(Screen.FONT, 1101))
        assertFalse(life.target(token, true))
        assertFalse(life.fontScaleChanged)
        assertNull(life.fontScaleBaseline)
    }

    @Test fun notificationStopDuringOverlapRejectsLateFontAndStaleStop() {
        launch()
        val token = life.generation
        higherSystemOverlap(100)
        assertTrue(life.notificationStop(token))
        assertEquals(Phase.STOPPING, life.phase)
        assertFalse(life.identify(Screen.FONT, 120))
        assertFalse(life.target(token, true))
        life.closed()
        assertFalse(life.notificationStop(token))
        assertEquals(Phase.IDLE, life.phase)
    }

    @Test fun pixelNavigationLosesActiveWindowThenFindsFont() {
        launch()
        assertEquals(Selection.UNKNOWN, selectWindow(listOf(app.copy(active = false))))
        assertFalse(life.identify(Screen.UNKNOWN, 10))
        assertEquals(Phase.RECOVERING, life.phase)
        assertFalse(life.target(life.generation, true))
        assertTrue(life.identify(Screen.FONT, 200))
        assertTrue(life.target(life.generation, true))
        assertEquals(Phase.VERIFIED_TARGET, life.phase)
    }

    @Test fun obscuredSemanticTargetRecordsFontScaleAcrossRelayoutAndRestore() {
        launch()
        val token = life.generation
        val slider = ScreenBox(10, 20, 100, 40)
        val tree = Control(children = listOf(
            Control(Part.FONT_TITLE),
            Control(Part.FRAME, slider, children = listOf(Control(Part.MINUS), Control(Part.PLUS))),
        ))
        assertTrue(life.identify(Screen.FONT, 10))
        assertEquals(slider, FontTarget.resolve(tree, false).box)
        assertTrue(life.observeVerifiedFontScale(token, 1f))
        assertTrue(life.target(token, attached = true))

        assertFalse(life.identify(Screen.UNKNOWN, 20))
        assertFalse(life.observeVerifiedFontScale(token, 1.15f))
        assertFalse(life.fontScaleChanged)
        assertTrue(life.identify(Screen.FONT, 100))
        assertEquals(slider, FontTarget.resolve(tree, false).box)
        val before = invalidations
        assertFalse(life.target(token, attached = false))
        assertEquals(before + 1, invalidations)
        assertTrue(life.observeVerifiedFontScale(token, 1.15f))
        assertTrue(life.fontScaleChanged)
        assertEquals(Phase.NAVIGATING, life.phase)

        assertTrue(life.identify(Screen.FONT, 200))
        assertTrue(life.observeVerifiedFontScale(token, 1f))
        assertEquals(1f, life.fontScaleBaseline)
        assertTrue(life.fontScaleChanged)
        assertEquals(Phase.NAVIGATING, life.phase)
        assertTrue(life.target(token, attached = true))
        assertTrue(life.notificationStop(token))
        life.closed()
        assertTrue(life.fontScaleChanged)
        assertTrue(life.start(300))
        assertNull(life.fontScaleBaseline)
        assertFalse(life.fontScaleChanged)
    }

    @Test fun absentRootTitleOrMismatchedWindowSuspendOutputsUntilFreshScan() {
        launch()
        for (screen in listOf(
            SettingsProbe.classifyRoot(null, "self", false, null),
            SettingsProbe.classifyRoot("com.android.settings", "self", true, " "),
            SettingsProbe.classifyRoot("com.android.settings", "self", false, "Font size"),
        )) {
            assertTrue(life.identify(Screen.FONT, 10))
            assertTrue(life.target(life.generation, true))
            val before = invalidations
            assertFalse(life.identify(screen, 20))
            assertEquals(before + 1, invalidations)
            assertFalse(life.target(life.generation, true))
            assertEquals(Phase.RECOVERING, life.phase)
        }
    }

    @Test fun unknownEventsCannotExtendTheDeadlineOrOverrideSafety() {
        launch()
        life.identify(Screen.UNKNOWN, 100)
        life.identify(Screen.UNKNOWN, 1099)
        assertNull(life.failure(1099, true, true, true, true))
        assertNotNull(life.failure(1100, true, true, true, true))
        assertNotNull(life.failure(200, false, true, true, true))
        assertNotNull(life.failure(200, true, false, true, true))
        assertNotNull(life.failure(200, true, true, false, true))
        assertNotNull(life.failure(200, true, true, true, false))
        assertFalse(life.identify(SettingsProbe.classifyRoot("other", "self", true, null), 300))
        assertEquals(Phase.STOPPING, life.phase)
    }

    @Test fun coveredFocusedAppCannotWin() {
        assertEquals(Selection.UNKNOWN, selectWindow(listOf(app, modal)))
        assertEquals(Selection.UNKNOWN, selectWindow(listOf(app, modal.copy(system = false, application = true))))
        assertEquals(Selection.SYSTEM, selectWindow(listOf(app.copy(active = false), modal.copy(active = true))))
        assertEquals(Selection.APPLICATION, selectWindow(listOf(app, modal.copy(overlapsContent = false))))
        val overlay = modal.copy(system = false, ownOutline = true)
        assertEquals(Selection.APPLICATION, selectWindow(listOf(overlay, app)))
        assertEquals(Selection.UNKNOWN, selectWindow(listOf(overlay.copy(active = true), app.copy(active = false))))
        assertEquals(Selection.UNKNOWN, selectWindow(listOf(app, overlay.copy(ownOutline = false))))
        assertEquals(Selection.UNKNOWN, selectWindow(listOf(app, app)))
    }

    @Test fun floatingShortcutIsNotAShadeOrDialog() {
        val content = ScreenBox(0, 20, 600, 900)
        val small = ScreenBox(540, 600, 600, 660)
        val shortcut = modal.copy(edgeShortcut = edgeShortcut(content, small))
        assertEquals(Selection.APPLICATION, selectWindow(listOf(shortcut, app)))
        assertFalse(edgeShortcut(content, small.copy(left = 400)))
        assertFalse(edgeShortcut(content, ScreenBox(200, 100, 600, 500)))
        assertEquals(Selection.UNKNOWN, selectWindow(listOf(shortcut, app.copy(focused = false))))
        assertEquals(Selection.SYSTEM, selectWindow(listOf(shortcut.copy(focused = true), app)))
    }

    @Test fun systemControlsPauseUntilNotificationStop() {
        launch()
        val token = life.generation
        life.identify(Screen.SYSTEM, 50)
        assertEquals(Phase.PAUSED_FOR_SYSTEM_UI, life.phase)
        assertFalse(life.identify(Screen.FONT, 60))
        assertTrue(life.notificationStop(token))
        assertFalse(life.notificationStop(token))
        life.closed()
        launch()
        assertFalse(life.notificationStop(token))
        assertTrue(life.identify(Screen.FONT, 80))
        assertFalse(life.target(token, true))
        assertEquals(Phase.NAVIGATING, life.phase)
    }

    @Test fun stopDuringRecoveryIsFinalAndIdempotent() {
        launch()
        life.identify(Screen.UNKNOWN, 20)
        val before = invalidations
        repeat(2) { life.stop() }
        assertEquals(before + 1, invalidations)
        assertFalse(life.start(100))
        assertFalse(life.identify(Screen.FONT, 120))
        life.closed()
        assertEquals(Phase.IDLE, life.phase)
    }

    @Test fun cancelFreezesFramesAndReleaseSerializesReaders() {
        val first = checkNotNull(RecorderLease.acquire())
        assertTrue(first.accept(320))
        assertEquals(320L, first.cancel())
        assertFalse(first.accept(320))
        assertNull(RecorderLease.acquire())
        first.released()
        val second = checkNotNull(RecorderLease.acquire())
        first.released()
        assertNull(RecorderLease.acquire())
        assertTrue(second.accept(160))
        assertFalse(second.accept(-3))
        assertFalse(second.accept(0))
        assertEquals(480L, first.frames + second.cancel())
        second.released()
        // Initialization failure releases ownership even without starting a read loop.
        checkNotNull(RecorderLease.acquire()).released()
        assertFalse(RecorderLease.busy)
    }
}

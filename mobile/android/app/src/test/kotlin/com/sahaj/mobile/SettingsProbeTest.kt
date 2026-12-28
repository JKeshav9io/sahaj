package com.sahaj.mobile

import com.sahaj.mobile.assistance.Reason
import com.sahaj.mobile.assistance.ScreenNode
import com.sahaj.mobile.assistance.ScreenSnapshot
import com.sahaj.mobile.assistance.ScreenWindow
import com.sahaj.mobile.assistance.Semantics
import com.sahaj.mobile.assistance.Target
import org.junit.Assert.*
import org.junit.Test

class SettingsProbeTest {
    @Test fun settlingPreservesOnlyAnIdenticalRecentAttachedOutline() {
        val box = ScreenBox(0, 0, 100, 100)
        val window = ScreenWindow(true, Selection.APPLICATION, true, Screen.FONT, 1, 0, box, box, null, 1f, 360)
        val node = ScreenNode(-1, Semantics(), true, box, false)
        fun sample(w: ScreenWindow = window, n: ScreenNode = node) =
            ScreenSnapshot(w, 400, 1, 1, false, listOf(n))
        val previous = Target(ScreenSnapshot(window, 200, 1, 1, true, listOf(node)), 0)
        fun keep(reason: Reason = Reason.SETTLING, fresh: ScreenSnapshot = sample(), now: Long = 400,
                 attached: Boolean = true) =
            SettingsProbe.mayKeepAttached(reason, previous, fresh, box, now, attached)

        assertTrue(keep())
        assertFalse(keep(attached = false))
        assertFalse(keep(now = 701))
        for (reason in listOf(Reason.STALE, Reason.OCCLUDED, Reason.BOUNDS, Reason.HIDDEN, Reason.RESTRICTED)) {
            assertFalse(keep(reason))
        }
        assertFalse(keep(fresh = sample(window.copy(surface = Screen.DISPLAY))))
        assertFalse(keep(fresh = sample(window.copy(focused = false))))
        assertFalse(keep(fresh = sample(n = node.copy(enabled = false))))
        assertFalse(keep(fresh = sample(n = node.copy(box = ScreenBox(1, 0, 100, 100)))))
    }

    @Test fun recoveryDiagnosticsContainOnlyReasonsAndCounts() {
        val app = WindowFacts(413, true, true, true, false, false, true)
        val cover = WindowFacts(426, false, false, false, true, false, true)
        fun code(vararg facts: WindowFacts): String =
            SettingsProbe.windowDiagnostic(selectWindow(facts.toList()), facts.toList(), false)
        assertEquals("window=OBSTRUCTED count=2 systemOverlap=1 edge=0 other=0", code(app, cover))
        assertTrue(code(app, cover.copy(focused = true)).startsWith("window=SYSTEM_UI "))
        assertTrue(code(app, app).startsWith("window=NO_UNIQUE_ACTIVE "))
        assertTrue(code(app, cover.copy(system = false, focused = true)).startsWith("window=OTHER_FOCUSED "))
        assertEquals("RECOVERY_EXPIRED", stopCode("Window recovery expired."))
        assertEquals("OTHER", stopCode("untrusted\ninput"))
    }

    @Test fun pixelTitlesAreRecognizedOnlyAsCompleteNames() {
        assertEquals(Screen.DISPLAY, SettingsProbe.classifyTitle("Display & touch"))
        for (title in listOf("Display size & text", "Display size and text", "Font size")) {
            assertEquals(Screen.FONT, SettingsProbe.classifyTitle(title))
        }
        assertEquals(Screen.UNSUPPORTED, SettingsProbe.classifyTitle("Display size & text passwords"))
        assertEquals(Screen.UNSUPPORTED, SettingsProbe.classifyTitle("Settings"))
        assertEquals(Screen.UNKNOWN, SettingsProbe.classifyTitle(null))
    }

    @Test fun idAloneDoesNotIdentifyARange() {
        val display = SettingsProbe.labelKind(null, "Display size", null)
        val font = SettingsProbe.labelKind(null, null, "Font size, 100%")
        val id = SettingsProbe.labelKind("com.android.settings:id/font_size_seekbar", null, null)
        val bounds = ScreenBox(0, 0, 20, 20)
        fun resolve(vararg labels: Int) = FontTarget.resolve(Control(children = labels.map {
            Control(range = true, labels = it, box = bounds)
        }), false).box
        assertEquals(bounds, resolve(display, font))
        assertNull(resolve(id, display))
        assertNull(resolve(font, font))
        assertNull(resolve(display or font))
    }
}

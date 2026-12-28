package com.sahaj.mobile

import org.junit.Assert.*
import org.junit.Test

class SettingsProbeTest {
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

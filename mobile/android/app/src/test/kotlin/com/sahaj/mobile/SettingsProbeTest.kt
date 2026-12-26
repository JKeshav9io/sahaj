package com.sahaj.mobile

import org.junit.Assert.*
import org.junit.Test

class SettingsProbeTest {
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

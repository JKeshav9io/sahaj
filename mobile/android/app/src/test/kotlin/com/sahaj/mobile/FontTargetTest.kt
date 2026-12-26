package com.sahaj.mobile

import org.junit.Assert.*
import org.junit.Test

class FontTargetTest {
    private val bounds = ScreenBox(12, 20, 80, 40)
    private val otherBounds = ScreenBox(12, 50, 80, 70)
    private fun group(vararg nodes: Control) = Control(children = nodes.toList())

    private fun preference(
        title: String = "font size",
        name: String = title,
        box: ScreenBox? = bounds,
        decrease: Boolean = true,
        increase: Boolean = true,
        extra: List<Control> = emptyList(),
    ): Control {
        val prefix = "com.android.settings:id/"
        fun button(id: String, description: String, enabled: Boolean) =
            Control(FontTarget.part(prefix + id, "", description), enabled = enabled)
        return group(
            Control(FontTarget.part("android:id/title", title, "")),
            Control(FontTarget.part(prefix + "slider_frame", "", ""), box, children = listOf(
                button("icon_start_frame", "decrease $name", decrease),
                button("icon_end_frame", "increase $name", increase),
            ) + extra),
        )
    }

    @Test fun pixelHierarchyUsesAssociatedFrameWithSharedIds() {
        val display = preference("display size", box = otherBounds)
        val result = FontTarget.resolve(group(display, preference()), false)
        assertEquals("semantic-container", result.method)
        assertEquals(bounds, result.box)
        assertNull(FontTarget.resolve(group(display), false).box)
    }

    @Test fun eitherEndpointMayBeDisabled() {
        assertEquals(bounds, FontTarget.resolve(preference(decrease = false), false).box)
        assertEquals(bounds, FontTarget.resolve(preference(increase = false), false).box)
        assertNull(FontTarget.resolve(preference(increase = false, decrease = false), false).box)
    }

    @Test fun conflictingMissingAndDuplicateLabelsFailClosed() {
        for (tree in listOf(
            preference(name = "display size"), preference(title = "", name = "font size"),
            preference(name = ""), group(preference(), preference()),
            preference(extra = listOf(Control(Part.PLUS))),
            group(Control(Part.FONT_TITLE), group(Control(Part.FRAME, bounds))),
        )) assertNull(FontTarget.resolve(tree, false).box)
    }

    @Test fun missingBoundsAndTruncatedTreesAreRejected() {
        assertNull(FontTarget.resolve(preference(box = null), false).box)
        assertNull(FontTarget.resolve(preference(box = ScreenBox(5, 4, 5, 8)), false).box)
        assertNull(FontTarget.resolve(preference(), true).box)
    }

    @Test fun validRangeTakesPriorityOverContainer() {
        val range = Control(box = otherBounds, range = true,
            labels = SettingsProbe.labelKind(null, "Font size", null))
        assertEquals(otherBounds, FontTarget.resolve(group(range), false).box)
        val result = FontTarget.resolve(preference(extra = listOf(range)), false)
        assertEquals("range", result.method)
        assertEquals(otherBounds, result.box)
        assertNull(FontTarget.resolve(group(range, preference()), false).box)
    }

    // Relevant paths from the two live Pixel scans. The list also contains Display size.
    // Keep inert siblings to reproduce the observed row/slider child counts.
    @Test fun pixelCompactRowRequiresFreshExpandedScanBeforeHighlight() {
        val title = Control(Part.FONT_TITLE, labels = 1)
        val minus = Control(Part.MINUS, children = listOf(Control()))
        val plus = Control(Part.PLUS, children = listOf(Control()))
        val display = preference("display size", box = otherBounds)
        val compactRow = group(title, Control(), Control(Part.MINUS), Control(), Control(Part.PLUS))
        val compactDisplay = group(Control(Part.OTHER_TITLE, labels = 2), Control(),
            Control(Part.OTHER_BUTTON), Control(), Control(Part.OTHER_BUTTON))
        val compact = FontTarget.resolve(group(compactRow, compactDisplay), false)
        assertTrue(compact.needsLayoutNodes)
        assertNull(compact.box)
        assertEquals("none", compact.method)

        val slider = Control(Part.FRAME, bounds, children = listOf(minus, Control(), plus))
        val relative = group(title, Control(), slider)
        val expanded = group(group(relative), display)
        val result = FontTarget.resolve(expanded, false)
        assertEquals("semantic-container", result.method)
        assertEquals(bounds, result.box)
        assertFalse(result.needsLayoutNodes)
        assertNull(FontTarget.resolve(expanded, true).box)
        // A layout shared with the other preference cannot supply the association.
        val mixed = group(title, slider, Control(Part.OTHER_TITLE, labels = 2))
        assertNull(FontTarget.resolve(mixed, false).box)
    }

    @Test fun completeSemanticsWithoutFrameRequestsLayoutMetadataOnly() {
        val title = Control(Part.FONT_TITLE)
        val minus = Control(Part.MINUS, bounds)
        val plus = Control(Part.PLUS, otherBounds)
        val compact = group(title, minus, plus)
        val result = FontTarget.resolve(compact, false)
        assertTrue(result.needsLayoutNodes)
        assertNull(result.box)
        assertFalse(FontTarget.resolve(compact, true).needsLayoutNodes)
        assertFalse(FontTarget.resolve(group(title, minus), false).needsLayoutNodes)
        assertFalse(FontTarget.resolve(group(compact, plus), false).needsLayoutNodes)
        assertFalse(FontTarget.resolve(preference(box = null), false).needsLayoutNodes)
        assertFalse(FontTarget.resolve(preference(), false).needsLayoutNodes)
    }

    @Test fun scaleSurvivesRelayoutAndRestoration() {
        val check = FontScaleCheck()
        check.observe(Float.NaN)
        assertNull(check.baseline)
        check.observe(1.15f)
        // A density/display-size change delivers the same fontScale.
        check.observe(1.15f)
        assertFalse(check.changed)
        check.observe(1.3f)
        check.observe(1.15f)
        assertTrue(check.changed)
        assertEquals(1.15f, check.baseline)
    }
}

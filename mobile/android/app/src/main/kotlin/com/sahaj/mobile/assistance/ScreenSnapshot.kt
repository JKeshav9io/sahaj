package com.sahaj.mobile.assistance

import com.sahaj.mobile.Part
import com.sahaj.mobile.Screen
import com.sahaj.mobile.ScreenBox
import com.sahaj.mobile.Selection
import java.util.Collections

// Local, classified inputs. No native objects, raw package names, text, IDs or projections.
internal data class ScreenWindow(
    val authorized: Boolean,
    val selection: Selection,
    val focused: Boolean,
    val surface: Screen,
    val windowId: Int,
    val displayId: Int,
    val bounds: ScreenBox,
    val content: ScreenBox,
    val shortcut: ScreenBox?,
    val fontScale: Float,
    val densityDpi: Int,
)

internal data class Semantics(
    val part: Part = Part.NONE,
    val labels: Int = 0,
    val range: Boolean = false,
    val clickable: Boolean = false,
    val scrollable: Boolean = false,
    val selected: Boolean = false,
)

internal data class ScreenNode(
    val parent: Int,
    val semantics: Semantics,
    val enabled: Boolean,
    val box: ScreenBox,
    val clipped: Boolean,
)

internal enum class Reason {
    INACTIVE, WINDOW, SURFACE, MISSING_ROOT, RESTRICTED, HIDDEN, BOUNDS, LIMIT, MISSING_CHILD,
    INVALID_RANGE, UNSAFE_LABEL, UNAVAILABLE, STALE, SETTLING, MISSING, NEEDS_LAYOUT, AMBIGUOUS,
    DISABLED, OCCLUDED, RESOLVED,
}

// Only complete, eligible traversals become snapshots. A node's index belongs to this instance only.
internal class ScreenSnapshot(
    val window: ScreenWindow,
    val observedAt: Long,
    val semanticRevision: Long,
    val geometryRevision: Long,
    val stable: Boolean,
    nodes: List<ScreenNode>,
) {
    val nodes: List<ScreenNode> = Collections.unmodifiableList(ArrayList(nodes))
}

internal data class Observation(val snapshot: ScreenSnapshot?, val rejection: Reason?, val visited: Int)

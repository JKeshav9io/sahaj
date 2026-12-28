package com.sahaj.mobile.assistance

import com.sahaj.mobile.Screen
import com.sahaj.mobile.ScreenBox
import com.sahaj.mobile.Selection
import com.sahaj.mobile.edgeShortcut

internal fun ScreenBox.intersection(other: ScreenBox): ScreenBox? = ScreenBox(
    maxOf(left, other.left), maxOf(top, other.top), minOf(right, other.right), minOf(bottom, other.bottom),
).takeIf { it.valid }

internal data class NodeMetadata(
    val owned: Boolean,
    val restricted: Boolean,
    val visible: Boolean,
    val enabled: Boolean,
    val bounds: ScreenBox,
    val children: Int,
)

internal object SafetyPolicy {
    fun reject(window: ScreenWindow): Reason? = with(window) {
        when {
            !authorized -> Reason.INACTIVE
            selection != Selection.APPLICATION || !focused || windowId < 0 || displayId < 0 -> Reason.WINDOW
            surface != Screen.FONT -> Reason.SURFACE
            !bounds.valid || !content.valid || bounds.intersection(content) != content -> Reason.BOUNDS
            shortcut != null && !edgeShortcut(content, shortcut) -> Reason.WINDOW
            !fontScale.isFinite() || fontScale <= 0 || densityDpi <= 0 -> Reason.UNAVAILABLE
            else -> null
        }
    }

    fun reject(meta: NodeMetadata): Reason? = when {
        !meta.owned || meta.restricted -> Reason.RESTRICTED
        meta.children < 0 -> Reason.MISSING_CHILD
        !meta.visible -> Reason.HIDDEN
        else -> null
    }
}

package com.sahaj.mobile.assistance.adapters

import android.graphics.Rect
import android.os.Build
import android.view.accessibility.AccessibilityNodeInfo
import com.sahaj.mobile.FontTarget
import com.sahaj.mobile.ScreenBox
import com.sahaj.mobile.SettingsProbe
import com.sahaj.mobile.assistance.NodeAccess
import com.sahaj.mobile.assistance.NodeMetadata
import com.sahaj.mobile.assistance.ScreenWindow
import com.sahaj.mobile.assistance.Semantics

internal object SettingsNodes : NodeAccess<AccessibilityNodeInfo> {
    override fun metadata(node: AccessibilityNodeInfo, window: ScreenWindow): NodeMetadata {
        val rect = Rect().also(node::getBoundsInScreen)
        val owned = node.windowId == window.windowId && node.packageName?.toString() == "com.android.settings"
        val restricted = node.isPassword || node.isEditable ||
            (Build.VERSION.SDK_INT >= 34 && node.isAccessibilityDataSensitive)
        val visible = node.isVisibleToUser
        return NodeMetadata(
            owned = owned,
            restricted = restricted,
            visible = visible,
            enabled = node.isEnabled,
            bounds = ScreenBox(rect.left, rect.top, rect.right, rect.bottom),
            children = node.childCount,
        )
    }

    override fun child(node: AccessibilityNodeInfo, index: Int): AccessibilityNodeInfo? = node.getChild(index)

    override fun semantics(node: AccessibilityNodeInfo): Semantics? {
        val range = node.rangeInfo
        if (range != null && (!range.min.isFinite() || !range.max.isFinite() || !range.current.isFinite() ||
                range.max <= range.min || range.current !in range.min..range.max)) return null
        val id = node.viewIdResourceName
        val title = id == "android:id/title"
        val endpoint = id == "com.android.settings:id/icon_start_frame" || id == "com.android.settings:id/icon_end_frame"
        val text = if (title || range != null) node.text else null
        val description = if (title || endpoint || range != null) node.contentDescription else null
        return Semantics(
            part = FontTarget.part(id, SettingsProbe.normalize(text), SettingsProbe.normalize(description)),
            labels = SettingsProbe.labelKind(id, text, description),
            range = range != null,
            clickable = node.isClickable,
            scrollable = node.isScrollable,
            selected = node.isSelected,
        )
    }

    @Suppress("DEPRECATION")
    override fun linkedLabels(node: AccessibilityNodeInfo): List<AccessibilityNodeInfo> =
        if (Build.VERSION.SDK_INT >= 36) node.labeledByList else listOfNotNull(node.labeledBy)

    @Suppress("DEPRECATION")
    override fun release(node: AccessibilityNodeInfo) {
        if (Build.VERSION.SDK_INT < 33) node.recycle()
    }
}

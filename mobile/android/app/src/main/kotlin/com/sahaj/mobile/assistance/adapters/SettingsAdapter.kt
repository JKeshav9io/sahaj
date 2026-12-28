package com.sahaj.mobile.assistance.adapters

import com.sahaj.mobile.Control
import com.sahaj.mobile.FontTarget
import com.sahaj.mobile.Part
import com.sahaj.mobile.Screen
import com.sahaj.mobile.assistance.Match
import com.sahaj.mobile.assistance.Reason
import com.sahaj.mobile.assistance.ScreenSnapshot
import com.sahaj.mobile.assistance.intersection

internal object SettingsAdapter {
    // Keep the existing range-first association rules. Never infer a slider from endpoint positions.
    fun fontSize(snapshot: ScreenSnapshot): Match {
        if (snapshot.window.surface != Screen.FONT) return Match.Rejected(Reason.SURFACE)
        val nodes = snapshot.nodes
        val children = Array(nodes.size) { mutableListOf<Control>() }
        val controls = nodes.mapIndexed { index, node ->
            val facts = node.semantics
            if (facts.part == Part.FONT_TITLE && !node.enabled) return Match.Rejected(Reason.DISABLED)
            if (node.clipped && (facts.part == Part.FONT_TITLE || facts.part == Part.MINUS || facts.part == Part.PLUS)) {
                return Match.Rejected(Reason.BOUNDS)
            }
            Control(facts.part, node.box, facts.range, facts.labels, children[index], node.enabled).also {
                if (node.parent >= 0) children[node.parent].add(it)
            }
        }
        val result = FontTarget.resolve(controls.first(), incomplete = false)
        if (result.needsLayoutNodes) return Match.Rejected(Reason.NEEDS_LAYOUT)
        val box = result.box ?: return Match.Rejected(Reason.MISSING)
        val index = controls.indices.singleOrNull {
            val control = controls[it]
            control.box == box && (if (result.method == "range") control.range else control.part == Part.FRAME)
        } ?: return Match.Rejected(Reason.AMBIGUOUS)
        if (result.method == "range") {
            // An explicit range label must agree with its nearest labelled preference.
            var parent = nodes[index].parent
            while (parent >= 0) {
                val row = children[parent]
                if (row.any { it.part == Part.OTHER_TITLE }) return Match.Rejected(Reason.AMBIGUOUS)
                if (row.any { it.part == Part.FONT_TITLE }) break
                parent = nodes[parent].parent
            }
        } else {
            for (child in children[index]) {
                if (child.part != Part.MINUS && child.part != Part.PLUS) continue
                val endpoint = child.box ?: return Match.Rejected(Reason.BOUNDS)
                if (box.intersection(endpoint) != endpoint) return Match.Rejected(Reason.BOUNDS)
            }
        }
        return Match.Candidate(index)
    }
}

package com.sahaj.mobile.assistance

import com.sahaj.mobile.ScreenBox

internal sealed interface Match {
    data class Candidate(val index: Int) : Match
    data class Rejected(val reason: Reason) : Match
}

internal class Target(val snapshot: ScreenSnapshot, val index: Int) {
    val box: ScreenBox get() = snapshot.nodes[index].box
}

internal data class Resolution(val reason: Reason, val target: Target? = null)

internal class TargetResolver(private val observer: ScreenObserver<*>) {
    // Re-resolve from this scan, never from a previous node index or matching coordinates.
    fun resolve(snapshot: ScreenSnapshot, match: (ScreenSnapshot) -> Match): Resolution {
        if (!observer.isCurrent(snapshot)) return Resolution(Reason.STALE)
        val candidate = when (val result = match(snapshot)) {
            is Match.Rejected -> return Resolution(result.reason)
            is Match.Candidate -> result.index
        }
        val nodes = snapshot.nodes
        if (candidate !in 1..nodes.lastIndex) return Resolution(Reason.MISSING)
        val control = nodes[candidate]
        if (control.clipped || control.box.intersection(snapshot.window.content) != control.box) {
            return Resolution(Reason.BOUNDS)
        }
        if (snapshot.window.shortcut?.intersection(control.box) != null) return Resolution(Reason.OCCLUDED)

        // Protect every edge on the path. Siblings can obscure an otherwise valid leaf.
        var index = candidate
        while (index >= 0) {
            val node = nodes[index]
            if (!node.enabled) return Resolution(Reason.DISABLED)
            if (node.box.intersection(control.box) != control.box) return Resolution(Reason.BOUNDS)
            if (nodes.any { it !== node && it.parent == node.parent && it.box.intersection(node.box) != null }) {
                return Resolution(Reason.OCCLUDED)
            }
            index = node.parent
        }
        if (!observer.isCurrent(snapshot)) return Resolution(Reason.STALE)
        if (!snapshot.stable) return Resolution(Reason.SETTLING)
        return Resolution(Reason.RESOLVED, Target(snapshot, candidate))
    }
}

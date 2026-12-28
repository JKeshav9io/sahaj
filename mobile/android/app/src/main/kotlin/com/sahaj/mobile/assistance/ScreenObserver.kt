package com.sahaj.mobile.assistance

// The caller owns the root. Every acquired child and label is released within the walk.
internal interface NodeAccess<N : Any> {
    fun metadata(node: N, window: ScreenWindow): NodeMetadata
    fun child(node: N, index: Int): N?
    fun semantics(node: N): Semantics?
    fun linkedLabels(node: N): List<N>
    fun release(node: N)
}

internal class ScreenObserver<N : Any>(private val access: NodeAccess<N>, private val clock: () -> Long) {
    private class Frame<N>(val node: N, val nodeIndex: Int, val count: Int, var next: Int = 0)

    private var current: ScreenSnapshot? = null
    private var lastSnapshot: ScreenSnapshot? = null
    private var semanticRevision = 0L
    private var geometryRevision = 0L
    private var unchangedSince = 0L

    fun invalidate(keepStability: Boolean = false) {
        current = null
        if (!keepStability) lastSnapshot = null
    }

    fun isCurrent(snapshot: ScreenSnapshot): Boolean =
        current === snapshot && clock() - snapshot.observedAt in 0..MAX_GAP_MS

    fun observe(window: ScreenWindow, root: N?, revalidate: () -> Boolean): Observation {
        val previous = lastSnapshot
        invalidate(keepStability = true)
        var visited = 0
        fun reject(reason: Reason): Observation {
            // A failed post-check cannot authorize this walk. A retry can still
            // compare its own complete result with recent successful history.
            if (reason != Reason.STALE) lastSnapshot = null
            return Observation(null, reason, visited)
        }
        SafetyPolicy.reject(window)?.let { return reject(it) }
        if (root == null) return reject(Reason.MISSING_ROOT)

        val nodes = ArrayList<ScreenNode>()
        val stack = ArrayList<Frame<N>>()
        val started = clock()
        fun enter(node: N, parent: Int): Reason? {
            visited++
            val meta = access.metadata(node, window)
            // Only a safe hidden descendant prunes its own branch. No frame is pushed,
            // so the child is released by the caller and the next sibling is still checked.
            val rejection = SafetyPolicy.reject(meta)
            if (rejection == Reason.HIDDEN && parent >= 0) return null
            if (rejection != null) return rejection
            val box = meta.bounds.intersection(window.bounds) ?: return Reason.BOUNDS
            var facts = access.semantics(node) ?: return Reason.INVALID_RANGE
            if (facts.range) {
                val labels = access.linkedLabels(node)
                try {
                    if (labels.size > 1) return Reason.UNSAFE_LABEL
                    for (label in labels) {
                        if (visited >= MAX_NODES) return Reason.LIMIT
                        visited++
                        val link = access.metadata(label, window)
                        if (SafetyPolicy.reject(link) != null || !link.enabled ||
                            link.bounds.intersection(window.bounds) != link.bounds) return Reason.UNSAFE_LABEL
                        val linked = access.semantics(label) ?: return Reason.UNSAFE_LABEL
                        if (linked.range || linked.labels !in 1..2) return Reason.UNSAFE_LABEL
                        facts = facts.copy(labels = facts.labels or linked.labels)
                    }
                } finally {
                    labels.forEach(access::release)
                }
            }
            nodes.add(ScreenNode(parent, facts, meta.enabled, box, meta.bounds != box))
            stack.add(Frame(node, nodes.lastIndex, meta.children))
            return null
        }

        try {
            enter(root, -1)?.let { return reject(it) }
            while (stack.isNotEmpty()) {
                val top = stack.last()
                if (top.next == top.count) {
                    stack.removeAt(stack.lastIndex)
                    if (stack.isNotEmpty()) access.release(top.node)
                    continue
                }
                if (visited >= MAX_NODES || stack.size > MAX_DEPTH) return reject(Reason.LIMIT)
                val child = access.child(top.node, top.next++) ?: return reject(Reason.MISSING_CHILD)
                val size = stack.size
                try {
                    enter(child, top.nodeIndex)?.let { return reject(it) }
                } finally {
                    if (stack.size == size) access.release(child)
                }
            }
            if (!revalidate()) return reject(Reason.STALE)
        } catch (_: RuntimeException) {
            return reject(Reason.UNAVAILABLE)
        } finally {
            for (index in stack.lastIndex downTo 1) access.release(stack[index].node)
        }
        val now = clock()
        if (now - started !in 0..MAX_GAP_MS) return reject(Reason.STALE)
        val fresh = previous != null && now - previous.observedAt in 0..MAX_GAP_MS
        val sameIdentity = fresh && previous.window.windowId == window.windowId &&
            previous.window.displayId == window.displayId && previous.window.surface == window.surface
        val sameStructure = sameIdentity && previous.nodes.size == nodes.size &&
            nodes.indices.all { i ->
                val old = previous.nodes[i]
                val new = nodes[i]
                old.parent == new.parent && old.semantics == new.semantics && old.enabled == new.enabled
            }
        val sameMeaning = sameStructure && previous.window.fontScale == window.fontScale
        val sameGeometry = sameIdentity && previous.window.bounds == window.bounds &&
            previous.window.content == window.content && previous.window.shortcut == window.shortcut &&
            previous.window.densityDpi == window.densityDpi && previous.nodes.size == nodes.size &&
            nodes.indices.all { i -> previous.nodes[i].box == nodes[i].box && previous.nodes[i].clipped == nodes[i].clipped }
        if (!sameMeaning) semanticRevision++
        if (!sameGeometry) geometryRevision++
        if (!sameMeaning || !sameGeometry) unchangedSince = now
        val snapshot = ScreenSnapshot(window, now, semanticRevision, geometryRevision,
            started - unchangedSince >= STABILITY_MS, nodes)
        lastSnapshot = snapshot
        current = snapshot
        return Observation(snapshot, null, visited)
    }

    private companion object {
        const val MAX_NODES = 200
        const val MAX_DEPTH = 24
        const val STABILITY_MS = 200L
        const val MAX_GAP_MS = 500L
    }
}

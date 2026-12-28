package com.sahaj.mobile.assistance

import com.sahaj.mobile.Part
import com.sahaj.mobile.Screen
import com.sahaj.mobile.ScreenBox
import com.sahaj.mobile.Selection
import com.sahaj.mobile.assistance.adapters.SettingsAdapter
import com.sahaj.mobile.assistance.adapters.SettingsShadow
import org.junit.Assert.*
import org.junit.Test

class ScreenObserverTest {
    @Test fun shadowDropsPendingAuthorityOnBurstRecoveryAndSessionReset() {
        val shadow = SettingsShadow(access) { now }
        val tree = root(node(slider, range))
        fun checkScan() = shadow.compare(window, tree, slider) { true }
        checkScan()
        now = 50
        shadow.contentChanged()
        checkScan()
        assertEquals(1, tree.reads)
        now = 250
        checkScan()
        now = 500
        checkScan()
        shadow.invalidate() // MISSING_ROOT during navigation
        now = 750
        checkScan()
        assertEquals("shadow samples=4 settling=3 targetMatches=1 differences=0", shadow.reset())
        now = 1000
        checkScan()
        assertEquals("shadow samples=1 settling=1 targetMatches=0 differences=0", shadow.reset())
        assertNull(shadow.reset())
    }

    @Test fun staleOrFailedPostScanValidationNeverCountsAsParity() {
        val tree = root(node(slider, range))
        val shadow = SettingsShadow(access) { now }
        shadow.compare(window, tree, slider) { true }
        now = 250
        assertEquals("shadow diff=UNVERIFIED reason=STALE nodes=2",
            shadow.compare(window, tree, slider) { false })
        now = 500
        assertEquals("shadow diff=UNVERIFIED reason=UNAVAILABLE nodes=2",
            shadow.compare(window, tree, slider) { error("private") })
        now = 750
        shadow.compare(window, tree, slider) { true }
        assertEquals("shadow samples=4 settling=2 targetMatches=0 differences=2", shadow.reset())
        shadow.unavailable()
        assertEquals("shadow samples=0 settling=0 targetMatches=0 differences=1", shadow.reset())
    }

    @Test fun snapshotListCannotBeMutatedAfterCapture() {
        val tree = root(node(slider, range))
        val screen = snapshot(tree)
        assertThrows(UnsupportedOperationException::class.java) {
            (screen.nodes as MutableList<ScreenNode>).clear()
        }
        assertEquals(2, screen.nodes.size)
    }

    private val bounds = ScreenBox(0, 0, 400, 800)
    private val slider = ScreenBox(10, 100, 390, 160)
    private val title = ScreenBox(10, 40, 390, 100)
    private val window = ScreenWindow(true, Selection.APPLICATION, true, Screen.FONT, 3, 0,
        bounds, bounds, null, 1f, 360)
    private var now = 0L

    private class Node(
        val meta: NodeMetadata,
        val facts: Semantics?,
        val children: List<Node>,
        val links: List<Node>,
    ) {
        var reads = 0
        var released = 0
        var fail = false
    }

    private fun node(
        box: ScreenBox = bounds,
        facts: Semantics? = Semantics(),
        children: List<Node> = emptyList(),
        links: List<Node> = emptyList(),
        visible: Boolean = true,
        owned: Boolean = true,
        restricted: Boolean = false,
        enabled: Boolean = true,
        count: Int = children.size,
    ) = Node(NodeMetadata(owned, restricted, visible, enabled, box, count), facts, children, links)

    private val access = object : NodeAccess<Node> {
        override fun metadata(node: Node, window: ScreenWindow) = node.meta
        override fun child(node: Node, index: Int) = node.children.getOrNull(index)
        override fun semantics(node: Node): Semantics? {
            node.reads++
            if (node.fail) error("untrusted failure detail")
            return node.facts
        }
        override fun linkedLabels(node: Node) = node.links
        override fun release(node: Node) { node.released++ }
    }

    private val observer = ScreenObserver(access) { now }
    private val resolver = TargetResolver(observer)
    private val font = Semantics(Part.FONT_TITLE, labels = 1)
    private val range = Semantics(range = true, labels = 1)
    private fun root(vararg children: Node) = node(children = children.toList())
    private fun snapshot(tree: Node, context: ScreenWindow = window): ScreenSnapshot =
        checkNotNull(observer.observe(context, tree) { true }.snapshot)
    private fun resolve(screen: ScreenSnapshot) = resolver.resolve(screen, SettingsAdapter::fontSize)
    private fun settled(tree: Node, context: ScreenWindow = window): Resolution {
        snapshot(tree, context)
        now += 250
        return resolve(snapshot(tree, context))
    }

    @Test fun gatePrecedesAnySemanticRead() {
        val tree = node()
        for (blocked in listOf(
            window.copy(authorized = false), window.copy(selection = Selection.UNKNOWN),
            window.copy(selection = Selection.SYSTEM), window.copy(focused = false),
            window.copy(surface = Screen.DISPLAY), window.copy(surface = Screen.UNSUPPORTED),
            window.copy(surface = Screen.SELF), window.copy(surface = Screen.UNKNOWN),
            window.copy(displayId = -1), window.copy(windowId = -1),
            window.copy(fontScale = Float.NaN), window.copy(densityDpi = 0),
            window.copy(content = bounds.copy(left = -1)), window.copy(shortcut = slider),
        )) assertNull(observer.observe(blocked, tree) { error("unexpected revalidation") }.snapshot)
        assertEquals(0, tree.reads)
        assertEquals(Reason.MISSING_ROOT, observer.observe(window, null) { true }.rejection)
    }

    @Test fun hiddenCannotMaskHardRejections() {
        for (child in listOf(
            node(restricted = true), node(owned = false),
            node(restricted = true, visible = false), node(owned = false, visible = false),
        )) {
            val result = observer.observe(window, root(node(visible = false), node(slider, range), child)) { true }
            assertNull(result.snapshot)
            assertEquals(Reason.RESTRICTED, result.rejection)
            assertEquals(0, child.reads)
            assertEquals(1, child.released)
        }
    }

    @Test fun hiddenSubtreesAreExcludedBeforeVisibleTargets() {
        val nested = node(slider, range)
        val branch = node(slider, range, children = listOf(nested), visible = false)
        val tree = root(branch, node(title, font, visible = false), node(slider, range))
        val scan = observer.observe(window, tree) { true }
        assertEquals(4, scan.visited)
        assertEquals(2, checkNotNull(scan.snapshot).nodes.size)
        assertEquals(1, branch.released)
        assertEquals(0, nested.released)
        assertEquals(slider, settled(tree).target?.box)
        assertEquals(0, branch.reads + nested.reads)
        assertNull(settled(root(branch)).target)
    }

    @Test fun hiddenLeavesCannotSupplyEvidenceOrBypassRootSafety() {
        val empty = ScreenBox(0, 0, 0, 0)
        val hidden = node(empty, visible = false)
        assertEquals(slider, settled(root(node(slider, range), hidden)).target?.box)
        assertEquals(0, hidden.reads)
        for (other in listOf(node(empty), node(empty, owned = false, visible = false),
            node(empty, restricted = true, visible = false), node(visible = false, count = -1))) {
            assertNull(observer.observe(window, root(node(slider, range), other)) { true }.snapshot)
        }
        assertEquals(Reason.HIDDEN, observer.observe(window, hidden) { true }.rejection)
        assertEquals(Reason.RESTRICTED, observer.observe(window, node(visible = false, restricted = true)) { true }.rejection)
        assertNull(settled(root(node(empty, range, visible = false), node(empty, font, visible = false))).target)
    }

    @Test fun hiddenSiblingsConsumeTheTraversalBudget() {
        val tree = node(children = List(199) { node(visible = false) } + node(slider, range))
        val result = observer.observe(window, tree) { true }
        assertEquals(Reason.LIMIT, result.rejection)
        assertEquals(200, result.visited)
        assertEquals(199, tree.children.sumOf { it.released })
    }

    @Test fun exactTraversalLimitsAndNoPartialUniqueness() {
        val complete = node(children = List(199) { node() })
        assertEquals(200, snapshot(complete).nodes.size)
        val overflow = node(children = listOf(node(slider, range)) + List(198) { node() } + node(slider, range))
        val result = observer.observe(window, overflow) { true }
        assertEquals(Reason.LIMIT, result.rejection)
        assertEquals(200, result.visited)
        assertNull(result.snapshot)
        assertEquals(0, overflow.children.last().reads)
        var chain = node()
        repeat(24) { chain = root(chain) }
        assertEquals(25, snapshot(chain).nodes.size)
        assertEquals(Reason.LIMIT, observer.observe(window, root(chain)) { true }.rejection)
        assertEquals(Reason.MISSING_CHILD, observer.observe(window, node(count = 1)) { true }.rejection)
    }

    @Test fun exceptionRetiresPreviousEvidenceAndReleasesEveryAcquiredChild() {
        val old = checkNotNull(settled(root(node(slider, range))).target)
        val leaf = node().also { it.fail = true }
        val parent = root(leaf)
        val tree = root(parent)
        val failed = observer.observe(window, tree) { true }
        assertEquals(Reason.UNAVAILABLE, failed.rejection)
        assertFalse(failed.toString().contains("untrusted"))
        assertEquals(1, leaf.released)
        assertEquals(1, parent.released)
        assertEquals(0, tree.released)
        assertEquals(Reason.STALE, resolve(old.snapshot).reason)
    }

    @Test fun linkedLabelRequiresIndependentSafetyAndUniqueness() {
        fun linked(vararg labels: Node) = root(node(slider, Semantics(range = true), links = labels.toList()))
        val label = node(title, font)
        assertEquals(slider, settled(linked(label)).target?.box)
        assertEquals(2, label.released)
        for (bad in listOf(node(title, font, restricted = true), node(title, font, owned = false),
            node(title, font, visible = false), node(title, font, enabled = false), node(title.copy(top = -1), font))) {
            assertEquals(Reason.UNSAFE_LABEL, observer.observe(window, linked(bad)) { true }.rejection)
            assertEquals(0, bad.reads)
            assertEquals(1, bad.released)
        }
        val duplicate = node(title, font)
        assertEquals(Reason.UNSAFE_LABEL, observer.observe(window, linked(label, duplicate)) { true }.rejection)
        assertEquals(1, duplicate.released)
        assertNull(settled(linked(node(title, Semantics(Part.OTHER_TITLE, labels = 2)))).target)
        assertEquals(Reason.INVALID_RANGE, observer.observe(window, root(node(slider, null))) { true }.rejection)
    }

    @Test fun freshCompleteSamplesMustSpanTheStabilityWindow() {
        val tree = root(node(slider, range))
        val first = snapshot(tree)
        assertEquals(Reason.SETTLING, resolve(first).reason)
        now = 199
        assertEquals(Reason.SETTLING, resolve(snapshot(tree)).reason)
        now = 200
        val stable = snapshot(tree)
        assertEquals(slider, resolve(stable).target?.box)
        assertEquals(Reason.STALE, resolve(first).reason)
        now = 701
        assertEquals(Reason.STALE, resolve(stable).reason)
        assertEquals(Reason.SETTLING, resolve(snapshot(tree)).reason)
    }

    @Test fun coalescedInvalidationRevokesFreshnessWithoutLosingStability() {
        val tree = root(node(slider, range))
        val old = checkNotNull(settled(tree).target)
        observer.invalidate(keepStability = true)
        assertEquals(Reason.STALE, resolve(old.snapshot).reason)
        now += 250
        val fresh = snapshot(tree)
        assertEquals(Reason.RESOLVED, resolve(fresh).reason)
        assertEquals(old.snapshot.geometryRevision, fresh.geometryRevision)

        observer.invalidate(keepStability = true)
        now += 50
        assertEquals(Reason.SETTLING, resolve(snapshot(tree, window.copy(fontScale = 1.2f))).reason)
    }

    @Test fun interruptedPostCheckCanRetryWithoutResetButSafetyLossRequiresSettling() {
        val tree = root(node(slider, range))
        val old = checkNotNull(settled(tree).target)
        now += 50
        assertEquals(Reason.STALE, observer.observe(window, tree) { false }.rejection)
        assertEquals(Reason.STALE, resolve(old.snapshot).reason)
        assertEquals(Reason.RESOLVED, resolve(snapshot(tree)).reason)
        observer.invalidate()
        assertEquals(Reason.SETTLING, resolve(snapshot(tree)).reason)
    }

    @Test fun transientEligibilityAndStopCannotBeBridgedByATimer() {
        val tree = root(node(slider, range))
        val first = snapshot(tree)
        now = 100
        observer.observe(window.copy(authorized = false), tree) { true }
        now = 300
        assertEquals(Reason.STALE, resolve(first).reason)
        assertEquals(Reason.SETTLING, resolve(snapshot(tree)).reason)
        val ready = checkNotNull(settled(tree).target)
        observer.invalidate()
        assertEquals(Reason.STALE, resolve(ready.snapshot).reason)
        now += 250
        assertEquals(Reason.SETTLING, resolve(snapshot(tree)).reason)
        assertEquals(Reason.STALE, observer.observe(window, tree) { false }.rejection)
        assertEquals(Reason.STALE, observer.observe(window, tree) { now += 501; true }.rejection)
    }

    @Test fun geometryRevisionAndRecycledRowDoNotReuseAuthority() {
        val old = checkNotNull(settled(root(node(slider, range))).target)
        val moved = slider.copy(top = 105)
        val relayout = snapshot(root(node(moved, range)))
        assertEquals(old.snapshot.semanticRevision, relayout.semanticRevision)
        assertNotEquals(old.snapshot.geometryRevision, relayout.geometryRevision)
        assertEquals(Reason.SETTLING, resolve(relayout).reason)
        assertEquals(Reason.STALE, resolve(old.snapshot).reason)
        val recycled = snapshot(root(node(moved, range.copy(labels = 2))))
        assertNotEquals(relayout.semanticRevision, recycled.semanticRevision)
        assertEquals(relayout.geometryRevision, recycled.geometryRevision)
        assertNull(resolve(recycled).target)
        assertNull(resolve(snapshot(root(node(moved, range)))).target)
    }

    @Test fun replacementAndConfigurationChangesNeedFreshEvidence() {
        val tree = root(node(slider, range))
        for (changed in listOf(window.copy(windowId = 4), window.copy(displayId = 1),
            window.copy(fontScale = 1.2f), window.copy(densityDpi = 400))) {
            val prior = checkNotNull(settled(tree).target)
            now += 250
            assertEquals(Reason.SETTLING, resolve(snapshot(tree, changed)).reason)
            assertEquals(Reason.STALE, resolve(prior.snapshot).reason)
        }
    }

    @Test fun duplicateMissingDisabledAndOccludedTargetsAreWithheld() {
        val control = node(slider, range)
        assertNull(settled(root(control, node(title, range))).target)
        assertNull(settled(root(node(title, font))).target)
        assertNull(settled(root(node(slider, range, enabled = false))).target)
        assertEquals(Reason.DISABLED, settled(root(node(children = listOf(control), enabled = false))).reason)
        assertEquals(Reason.OCCLUDED, settled(root(control, node(slider.copy(left = -5)))).reason)
        assertEquals(Reason.OCCLUDED, settled(root(control), window.copy(shortcut = ScreenBox(0, 100, 40, 140))).reason)
        assertEquals(Reason.BOUNDS, settled(root(control), window.copy(content = bounds.copy(top = 120))).reason)
    }

    @Test fun clipAncestorsButNeverClipAControlIntoEligibility() {
        val large = bounds.copy(left = -20)
        assertEquals(slider, settled(root(node(large, children = listOf(node(slider, range))))).target?.box)
        assertEquals(Reason.BOUNDS, settled(root(node(slider.copy(left = -1), range))).reason)
        assertEquals(Reason.BOUNDS, settled(root(node(title, children = listOf(node(slider, range))))).reason)
        assertEquals(Reason.BOUNDS, observer.observe(window, node(bounds.copy(left = 500))) { true }.rejection)
    }

    @Test fun compareIsSilentOnParityAndOnlyReportsClassifiedDifferences() {
        val shadow = SettingsShadow(access) { now }
        val tree = root(node(slider, range))
        assertNull(shadow.compare(window, tree, slider) { true })
        now = 199
        assertNull(shadow.compare(window, tree, slider) { error("should coalesce") })
        assertEquals(1, tree.reads)
        now = 250
        assertNull(shadow.compare(window, tree, slider) { true })
        now = 500
        assertEquals("shadow diff=GEOMETRY reason=RESOLVED nodes=2",
            shadow.compare(window, tree, title) { true })
        now = 750
        assertNull(shadow.compare(window, tree, title) { true })
        now = 1000
        assertEquals("shadow diff=SHARED_ONLY reason=RESOLVED nodes=2",
            shadow.compare(window, tree, null) { true })
        now = 1250
        assertEquals("shadow diff=LEGACY_ONLY reason=RESTRICTED nodes=1",
            shadow.compare(window, node(restricted = true), slider) { true })
        assertEquals("shadow samples=6 settling=1 targetMatches=1 differences=4", shadow.reset())
        assertNull(shadow.reset())
    }

    @Test fun shadowCannotCoalesceOverSafetyLossOrReplacement() {
        val tree = root(node(slider, range))
        val shadow = SettingsShadow(access) { now }
        shadow.compare(window, tree, slider) { true }
        now = 50
        shadow.compare(window.copy(authorized = false), tree, null) { true }
        now = 250
        shadow.compare(window, tree, slider) { true }
        now = 260
        shadow.compare(window, null, null) { true }
        now = 500
        shadow.compare(window, tree, slider) { true }
        now = 550
        shadow.compare(window.copy(windowId = 4), tree, slider) { true }
        assertEquals("shadow samples=6 settling=4 targetMatches=0 differences=0", shadow.reset())
    }

    @Test fun compactTreeNeverAuthorizesEndpointGuessing() {
        val minus = node(ScreenBox(10, 100, 60, 160), Semantics(Part.MINUS))
        val plus = node(ScreenBox(340, 100, 390, 160), Semantics(Part.PLUS))
        val compact = root(node(title, font), minus, plus)
        assertEquals(Reason.NEEDS_LAYOUT, settled(compact).reason)
        val frame = node(slider, Semantics(Part.FRAME), listOf(minus, plus))
        val expanded = root(node(title, font), frame)
        assertEquals(Reason.SETTLING, resolve(snapshot(expanded)).reason)
        assertEquals(slider, settled(expanded).target?.box)
        assertNull(settled(root(node(title, font), frame, frame)).target)
        assertNull(settled(root(node(title, font), frame, node(title, font))).target)
    }

    @Test fun directRangeCannotOverrideAContradictoryPreferenceTitle() {
        val wrongTitle = node(title, Semantics(Part.OTHER_TITLE, labels = 2))
        assertNull(settled(root(wrongTitle, node(slider, range))).target)
        assertNull(settled(root(wrongTitle, root(node(slider, range)))).target)
        assertEquals(slider, settled(root(node(title, font), node(slider, range))).target?.box)
    }

    @Test fun frameMustActuallyContainItsSupportingEndpoints() {
        val minus = node(ScreenBox(10, 100, 60, 160), Semantics(Part.MINUS))
        val plus = node(ScreenBox(340, 170, 390, 230), Semantics(Part.PLUS))
        val frame = node(slider, Semantics(Part.FRAME), listOf(minus, plus))
        assertNull(settled(root(node(title, font), frame)).target)
    }

    @Test fun aShortLossOfLegacyEvidenceMustRestartSettling() {
        val shadow = SettingsShadow(access) { now }
        val tree = root(node(slider, range))
        shadow.compare(window, tree, slider) { true }
        now = 50
        shadow.compare(window, root(node(title, font)), null) { true }
        now = 250
        shadow.compare(window, tree, slider) { true }
        assertEquals("shadow samples=3 settling=2 targetMatches=0 differences=0", shadow.reset())
    }
}

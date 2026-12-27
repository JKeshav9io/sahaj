package com.sahaj.mobile

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

class FeasibilityEvidenceTest {
    private val calculator = FeasibilitySurface.CALCULATOR
    private val competitor = "com.android.calculator2.History"
    private val declared = setOf(calculator.activityClass, competitor)

    private fun ActivityWindowBinding.matches(active: Int): Boolean = revalidate(active) { it == active }

    private fun boundCalculator(): ActivityWindowBinding {
        val binding = ActivityWindowBinding { 0L }
        repeat(2) {
            assertTrue(binding.observe(calculator, calculator.packageName, calculator.activityClass, 7))
            assertTrue(binding.isPending(7))
            assertTrue(binding.matches(7))
        }
        return binding
    }

    @Test fun absentUnmatchedCallbackRevalidatesTheOriginalForegroundWindow() {
        val binding = boundCalculator()
        assertFalse(binding.isBound(99))
        assertFalse(binding.isPending(99))
        assertFalse(binding.observe(calculator, calculator.packageName, "android.view.View", 99))
        var checked = false
        assertTrue(binding.revalidate(7) { id ->
            checked = true
            id == 7
        })
        assertTrue(checked)
        assertFalse(binding.matches(99))
    }

    @Test fun unrelatedEventsPreserveOnlyTheIndependentlyVerifiedForeground() {
        for (sender in listOf(99, -1)) {
            val binding = boundCalculator()
            binding.observe(calculator, "foreign", "other.Panel", sender)
            assertTrue(binding.matches(7))
            assertFalse(binding.hasPending)
        }
    }

    @Test fun missingOccludedOrReplacedForegroundRevokesEvenAfterUnrelatedCallback() {
        // The Android foreground gate supplies null for missing, obscured or ambiguous windows.
        for (foreground in listOf(null, -1, 8)) {
            val binding = boundCalculator()
            binding.observe(calculator, calculator.packageName, "android.view.View", 99)
            assertFalse(binding.revalidate(foreground) { error("Cannot read an unverified window") })
            assertFalse(binding.matches(7))
        }
        val binding = boundCalculator()
        binding.observe(calculator, calculator.packageName, "android.view.View", 99)
        assertFalse(binding.revalidate(7) { false })
        assertFalse(binding.matches(7))
    }

    @Test fun pendingAndRemovedWindowsCannotReviveAfterLiveValidationFails() {
        val binding = boundCalculator()
        binding.observe(calculator, calculator.packageName, calculator.activityClass, 8)
        assertFalse(binding.revalidate(8) { false })
        assertFalse(binding.matches(8))
        assertFalse(binding.matches(7))
        val removed = boundCalculator()
        removed.removed(7)
        removed.observe(calculator, calculator.packageName, "android.view.View", 99)
        assertFalse(removed.matches(7))
    }

    @Test fun sameWindowInternalCallbackRetainsOnlyVerifiedCalculatorIdentity() {
        val binding = boundCalculator()
        for (name in listOf("com.google.android.calculator.Panel", "android.widget.FrameLayout")) {
            assertFalse(binding.observe(calculator, calculator.packageName, name, 7, declared))
            assertTrue(binding.matches(7))
            assertFalse(binding.hasPending)
        }
        binding.clear()
        assertFalse(binding.observe(calculator, calculator.packageName, "android.view.View", 7, declared))
        assertFalse(binding.matches(7))
    }

    @Test fun competingActivityAndUnverifiedIdentitiesRevokeCalculatorBinding() {
        fun rejected(
            name: String? = "com.google.android.calculator.Panel", source: String? = calculator.packageName,
            activities: Set<String>? = declared,
        ) {
            val binding = boundCalculator()
            assertFalse(binding.observe(calculator, source, name, 7, activities))
            assertFalse(binding.matches(7))
            assertFalse(binding.matches(8))
        }
        rejected(name = competitor)
        rejected(name = null)
        rejected(source = "foreign")
        rejected(activities = null)
        rejected(activities = emptySet())
    }

    @Test fun internalCallbackDoesNotExtendPendingLifetimeOrRestoreRemovedEvidence() {
        var now = 0L
        val binding = ActivityWindowBinding { now }
        binding.observe(calculator, calculator.packageName, calculator.activityClass, 7)
        assertTrue(binding.matches(7))
        binding.observe(calculator, calculator.packageName, calculator.activityClass, 8)
        now = 499
        binding.observe(calculator, calculator.packageName, "android.view.View", 7, declared)
        assertTrue(binding.isPending(8))
        now = 500
        assertFalse(binding.isPending(8))
        binding.removed(7)
        assertFalse(binding.matches(7))
        assertFalse(binding.matches(8))
    }

    @Test fun requiresKnownActivityAndMatchingWindow() {
        val target = FeasibilitySurface.WHATSAPP
        val binding = ActivityWindowBinding { 0L }
        assertTrue(binding.observe(target, target.packageName, target.activityClass, 4))
        assertFalse(binding.matches(5))
        assertTrue(binding.matches(4))
        assertFalse(binding.observe(target, target.packageName, "com.whatsapp.HomeActivity", 4))
        assertFalse(binding.matches(4))
        assertFalse(binding.observe(target, "com.google.android.documentsui", target.activityClass, 4))
        assertFalse(binding.observe(target, target.packageName, target.activityClass, -1))
        assertFalse(binding.matches(-1))
        assertFalse(binding.observe(target, target.packageName, "com.whatsapp.documentpicker.DocumentPickerActivity", 4))
        // Restore the conversation after the preceding conflicting activity revoked it.
        assertTrue(binding.observe(target, target.packageName, target.activityClass, 4))
        assertTrue(binding.matches(4))
        val preview = "com.whatsapp.mediacomposer.ui.app.documentpicker.DocumentPreviewActivity"
        assertTrue(binding.observe(target, target.packageName, preview, 6))
        assertTrue(binding.matches(4))
        assertTrue(binding.isPending(6))
        assertFalse(binding.documentPreview)
        assertTrue(binding.matches(6))
        assertFalse(binding.isBound(4))
        assertTrue(binding.documentPreview)
    }

    @Test fun calculatorPromotesPendingWindowWhenTheActiveWindowCatchesUp() {
        val target = FeasibilitySurface.CALCULATOR
        var time = 0L
        val binding = ActivityWindowBinding { time }
        // Synthetic window IDs reproduce the two pairs of matching activity callbacks.
        for (active in listOf(10, 20)) {
            assertTrue(binding.observe(target, target.packageName, target.activityClass, active))
            assertTrue(binding.matches(active))
            assertTrue(binding.observe(target, target.packageName, target.activityClass, active + 1))
            assertTrue(binding.matches(active))
            time += 105
            assertTrue(binding.matches(active))
            time += 135
            assertTrue(binding.matches(active + 1))
            assertFalse(binding.matches(active))
        }
    }

    @Test fun calculatorRequiresLiveMatchAndClearsOnForeignEventsAndStop() {
        val target = FeasibilitySurface.CALCULATOR
        val binding = ActivityWindowBinding { 0L }
        assertFalse(binding.matches(2))
        assertTrue(binding.observe(target, target.packageName, target.activityClass, 2))
        assertFalse(binding.matches(1))
        assertTrue(binding.matches(2))
        assertTrue(binding.observe(target, target.packageName, target.activityClass, 3))
        assertTrue(binding.matches(3))
        assertFalse(binding.observe(target, "other", target.activityClass, 3))
        assertFalse(binding.matches(3))
        assertTrue(binding.observe(target, target.packageName, target.activityClass, 4))
        binding.clear()
        assertFalse(binding.matches(4))
    }

    @Test fun pendingCalculatorEvidenceExpiresAndCannotCrossUnrelatedWindows() {
        val target = FeasibilitySurface.CALCULATOR
        var time = 0L
        val binding = ActivityWindowBinding { time }
        fun prepare() {
            binding.observe(target, target.packageName, target.activityClass, 1)
            assertTrue(binding.matches(1))
            binding.observe(target, target.packageName, target.activityClass, 2)
            assertTrue(binding.matches(1))
        }
        prepare()
        time += 500
        assertFalse(binding.matches(2))
        prepare()
        binding.removed(2)
        assertTrue(binding.matches(1))
        assertFalse(binding.matches(2))
        prepare()
        assertFalse(binding.matches(3))
        assertFalse(binding.matches(2))
        prepare()
        binding.observe(target, "foreign", target.activityClass, 2)
        assertFalse(binding.matches(2))
        prepare()
        binding.removed(1)
        assertTrue(binding.matches(2))
        binding.removed(2)
        assertFalse(binding.matches(2))
    }

    // Replay inputs at the foreground gate. A rejected overlap supplies null.
    private fun interrupted(target: FeasibilitySurface): ActivityWindowBinding {
        val binding = ActivityWindowBinding { 0L }
        assertTrue(binding.observe(target, target.packageName, target.activityClass, 4))
        assertTrue(binding.matches(4))
        assertFalse(binding.revalidate(null) { error("Obstructed window") })
        assertFalse(binding.hasBound)
        assertFalse(binding.hasPending)
        return binding
    }

    @Test fun documentPickerCancellationCanReturnWithFreshConversationEvidence() {
        val target = FeasibilitySurface.WHATSAPP
        val binding = interrupted(target)
        assertFalse(binding.observe(target, "com.google.android.documentsui", "Picker", 8))
        assertFalse(binding.matches(8))
        assertTrue(binding.observe(target, target.packageName, target.activityClass, 4))
        assertTrue(binding.matches(4))
        assertFalse(binding.documentPreview)
    }

    @Test fun galleryReturnWithoutConversationEvidenceStaysBlockedEvenOnSameWindowId() {
        val target = FeasibilitySurface.WHATSAPP
        val binding = interrupted(target)
        assertFalse(binding.observe(target, target.packageName, "android.view.View", 4))
        repeat(2) {
            assertFalse(binding.revalidate(4) { error("Window ID alone cannot authorize return") })
        }
    }

    @Test fun shadeReturnNeedsFreshActivityAndVerifiedCalculatorRoot() {
        val binding = interrupted(calculator)
        assertFalse(binding.observe(calculator, "com.android.systemui", "Shade", 9))
        assertFalse(binding.matches(4))
        assertTrue(binding.observe(calculator, calculator.packageName, calculator.activityClass, 4))
        assertFalse(binding.revalidate(4) { false })
        assertFalse(binding.matches(4))
        assertTrue(binding.observe(calculator, calculator.packageName, calculator.activityClass, 4))
        assertTrue(binding.matches(4))
    }

    @Test fun previewRolesReportMissingUniqueAndDuplicateMatchesSeparately() {
        fun preview(container: Int, composer: Int) = screenEvidence(FeasibilitySurface.WHATSAPP, true) {
            when (it) {
                "com.whatsapp:id/document_preview" -> container
                "com.whatsapp:id/document_composer_send" -> composer
                else -> error("Unexpected preview lookup")
            }
        }
        assertEquals("DOCUMENT_PREVIEW=0 DOCUMENT_COMPOSER=0", preview(0, 0))
        assertEquals("DOCUMENT_PREVIEW=1 DOCUMENT_COMPOSER=2", preview(1, 3))
        assertEquals("DOCUMENT_PREVIEW=2 DOCUMENT_COMPOSER=1", preview(2, 1))
    }

    @Test fun previewFiltersExcludeUnsafeNodesBeforeCountingEitherRole() {
        fun rejection(
            window: Boolean = true, samePackage: Boolean = true, visible: Boolean = true, enabled: Boolean = true,
            password: Boolean = false, empty: Boolean = false, inside: Boolean = true, editable: Boolean = false,
        ) = controlRejection(window, samePackage, visible, enabled, password, empty, inside, editable)

        assertEquals(null, rejection())
        val rejected = listOf(
            rejection(window = false), rejection(samePackage = false), rejection(visible = false),
            rejection(enabled = false), rejection(password = true, editable = true),
            rejection(empty = true, inside = false), rejection(inside = false), rejection(editable = true),
        )
        assertEquals(
            listOf(
                ResultNodeRejection.WRONG_WINDOW, ResultNodeRejection.WRONG_PACKAGE, ResultNodeRejection.HIDDEN,
                ResultNodeRejection.DISABLED, ResultNodeRejection.PASSWORD, ResultNodeRejection.EMPTY_BOUNDS,
                ResultNodeRejection.OUTSIDE_WINDOW, ResultNodeRejection.EDITABLE,
            ),
            rejected,
        )
        val counts = screenEvidence(FeasibilitySurface.WHATSAPP, true) { rejected.count { it == null } }
        assertEquals("DOCUMENT_PREVIEW=0 DOCUMENT_COMPOSER=0", counts)
    }

    @Test fun positiveSilencedReadsAreSeparateFromQuietAndFailedReads() {
        val evidence = CaptureEvidence()
        evidence.accept(ShortArray(20), 20, true)
        assertEquals("blocks=1 activeBlocks=0 silenced=true readFailed=false", evidence.summary())
        evidence.accept(ShortArray(20) { 1024 }, 20, false)
        assertEquals("blocks=2 activeBlocks=1 silenced=true readFailed=false", evidence.summary())
        evidence.failedRead()
        assertEquals("blocks=2 activeBlocks=1 silenced=true readFailed=true", evidence.summary())
    }

    @Test fun missingConfigurationDoesNotImplyUnsilencedOrFailedInput() {
        val evidence = CaptureEvidence()
        evidence.accept(ShortArray(20), 20, null)
        assertEquals("blocks=1 activeBlocks=0 silenced=unknown readFailed=false", evidence.summary())
        evidence.accept(ShortArray(20), 20, false)
        assertEquals("blocks=2 activeBlocks=0 silenced=false readFailed=false", evidence.summary())
    }

    @Test fun permissionLossCancelsPressAndLeaseUntilReleaseAndManualRetry() {
        val press = FeasibilityPress()
        assertTrue(press.start(0, ready = true))
        val lease = checkNotNull(RecorderLease.acquire())
        try {
            assertFalse(press.current(10, eligible = false))
            press.cancel()
            lease.cancel()
            assertFalse(lease.running)
            assertFalse(lease.accept(20))
            assertEquals(null, RecorderLease.acquire())
        } finally {
            lease.released()
        }
        assertFalse(press.current(20, eligible = true))
        assertFalse(press.start(20, ready = false))
        assertTrue(press.start(30, ready = true))
        val retry = checkNotNull(RecorderLease.acquire())
        try {
            assertTrue(retry.running)
        } finally {
            retry.cancel()
            retry.released()
            press.cancel()
        }
    }

    @Test fun newManualCaptureDoesNotInheritContention() {
        val first = CaptureEvidence()
        first.accept(ShortArray(20), 20, true)
        assertEquals("blocks=1 activeBlocks=0 silenced=true readFailed=false", first.summary())
        val retry = CaptureEvidence()
        retry.accept(ShortArray(20) { 1024 }, 20, false)
        assertEquals("blocks=1 activeBlocks=1 silenced=false readFailed=false", retry.summary())
    }

    @Test fun deadlineReasonUsesTheExactPressBoundaryEvenWhenPollingIsLate() {
        val press = FeasibilityPress()
        assertTrue(press.start(100, ready = true))
        assertEquals(null, press.stopReason(4_099, eligible = true))
        assertEquals("deadline", press.stopReason(4_100, eligible = true))
        assertEquals("deadline", press.stopReason(4_101, eligible = true))
        assertEquals("deadline", press.stopReason(4_202, eligible = true))
        assertEquals("invalidated", press.stopReason(4_202, eligible = false))
    }

    @Test fun releaseBeforeOrAtDeadlineCannotRetireAFreshPress() {
        for (release in listOf(3_999L, 4_000L, 4_067L)) {
            val press = FeasibilityPress()
            assertTrue(press.start(0, ready = true))
            val reason = press.stopReason(release, eligible = true) ?: "release"
            assertEquals(if (release < 4_000) "release" else "deadline", reason)
            press.cancel()
            assertFalse(press.current(release, eligible = true))
            assertTrue(press.start(release + 1, ready = true))
            assertEquals(null, press.stopReason(4_102, eligible = true))
            assertEquals("deadline", press.stopReason(release + 4_001, eligible = true))
        }
    }

    @Test fun previewDiagnosticsReportOnlyTheTwoAllowlistedRoles() {
        val reports = mutableListOf<String>()
        screenEvidence(FeasibilitySurface.WHATSAPP, documentPreview = true) { id ->
            reports += checkNotNull(PreviewCounts.forId(id)).summary()
            0
        }
        assertEquals(
            listOf(
                "DOCUMENT_PREVIEW(raw=0,accepted=0,rejected=none)",
                "DOCUMENT_COMPOSER(raw=0,accepted=0,rejected=none)",
            ),
            reports,
        )
        screenEvidence(FeasibilitySurface.WHATSAPP) { id ->
            assertEquals(null, PreviewCounts.forId(id))
            0
        }
        assertEquals(null, PreviewCounts.forId(""))
    }

    @Test fun previewDiagnosticsSeparateUniqueDuplicateAndRejectedMatches() {
        val preview = checkNotNull(PreviewCounts.forId("com.whatsapp:id/document_preview"))
        val composer = checkNotNull(PreviewCounts.forId("com.whatsapp:id/document_composer_send"))
        preview.record(null)
        assertEquals("DOCUMENT_PREVIEW(raw=1,accepted=1,rejected=none)", preview.summary())
        preview.record(ResultNodeRejection.EDITABLE)
        assertEquals("DOCUMENT_PREVIEW(raw=2,accepted=1,rejected=EDITABLE:1)", preview.summary())
        repeat(2) { composer.record(null) }
        assertEquals("DOCUMENT_COMPOSER(raw=2,accepted=2,rejected=none)", composer.summary())
        repeat(10) {
            composer.record(null)
            composer.record(ResultNodeRejection.HIDDEN)
        }
        assertEquals("DOCUMENT_COMPOSER(raw=2+,accepted=2+,rejected=HIDDEN:2+)", composer.summary())
    }

    @Test fun previewDiagnosticsCountEachFilterOnceWithoutLeakingValues() {
        val report = checkNotNull(PreviewCounts.forId("com.whatsapp:id/document_composer_send"))
        for (reason in ResultNodeRejection.entries) {
            report.record(controlRejection(
                sameWindow = reason != ResultNodeRejection.WRONG_WINDOW,
                samePackage = reason != ResultNodeRejection.WRONG_PACKAGE,
                visible = reason != ResultNodeRejection.HIDDEN,
                enabled = reason != ResultNodeRejection.DISABLED,
                password = reason == ResultNodeRejection.PASSWORD,
                emptyBounds = reason == ResultNodeRejection.EMPTY_BOUNDS,
                withinWindow = reason != ResultNodeRejection.OUTSIDE_WINDOW,
                editable = true, // Every other rejection must take precedence over editable.
            ))
        }
        assertEquals(
            "DOCUMENT_COMPOSER(raw=2+,accepted=0,rejected=WRONG_WINDOW:1|WRONG_PACKAGE:1|HIDDEN:1|" +
                "DISABLED:1|PASSWORD:1|EDITABLE:1|EMPTY_BOUNDS:1|OUTSIDE_WINDOW:1)",
            report.summary(),
        )
    }

    private val header = FeasibilityControl.CHAT_HEADER
    private val attach = FeasibilityControl.ATTACH
    private val document = FeasibilityControl.DOCUMENT_OPTION
    private val gallery = FeasibilityControl.GALLERY_OPTION

    // No input-focus signal. The only information about a non-role sibling is its box.
    private fun chatProof(
        controls: List<FeasibilityControl> = listOf(header, attach),
        extraBranches: Int = 0,
        unsafe: String? = null,
        siblings: List<ScreenBox?> = emptyList(),
        missingChild: Boolean = false,
        controlChildren: Int = 0,
        rootRole: FeasibilityControl? = null,
        ignored: Set<String> = emptySet(),
        boxes: Map<String, ScreenBox> = emptyMap(),
    ): WhatsAppCheck? {
        val nodes = controls.map { it.name }
        val rootChildren = listOf("panel") + List(extraBranches) { "sheet$it" }
        val panelChildren = nodes + siblings.indices.map { "other$it" }
        val kind = conversationSurface(
            root = "root",
            window = ScreenBox(0, 0, 100, 200),
            matches = { role -> if (role == rootRole) listOf("root") else nodes.filter { it == role.name } },
            parent = { if (it == "panel") "root" else "panel" },
            children = { when (it) {
                "root" -> rootChildren.size
                "panel" -> panelChildren.size
                else -> controlChildren
            } },
            childAt = { node, index ->
                when {
                    missingChild -> null
                    node == "root" -> rootChildren[index]
                    else -> panelChildren[index]
                }
            },
            safe = { !it.startsWith("other") && it != unsafe },
            bounds = { boxes[it] ?: when (it) {
                "root" -> ScreenBox(0, 0, 100, 200)
                "panel" -> ScreenBox(0, 0, 100, 200)
                header.name -> ScreenBox(0, 0, 100, 20)
                attach.name -> ScreenBox(80, 180, 100, 200)
                document.name -> ScreenBox(0, 100, 40, 140)
                gallery.name -> ScreenBox(50, 100, 90, 140)
                else -> if (it.startsWith("sheet")) ScreenBox(0, 60, 100, 200)
                    else siblings[it.removePrefix("other").toInt()]
            } },
            ignorable = { it in ignored },
        )
        return kind?.let { WhatsAppCheck(4, it) }
    }

    @Test fun conversationAndMenuUseUniqueRolePathsWithoutInputFocus() {
        assertEquals(WhatsAppCheck(4, WhatsAppSurface.CONVERSATION), chatProof())
        val menu = listOf(header, attach, document, gallery)
        assertEquals(WhatsAppCheck(4, WhatsAppSurface.ATTACHMENTS), chatProof(menu))
        assertEquals(null, chatProof(listOf(header, attach, gallery)))
    }

    @Test fun controlContainersMayHaveChildrenButCannotBeTheRoot() {
        val menu = listOf(header, attach, document, gallery)
        assertEquals(WhatsAppSurface.CONVERSATION, chatProof(controlChildren = 1)?.kind)
        assertEquals(WhatsAppSurface.ATTACHMENTS, chatProof(menu, controlChildren = 1)?.kind)
        for (role in menu) assertEquals(null, chatProof(menu, rootRole = role))
        assertEquals(null, chatProof(menu, controlChildren = 1, extraBranches = 1))
    }

    @Test fun hiddenRoleDiagnosticsAreAllowlistedAndThrottledIndependently() {
        val log = WhatsAppVisibilityLog()
        for (role in FeasibilityControl.entries) {
            assertEquals(null, log.hiddenRole(role, hidden = false, now = 0))
            if (role in listOf(header, attach, document, gallery)) {
                assertEquals(role.name, log.hiddenRole(role, hidden = true, now = 0))
                assertEquals(null, log.hiddenRole(role, hidden = true, now = 1_999))
                assertEquals(role.name, log.hiddenRole(role, hidden = true, now = 2_000))
            } else {
                assertEquals(null, log.hiddenRole(role, hidden = true, now = 0))
            }
        }
    }

    @Test fun reportingAnUnsafeRoleCannotAuthorizeTheUnderlyingHeader() {
        val menu = listOf(header, attach, document, gallery)
        val log = WhatsAppVisibilityLog()
        val gate = WhatsAppGate()
        for (role in menu) {
            gate.update(chatProof(menu))
            assertEquals(role.name, log.hiddenRole(role, hidden = true, now = 0))
            val blocked = chatProof(menu, unsafe = role.name, controlChildren = 1)
            assertEquals(null, blocked)
            assertEquals(null, gate.header(blocked) { error("Hidden control must block header access") })
            assertFalse(gate.permits(chatProof(menu)))
        }
    }

    @Test fun separateComposerIsNeverUsedAsAnEligibleControl() {
        val composer = ScreenBox(0, 180, 80, 200)
        assertEquals(WhatsAppCheck(4, WhatsAppSurface.CONVERSATION), chatProof(siblings = listOf(composer)))
        val menu = listOf(header, attach, document, gallery)
        assertEquals(WhatsAppSurface.ATTACHMENTS, chatProof(menu, siblings = listOf(composer))?.kind)
        assertEquals(null, chatProof(siblings = listOf(composer), unsafe = attach.name))
    }

    @Test fun overlappingSiblingBlocksRetainedControlsEvenInsideTheSamePanel() {
        val menu = listOf(header, attach, document, gallery)
        val sheet = ScreenBox(0, 80, 100, 200)
        val gate = WhatsAppGate()
        gate.update(chatProof())
        val covered = chatProof(siblings = listOf(sheet))
        assertEquals(null, covered)
        assertEquals(null, gate.header(covered) { error("No header access behind Gallery") })
        assertEquals(null, chatProof(menu, siblings = listOf(sheet)))
        assertEquals(null, chatProof(menu, siblings = listOf(ScreenBox(55, 100, 75, 130))))
        assertFalse(gate.permits(chatProof()))
    }

    @Test fun clippingCannotRescueAnyPartialControlEvenWithoutSiblings() {
        val menu = listOf(header, attach, document, gallery)
        for (role in menu) for (box in listOf(
            ScreenBox(-1, 0, 30, 20), ScreenBox(0, -1, 30, 20),
            ScreenBox(80, 10, 101, 20), ScreenBox(0, 180, 30, 201),
            ScreenBox(4, 5, 4, 20), ScreenBox(100, 0, 110, 10),
        )) assertEquals(null, chatProof(menu, boxes = mapOf(role.name to box)))
    }

    @Test fun partiallyVisibleAncestorIsAllowedButMissingIntersectionIsUnsafe() {
        val panel = mapOf("panel" to ScreenBox(-20, 0, 100, 200))
        assertEquals(WhatsAppSurface.CONVERSATION, chatProof(boxes = panel)?.kind)
        assertEquals(null, chatProof(boxes = panel, unsafe = "panel"))
        assertEquals(null, chatProof(boxes = mapOf("panel" to ScreenBox(-20, 0, 0, 200))))
    }

    @Test fun partialSiblingStillBlocksWhereItCoversAControl() {
        val menu = listOf(header, attach, document, gallery)
        val clear = ScreenBox(-20, 20, 20, 100)
        assertEquals(WhatsAppSurface.ATTACHMENTS, chatProof(menu, siblings = listOf(clear))?.kind)
        assertEquals(null, chatProof(menu, siblings = listOf(clear.copy(bottom = 101))))
    }

    @Test fun onlyTheExactEmptyOverlayOrAHiddenEmptyNodeIsIgnorable() {
        val id = "com.whatsapp:id/drag_n_drop_overlay"
        val view = "android.view.View"
        assertTrue(ignorableSibling(id, view, 0, visible = true, emptyBounds = false))
        assertTrue(ignorableSibling(null, null, 2, visible = false, emptyBounds = true))
        assertFalse(ignorableSibling(null, view, 0, visible = true, emptyBounds = false))
        assertFalse(ignorableSibling(id, "android.widget.FrameLayout", 0, visible = true, emptyBounds = false))
        assertFalse(ignorableSibling(id, view, 1, visible = true, emptyBounds = false))
        assertFalse(ignorableSibling(null, view, 0, visible = false, emptyBounds = false))
        assertFalse(ignorableSibling(null, view, 0, visible = true, emptyBounds = true))
    }

    @Test fun ignoringOneSiblingDoesNotExcuseAnotherSheetOrAnUnsafeControl() {
        val sheet = ScreenBox(0, 0, 100, 200)
        assertEquals(null, chatProof(siblings = listOf(sheet)))
        assertEquals(WhatsAppSurface.CONVERSATION, chatProof(siblings = listOf(sheet), ignored = setOf("other0"))?.kind)
        assertEquals(null, chatProof(siblings = listOf(sheet, sheet), ignored = setOf("other0")))
        val menu = listOf(header, attach, document, gallery)
        for (role in menu) assertEquals(null, chatProof(menu, unsafe = role.name, ignored = setOf(role.name)))
    }

    @Test fun missingInvalidOrExcessSiblingEvidenceFailsClosed() {
        val other = ScreenBox(0, 40, 80, 60)
        assertEquals(null, chatProof(siblings = listOf(null)))
        assertEquals(null, chatProof(siblings = listOf(ScreenBox(0, 0, 0, 0))))
        assertEquals(null, chatProof(siblings = listOf(other), missingChild = true))
        assertEquals(null, chatProof(siblings = List(65) { other }))
    }

    @Test fun sameWindowGalleryWithRetainedControlsCannotAuthorizeOrReadHeader() {
        val gate = WhatsAppGate()
        val chat = checkNotNull(chatProof())
        gate.update(chat)
        val sheet = chatProof(extraBranches = 1)
        assertEquals(null, sheet)
        assertEquals(null, gate.header(sheet) { error("Must not read the underlying header") })
        assertFalse(gate.permits(chat))
        assertEquals(null, chatProof(listOf(header, attach, document, gallery), extraBranches = 1))
    }

    @Test fun missingDuplicateOrUnsafeStructureCannotProveForeground() {
        assertEquals(null, chatProof(listOf(attach)))
        assertEquals(null, chatProof(listOf(header, attach, attach)))
        assertEquals(null, chatProof(listOf(header, attach, document)))
        for (unsafe in listOf("root", "panel", attach.name, header.name)) {
            assertEquals(null, chatProof(unsafe = unsafe))
        }
    }

    @Test fun contentChangeOnlyRevokesAndRecoveryNeedsFreshStructuralProof() {
        val gate = WhatsAppGate()
        val chat = checkNotNull(chatProof())
        gate.invalidate()
        assertFalse(gate.permits(chat))
        gate.update(chat)
        assertEquals(TestHeader.A, gate.header(chat) { "Sahaj M0 Test A" })
        gate.invalidate()
        assertEquals(null, gate.header(chat) { error("Content events cannot grant access") })
        gate.update(chatProof(extraBranches = 1))
        assertFalse(gate.permits(chat))
        gate.update(chatProof())
        assertTrue(gate.permits(chat))
    }

    @Test fun publicationRejectsChangedModeWindowOrAmbiguityAfterHeaderCheck() {
        val chat = checkNotNull(chatProof())
        val menu = chatProof(listOf(header, attach, document, gallery))
        for (changed in listOf(null, chat.copy(window = 8), menu, WhatsAppCheck(4, WhatsAppSurface.PREVIEW))) {
            val gate = WhatsAppGate()
            gate.update(chat)
            assertEquals(TestHeader.B, gate.header(chat) { "Sahaj M0 Test B" })
            assertFalse(gate.permits(changed))
            assertFalse(gate.permits(chat))
        }
    }

    @Test fun documentPreviewCanNeverAuthorizeConversationHeader() {
        val gate = WhatsAppGate()
        val preview = WhatsAppCheck(4, WhatsAppSurface.PREVIEW)
        gate.update(preview)
        assertTrue(gate.permits(preview))
        assertEquals(null, gate.header(preview) { error("Preview must never read a header") })
        assertFalse(gate.permits(chatProof()))
    }

    @Test fun whatsappConflictWithNullDeclarationsStillRevokesOwnership() {
        val target = FeasibilitySurface.WHATSAPP
        val binding = ActivityWindowBinding { 0L }
        assertTrue(binding.observe(target, target.packageName, target.activityClass, 4))
        assertTrue(binding.matches(4))
        assertFalse(binding.observe(target, target.packageName, "android.view.View", 4, declaredActivities = null))
        assertFalse(binding.matches(4))
    }

    private fun withCaptureLease(test: (RecorderLease) -> Unit) {
        val lease = checkNotNull(RecorderLease.acquire())
        try {
            test(lease)
        } finally {
            lease.cancel()
            lease.released()
        }
    }

    @Test fun workerRejectsReadsThatFinishAtOrAfterDeadlineWithoutWatchdog() {
        for (elapsed in listOf(4_000L, 4_001L, 4_126L)) {
            withCaptureLease { lease ->
                val start = 8_000_000L
                var now = start + 3_999
                val timing = CaptureTiming(start, lease) { now }
                assertTrue(timing.accept(320))
                assertTrue(timing.canRead())
                now = start + elapsed // Read or configuration query finished late.
                assertFalse(timing.accept(320))
                assertEquals(320L, lease.frames)
                assertFalse(lease.running)
                now += 30
                assertEquals("deadline", timing.cancel("release"))
                assertEquals(
                    "pressStarted=0 deadlineAt=4000 lastAcceptedBlock=3999 " +
                        "cancellationRequested=$elapsed recorderReleased=${elapsed + 30}",
                    timing.releasedSummary(),
                )
            }
        }
    }

    @Test fun workerStopsBeforeAnotherReadAndReportsNoAcceptedBlock() {
        withCaptureLease { lease ->
            var now = 55_000L
            val timing = CaptureTiming(now, lease) { now }
            now += 4_000
            assertFalse(timing.canRead())
            assertFalse(timing.accept(320))
            assertEquals(0L, lease.frames)
            assertEquals("deadline", timing.cancel("input_ended"))
            now += 126
            assertEquals(
                "pressStarted=0 deadlineAt=4000 lastAcceptedBlock=none cancellationRequested=4000 recorderReleased=4126",
                timing.releasedSummary(),
            )
        }
    }

    @Test fun timingPreservesEarlierCancellationAndRejectsInFlightBlock() {
        for (cause in listOf("release", "invalidated", "drag", "touch_cancel")) {
            withCaptureLease { lease ->
                var now = 123_456L
                val timing = CaptureTiming(now, lease) { now }
                now += 20
                assertTrue(timing.accept(320))
                now += 10
                assertEquals(cause, timing.cancel(cause))
                now += 4_000
                assertFalse(timing.accept(320))
                assertEquals(cause, timing.cancel("deadline"))
                assertEquals(320L, lease.frames)
                assertEquals(
                    "pressStarted=0 deadlineAt=4000 lastAcceptedBlock=20 cancellationRequested=30 recorderReleased=4030",
                    timing.releasedSummary(),
                )
            }
        }
    }

    @Test fun manualReleaseAndFreshPressHaveIndependentTimingAndLease() {
        val press = FeasibilityPress()
        for (start in listOf(9_000L, 11_000L)) {
            assertFalse(press.current(start, true))
            assertTrue(press.start(start, ready = true))
            withCaptureLease { lease ->
                var now = start + 100 // Recorder setup time is part of the press.
                val timing = CaptureTiming(checkNotNull(press.startedAt), lease) { now }
                assertTrue(timing.canRead())
                assertTrue(timing.accept(320))
                now += 900
                assertEquals("release", timing.cancel(press.stopReason(now, true) ?: "release"))
                press.cancel()
                assertFalse(timing.canRead())
                now += 5
                assertEquals(
                    "pressStarted=0 deadlineAt=4000 lastAcceptedBlock=100 cancellationRequested=1000 recorderReleased=1005",
                    timing.releasedSummary(),
                )
            }
        }
    }

    @Test fun emitsOnlyFixedCategoriesAndBoundedCounts() {
        val queries = mutableListOf<String>()
        val result = screenEvidence(FeasibilitySurface.CALCULATOR) {
            queries += it
            when {
                it.endsWith("/digit_2") -> 200
                it.endsWith("/result_final") -> 1
                else -> 0
            }
        }
        assertEquals("CALCULATOR_DIGIT=2 CALCULATOR_ADD=0 CALCULATOR_EQUALS=0 CALCULATOR_RESULT=1", result)
        assertTrue(queries.all { it.startsWith("com.google.android.calculator:id/") })
        assertFalse(result.contains("digit_2"))

        queries.clear()
        screenEvidence(FeasibilitySurface.WHATSAPP) {
            queries += it
            1
        }
        assertEquals(
            listOf(
                "conversation_contact_name", "input_attach_button", "pickfiletype_document_holder",
                "pickfiletype_gallery_holder",
            ).map { "com.whatsapp:id/$it" },
            queries,
        )
        queries.clear()
        screenEvidence(FeasibilitySurface.WHATSAPP, documentPreview = true) {
            queries += it
            1
        }
        assertEquals(listOf("com.whatsapp:id/document_preview", "com.whatsapp:id/document_composer_send"), queries)
    }

    @Test fun emitsOnlySyntheticHeaderCategories() {
        assertEquals(TestHeader.A, TestHeader.classify("Sahaj M0 Test A"))
        assertEquals(TestHeader.B, TestHeader.classify("Sahaj M0 Test B"))
        assertEquals(TestHeader.UNKNOWN, TestHeader.classify("Sahaj M0 Test A (Group)"))
        assertEquals(TestHeader.UNKNOWN, TestHeader.classify("Unknown name or private text"))
        assertEquals(TestHeader.UNKNOWN, TestHeader.classify(null))
    }

    @Test fun reportsResultMatchesAndRejectionsIndependently() {
        val final = ResultNodeReport(CalculatorResultKind.FINAL, 4).apply {
            reject(ResultNodeRejection.EDITABLE)
            reject(ResultNodeRejection.HIDDEN)
            reject(ResultNodeRejection.HIDDEN)
        }
        val preview = ResultNodeReport(CalculatorResultKind.PREVIEW, 0)
        assertEquals("FINAL(raw=4,structural=2,accepted=1,rejected=HIDDEN:2+EDITABLE:1,value=UNAVAILABLE)", final.summary())
        assertEquals("PREVIEW(raw=0,structural=0,accepted=0,rejected=none,value=UNAVAILABLE)", preview.summary())
    }

    @Test fun editableResultMetadataCanShowAViewTransitionWithoutAValue() {
        val display = CalculatorDisplay()
        fun reports(kind: CalculatorResultKind) = CalculatorResultKind.entries.map {
            ResultNodeReport(it, if (it == kind) 1 else 0).apply {
                if (it == kind) reject(ResultNodeRejection.EDITABLE)
            }
        }
        val preview = reports(CalculatorResultKind.PREVIEW)
        val final = reports(CalculatorResultKind.FINAL)
        assertEquals("display=PREVIEW previewToFinal=false", display.observe(1, preview))
        assertEquals("display=FINAL previewToFinal=true", display.observe(1, final))
        assertEquals("display=FINAL previewToFinal=false", display.observe(1, final))
        assertTrue(final.first().summary().contains("structural=1,accepted=0"))
        display.observe(1, preview)
        assertEquals("display=FINAL previewToFinal=false", display.observe(2, final))
        display.observe(2, preview)
        display.reset()
        assertEquals("display=FINAL previewToFinal=false", display.observe(2, final))
    }

    @Test fun unsafeOrAmbiguousResultMetadataCannotProveATransition() {
        val display = CalculatorDisplay()
        val preview = ResultNodeReport(CalculatorResultKind.PREVIEW, 1)
        val final = ResultNodeReport(CalculatorResultKind.FINAL, 1)
        val absent = ResultNodeReport(CalculatorResultKind.FINAL, 0)
        val blocked = ResultNodeRejection.entries.filter { it != ResultNodeRejection.EDITABLE }.map {
            listOf(ResultNodeReport(CalculatorResultKind.PREVIEW, 1).apply { reject(it) }, absent)
        }
        for (reports in blocked + listOf(listOf(preview, final), listOf(preview), listOf(preview, preview, absent))) {
            display.observe(1, listOf(preview, absent))
            assertEquals("display=UNKNOWN previewToFinal=false", display.observe(1, reports))
            assertEquals("display=FINAL previewToFinal=false", display.observe(1,
                listOf(final, ResultNodeReport(CalculatorResultKind.PREVIEW, 0))))
        }
    }

    @Test fun logsTransitionsAndThrottlesChangesBetweenBlockedReasons() {
        val log = EligibilityLog()
        val eligible = EligibilityDiagnostic(true)
        val ownOverlay = EligibilityDiagnostic(false, WindowRejection.OVERLAPPING_WINDOW, WindowBlocker.OWN_OVERLAY)
        val system = EligibilityDiagnostic(false, WindowRejection.OVERLAPPING_WINDOW, WindowBlocker.SYSTEM)
        assertTrue(log.shouldLog(eligible, 0))
        assertFalse(log.shouldLog(eligible, 100))
        assertTrue(log.shouldLog(ownOverlay, 150))
        assertFalse(log.shouldLog(ownOverlay, 250))
        assertFalse(log.shouldLog(system, 500))
        assertTrue(log.shouldLog(system, 650))
        assertTrue(log.shouldLog(eligible, 700))
        assertTrue(log.shouldLog(system, 710))
        assertFalse(log.shouldLog(system, 1_000))
    }

    @Test fun captureRequiresReadyPressAndCannotSurviveCancellationOrDeadline() {
        val press = FeasibilityPress()
        assertFalse(press.current(0, true))
        assertFalse(press.start(0, false))
        assertTrue(press.start(10, true))
        assertFalse(press.start(11, true))
        assertTrue(press.current(4_009, true))
        assertFalse(press.current(100, false))
        assertFalse(press.current(4_010, true))
        press.cancel()
        assertFalse(press.current(20, true))
        assertTrue(press.start(30, true))
    }

    @Test fun pcmSummaryDistinguishesQuietFromSignalAndIgnoresUnreadSamples() {
        val activity = InputActivity()
        activity.accept(ShortArray(20), 20)
        activity.accept(ShortArray(20) { if (it == 19) Short.MIN_VALUE else 0 }, 19)
        activity.accept(ShortArray(20) { if (it == 19) Short.MIN_VALUE else 0 }, 20)
        activity.accept(ShortArray(2), 3)
        assertEquals("blocks=3 activeBlocks=1", activity.summary())
    }
}

@RunWith(Parameterized::class)
internal class UnifiedBindingTest(private val target: FeasibilitySurface) {
    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun surfaces() = FeasibilitySurface.entries.toList()
    }

    private var now = 0L
    private val bound = 4
    private val pending = 6

    private fun ActivityWindowBinding.verify(window: Int) = revalidate(window) { it == window }

    private fun prepare(): ActivityWindowBinding = ActivityWindowBinding { now }.apply {
        assertTrue(observe(target, target.packageName, target.activityClass, bound))
        assertTrue(verify(bound))
        assertTrue(observe(target, target.packageName, target.activityClass, pending))
        assertTrue(isBound(bound))
        assertTrue(isPending(pending))
    }

    private fun ActivityWindowBinding.assertCleared() {
        assertFalse(hasBound)
        assertFalse(hasPending)
        assertFalse(documentPreview)
        assertFalse(verify(bound))
        assertFalse(verify(pending))
    }

    @Test fun unrelatedCallbacksPreserveBothWindowsUntilLivePromotion() {
        val binding = prepare()
        for ((source, sender) in listOf(null to -1, target.packageName to 99, "foreign" to 98, "com.android.systemui" to 97)) {
            assertFalse(binding.observe(target, source, "android.view.View", sender))
            var checked = false
            assertTrue(binding.revalidate(bound) {
                checked = true
                it == bound
            })
            assertTrue(checked)
            assertTrue(binding.isPending(pending))
        }
        now = 499
        assertTrue(binding.verify(pending))
        assertFalse(binding.isBound(bound))
        assertFalse(binding.hasPending)
    }

    @Test fun matchingContradictionsRetireOnlyTheNamedWindow() {
        val competitor = "${target.packageName}.OtherActivity"
        val declared = setOf(target.activityClass, competitor)
        for (id in listOf(bound, pending)) {
            for (source in listOf(null, target.packageName, "foreign", "com.android.systemui")) {
                val binding = prepare()
                assertFalse(binding.observe(target, source, competitor, id, declared))
                assertEquals(id != bound, binding.isBound(bound))
                assertEquals(id != pending, binding.isPending(pending))
                assertTrue(binding.verify(if (id == bound) pending else bound))
                assertFalse(binding.isBound(id))
            }
        }
    }

    @Test fun internalEventsRequireDeclaredIdentityAndCannotExtendThePendingCap() {
        for (id in listOf(bound, pending)) {
            val binding = prepare()
            now += 499
            assertFalse(binding.observe(target, target.packageName, "android.view.View", id, setOf(target.activityClass)))
            assertTrue(binding.verify(bound))
            assertTrue(binding.isPending(pending))
            now++
            assertFalse(binding.isPending(pending))
            assertTrue(binding.verify(bound))
            assertFalse(binding.hasPending)
            assertFalse(binding.verify(pending))

            // The probe supplies declared activity metadata only for Calculator.
            val unknown = prepare()
            assertFalse(unknown.observe(target, target.packageName, "android.view.View", id))
            assertFalse(unknown.isBound(id))
            assertFalse(unknown.isPending(id))
        }
    }

    @Test fun removalCannotReviveTheRemovedOwner() {
        for (id in listOf(bound, pending)) {
            val binding = prepare()
            binding.removed(id)
            assertTrue(binding.verify(if (id == bound) pending else bound))
            assertFalse(binding.verify(id))
            binding.assertCleared()
        }
    }

    @Test fun obstructionOrUnrecognizedReplacementClearsBothWithoutReadingRoot() {
        // The foreground gate returns null for an obstructed or missing window.
        for (active in listOf(null, -1, 99)) {
            val binding = prepare()
            assertFalse(binding.observe(target, target.packageName, "unknown.Activity", 99))
            assertFalse(binding.revalidate(active) { error("Unexpected root check") })
            binding.assertCleared()
        }
    }

    @Test fun missingOrWrongRootRejectsBoundAndPendingOwners() {
        for (active in listOf(bound, pending)) {
            for (rootWindow in listOf(null, 99)) {
                val binding = prepare()
                var checked: Int? = null
                assertFalse(binding.revalidate(active) {
                    checked = it
                    it == rootWindow
                })
                assertEquals(active, checked)
                binding.assertCleared()
            }
        }
    }

    @Test fun explicitStopAndHardExpiryShareTerminalClearEvenWithFreshPendingEvidence() {
        // Both service paths call clear(). Exercise the binding boundary, not Android's watchdog.
        for (stopAt in listOf(100L, 120_000L)) {
            now = stopAt - 1
            val binding = prepare()
            if (target == FeasibilitySurface.WHATSAPP) {
                val preview = "com.whatsapp.mediacomposer.ui.app.documentpicker.DocumentPreviewActivity"
                assertTrue(binding.observe(target, target.packageName, preview, bound))
                assertTrue(binding.verify(bound))
                assertTrue(binding.documentPreview)
                assertTrue(binding.observe(target, target.packageName, target.activityClass, pending))
            }
            now = stopAt
            assertTrue(binding.isPending(pending))
            binding.clear()
            binding.assertCleared()
        }
    }

    @Test fun verifiedReplacementCannotInheritPressOrCalculatorPreview() {
        val binding = prepare()
        val press = if (target != FeasibilitySurface.WHATSAPP) FeasibilityPress() else null
        val display = if (target == FeasibilitySurface.CALCULATOR) CalculatorDisplay() else null
        fun reports(kind: CalculatorResultKind) = CalculatorResultKind.entries.map {
            ResultNodeReport(it, if (it == kind) 1 else 0)
        }
        press?.let { assertTrue(it.start(now, binding.isBound(bound))) }
        display?.let {
            assertEquals("display=PREVIEW previewToFinal=false", it.observe(bound, reports(CalculatorResultKind.PREVIEW)))
        }

        now = 100
        assertTrue(binding.verify(pending))
        assertFalse(binding.isBound(bound))
        // Exercise the owner check and cancellation primitives used by the service.
        press?.let {
            assertFalse(it.current(now, binding.isBound(bound)))
            it.cancel()
            assertFalse(it.current(now, binding.isBound(pending)))
            assertTrue(it.start(now, binding.isBound(pending)))
        }
        display?.let {
            assertEquals("display=FINAL previewToFinal=false", it.observe(pending, reports(CalculatorResultKind.FINAL)))
        }
    }
}

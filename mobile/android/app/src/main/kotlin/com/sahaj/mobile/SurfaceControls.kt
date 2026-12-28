package com.sahaj.mobile

internal enum class ScreenApp(val packageName: String, val activityClass: String) {
    WHATSAPP("com.whatsapp", "com.whatsapp.Conversation"),
    CALCULATOR("com.google.android.calculator", "com.android.calculator2.Calculator"),
    SETTINGS("com.android.settings", "com.android.settings.SubSettings");

    fun recognizes(source: String?, activity: String?): Boolean =
        source == packageName &&
            (activity == activityClass || isDocumentPreview(activity))

    fun isDocumentPreview(activity: String?): Boolean = this == WHATSAPP &&
        activity == "com.whatsapp.mediacomposer.ui.app.documentpicker.DocumentPreviewActivity"
}

// Window-state callbacks can precede the window list or describe a different window.
// Only a live application window that passed the foreground and overlap checks can bind.
internal class ActivityWindowBinding(private val now: () -> Long) {
    private var bound = -1
    private var pending = -1
    private var pendingUntil = 0L
    private var pendingPreview = false
    val hasBound get() = bound >= 0
    val hasPending get() = pending >= 0
    fun isBound(window: Int) = hasBound && bound == window
    fun isPending(window: Int) = hasPending && pending == window && (pendingUntil == 0L || now() < pendingUntil)
    var documentPreview = false
        private set

    fun observe(
        target: ScreenApp, source: String?, activity: String?, eventWindow: Int,
        declaredActivities: Set<String>? = null,
    ): Boolean {
        if (hasPending && !isPending(pending)) discardPending()
        if (eventWindow >= 0 && target.recognizes(source, activity)) {
            pending = eventWindow
            // Limit pending evidence to one screen consolidation interval. Never wait to bind.
            pendingUntil = now() + 500L
            pendingPreview = target.isDocumentPreview(activity)
            return true
        }
        // An event can contradict identity only for the window it describes.
        // Unrelated or absent-sender events still trigger revalidation against the live foreground.
        if (isBound(eventWindow) || isPending(eventWindow)) {
            val internal = source == target.packageName && !activity.isNullOrBlank() &&
                declaredActivities != null && target.activityClass in declaredActivities &&
                activity !in declaredActivities
            if (!internal) removed(eventWindow)
        }
        return false
    }

    fun revalidate(activeWindow: Int?, verifyRoot: (Int) -> Boolean): Boolean {
        if (pendingUntil != 0L && now() >= pendingUntil) discardPending()
        if (activeWindow == null || activeWindow < 0) {
            clear()
            return false
        }
        if (!isBound(activeWindow) && !isPending(activeWindow)) {
            if (hasBound) clear()
            return false
        }
        if (!verifyRoot(activeWindow)) {
            clear()
            return false
        }
        if (pending == activeWindow) {
            bound = pending
            documentPreview = pendingPreview
            discardPending()
        }
        return isBound(activeWindow)
    }

    fun removed(window: Int) {
        if (window == pending) discardPending()
        if (window == bound) {
            bound = -1
            documentPreview = false
        }
    }

    private fun discardPending() {
        pending = -1
        pendingUntil = 0L
        pendingPreview = false
    }

    fun clear() {
        bound = -1
        discardPending()
        documentPreview = false
    }
}

// All identifiers are fixed lookup keys. Only the enum names and counts can leave a scan.
internal enum class ScreenControl(val surface: ScreenApp, val ids: List<String>) {
    CHAT_HEADER(ScreenApp.WHATSAPP, listOf("conversation_contact_name")),
    ATTACH(ScreenApp.WHATSAPP, listOf("input_attach_button")),
    DOCUMENT_OPTION(ScreenApp.WHATSAPP, listOf("pickfiletype_document_holder")),
    GALLERY_OPTION(ScreenApp.WHATSAPP, listOf("pickfiletype_gallery_holder")),
    DOCUMENT_PREVIEW(ScreenApp.WHATSAPP, listOf("document_preview")),
    DOCUMENT_COMPOSER(ScreenApp.WHATSAPP, listOf("document_composer_send")),
    CALCULATOR_DIGIT(ScreenApp.CALCULATOR, listOf("digit_2")),
    CALCULATOR_ADD(ScreenApp.CALCULATOR, listOf("op_add")),
    CALCULATOR_EQUALS(ScreenApp.CALCULATOR, listOf("eq")),
    CALCULATOR_RESULT(ScreenApp.CALCULATOR, CalculatorResultKind.entries.map { it.id }),
}

internal enum class WhatsAppSurface { CONVERSATION, ATTACHMENTS, PREVIEW }

// Siblings that may be skipped by the overlap check. Never applied to the controls themselves.
// A hidden node with no area cannot cover anything. The drag-and-drop target is an empty view
// that WhatsApp keeps above the conversation.
internal fun ignorableSibling(
    id: String?, className: String?, childCount: Int, visible: Boolean, emptyBounds: Boolean,
): Boolean = (!visible && emptyBounds) ||
    (id == "com.whatsapp:id/drag_n_drop_overlay" && className == "android.view.View" && childCount == 0)

// Input focus can be an editable composer or absent. Prove the control paths
// independently, treating other branches only as possible obstructions.
internal fun <N : Any> conversationSurface(
    root: N, window: ScreenBox, matches: (ScreenControl) -> List<N>,
    parent: (N) -> N?, children: (N) -> Int, childAt: (N, Int) -> N?,
    safe: (N) -> Boolean, bounds: (N) -> ScreenBox?,
    onReject: (String) -> Unit = {},
    ignorable: (N) -> Boolean = { false },
): WhatsAppSurface? {
    fun no(code: String): Nothing? { onReject(code); return null }
    // Controls must fit in full. For containers and obstructions only their
    // intersection with this window can participate in the overlap check.
    fun geometry(node: N, control: Boolean): ScreenBox? {
        val raw = bounds(node) ?: return null
        val clipped = ScreenBox(
            maxOf(raw.left, window.left), maxOf(raw.top, window.top),
            minOf(raw.right, window.right), minOf(raw.bottom, window.bottom),
        )
        if (!clipped.valid || (control && raw != clipped)) return null
        return clipped
    }
    if (!window.valid || !safe(root) || geometry(root, false) == null) return no("ROOT")
    val headers = matches(ScreenControl.CHAT_HEADER)
    val header = headers.singleOrNull() ?: return no("HEADER_COUNT n=${headers.size}")
    val attaches = matches(ScreenControl.ATTACH)
    val attach = attaches.singleOrNull() ?: return no("ATTACH_COUNT n=${attaches.size}")
    val documents = matches(ScreenControl.DOCUMENT_OPTION)
    val galleries = matches(ScreenControl.GALLERY_OPTION)
    val leaves = mutableListOf(header, attach)
    val names = mutableListOf("CHAT_HEADER", "ATTACH")
    val kind = if (documents.isEmpty() && galleries.isEmpty()) {
        WhatsAppSurface.CONVERSATION
    } else {
        leaves.add(documents.singleOrNull() ?: return no("DOCUMENT_COUNT n=${documents.size}"))
        leaves.add(galleries.singleOrNull() ?: return no("GALLERY_COUNT n=${galleries.size}"))
        names.add("DOCUMENT_OPTION")
        names.add("GALLERY_OPTION")
        WhatsAppSurface.ATTACHMENTS
    }
    if (leaves.distinct().size != leaves.size) return no("DUPLICATE_LEAF")

    val edges = mutableMapOf<N, MutableSet<N>>()
    val trail = mutableMapOf<N, String>()
    for ((i, leaf) in leaves.withIndex()) {
        val role = names[i]
        if (leaf == root) return no("LEAF_IS_ROOT role=$role")
        var node = leaf
        var depth = 0
        while (node != root) {
            if (++depth > 24) return no("TOO_DEEP role=$role")
            if (!safe(node) || geometry(node, node in leaves) == null) {
                return no("UNSAFE role=$role depth=${depth - 1}")
            }
            trail.getOrPut(node) { "role=$role depth=${depth - 1}" }
            val ancestor = parent(node) ?: return no("NO_PARENT role=$role depth=${depth - 1}")
            edges.getOrPut(ancestor) { mutableSetOf() }.add(node)
            node = ancestor
        }
    }
    // Inspect only immediate sibling geometry, never descendants or values.
    // A sheet can leave all original controls visible to accessibility.
    var budget = 64
    for ((node, known) in edges) {
        val path = trail[known.first()]
        val count = children(node)
        if (count < known.size) return no("CHILD_COUNT $path count=$count")
        if (count == known.size) continue
        if (count > budget) return no("BUDGET $path count=$count left=$budget")
        budget -= count
        val protectedBoxes = known.map {
            geometry(it, it in leaves) ?: return no("PROTECTED_BOX ${trail[it]}")
        }
        val seen = mutableSetOf<N>()
        for (index in 0 until count) {
            val sibling = childAt(node, index) ?: return no("NULL_CHILD $path index=$index")
            if (!seen.add(sibling)) return no("DUPLICATE_CHILD $path index=$index")
            if (sibling in known || ignorable(sibling)) continue
            val box = geometry(sibling, false)
                ?: return no("SIBLING_BOX $path index=$index")
            if (protectedBoxes.any {
                box.left < it.right && it.left < box.right && box.top < it.bottom && it.top < box.bottom
            }) return no("OVERLAP $path index=$index")
        }
        if (!seen.containsAll(known)) return no("MISSING_CHILD $path")
    }
    return kind
}

internal enum class CalculatorResultKind(val id: String) {
    FINAL("result_final"), PREVIEW("result_preview"),
}

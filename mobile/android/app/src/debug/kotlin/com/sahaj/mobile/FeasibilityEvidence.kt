package com.sahaj.mobile

internal typealias FeasibilitySurface = ScreenApp
internal typealias FeasibilityControl = ScreenControl

internal data class WhatsAppCheck(val window: Int, val kind: WhatsAppSurface)

// Activity ownership is necessary but does not identify an in-window surface.
// Only a fresh foreground scan may update the grant. Events can only invalidate it.
internal class WhatsAppGate {
    private var grant: WhatsAppCheck? = null

    fun update(live: WhatsAppCheck?) {
        grant = live
    }

    fun invalidate() {
        grant = null
    }

    fun permits(live: WhatsAppCheck?): Boolean {
        if (live == null || live != grant) invalidate()
        return grant != null
    }

    fun header(live: WhatsAppCheck?, read: () -> CharSequence?): TestHeader? {
        if (!permits(live) || live?.kind == WhatsAppSurface.PREVIEW) return null
        return TestHeader.classify(read())
    }
}

// Per-arm, per-role throttling keeps a sustained hidden state observable across
// manual screen changes without logging node contents or every watchdog poll.
internal class WhatsAppVisibilityLog {
    private val last = mutableMapOf<FeasibilityControl, Long>()

    fun hiddenRole(role: FeasibilityControl, hidden: Boolean, now: Long): String? {
        when (role) {
            FeasibilityControl.CHAT_HEADER, FeasibilityControl.ATTACH,
            FeasibilityControl.DOCUMENT_OPTION, FeasibilityControl.GALLERY_OPTION -> Unit
            else -> return null
        }
        if (!hidden || last[role]?.let { now - it < 2_000L } == true) return null
        last[role] = now
        return role.name
    }
}

internal enum class ResultNodeRejection {
    WRONG_WINDOW, WRONG_PACKAGE, HIDDEN, DISABLED, PASSWORD, EDITABLE, EMPTY_BOUNDS, OUTSIDE_WINDOW,
}

internal class ResultNodeReport(val kind: CalculatorResultKind, val raw: Int) {
    private val rejected = mutableMapOf<ResultNodeRejection, Int>()
    val structuralCount get() = raw - rejected.values.sum() + (rejected[ResultNodeRejection.EDITABLE] ?: 0)

    fun reject(reason: ResultNodeRejection) {
        rejected[reason] = (rejected[reason] ?: 0) + 1
    }

    fun summary(): String {
        val counts = ResultNodeRejection.entries.mapNotNull { reason -> rejected[reason]?.let { "$reason:$it" } }
        return "$kind(raw=$raw,structural=$structuralCount,accepted=${raw - rejected.values.sum()}," +
            "rejected=${counts.joinToString("+").ifEmpty { "none" }},value=UNAVAILABLE)"
    }
}

internal class CalculatorDisplay {
    private var previewWindow = -1

    fun reset() {
        previewWindow = -1
    }

    fun observe(window: Int, reports: List<ResultNodeReport>): String {
        val complete = CalculatorResultKind.entries.all { kind -> reports.count { it.kind == kind } == 1 }
        val kind = if (window >= 0 && complete && reports.sumOf { it.raw } == 1) {
            reports.singleOrNull { it.structuralCount == 1 }?.kind
        } else null
        val transition = kind == CalculatorResultKind.FINAL && previewWindow == window
        previewWindow = if (kind == CalculatorResultKind.PREVIEW) window else -1
        return "display=${kind ?: "UNKNOWN"} previewToFinal=$transition"
    }
}

internal enum class WindowRejection {
    DEVICE_UNAVAILABLE, ACTIVE_OR_FOCUSED_SYSTEM_WINDOW, NO_UNIQUE_ACTIVE_APP, EMPTY_APP_BOUNDS, ROOT_UNVERIFIED,
    OUTSIDE_SAFE_CONTENT, OTHER_WINDOW_FOCUSED, OVERLAPPING_WINDOW, ACTIVITY_WINDOW_MISMATCH, SETTINGS_SURFACE,
    WHATSAPP_SURFACE_UNVERIFIED,
}

internal enum class WindowBlocker {
    OWN_OVERLAY, OTHER_OVERLAY, UNVERIFIED_ACCESSIBILITY_OVERLAY, SYSTEM, INPUT_METHOD, APPLICATION, OTHER,
}

internal data class EligibilityDiagnostic(
    val eligible: Boolean, val reason: WindowRejection? = null, val blocker: WindowBlocker? = null,
)

internal class EligibilityLog {
    private var last: EligibilityDiagnostic? = null
    private var lastAt = 0L

    fun shouldLog(current: EligibilityDiagnostic, now: Long): Boolean {
        val previous = last
        if (current == previous) return false
        // Keep every eligible/blocked transition and throttle changes between blocked reasons.
        if (previous?.eligible == false && !current.eligible && now - lastAt < 500) return false
        last = current
        lastAt = now
        return true
    }
}

internal fun screenEvidence(surface: FeasibilitySurface, documentPreview: Boolean = false, count: (String) -> Int): String =
    FeasibilityControl.entries.filter { control ->
        val previewControl = control == FeasibilityControl.DOCUMENT_PREVIEW || control == FeasibilityControl.DOCUMENT_COMPOSER
        control.surface == surface && previewControl == documentPreview
    }.joinToString(" ") { control ->
        "${control.name}=${control.ids.sumOf { count("${surface.packageName}:id/$it").coerceIn(0, 2) }.coerceAtMost(2)}"
    }

internal enum class TestHeader {
    A, B, UNKNOWN;

    companion object {
        fun classify(label: CharSequence?): TestHeader = when {
            "Sahaj M0 Test A".contentEquals(label) -> A
            "Sahaj M0 Test B".contentEquals(label) -> B
            else -> UNKNOWN
        }
    }
}

internal const val CAPTURE_LIMIT_MS = 4_000L

internal class FeasibilityPress {
    var startedAt: Long? = null
        private set

    fun start(now: Long, ready: Boolean): Boolean {
        if (!ready || startedAt != null) return false
        startedAt = now
        return true
    }

    fun current(now: Long, eligible: Boolean): Boolean = stopReason(now, eligible) == null

    fun stopReason(now: Long, eligible: Boolean): String? {
        val end = (startedAt ?: return "invalidated") + CAPTURE_LIMIT_MS
        return when {
            !eligible -> "invalidated"
            now >= end -> "deadline"
            else -> null
        }
    }

    fun cancel() {
        startedAt = null
    }
}

internal class InputActivity {
    private var blocks = 0
    private var activeBlocks = 0

    fun accept(samples: ShortArray, count: Int) {
        if (count !in 1..samples.size) return
        blocks++
        // Coarse evidence of signal above the noise floor. Compare with a quiet trial on device.
        if ((0 until count).count { kotlin.math.abs(samples[it].toInt()) >= 512 } * 20 >= count) activeBlocks++
    }

    fun summary(): String = "blocks=$blocks activeBlocks=$activeBlocks"
}

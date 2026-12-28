package com.sahaj.mobile

import com.sahaj.mobile.assistance.FontOutcome
import com.sahaj.mobile.assistance.OutcomeVerifier

internal enum class Phase {
    IDLE, STARTING, READY, LAUNCHING, NAVIGATING, VERIFIED_TARGET, RECOVERING, PAUSED_FOR_SYSTEM_UI, STOPPING
}

internal enum class SettingsAction { STOP, DONE, MORE_HELP }

internal enum class Screen { SELF, DISPLAY, FONT, UNKNOWN, SYSTEM, UNSUPPORTED }

internal data class WindowFacts(
    val layer: Int, val active: Boolean, val focused: Boolean,
    val application: Boolean, val system: Boolean, val ownOutline: Boolean, val overlapsContent: Boolean,
    val edgeShortcut: Boolean = false,
)

// Pixel System UI exposes its collapsed floating shortcut as a separate TYPE_SYSTEM.
// Bound the exception to one small square on a vertical edge. Expanded panels fail closed.
internal fun edgeShortcut(content: ScreenBox, box: ScreenBox): Boolean {
    val width = box.right - box.left
    return box.valid && content.valid && width == box.bottom - box.top &&
        width <= minOf(content.right - content.left, content.bottom - content.top) / 6 &&
        (box.left == content.left || box.right == content.right) &&
        box.top >= content.top && box.bottom <= content.bottom
}

internal enum class Selection { APPLICATION, SYSTEM, UNKNOWN }

internal fun selectWindow(windows: List<WindowFacts>): Selection {
    val active = windows.singleOrNull { it.active }
    if (windows.any { it.system && (it.active || it.focused) }) return Selection.SYSTEM
    if (active == null || !active.application) return Selection.UNKNOWN
    var shortcuts = 0
    for (other in windows) {
        if (other === active) continue
        if (other.focused) return Selection.UNKNOWN
        if (other.layer < active.layer || other.ownOutline) continue
        if (other.system && !other.overlapsContent) continue // status and navigation bars
        if (active.focused && other.system && other.edgeShortcut && ++shortcuts == 1) continue
        return Selection.UNKNOWN
    }
    // Active identifies touch. Input focus may lag, but may never belong to a different window.
    return Selection.APPLICATION
}

internal enum class ProbeMode {
    DIAGNOSTIC, TEXT, SAARAS, GUIDANCE;

    fun allowsCapture(explicitPress: Boolean, phase: Phase): Boolean =
        if (explicitPress) phase == Phase.READY && (this == SAARAS || this == GUIDANCE)
        else this == DIAGNOSTIC && phase == Phase.VERIFIED_TARGET

    fun allowsDisplayNavigation(
        phase: Phase, sampleAccepted: Boolean = false,
        guidanceConnected: Boolean = false, goalAccepted: Boolean = false,
    ): Boolean = phase == Phase.READY && when (this) {
        DIAGNOSTIC -> true
        TEXT -> sampleAccepted
        SAARAS -> false
        GUIDANCE -> guidanceConnected && goalAccepted
    }
}

/** Main-thread reducer. Time is elapsedRealtime, including screen-off time. */
internal class ProbeLifecycle(seed: Long = 0L, private val invalidate: () -> Unit) {
    var phase = Phase.IDLE
        private set
    var generation = seed
        private set
    private var fontScale = FontScaleCheck()
    val fontScaleBaseline get() = fontScale.baseline
    val fontScaleChanged get() = fontScale.changed
    private var expires = 0L
    private var transitionEnd = 0L
    private var recoveryStart = 0L
    private var rotationEnd = 0L
    private var shadeEnd = 0L
    private var returningForHelp = false
    var goalComplete = false
        private set
    val observing get() = phase in observingPhases ||
        (phase == Phase.PAUSED_FOR_SYSTEM_UI && shadeEnd > 0)
    val active get() = phase != Phase.IDLE && phase != Phase.STOPPING
    fun current(token: Long) = active && token == generation

    fun start(now: Long): Boolean {
        if (phase != Phase.IDLE) return false
        generation++
        fontScale = FontScaleCheck()
        goalComplete = false
        returningForHelp = false
        shadeEnd = 0L
        expires = now + 120_000
        rotationEnd = 0L
        transitionEnd = now + STARTUP_MS
        phase = Phase.STARTING
        return true
    }

    fun notificationStop(token: Long): Boolean {
        if (!current(token)) return false
        stop()
        return true
    }

    fun ready() {
        if (phase == Phase.STARTING) phase = Phase.READY
    }

    fun open(now: Long): Boolean {
        if (phase != Phase.READY) return false
        phase = Phase.LAUNCHING
        transitionEnd = now + STARTUP_MS
        return true
    }

    // Rebuilding the window gets at most the existing launch budget. If UNKNOWN
    // arrived first, charge the elapsed recovery time against that same budget.
    fun rotation(token: Long, now: Long): Boolean {
        if (!current(token) || !observing || phase in setOf(Phase.LAUNCHING, Phase.PAUSED_FOR_SYSTEM_UI) || now >= expires) return false
        if (phase == Phase.RECOVERING) {
            if (now >= transitionEnd) return false
        } else {
            recoveryStart = now
            phase = Phase.RECOVERING
        }
        if (rotationEnd <= recoveryStart) rotationEnd = minOf(expires, recoveryStart + STARTUP_MS)
        transitionEnd = rotationEnd
        invalidate()
        return true
    }

    fun failure(now: Long, unlocked: Boolean, microphone: Boolean, access: Boolean, notification: Boolean): String? =
        when {
            !unlocked -> "The phone locked or the display turned off."
            !microphone -> "Microphone permission was lost."
            !access -> "Accessibility access was lost."
            !notification -> "The Stop notification is unavailable."
            now >= expires -> "The two-minute test expired."
            shadeEnd > 0 && now >= shadeEnd -> "Window recovery expired."
            now < transitionEnd -> null
            phase == Phase.STARTING -> "The Stop notification did not appear."
            phase == Phase.LAUNCHING -> "Timed out waiting for Display Settings."
            phase == Phase.RECOVERING -> "Window recovery expired."
            else -> null
        }

    // Only a fresh FONT result authorizes traversal. Attachment alone never grants capture.
    fun identify(screen: Screen, now: Long, recoverSystemUi: Boolean = false): Boolean {
        if (!observing || (shadeEnd > 0 && now >= shadeEnd)) return false
        if (phase == Phase.RECOVERING && now >= transitionEnd) return false
        when (screen) {
            Screen.SELF -> if (returningForHelp) {
                returningForHelp = false
                shadeEnd = 0L
                phase = Phase.READY
                invalidate()
            } else if (phase != Phase.LAUNCHING) stop()
            Screen.UNSUPPORTED -> stop()
            Screen.SYSTEM -> if (phase != Phase.PAUSED_FOR_SYSTEM_UI) {
                if (recoverSystemUi) {
                    val start = if (phase == Phase.RECOVERING) recoveryStart else now
                    shadeEnd = minOf(expires, start + STARTUP_MS)
                }
                phase = Phase.PAUSED_FOR_SYSTEM_UI
                invalidate()
            }
            Screen.UNKNOWN -> {
                if (phase != Phase.LAUNCHING && phase != Phase.RECOVERING && shadeEnd == 0L) {
                    phase = Phase.RECOVERING
                    recoveryStart = now
                    transitionEnd = if (now < rotationEnd) rotationEnd else now + RECOVERY_MS
                    invalidate()
                }
            }
            Screen.DISPLAY, Screen.FONT -> {
                shadeEnd = 0L
                if (screen == Screen.DISPLAY || phase != Phase.VERIFIED_TARGET) phase = Phase.NAVIGATING
                if (screen == Screen.DISPLAY) invalidate()
                return screen == Screen.FONT
            }
        }
        return false
    }

    fun completeGoal(token: Long, scale: Float): Boolean {
        if (goalComplete || OutcomeVerifier.fontScale(fontScaleBaseline, scale, acceptsTarget(token)) !=
            FontOutcome.INCREASED) {
            return false
        }
        goalComplete = true
        return true
    }

    fun beginGoal() {
        check(phase == Phase.READY)
        fontScale = FontScaleCheck()
        goalComplete = false
    }

    fun moreHelp(token: Long): Boolean {
        if (!allowsAction(token, SettingsAction.MORE_HELP)) return false
        returningForHelp = true
        return true
    }

    fun allowsAction(token: Long, action: SettingsAction): Boolean =
        acceptsTarget(token) && !returningForHelp && (action == SettingsAction.STOP || goalComplete)

    private fun acceptsTarget(token: Long): Boolean =
        current(token) && (phase == Phase.NAVIGATING || phase == Phase.VERIFIED_TARGET)

    // Called only for a fresh, unique semantic target on the eligible Font size page.
    fun observeVerifiedFontScale(token: Long, scale: Float): Boolean {
        if (!acceptsTarget(token)) return false
        fontScale.observe(scale)
        return fontScaleBaseline != null
    }

    fun target(token: Long, attached: Boolean): Boolean {
        if (!acceptsTarget(token)) return false
        phase = if (attached) Phase.VERIFIED_TARGET else Phase.NAVIGATING
        if (attached) rotationEnd = 0L
        if (!attached) invalidate()
        return attached
    }

    fun stop() {
        if (!active) return
        phase = Phase.STOPPING
        invalidate()
    }

    fun closed() {
        if (phase == Phase.STOPPING) phase = Phase.IDLE
    }

    private companion object {
        const val RECOVERY_MS = 1_000L
        const val STARTUP_MS = 5_000L
        val observingPhases = setOf(Phase.LAUNCHING, Phase.NAVIGATING, Phase.VERIFIED_TARGET, Phase.RECOVERING)
    }
}

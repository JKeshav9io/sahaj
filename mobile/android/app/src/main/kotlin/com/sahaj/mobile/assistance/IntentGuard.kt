package com.sahaj.mobile.assistance

internal enum class IntentMismatch { DISPLAY_SIZE, FONT_DECREASE }

/** Counts changes in meaningful contradictory evidence, never individual scans. */
internal class IntentGuard {
    private var previous: Pair<IntentMismatch, Number>? = null
    private var attempts = 0
    var handedOff = false
        private set

    fun observe(mismatch: IntentMismatch?, observedValue: Number): Boolean {
        if (handedOff) return false
        val key = mismatch?.let { it to observedValue }
        if (key != null && key != previous && ++attempts > 2) handedOff = true
        previous = key
        return !handedOff
    }

    fun reset() {
        previous = null
        attempts = 0
        handedOff = false
    }
}

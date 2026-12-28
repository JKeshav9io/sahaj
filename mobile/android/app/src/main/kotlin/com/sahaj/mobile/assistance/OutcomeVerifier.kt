package com.sahaj.mobile.assistance

/** A typed outcome from a fresh native reading. A report alone is never evidence. */
internal enum class FontOutcome { UNAVAILABLE, UNCHANGED, DECREASED, INCREASED }

internal object OutcomeVerifier {
    private const val EPSILON = 0.0001f

    fun fontScale(baseline: Float?, scale: Float, fresh: Boolean = true): FontOutcome {
        if (!fresh || baseline == null || !baseline.isFinite() || baseline <= 0f ||
            !scale.isFinite() || scale <= 0f) return FontOutcome.UNAVAILABLE
        return when {
            scale > baseline + EPSILON -> FontOutcome.INCREASED
            scale < baseline - EPSILON -> FontOutcome.DECREASED
            else -> FontOutcome.UNCHANGED
        }
    }
}

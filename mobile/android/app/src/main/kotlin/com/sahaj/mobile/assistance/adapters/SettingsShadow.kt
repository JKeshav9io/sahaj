package com.sahaj.mobile.assistance.adapters

import com.sahaj.mobile.ScreenBox
import com.sahaj.mobile.assistance.NodeAccess
import com.sahaj.mobile.assistance.Reason
import com.sahaj.mobile.assistance.ScreenObserver
import com.sahaj.mobile.assistance.ScreenWindow
import com.sahaj.mobile.assistance.TargetResolver

// Diagnostic boundary. No target, node, callback, or session control can escape to the legacy UI.
internal class SettingsShadow<N : Any>(access: NodeAccess<N>, private val clock: () -> Long) {
    private val observer = ScreenObserver(access, clock)
    private val resolver = TargetResolver(observer)
    private var nextScan = 0L
    private var lastWindow: ScreenWindow? = null
    private var lastLegacy: ScreenBox? = null
    private var lastDiff: String? = null
    private var samples = 0
    private var settling = 0
    private var matches = 0
    private var differences = 0

    // Retire authority immediately without restarting the scan budget during a burst.
    fun contentChanged() {
        observer.invalidate()
    }

    fun unavailable(): String {
        invalidate()
        differences++
        return "shadow diff=UNVERIFIED reason=UNAVAILABLE"
    }

    fun invalidate() {
        observer.invalidate()
        nextScan = 0L
        lastWindow = null
        lastLegacy = null
        lastDiff = null
    }

    // Call only after the live window gate. The existing watchdog supplies the next independent scan.
    fun compare(window: ScreenWindow, root: N?, legacy: ScreenBox?, revalidate: () -> Boolean): String? {
        val now = clock()
        // Never coalesce across suspected replacement. Only fresh shared evidence can grant stability.
        if (now < nextScan && root != null && window == lastWindow && lastLegacy == legacy) return null
        samples++
        val result = observer.observe(window, root, revalidate)
        lastWindow = if (result.snapshot != null) window else null
        lastLegacy = if (result.snapshot != null) legacy else null
        nextScan = now + 200
        val resolution = result.snapshot?.let { resolver.resolve(it, SettingsAdapter::fontSize) }
        val shared = resolution?.target?.box
        val reason = result.rejection ?: checkNotNull(resolution).reason
        val diff = when {
            reason == Reason.SETTLING -> {
                settling++
                null
            }
            reason == Reason.UNAVAILABLE || reason == Reason.STALE -> "UNVERIFIED"
            legacy != null && shared == null -> "LEGACY_ONLY"
            legacy == null && shared != null -> "SHARED_ONLY"
            legacy != shared -> "GEOMETRY"
            else -> {
                if (shared != null) matches++
                null
            }
        }
        if (diff != null) differences++
        val code = diff?.let { "diff=$it reason=$reason" }
        if (code == lastDiff) return null
        lastDiff = code
        return code?.let { "shadow $it nodes=${result.visited}" }
    }

    fun reset(): String? {
        val summary = if (samples == 0 && differences == 0) null else
            "shadow samples=$samples settling=$settling targetMatches=$matches differences=$differences"
        invalidate()
        samples = 0
        settling = 0
        matches = 0
        differences = 0
        return summary
    }
}

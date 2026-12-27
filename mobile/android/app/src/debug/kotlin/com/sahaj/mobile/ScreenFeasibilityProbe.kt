package com.sahaj.mobile

import android.Manifest
import android.accessibilityservice.AccessibilityService
import android.app.Activity
import android.app.KeyguardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.PixelFormat
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

// Shared by the fixed-ID lookups. This decision uses structural metadata only.
internal fun controlRejection(
    sameWindow: Boolean, samePackage: Boolean, visible: Boolean, enabled: Boolean,
    password: Boolean, emptyBounds: Boolean, withinWindow: Boolean, editable: Boolean,
): ResultNodeRejection? = when {
    !sameWindow -> ResultNodeRejection.WRONG_WINDOW
    !samePackage -> ResultNodeRejection.WRONG_PACKAGE
    !visible -> ResultNodeRejection.HIDDEN
    !enabled -> ResultNodeRejection.DISABLED
    password -> ResultNodeRejection.PASSWORD
    emptyBounds -> ResultNodeRejection.EMPTY_BOUNDS
    !withinWindow -> ResultNodeRejection.OUTSIDE_WINDOW
    editable -> ResultNodeRejection.EDITABLE
    else -> null
}

// Counts only. Never retain a node, resource key or value in a report.
internal class PreviewCounts private constructor(private val role: FeasibilityControl) {
    private var raw = 0
    private var accepted = 0
    private val rejected = IntArray(ResultNodeRejection.entries.size)

    fun record(reason: ResultNodeRejection?) {
        raw++
        if (reason == null) accepted++ else rejected[reason.ordinal]++
    }

    private fun bounded(count: Int) = if (count > 2) "2+" else count.toString()

    fun summary(): String {
        val reasons = ResultNodeRejection.entries.filter { rejected[it.ordinal] > 0 }
            .joinToString("|") { "${it.name}:${bounded(rejected[it.ordinal])}" }
        return "${role.name}(raw=${bounded(raw)},accepted=${bounded(accepted)},rejected=${reasons.ifEmpty { "none" }})"
    }

    companion object {
        private val roles = listOf(FeasibilityControl.DOCUMENT_PREVIEW, FeasibilityControl.DOCUMENT_COMPOSER)
            .associateBy { "${it.surface.packageName}:id/${it.ids.single()}" }

        fun forId(id: String): PreviewCounts? = roles[id]?.let { PreviewCounts(it) }
    }
}

class FeasibilityActivity : Activity() {
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val panel = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val status = TextView(this).apply {
            text = "M0 local test. Use a test account, synthetic contacts and a synthetic image. " +
                "Enable Sahaj M0 screen diagnostics, then arm one test. No audio or screen text is saved."
        }
        panel.addView(status)
        fun action(label: String, run: () -> Unit) {
            panel.addView(Button(this).apply {
                text = label
                setOnClickListener { run() }
            })
        }
        action("Accessibility settings") { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        action("Grant microphone and notification permissions") {
            val permissions = mutableListOf(Manifest.permission.RECORD_AUDIO)
            if (Build.VERSION.SDK_INT >= 33) permissions += Manifest.permission.POST_NOTIFICATIONS
            requestPermissions(permissions.toTypedArray(), 1)
        }
        for (target in FeasibilitySurface.entries) {
            action("Arm ${target.name.lowercase()} test") {
                val armed = ScreenFeasibilityProbe.connected?.arm(this, target) == true
                status.text = if (armed) "Open ${target.name.lowercase()} on the test device. The M0 panel is active for two minutes."
                else "Enable M0 accessibility. For audio tests grant microphone and notifications, and stop any Settings test."
            }
        }
        action("Stop M0") { ScreenFeasibilityProbe.connected?.stop("activity_stop") }
        setContentView(panel)
    }
}

class ScreenFeasibilityProbe : AccessibilityService() {
    private val main = Handler(Looper.getMainLooper())
    private val press = FeasibilityPress()
    private var overlay: LinearLayout? = null
    private var pointer = -1
    private var downX = 0f
    private var downY = 0f
    private val binding = ActivityWindowBinding(SystemClock::elapsedRealtime)
    private val calculatorDisplay = CalculatorDisplay()
    private val whatsAppGate = WhatsAppGate()
    private var whatsAppVisibility = WhatsAppVisibilityLog()
    private var bindingLogs = 0
    private var lastReject: String? = null
    private var overlayWindow = -1
    private var expires = 0L
    private var surface: FeasibilitySurface? = null
    private var audio: FeasibilityMicrophone? = null
    private var calculatorWindow = -1
    private var micButton: Button? = null
    private var probeButton: Button? = null
    private var eligibilityLog = EligibilityLog()
    private var acceptedWindowStateCallbacks = 0
    private var windowListCallbacks = 0

    internal var token = 0L
        private set

    private val watchdog = object : Runnable {
        override fun run() {
            val target = surface ?: return
            val now = SystemClock.elapsedRealtime()
            val stopReason = when {
                now >= expires -> "hard_expiry"
                !getSystemService(PowerManager::class.java).isInteractive -> "screen_not_interactive"
                getSystemService(KeyguardManager::class.java).isKeyguardLocked -> "keyguard_locked"
                ProbeSession.active -> "legacy_session_active"
                target == FeasibilitySurface.WHATSAPP -> null
                !hasMicrophonePermission() -> "microphone_permission_lost"
                !ProbeMicrophone.notificationsAllowed(this@ScreenFeasibilityProbe) -> "notifications_unavailable"
                expires - now > 115_000 -> null
                audio == null -> "microphone_service_not_ready"
                audio?.hasStopAction() != true -> "stop_notification_missing"
                else -> null
            }
            if (stopReason != null) {
                stop(stopReason)
                return
            }
            updateEligibility()
            main.postDelayed(this, 100)
        }
    }

    override fun onServiceConnected() {
        connected = this
        listen(false)
    }

    internal fun arm(activity: Activity, target: FeasibilitySurface): Boolean {
        if (connected !== this || !activity.hasWindowFocus() || !unlocked() || ProbeSession.active ||
            Build.VERSION.SDK_INT < 26 || (target != FeasibilitySurface.WHATSAPP && !microphoneAllowed())) return false
        if (surface != null || RecorderLease.busy) return false
        token = SystemClock.elapsedRealtimeNanos()
        expires = SystemClock.elapsedRealtime() + 120_000
        surface = target
        return try {
            showPanel(target)
            listen(true)
            if (target != FeasibilitySurface.WHATSAPP) {
                activity.startForegroundService(Intent(this, FeasibilityMicrophone::class.java).putExtra("token", token))
            }
            main.post(watchdog)
            Log.i(TAG, "armed surface=$target")
            true
        } catch (_: RuntimeException) {
            stop("startup_failed")
            false
        }
    }

    internal fun acceptsAudioService(candidate: Long) =
        candidate == token && (surface == FeasibilitySurface.SETTINGS || surface == FeasibilitySurface.CALCULATOR)

    internal fun audioReady(service: FeasibilityMicrophone) {
        audio = service
        updateEligibility()
    }

    internal fun audioDestroyed(service: FeasibilityMicrophone) {
        if (audio === service) {
            audio = null
            stop("microphone_service_lost")
        }
    }

    private fun unlocked() = getSystemService(PowerManager::class.java).isInteractive &&
        !getSystemService(KeyguardManager::class.java).isKeyguardLocked

    private fun hasMicrophonePermission() =
        checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun microphoneAllowed() = hasMicrophonePermission() && ProbeMicrophone.notificationsAllowed(this)

    private fun callbackCounts() =
        "acceptedWindowState=$acceptedWindowStateCallbacks windowListCallbacks=$windowListCallbacks"

    private fun listen(enabled: Boolean) {
        val info = serviceInfo ?: return
        info.eventTypes = if (enabled) AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED or
            AccessibilityEvent.TYPE_WINDOWS_CHANGED else 0
        if (enabled && surface == FeasibilitySurface.WHATSAPP) {
            info.eventTypes = info.eventTypes or AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
        }
        serviceInfo = info
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        val target = surface ?: return
        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) {
            // Do not observe this event as an activity or read its source. The existing
            // watchdog will independently revalidate, coalescing content bursts.
            if (target == FeasibilitySurface.WHATSAPP && event.packageName?.toString() != packageName) {
                revokeEligibility()
            }
            return
        }
        if (event.eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED) {
            windowListCallbacks++
            if (Build.VERSION.SDK_INT >= 28 && event.windowChanges and AccessibilityEvent.WINDOWS_CHANGE_REMOVED != 0) {
                if (binding.isBound(event.windowId)) revokeEligibility()
                binding.removed(event.windowId)
            }
        }
        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
            event.packageName?.toString() != packageName) {
            val source = event.packageName?.toString()
            val activity = event.className?.toString()
            val id = event.windowId
            val matchesBound = binding.isBound(id)
            val matchesPending = binding.isPending(id)
            val recognized = target.recognizes(source, activity)
            val startsWithPackage = activity?.startsWith(target.packageName) == true
            val snapshot = windowSnapshot()
            val active = snapshot.singleOrNull { it.isActive && it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
            val matchesActive = id >= 0 && active?.id == id
            val recheck = target == FeasibilitySurface.CALCULATOR && !recognized &&
                source == target.packageName && (matchesBound || matchesPending)
            val activities = if (recheck) calculatorActivities() else null
            val hadBinding = binding.hasBound
            val hadEvidence = hadBinding || binding.hasPending
            val sender = snapshot.singleOrNull { it.id == id }
            // A stale activity event from a vanished window cannot seed a future binding.
            if (!recognized || target != FeasibilitySurface.CALCULATOR ||
                sender?.type == AccessibilityWindowInfo.TYPE_APPLICATION) {
                if (binding.observe(target, source, activity, id, activities)) acceptedWindowStateCallbacks++
            }
            if (target == FeasibilitySurface.CALCULATOR && hadBinding && !binding.hasBound) revokeEligibility()
            val verified = updateEligibility(snapshot)
            val cleared = hadEvidence && !binding.hasBound && !binding.hasPending
            if (bindingLogs < 16 && (hadEvidence || recognized)) {
                bindingLogs++
                val kind = sender?.let(::classifyBlocker) ?: "absent"
                Log.i(TAG, "windowState sender=$kind samePackage=${source == target.packageName} validId=${id >= 0} " +
                    "matchesBound=$matchesBound matchesPending=$matchesPending matchesActive=$matchesActive " +
                    "recognizedActivity=$recognized startsWithPackage=$startsWithPackage " +
                    "declared=${activities?.contains(activity) ?: "unknown"} verified=$verified " +
                    "cleared=$cleared ${callbackCounts()}")
            }
            return
        }
        updateEligibility()
    }

    @Suppress("DEPRECATION")
    private fun calculatorActivities(): Set<String>? = try {
        val flags = PackageManager.GET_ACTIVITIES or PackageManager.MATCH_DISABLED_COMPONENTS
        packageManager.getPackageInfo(FeasibilitySurface.CALCULATOR.packageName, flags).activities
            ?.flatMap { listOfNotNull(it.name, it.targetActivity) }?.toSet()
    } catch (_: PackageManager.NameNotFoundException) {
        null
    } catch (_: SecurityException) {
        null
    }

    private fun windowSnapshot(): List<AccessibilityWindowInfo> = try {
        windows
    } catch (_: RuntimeException) {
        emptyList()
    }

    private fun activeRoot(): AccessibilityNodeInfo? = try {
        rootInActiveWindow
    } catch (_: RuntimeException) {
        null
    }

    private fun verifiedCalculatorRoot(id: Int): Boolean {
        val root = activeRoot() ?: return false
        return try {
            root.windowId == id && root.packageName?.toString() == FeasibilitySurface.CALCULATOR.packageName &&
                !root.isPassword && !root.isEditable
        } finally {
            release(root)
        }
    }

    private fun eligibleWindow(
        target: FeasibilitySurface,
        snapshot: List<AccessibilityWindowInfo> = windowSnapshot(),
        onRejected: ((WindowRejection, AccessibilityWindowInfo?) -> Unit)? = null,
    ): AccessibilityWindowInfo? {
        val window = try {
            foregroundWindow(target, snapshot, onRejected)
        } catch (_: RuntimeException) {
            onRejected?.invoke(WindowRejection.DEVICE_UNAVAILABLE, null)
            null
        }
        if (window != null && binding.hasBound && !binding.isBound(window.id)) {
            // Even a separately verified replacement cannot inherit a press or preview.
            revokeEligibility()
        }
        var failure = WindowRejection.ACTIVITY_WINDOW_MISMATCH
        val verified = binding.revalidate(window?.id) { id ->
            failure = WindowRejection.ROOT_UNVERIFIED
            target != FeasibilitySurface.CALCULATOR || verifiedCalculatorRoot(id)
        }
        if (verified) return window
        if (window != null) onRejected?.invoke(failure, null)
        revokeEligibility()
        return null
    }

    private fun revokeEligibility() {
        whatsAppGate.invalidate()
        probeButton?.isEnabled = false
        micButton?.isEnabled = false
        resetCalculator()
        if (pointer >= 0) cancelPress("invalidated")
    }

    private fun foregroundWindow(
        target: FeasibilitySurface, current: List<AccessibilityWindowInfo>,
        onRejected: ((WindowRejection, AccessibilityWindowInfo?) -> Unit)? = null,
    ): AccessibilityWindowInfo? {
        fun reject(reason: WindowRejection, blocker: AccessibilityWindowInfo? = null): AccessibilityWindowInfo? {
            onRejected?.invoke(reason, blocker)
            return null
        }
        if (!unlocked()) return reject(WindowRejection.DEVICE_UNAVAILABLE)
        current.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_SYSTEM && (it.isActive || it.isFocused) }?.let {
            return reject(WindowRejection.ACTIVE_OR_FOCUSED_SYSTEM_WINDOW, it)
        }
        val window = current.singleOrNull { it.isActive && it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
            ?: return reject(WindowRejection.NO_UNIQUE_ACTIVE_APP, current.singleOrNull { it.isActive })
        val content = Rect().also(window::getBoundsInScreen)
        if (Build.VERSION.SDK_INT >= 30) {
            val metrics = getSystemService(WindowManager::class.java).maximumWindowMetrics
            val bars = metrics.windowInsets.getInsetsIgnoringVisibility(
                WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout(),
            )
            val safe = Rect(metrics.bounds).apply {
                left += bars.left
                top += bars.top
                right -= bars.right
                bottom -= bars.bottom
            }
            if (!content.intersect(safe)) return reject(WindowRejection.OUTSIDE_SAFE_CONTENT)
        }
        if (content.isEmpty) return reject(WindowRejection.EMPTY_APP_BOUNDS)
        for (other in current) {
            if (other.id == window.id || other.id == overlayWindow) continue
            if (other.isFocused) return reject(WindowRejection.OTHER_WINDOW_FOCUSED, other)
            if (other.layer >= window.layer && Rect.intersects(content, Rect().also(other::getBoundsInScreen))) {
                return reject(WindowRejection.OVERLAPPING_WINDOW, other)
            }
        }
        if (target == FeasibilitySurface.SETTINGS && SettingsProbe.classifyTitle(window.title) != Screen.FONT) {
            return reject(WindowRejection.SETTINGS_SURFACE)
        }
        return window
    }

    private fun classifyBlocker(window: AccessibilityWindowInfo): WindowBlocker = when (window.type) {
        AccessibilityWindowInfo.TYPE_SYSTEM -> WindowBlocker.SYSTEM
        AccessibilityWindowInfo.TYPE_APPLICATION -> WindowBlocker.APPLICATION
        AccessibilityWindowInfo.TYPE_INPUT_METHOD -> WindowBlocker.INPUT_METHOD
        AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY -> {
            // The live ID is diagnostic only. The gate still uses the attach-time ID above.
            val liveId = runCatching {
                overlay?.takeIf { it.isAttachedToWindow }?.createAccessibilityNodeInfo()?.let { node ->
                    try {
                        node.windowId
                    } finally {
                        release(node)
                    }
                } ?: -1
            }.getOrDefault(-1)
            when {
                window.id >= 0 && (window.id == overlayWindow || window.id == liveId) -> WindowBlocker.OWN_OVERLAY
                liveId >= 0 -> WindowBlocker.OTHER_OVERLAY
                else -> WindowBlocker.UNVERIFIED_ACCESSIBILITY_OVERLAY
            }
        }
        else -> WindowBlocker.OTHER
    }

    private fun withEligibleRoot(target: FeasibilitySurface, inspect: (AccessibilityNodeInfo, Rect) -> Unit): Boolean {
        val window = eligibleWindow(target) ?: return false
        val root = activeRoot()
        if (root == null) {
            binding.clear()
            revokeEligibility()
            return false
        }
        try {
            if (root.windowId != window.id || root.packageName?.toString() != target.packageName ||
                root.isPassword || root.isEditable) {
                binding.clear()
                revokeEligibility()
                return false
            }
            inspect(root, Rect().also(window::getBoundsInScreen))
            return true
        } finally {
            release(root)
        }
    }

    // Fixed codes, role names, numbers and booleans only. Logged when the code changes.
    private fun logReject(code: String) {
        if (code == lastReject) return
        lastReject = code
        Log.i(TAG, "waReject=$code")
    }

    // Keep only a window and surface kind between scans. All nodes are scan-local.
    private fun whatsAppCheck(window: AccessibilityWindowInfo?, header: AccessibilityNodeInfo? = null): WhatsAppCheck? {
        val target = FeasibilitySurface.WHATSAPP
        if (window == null || surface != target || !binding.isBound(window.id)) return null
        val acquired = mutableListOf<AccessibilityNodeInfo>()
        try {
            val root = activeRoot() ?: return null
            acquired.add(root)
            fun owned(node: AccessibilityNodeInfo) = node.windowId == window.id &&
                node.packageName?.toString() == target.packageName && !node.isPassword && !node.isEditable
            if (!owned(root)) { logReject("ROOT_NOT_OWNED"); return null }
            if (binding.documentPreview) return WhatsAppCheck(window.id, WhatsAppSurface.PREVIEW)
            if (!window.isFocused) { logReject("WINDOW_NOT_FOCUSED"); return null }
            val bounds = Rect().also(window::getBoundsInScreen)
            // Unrelated branches (including the composer) can only block a check.
            // Never read their values or use them as positive role evidence.
            fun rawBounds(node: AccessibilityNodeInfo): ScreenBox? {
                if (node.windowId != window.id || node.packageName?.toString() != target.packageName ||
                    node.isPassword) return null
                val box = Rect().also(node::getBoundsInScreen)
                return ScreenBox(box.left, box.top, box.right, box.bottom)
            }
            val kind = conversationSurface(
                root = root,
                window = ScreenBox(bounds.left, bounds.top, bounds.right, bounds.bottom),
                matches = matches@{ role ->
                    val id = "${target.packageName}:id/${role.ids.single()}"
                    val nodes = root.findAccessibilityNodeInfosByViewId(id).orEmpty()
                    acquired.addAll(nodes)
                    val hidden = nodes.any { it != root && owned(it) && !it.isVisibleToUser }
                    whatsAppVisibility.hiddenRole(role, hidden, SystemClock.elapsedRealtime())?.let {
                        Log.i(TAG, "waHiddenRole=$it")
                    }
                    if (role == FeasibilityControl.CHAT_HEADER && header != null && nodes.singleOrNull() != header) {
                        return@matches emptyList()
                    }
                    nodes
                },
                parent = { it.parent?.also(acquired::add) },
                children = { it.childCount },
                childAt = { node, index -> node.getChild(index)?.also(acquired::add) },
                safe = { node ->
                    owned(node) && node.isVisibleToUser && node.isEnabled
                },
                bounds = ::rawBounds,
                onReject = ::logReject,
                ignorable = { node ->
                    owned(node) && ignorableSibling(
                        node.viewIdResourceName, node.className?.toString(), node.childCount,
                        node.isVisibleToUser, Rect().also(node::getBoundsInScreen).isEmpty,
                    )
                },
            ) ?: return null
            lastReject = null
            return WhatsAppCheck(window.id, kind)
        } catch (e: RuntimeException) {
            logReject("EXCEPTION type=${e.javaClass.simpleName}")
            return null
        } finally {
            acquired.forEach(::release)
        }
    }

    private fun updateEligibility(snapshot: List<AccessibilityWindowInfo> = windowSnapshot()): Boolean {
        val target = surface ?: return false
        var reason: WindowRejection? = null
        var blockingWindow: AccessibilityWindowInfo? = null
        val window = eligibleWindow(target, snapshot) { rejection, blocker ->
            reason = rejection
            blockingWindow = blocker
        }
        var eligible = window != null
        if (target == FeasibilitySurface.WHATSAPP) {
            val live = whatsAppCheck(window)
            whatsAppGate.update(live)
            if (eligible && live == null) reason = WindowRejection.WHATSAPP_SURFACE_UNVERIFIED
            eligible = live != null
        }
        val diagnostic = EligibilityDiagnostic(eligible, reason, blockingWindow?.let(::classifyBlocker))
        if (eligibilityLog.shouldLog(diagnostic, SystemClock.elapsedRealtime())) {
            Log.i(
                TAG,
                "eligible=$eligible surface=$target reason=${reason ?: "none"} " +
                    "blocker=${diagnostic.blocker ?: "none"} bound=${binding.hasBound} " +
                    "pending=${binding.hasPending} ${callbackCounts()}",
            )
        }
        probeButton?.isEnabled = eligible
        micButton?.isEnabled = eligible && audio != null
        if (!eligible || !binding.isBound(calculatorWindow)) resetCalculator()
        if (pointer >= 0) {
            val captureEligible = eligible && microphoneAllowed() && withEligibleRoot(target) { _, _ -> }
            press.stopReason(SystemClock.elapsedRealtime(), captureEligible)?.let(::cancelPress)
        }
        return eligible && binding.hasBound
    }

    private fun resetCalculator() {
        calculatorDisplay.reset()
        calculatorWindow = -1
    }

    private fun inspectScreen(target: FeasibilitySurface) {
        if (surface != target) return
        try {
            if (target == FeasibilitySurface.WHATSAPP && !whatsAppGate.permits(whatsAppCheck(eligibleWindow(target)))) {
                revokeEligibility()
                return
            }
            if (!withEligibleRoot(target) { root, windowBounds ->
                var header = TestHeader.UNKNOWN
                val resultReports = mutableListOf<ResultNodeReport>()
                val preview = binding.documentPreview
                val previewReports = mutableListOf<PreviewCounts>()
                val observation = screenEvidence(target, preview) { id ->
                    val matches = root.findAccessibilityNodeInfosByViewId(id).orEmpty()
                    try {
                        val resultKind = CalculatorResultKind.entries.firstOrNull { id.endsWith(":id/${it.id}") }
                        val report = resultKind?.let { ResultNodeReport(it, matches.size).also(resultReports::add) }
                        val counts = if (preview) PreviewCounts.forId(id)?.also(previewReports::add) else null
                        val visible = matches.filter { node ->
                            val bounds = Rect().also(node::getBoundsInScreen)
                            val rejection = controlRejection(
                                sameWindow = node.windowId == root.windowId,
                                samePackage = node.packageName?.toString() == target.packageName,
                                visible = node.isVisibleToUser,
                                enabled = node.isEnabled,
                                password = node.isPassword,
                                emptyBounds = bounds.isEmpty,
                                withinWindow = windowBounds.contains(bounds),
                                editable = node.isEditable,
                            )
                            counts?.record(rejection)
                            if (rejection != null) report?.reject(rejection)
                            rejection == null
                        }
                        if (id == "com.whatsapp:id/conversation_contact_name") {
                            val node = visible.singleOrNull()
                            val live = if (node != null) whatsAppCheck(eligibleWindow(target), node) else null
                            header = whatsAppGate.header(live) { node?.text } ?: run {
                                revokeEligibility()
                                TestHeader.UNKNOWN // The revoked grant also prevents publication.
                            }
                        }
                        visible.size
                    } finally {
                        matches.forEach(::release)
                    }
                }
                val current = eligibleWindow(target)
                if (current?.id != root.windowId || preview != binding.documentPreview ||
                    (target == FeasibilitySurface.WHATSAPP && !whatsAppGate.permits(whatsAppCheck(current)))) {
                    if (target == FeasibilitySurface.WHATSAPP) revokeEligibility()
                    resetCalculator()
                    Log.i(TAG, "screen stale")
                    return@withEligibleRoot
                }
                calculatorWindow = root.windowId
                val detail = when {
                    binding.documentPreview -> "documentPreview=true"
                    target == FeasibilitySurface.WHATSAPP -> "testHeader=$header"
                    else -> "resultChanged=unavailable " +
                        calculatorDisplay.observe(root.windowId, resultReports)
                }
                val results = if (preview) previewReports.joinToString(" ") { it.summary() }
                    else resultReports.joinToString(" ") { it.summary() }
                val suffix = if (results.isEmpty()) "" else " $results"
                Log.i(TAG, "screen surface=$target $observation $detail ${callbackCounts()}$suffix")
            }) {
                resetCalculator()
                Log.i(TAG, "screen blocked")
            }
        } catch (_: RuntimeException) {
            if (target == FeasibilitySurface.WHATSAPP) revokeEligibility() else resetCalculator()
            Log.i(TAG, "screen unavailable")
        }
    }

    private fun showPanel(target: FeasibilitySurface) {
        val panel = LinearLayout(this)
        fun button(label: String) = Button(this).also { it.text = label; panel.addView(it) }
        if (target != FeasibilitySurface.SETTINGS) {
            probeButton = button("M0 Check").apply {
                isEnabled = false
                setOnClickListener { inspectScreen(target) }
            }
        }
        if (target != FeasibilitySurface.WHATSAPP) {
            micButton = button("M0 Hold mic").apply {
                isEnabled = false
                setOnTouchListener { view, event ->
                    when (event.actionMasked) {
                        MotionEvent.ACTION_DOWN -> {
                            downX = event.x
                            downY = event.y
                            val owner = audio
                            if (owner != null && microphoneAllowed() && withEligibleRoot(target) { _, _ -> } &&
                                press.start(SystemClock.elapsedRealtime(), ready = true)) {
                                if (owner.startCapture(checkNotNull(press.startedAt))) {
                                    pointer = event.getPointerId(0)
                                    text = "M0 Recording"
                                } else press.cancel()
                            }
                        }
                        MotionEvent.ACTION_MOVE -> if (
                            event.x !in 0f..view.width.toFloat() || event.y !in 0f..view.height.toFloat() ||
                            kotlin.math.abs(event.x - downX) > 48 * resources.displayMetrics.density ||
                            kotlin.math.abs(event.y - downY) > 48 * resources.displayMetrics.density
                        ) cancelPress("drag")
                        MotionEvent.ACTION_UP -> {
                            if (pointer == event.getPointerId(0)) view.performClick()
                            cancelPress(press.stopReason(SystemClock.elapsedRealtime(), eligible = true) ?: "release")
                        }
                        MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> cancelPress("touch_cancel")
                    }
                    true
                }
                setOnClickListener { /* Capture requires an owned, active touch press. */ }
            }
        }
        button("M0 Stop").setOnClickListener { stop("overlay_stop") }
        overlay = panel
        panel.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(view: View) {
                val node = view.createAccessibilityNodeInfo()
                try {
                    overlayWindow = node.windowId
                } finally {
                    release(node)
                }
            }

            override fun onViewDetachedFromWindow(view: View) {
                overlayWindow = -1
                if (surface != null) stop("overlay_lost")
            }
        })
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT,
        ).apply { gravity = Gravity.TOP or Gravity.END }
        getSystemService(WindowManager::class.java).addView(panel, params)
    }

    internal fun captureDeadline(service: FeasibilityMicrophone) {
        if (audio === service && pointer >= 0) cancelPress("deadline")
    }

    private fun cancelPress(reason: String) {
        pointer = -1
        press.cancel()
        audio?.stopCapture(reason)
        micButton?.text = "M0 Hold mic"
    }

    internal fun stop(reason: String) {
        val target = surface ?: return
        surface = null
        main.removeCallbacks(watchdog)
        cancelPress(reason)
        audio = null
        if (target != FeasibilitySurface.WHATSAPP) stopService(Intent(this, FeasibilityMicrophone::class.java))
        overlay?.let {
            if (it.isAttachedToWindow) getSystemService(WindowManager::class.java).removeViewImmediate(it)
        }
        overlay = null
        probeButton = null
        micButton = null
        binding.clear()
        whatsAppGate.invalidate()
        whatsAppVisibility = WhatsAppVisibilityLog()
        bindingLogs = 0
        lastReject = null
        overlayWindow = -1
        resetCalculator()
        listen(false)
        Log.i(TAG, "stopped reason=$reason ${callbackCounts()}")
        eligibilityLog = EligibilityLog()
        acceptedWindowStateCallbacks = 0
        windowListCallbacks = 0
    }

    override fun onInterrupt() = stop("accessibility_interrupted")

    override fun onDestroy() {
        stop("accessibility_disconnected")
        if (connected === this) connected = null
        super.onDestroy()
    }

    @Suppress("DEPRECATION")
    private fun release(node: AccessibilityNodeInfo) {
        if (Build.VERSION.SDK_INT < 33) node.recycle()
    }

    internal companion object {
        const val TAG = "SahajM0"
        var connected: ScreenFeasibilityProbe? = null
            private set
    }
}

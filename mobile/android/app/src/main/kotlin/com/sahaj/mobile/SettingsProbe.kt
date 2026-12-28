package com.sahaj.mobile

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.ComponentName
import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.FrameLayout
import android.widget.TextView
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import com.sahaj.mobile.assistance.Observation
import com.sahaj.mobile.assistance.Reason
import com.sahaj.mobile.assistance.ScreenSnapshot
import com.sahaj.mobile.assistance.Target
import com.sahaj.mobile.assistance.ScreenObserver
import com.sahaj.mobile.assistance.TargetResolver
import com.sahaj.mobile.assistance.adapters.SettingsAdapter
import com.sahaj.mobile.assistance.ScreenWindow
import com.sahaj.mobile.assistance.adapters.SettingsNodes
import com.sahaj.mobile.assistance.adapters.SettingsShadow

class SettingsProbe : AccessibilityService() {
    private val shadow = SettingsShadow(SettingsNodes, SystemClock::elapsedRealtime)
    private val activeObserver = ScreenObserver(SettingsNodes, SystemClock::elapsedRealtime)
    private val activeResolver = TargetResolver(activeObserver)
    private var outline: View? = null
    private var verifiedEvidence: Target? = null
    private var actions: View? = null
    private var overlayMicButton: Button? = null
    private var actionsId = -1
    private var actionsRegion: Rect? = null
    private var actionsContent: Pair<Boolean, String>? = null
    private var caption: TextView? = null
    private var overlayBounds: Rect? = null
    private var outlinedBounds: Rect? = null
    private var lastResult = ""
    private var events = 0
    private var nextDiagnostic = 0L
    private var shortcutObscuredTarget = false
    private var includeLayouts = false
    private val traceAttempts = IntArray(2)

    override fun onServiceConnected() {
        ProbeSession.debugBuild = applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0
        listenForScreenEvents(false)
        if (ProbeSession.observer !== this) ProbeSession.stop("Accessibility service reconnected.")
        ProbeSession.observer = this
        probeLog("accessibility connected")
    }

    fun expectDisplay() {
        activeObserver.invalidate()
        shadow.reset()
        observationToken = ProbeSession.generation
        orientation = resources.configuration.orientation
        traceAttempts.fill(0)
        events = 0
        nextDiagnostic = 0
        lastResult = ""
        listenForScreenEvents(true)
        probeLog("session awaiting Display Settings")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        if (ProbeSession.observer !== this || !ProbeSession.observing) return
        events++
        if (events == 1 || events % 100 == 0) {
            val source = when (event.packageName?.toString()) {
                SETTINGS -> "settings"
                SYSTEM_UI -> "system"
                packageName -> "self"
                else -> "other"
            }
            probeLog("event count=$events type=${event.eventType} source=$source")
        }
        // Event senders include overlays and outgoing activities. Validate the live window instead.
        if (event.packageName?.toString() != packageName) {
            activeObserver.invalidate(keepStability = true)
            if (event.eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) shadow.contentChanged()
            else shadow.invalidate()
        }
        inspect(event.eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)
    }

    private fun diagnostic(result: String) {
        val now = SystemClock.elapsedRealtime()
        val selectionChanged = result.substringAfter("method=", result.substringBefore(' ')) !=
            lastResult.substringAfter("method=", lastResult.substringBefore(' '))
        if (result == lastResult || (!selectionChanged && now < nextDiagnostic)) return
        probeLog(result)
        nextDiagnostic = now + 500
        lastResult = result
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (ProbeSession.observer !== this || !ProbeSession.observing) return
        probeLog("configuration changed")
        finishShadowInterval()
        activeObserver.invalidate()
        clearHighlight("CONFIGURATION")
        clearActions()
        ProbeSession.noTarget()
        inspect()
    }

    private var orientation = Configuration.ORIENTATION_UNDEFINED
    private var observationToken = -1L

    // A window callback can precede the configuration callback. Consult current
    // resources before expiry validation and consume each real orientation change once.
    private fun checkOrientation() {
        val current = resources.configuration.orientation
        if (current == Configuration.ORIENTATION_UNDEFINED || current == orientation) return
        val previous = orientation
        orientation = current
        if (previous == Configuration.ORIENTATION_UNDEFINED) return
        shadow.invalidate()
        activeObserver.invalidate()
        clearHighlight("ROTATION")
        nextScan = 0L
        ProbeSession.rotation(this, observationToken)
    }

    private var nextScan = 0L
    private var lastWindowId = -1
    private var outlineId = -1

    fun inspect(contentEvent: Boolean = false) {
        if (ProbeSession.observer !== this || !ProbeSession.observing || observationToken != ProbeSession.generation) return
        try {
            checkOrientation()
            if (!ProbeSession.validate()) return
            val snapshot = windows
            try {
                inspectWindows(snapshot, contentEvent)
            } finally {
                @Suppress("DEPRECATION")
                if (android.os.Build.VERSION.SDK_INT < 33) snapshot.forEach { it.recycle() }
            }
        } catch (_: RuntimeException) {
            probeLog("inspection failure")
            ProbeSession.stop("Android could not verify the font size control.")
        }
    }

    private class Foreground(
        val window: AccessibilityWindowInfo?, val content: Rect, val shortcut: Rect?, val facts: List<WindowFacts>,
    ) {
        val selection = selectWindow(facts)
    }

    private fun foreground(snapshot: List<AccessibilityWindowInfo>): Foreground {
        val window = snapshot.singleOrNull { it.isActive }
        val content = Rect()
        window?.getBoundsInScreen(content)
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            val metrics = getSystemService(WindowManager::class.java).currentWindowMetrics
            val bars = metrics.windowInsets.getInsetsIgnoringVisibility(
                android.view.WindowInsets.Type.systemBars() or android.view.WindowInsets.Type.displayCutout(),
            )
            val safe = Rect(metrics.bounds).apply { inset(bars) }
            if (!content.intersect(safe)) content.setEmpty()
        }
        val contentBox = ScreenBox(content.left, content.top, content.right, content.bottom)
        var shortcut: Rect? = null
        val facts = snapshot.map {
            val bounds = Rect().also(it::getBoundsInScreen)
            val system = it.type == AccessibilityWindowInfo.TYPE_SYSTEM
            val edge = system && edgeShortcut(contentBox, ScreenBox(bounds.left, bounds.top, bounds.right, bounds.bottom))
            if (edge) shortcut = bounds
            WindowFacts(
                it.layer, it.isActive, it.isFocused,
                it.type == AccessibilityWindowInfo.TYPE_APPLICATION,
                system,
                it.type == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY &&
                    ((outlineId >= 0 && it.id == outlineId && outline?.isAttachedToWindow == true) ||
                        (actionsId >= 0 && it.id == actionsId && actions?.isAttachedToWindow == true)),
                bounds.isEmpty || content.isEmpty || Rect.intersects(bounds, content), edge,
            )
        }
        return Foreground(window, content, shortcut, facts)
    }

    private fun inspectWindows(snapshot: List<AccessibilityWindowInfo>, contentEvent: Boolean) {
        val live = foreground(snapshot)
        val window = live.window
        val content = live.content
        val shortcut = live.shortcut
        val selection = live.selection
        if (selection != Selection.APPLICATION || window == null || content.isEmpty) {
            shadow.invalidate()
            activeObserver.invalidate()
            clearActions()
            clearHighlight(if (selection == Selection.SYSTEM) "SYSTEM_UI" else "WINDOW")
            diagnostic(windowDiagnostic(selection, live.facts, content.isEmpty))
            ProbeSession.identify(if (selection == Selection.SYSTEM) Screen.SYSTEM else Screen.UNKNOWN)
            setLayoutNodes(false)
            return
        }
        val root = if (ProbeSession.guidanceMode) rootInActiveWindow
            else if (android.os.Build.VERSION.SDK_INT >= 33) window.getRoot(0) else window.root
        if (root == null) {
            shadow.invalidate()
            activeObserver.invalidate()
            clearActions()
            clearHighlight("MISSING_ROOT")
            diagnostic("window=MISSING_ROOT")
            ProbeSession.identify(Screen.UNKNOWN)
            setLayoutNodes(false)
            return
        }
        try {
            val source = root.packageName?.toString()
            val screen = classifyRoot(source, packageName, root.windowId == window.id,
                if (source == SETTINGS) window.title else null)
            if (lastWindowId != window.id) {
                shadow.invalidate()
                activeObserver.invalidate()
                clearActions()
                clearHighlight("WINDOW_REPLACED")
                ProbeSession.noTarget()
                lastWindowId = window.id
                nextScan = 0
            }
            if (screen != Screen.FONT) {
                activeObserver.invalidate()
                clearHighlight(screen.name)
            }
            if (!ProbeSession.identify(screen)) {
                if (screen == Screen.DISPLAY) showActions(content, null, shortcut, ProbeSession.generation)
                else clearActions()
                shadow.invalidate()
                setLayoutNodes(false)
                val reason = when {
                    source.isNullOrEmpty() -> "MISSING_OWNER"
                    source == SETTINGS && root.windowId != window.id -> "ROOT_WINDOW_MISMATCH"
                    screen == Screen.UNKNOWN -> "MISSING_TITLE"
                    else -> screen.name
                }
                diagnostic("window=$reason")
                return
            }
            val now = SystemClock.elapsedRealtime()
            // Validate every event, but coalesce content bursts. The watchdog always rescans.
            if (contentEvent && now < nextScan && ProbeSession.verified &&
                outlinedBounds?.let { shortcut?.let { button -> Rect.intersects(button, it) } } != true) return
            nextScan = now + 100
            val token = ProbeSession.generation
            ProbeSession.noteInspection()
            val layouts = includeLayouts
            val target = findFontSize(root, window)
            if (!ProbeSession.goalComplete) {
                if (ProbeSession.assistanceMode) {
                    resolveAssistance(live, window, root, target, token, layouts == includeLayouts)
                } else handleLegacyTarget(target, shortcut, content, token, window)
            }
            if (target != null) showActions(content, target, shortcut, token)
            else clearActions()
            if (layouts != includeLayouts) shadow.invalidate()
            else if (ProbeSession.debugBuild && ProbeSession.observing) {
                compareShadow(live, window, root, token, target)
            }
        } finally {
            releaseNode(root)
        }
    }

    private fun resolveAssistance(
        live: Foreground, window: AccessibilityWindowInfo, root: AccessibilityNodeInfo,
        legacy: Rect?, token: Long, layoutUnchanged: Boolean,
    ) {
        fun reject(reason: String) {
            // Keep the new walk's history while it earns stability.
            if (reason != Reason.SETTLING.name) activeObserver.invalidate()
            diagnostic("eligible reason=$reason action=retire")
            clearHighlight(reason)
            ProbeSession.noTarget()
        }
        if (legacy == null || !layoutUnchanged) {
            reject(if (layoutUnchanged) "MISSING" else "NEEDS_LAYOUT")
            return
        }
        val expected = shadowWindow(live, window, token)
        val observation = try {
            observeAssistance(expected, root, token)
        } catch (_: RuntimeException) {
            reject("UNAVAILABLE")
            return
        }
        val snapshot = observation.snapshot
        val resolution = snapshot?.let { activeResolver.resolve(it, SettingsAdapter::fontSize) }
        val target = resolution?.target
        val reason = observation.rejection ?: checkNotNull(resolution).reason
        if (target != null && target.box == legacy.box()) {
            handleLegacyTarget(legacy, live.shortcut, live.content, token, window)
            if (ProbeSession.verified && outline?.isLaidOut == true && outlinedBounds == legacy) {
                verifiedEvidence = target
            }
        } else if (mayKeepAttached(
                reason, verifiedEvidence, snapshot, legacy.box(), SystemClock.elapsedRealtime(),
                ProbeSession.verified && outline?.isAttachedToWindow == true &&
                    outline?.isLaidOut == true && outlinedBounds == legacy,
            )
        ) {
            diagnostic("eligible reason=$reason action=keep_attached")
        } else {
            reject(if (target != null) "GEOMETRY" else reason.name)
        }
    }

    private fun observeAssistance(expected: ScreenWindow, root: AccessibilityNodeInfo, token: Long): Observation {
        val observation = activeObserver.observe(expected, root) { stillCurrent(expected, token) }
        if (observation.rejection != Reason.STALE || !stillCurrent(expected, token)) return observation

        // Reacquire the native root. The rejected walk grants no authority.
        val fresh = rootInActiveWindow ?: return observation
        return try {
            val retried = activeObserver.observe(expected, fresh) { stillCurrent(expected, token) }
            diagnostic("eligible reason=STALE action=retry result=${retried.rejection ?: "COMPLETE"}")
            retried
        } finally {
            releaseNode(fresh)
        }
    }

    private fun handleLegacyTarget(
        target: Rect?, shortcut: Rect?, content: Rect, token: Long, window: AccessibilityWindowInfo,
    ) {
        val obscured = target != null && shortcut?.let { Rect.intersects(it, target) } == true
        if (obscured && !shortcutObscuredTarget) probeLog("target obscured by system shortcut")
        shortcutObscuredTarget = obscured
        if (target == null) {
            ProbeSession.noTarget()
            return
        }
        if (ProbeSession.guidanceMode) {
            val config = resources.configuration
            val visible = !obscured && content.contains(target)
            if (ProbeSession.observeGuidanceTarget(window.id, config.fontScale, config.densityDpi, visible) &&
                showHighlight(target, token, content, shortcut)) {
                ProbeSession.reportTarget(token)
            }
            return
        }
        if (obscured) {
            ProbeSession.noTarget("The system shortcut covers Font size. Move the shortcut away to resume.")
        }
        // A fresh semantic match can verify font scale even if the overlay cannot be shown.
        val config = resources.configuration
        if (!ProbeSession.observeVerifiedFontScale(token, config.fontScale, config.densityDpi)) return
        if (!obscured && showHighlight(target, token, content, shortcut)) {
            ProbeSession.reportTarget(token)
        }
    }

    private fun Rect.box() = ScreenBox(left, top, right, bottom)

    private fun shadowWindow(live: Foreground, window: AccessibilityWindowInfo, token: Long): ScreenWindow {
        val config = resources.configuration
        return ScreenWindow(
            ProbeSession.permitsShadow(this, token), live.selection, window.isFocused, Screen.FONT,
            window.id, if (android.os.Build.VERSION.SDK_INT >= 33) window.displayId else 0,
            Rect().also(window::getBoundsInScreen).box(), live.content.box(), live.shortcut?.box(),
            config.fontScale, config.densityDpi,
        )
    }

    // The legacy decision is already final. Borrow the scan root, then verify against fresh windows.
    private fun compareShadow(
        live: Foreground, window: AccessibilityWindowInfo, root: AccessibilityNodeInfo, token: Long, target: Rect?,
    ) {
        try {
            val expected = shadowWindow(live, window, token)
            val visible = target?.takeIf { live.content.contains(it) &&
                live.shortcut?.let { shortcut -> Rect.intersects(it, shortcut) } != true }
            shadow.compare(expected, root, visible?.box()) { stillCurrent(expected, token) }?.let(::probeLog)
        } catch (_: RuntimeException) {
            probeLog(shadow.unavailable())
        }
    }

    private fun stillCurrent(expected: ScreenWindow, token: Long): Boolean {
        val snapshot = windows
        try {
            val live = foreground(snapshot)
            val window = live.window ?: return false
            if (shadowWindow(live, window, token) != expected || classifyTitle(window.title) != Screen.FONT) return false
            val root = rootInActiveWindow ?: return false
            try {
                val meta = SettingsNodes.metadata(root, expected)
                return meta.owned && !meta.restricted && meta.visible && meta.enabled
            } finally {
                releaseNode(root)
            }
        } finally {
            @Suppress("DEPRECATION")
            if (android.os.Build.VERSION.SDK_INT < 33) snapshot.forEach { it.recycle() }
        }
    }

    private fun findFontSize(root: AccessibilityNodeInfo, window: AccessibilityWindowInfo): Rect? {
        val windowBounds = Rect().also(window::getBoundsInScreen)
        var visited = 0
        var rawRanges = 0
        var skipped = 0
        var failure: String? = null
        // One complete path report per mode. Bound the cost even for a partial tree.
        val mode = if (includeLayouts) 1 else 0
        val trace = if (ProbeSession.debugBuild && traceAttempts[mode] < 4) {
            traceAttempts[mode]++
            StructureTrace(windowBounds)
        } else null
        fun scan(node: AccessibilityNodeInfo, depth: Int): Control? {
            if (++visited > 200 || depth > 24) failure = "limit"
            else if (node.packageName?.toString() != SETTINGS || node.isPassword || node.isEditable) {
                failure = "restricted"
            }
            if (failure != null) return null
            if (!node.isVisibleToUser) {
                trace?.hidden(node)
                skipped++
                return null
            }
            val part = FontTarget.part(node.viewIdResourceName, normalize(node.text), normalize(node.contentDescription))
            trace?.visit(node, part, visited, depth)
            val range = node.rangeInfo
            var labels = labelKind(node)
            if (range != null) {
                rawRanges++
                if (!range.min.isFinite() || !range.max.isFinite() || !range.current.isFinite() || range.max <= range.min || range.current !in range.min..range.max) {
                    failure = "invalid-range"
                    return null
                }
                labels = labels or linkedLabel(node)
            }
            val box = if (range != null || part == Part.FRAME) {
                val rect = Rect().also(node::getBoundsInScreen)
                if (windowBounds.contains(rect)) ScreenBox(rect.left, rect.top, rect.right, rect.bottom) else null
            } else null
            val children = mutableListOf<Control>()
            for (index in 0 until node.childCount) {
                if (failure != null) break
                val child = node.getChild(index)
                if (child == null) {
                    failure = "missing-child"
                    break
                }
                try {
                    scan(child, depth + 1)?.let(children::add)
                } finally {
                    releaseNode(child)
                }
            }
            return Control(part, box, range != null, labels, children, node.isEnabled)
        }
        val tree = scan(root, 0)
        val result = FontTarget.resolve(tree ?: Control(), tree == null || failure != null)
        diagnostic("target scan nodes=$visited hidden=$skipped nativeRanges=$rawRanges " +
            "filter=${failure ?: "ok"} ${result.diagnostic}")
        if (trace != null && failure == null && (trace.hasFontEvidence || traceAttempts[mode] == 4)) {
            probeLog(trace.summary(includeLayouts))
            traceAttempts[mode] = 4
        }
        // Never infer geometry from endpoints. Ask Android for otherwise omitted layout
        // nodes, then revalidate window, page and control on a subsequent fresh scan.
        if (result.needsLayoutNodes && !includeLayouts) setLayoutNodes(true)
        return result.box?.let { Rect(it.left, it.top, it.right, it.bottom) }
    }

    private fun setLayoutNodes(enabled: Boolean) {
        if (includeLayouts == enabled) return
        val info = serviceInfo ?: return
        val flag = AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS
        info.flags = if (enabled) info.flags or flag else info.flags and flag.inv()
        serviceInfo = info
        includeLayouts = enabled
        if (android.os.Build.VERSION.SDK_INT >= 33) clearCache()
        probeLog("layout nodes enabled=$enabled")
    }

    // Local ordinals identify shared ancestors within this scan only. No raw labels,
    // resource names, class strings, coordinates or Android objects leave the traversal.
    private class StructureTrace(private val window: Rect) {
        private val path = arrayOfNulls<String>(25)
        private val paths = mutableListOf<String>()
        private var frames = 0
        private var titles = 0
        private var endpoints = 0
        private var hiddenFrames = 0
        private var hiddenBranches = 0
        var hasFontEvidence = false
            private set

        fun hidden(node: AccessibilityNodeInfo) {
            if (node.childCount > 0) hiddenBranches++
            if (FontTarget.part(node.viewIdResourceName, "", "") == Part.FRAME) hiddenFrames++
        }

        fun visit(node: AccessibilityNodeInfo, part: Part, ordinal: Int, depth: Int) {
            val role = when (node.className?.toString()) {
                "android.widget.RelativeLayout" -> "relative"
                "android.widget.LinearLayout" -> "linear"
                "android.widget.FrameLayout" -> "frame"
                "androidx.recyclerview.widget.RecyclerView" -> "list"
                "android.widget.Button" -> "button"
                "android.widget.TextView" -> "text"
                else -> "other"
            }
            val rect = Rect().also(node::getBoundsInScreen)
            val valid = !rect.isEmpty && window.contains(rect)
            if (part == Part.FRAME) frames++
            if (part == Part.FONT_TITLE || part == Part.OTHER_TITLE) titles++
            if (part == Part.MINUS || part == Part.PLUS || part == Part.OTHER_BUTTON) endpoints++
            path[depth] = "$ordinal/$role/${node.childCount}" + (if (valid) "" else "!bounds") +
                (if (part == Part.FRAME) "/slider" else "")
            if (part == Part.FONT_TITLE || part == Part.PLUS || part == Part.MINUS) {
                hasFontEvidence = true
                if (paths.size < 4) paths += "$part=" + path.take(depth + 1).joinToString(">")
            }
        }

        fun summary(layouts: Boolean) = "structure layouts=$layouts titles=$titles endpoints=$endpoints " +
            "frames=$frames hiddenFrames=$hiddenFrames " +
            "hiddenBranches=$hiddenBranches " + paths.joinToString(" ")
    }

    private fun showHighlight(bounds: Rect, token: Long, content: Rect, shortcut: Rect?): Boolean {
        // During relayout a valid semantic frame can still be outside the live viewport.
        if (bounds.isEmpty || !content.contains(bounds)) {
            clearHighlight("BOUNDS")
            ProbeSession.noTarget()
            return false
        }
        val text = ProbeSession.overlayCaption()
        val captionHeight = (resources.displayMetrics.density * 52).toInt()
        val region = Rect(bounds)
        val captionArea = Rect(bounds.left, bounds.top - captionHeight, bounds.right, bounds.top)
        val showCaption = text != null && content.contains(captionArea) &&
            shortcut?.let { Rect.intersects(it, captionArea) } != true
        if (ProbeSession.guidanceMode && !showCaption) {
            clearHighlight("CAPTION_BOUNDS")
            ProbeSession.acceptedOverlayLost()
            return false
        }
        if (showCaption) region.top = captionArea.top
        val current = outline
        if (current != null && outlinedBounds == bounds && overlayBounds == region) {
            caption?.let { if (it.text != text) it.text = text }
            if (!current.isAttachedToWindow || !current.isLaidOut) {
                ProbeSession.acceptedOverlayLost()
                return false
            }
            val location = IntArray(2)
            current.getLocationOnScreen(location)
            if (location[0] == region.left && location[1] == region.top &&
                current.width == region.width() && current.height == region.height()) return true
            ProbeSession.stop("The highlight could not be aligned.")
            return false
        }
        if (current != null) {
            clearHighlight("GEOMETRY")
            if (ProbeSession.acceptedOverlayLost()) return false
            if (!ProbeSession.guidanceMode) ProbeSession.noTarget()
        }
        val manager = getSystemService(WindowManager::class.java)
        val params = WindowManager.LayoutParams(
            region.width(), region.height(), WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.LEFT
            x = region.left
            y = region.top
            if (android.os.Build.VERSION.SDK_INT >= 30) setFitInsetsTypes(0)
        }
        try {
            val view = FrameLayout(this).apply {
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                    override fun onViewAttachedToWindow(view: View) {
                        if (outline !== view || ProbeSession.generation != token) return
                        val info = view.createAccessibilityNodeInfo()
                        try {
                            outlineId = info.windowId
                        } finally {
                            releaseNode(info)
                        }
                        probeLog("overlay attached touchable=false")
                    }

                    override fun onViewDetachedFromWindow(view: View) {
                        if (outline === view && ProbeSession.generation == token) {
                            outline = null
                            verifiedEvidence = null
                            probeLog("overlay removed reason=DETACHED")
                            caption = null
                            overlayBounds = null
                            outlineId = -1
                            outlinedBounds = null
                            ProbeSession.noTarget()
                        }
                    }
                })
                val border = View(this@SettingsProbe).apply {
                    background = GradientDrawable().apply {
                        setColor(Color.TRANSPARENT)
                        setStroke((resources.displayMetrics.density * 3).toInt(), Color.CYAN)
                    }
                }
                addView(border, FrameLayout.LayoutParams(bounds.width(), bounds.height(), Gravity.BOTTOM))
                if (showCaption) {
                    caption = TextView(this@SettingsProbe).apply {
                        setText(text)
                        setTextColor(Color.WHITE)
                        setBackgroundColor(0xff162329.toInt())
                        gravity = Gravity.CENTER
                        textSize = 14f
                        maxLines = 2
                        ellipsize = android.text.TextUtils.TruncateAt.END
                    }.also { addView(it, FrameLayout.LayoutParams(region.width(), captionHeight)) }
                }
            }
            outline = view
            outlinedBounds = Rect(bounds)
            overlayBounds = region
            manager.addView(view, params)
            probeLog("overlay requested")
            // Only a later, independently verified scan may promote a laid-out view.
            return false
        } catch (_: RuntimeException) {
            probeLog("overlay failure")
            ProbeSession.stop("Android could not draw the accessibility highlight.")
            return false
        }
    }

    private fun showActions(content: Rect, target: Rect?, shortcut: Rect?, token: Long) {
        if (!ProbeSession.canShowActions(token)) {
            clearActions()
            return
        }
        fun dp(value: Int) = (value * resources.displayMetrics.density + 0.5f).toInt()
        val completed = ProbeSession.goalComplete
        val language = ProbeSession.completionLanguage
        val handoff = ProbeSession.guidanceHandoff
        val showMic = ProbeSession.overlayMicTest && !completed && !handoff && target != null
        val key = completed to "$language:$handoff:$showMic"
        val localized = language != "en"
        val panel = (if (actionsContent == key) actions else null) ?: LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xff162329.toInt())
            setPadding(dp(8), dp(4), dp(8), dp(4))
            val panelView = this
            fun button(label: String, action: SettingsAction) {
                addView(Button(this@SettingsProbe).apply {
                    text = label
                    isAllCaps = false
                    minimumHeight = dp(48)
                    minHeight = dp(48)
                    setOnClickListener {
                        if (actions !== panelView || !ProbeSession.canShowActions(token)) return@setOnClickListener
                        inspect()
                        if (actions !== panelView || !ProbeSession.canShowActions(token)) return@setOnClickListener
                        if (action == SettingsAction.MORE_HELP) ProbeSession.moreHelp(token)
                        else ProbeSession.stopFromSettings(token, action)
                    }
                }, LinearLayout.LayoutParams(-1, -2))
            }
            if (completed) {
                addView(TextView(this@SettingsProbe).apply {
                    text = ProbeSession.completionText()
                    setTextColor(Color.WHITE)
                    textSize = 16f
                    accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
                })
                button(if (localized) "हो गया" else "Done", SettingsAction.DONE)
                button(if (localized) "और मदद चाहिए" else "Need more help", SettingsAction.MORE_HELP)
            } else {
                if (handoff) addView(TextView(this@SettingsProbe).apply {
                    text = if (localized) "फ़ॉन्ट आकार ख़ुद जाँचें।" else "Check Font size yourself."
                    setTextColor(Color.WHITE)
                    textSize = 16f
                    accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
                })
                if (showMic) addView(buildOverlayMic(token), LinearLayout.LayoutParams(-1, -2))
                button(if (localized) "सहायता बंद करें" else "Stop assistance", SettingsAction.STOP)
            }
        }
        val width = minOf(content.width() - dp(16), dp(if (completed) 236 else 168))
        if (width < dp(48)) {
            clearActions()
            return
        }
        panel.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(content.height(), View.MeasureSpec.AT_MOST))
        val height = panel.measuredHeight
        if (height <= 0 || (panel.measuredHeightAndState and View.MEASURED_STATE_TOO_SMALL) != 0) {
            clearActions()
            return
        }
        val avoid = target?.let { Rect(it).apply { top -= dp(52) } }
        val region = listOf(content.bottom - height - dp(8), content.top + dp(8)).flatMap { y ->
            listOf(content.right - width - dp(8), content.left + dp(8)).map { x ->
                Rect(x, y, x + width, y + height)
            }
        }.firstOrNull { box ->
            content.contains(box) && (avoid == null || !Rect.intersects(box, avoid)) &&
                (shortcut == null || !Rect.intersects(box, shortcut))
        }
        if (region == null) {
            clearActions()
            return
        }
        if (actions === panel && actionsRegion == region) return
        val manager = getSystemService(WindowManager::class.java)
        val params = WindowManager.LayoutParams(
            width, height, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.LEFT
            x = region.left
            y = region.top
            if (android.os.Build.VERSION.SDK_INT >= 30) setFitInsetsTypes(0)
        }
        try {
            if (actions === panel) manager.updateViewLayout(panel, params)
            else {
                clearActions()
                actions = panel
                overlayMicButton = (panel as? LinearLayout)?.findViewWithTag("m5_overlay_mic")
                actionsContent = key
                panel.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                    override fun onViewAttachedToWindow(view: View) {
                        if (actions === view) {
                            val info = view.createAccessibilityNodeInfo()
                            try {
                                actionsId = info.windowId
                            } finally {
                                releaseNode(info)
                            }
                        }
                    }

                    override fun onViewDetachedFromWindow(view: View) {
                        if (actions === view) {
                            ProbeSession.cancelOverlayVoice()
                            overlayMicButton = null
                            actions = null
                            actionsId = -1
                            actionsRegion = null
                            actionsContent = null
                        }
                    }
                })
                manager.addView(panel, params)
            }
            actionsRegion = region
        } catch (_: RuntimeException) {
            clearActions()
            probeLog("Settings actions unavailable")
        }
    }

    fun ownsOverlayMic(control: Any): Boolean =
        control === overlayMicButton && overlayMicButton?.isAttachedToWindow == true &&
            outline?.isLaidOut == true && verifiedEvidence?.let { activeObserver.isCurrent(it.snapshot) } == true

    fun updateOverlayMicLabel(label: String) {
        overlayMicButton?.text = label
    }

    private fun buildOverlayMic(token: Long): Button = Button(this).apply {
        tag = "m5_overlay_mic"
        text = ProbeSession.currentOverlayMicLabel()
        isAllCaps = false
        minHeight = (48 * resources.displayMetrics.density).toInt()
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        var binding: VoicePress? = null
        setOnTouchListener { view, event ->
            fun finish(cancelled: Boolean) {
                binding?.let { ProbeSession.finishVoice(token, it, cancelled, VoiceOrigin.OVERLAY, view) }
                binding = null
            }
            when (event.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> {
                    inspect()
                    if (ownsOverlayMic(view)) {
                        try {
                            val started = ProbeSession.beginVoice(VoiceOrigin.OVERLAY, view)
                            binding = VoicePress(started.getValue("epoch"), started.getValue("turn_id"),
                                started.getValue("stream_id"))
                        } catch (_: RuntimeException) {
                            updateOverlayMicLabel("Mic unavailable - hold to retry")
                        }
                    }
                }
                android.view.MotionEvent.ACTION_MOVE -> if (event.x < 0 || event.y < 0 ||
                    event.x >= view.width || event.y >= view.height) finish(true)
                android.view.MotionEvent.ACTION_UP -> {
                    inspect()
                    finish(false)
                    view.performClick()
                }
                android.view.MotionEvent.ACTION_CANCEL, android.view.MotionEvent.ACTION_POINTER_DOWN -> finish(true)
            }
            true
        }
    }

    fun clearActions() {
        val panel = actions ?: return
        ProbeSession.cancelOverlayVoice()
        overlayMicButton = null
        actions = null
        actionsId = -1
        actionsRegion = null
        actionsContent = null
        try {
            getSystemService(WindowManager::class.java).removeViewImmediate(panel)
        } catch (_: IllegalArgumentException) {
            // The service may already have lost the window.
        }
    }

    fun clearHighlight(reason: String = "SESSION_INVALIDATED") {
        val view = outline
        verifiedEvidence = null
        ProbeSession.cancelOverlayVoice()
        outline = null
        caption = null
        overlayBounds = null
        outlineId = -1
        outlinedBounds = null
        if (view != null) {
            try {
                getSystemService(WindowManager::class.java).removeViewImmediate(view)
                probeLog("overlay removed reason=$reason")
            } catch (_: IllegalArgumentException) {
                // Android may have detached the overlay when the service was disabled.
            }
        }
    }

    // Separate counts before and after rotation or a scale change. Earlier matches cannot
    // establish parity on the new layout. Keep this summary independent of the event log budget.
    private fun finishShadowInterval() {
        shadow.reset()?.let { if (ProbeSession.debugBuild) android.util.Log.i("SahajProbe", it) }
    }

    fun reset() {
        clearActions()
        activeObserver.invalidate()
        observationToken = -1L
        orientation = Configuration.ORIENTATION_UNDEFINED
        finishShadowInterval()
        shortcutObscuredTarget = false
        setLayoutNodes(false)
        lastWindowId = -1
        nextScan = 0
        listenForScreenEvents(false)
    }

    private fun listenForScreenEvents(enabled: Boolean) {
        val info = serviceInfo ?: return
        info.eventTypes = if (enabled) {
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED or AccessibilityEvent.TYPE_WINDOWS_CHANGED or
                AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED or AccessibilityEvent.TYPE_VIEW_SELECTED or
                AccessibilityEvent.TYPE_VIEW_SCROLLED
        } else {
            0
        }
        serviceInfo = info
        probeLog("accessibility events enabled=$enabled")
    }

    override fun onInterrupt() {
        if (ProbeSession.observer === this) ProbeSession.stop("The accessibility service was interrupted.")
    }

    override fun onDestroy() {
        shadow.invalidate()
        probeLog("accessibility disconnected")
        if (ProbeSession.observer === this) {
            ProbeSession.stop("The accessibility service disconnected.")
            ProbeSession.observer = null
        }
        clearHighlight()
        clearActions()
        super.onDestroy()
    }

    internal companion object {
        private const val SETTINGS = "com.android.settings"
        private const val SYSTEM_UI = "com.android.systemui"
        private val DISPLAY_TITLES = setOf("display", "display and touch")
        private val ALLOWED_TITLES = DISPLAY_TITLES + setOf("font size", "display size and text", "display size and font")

        // Describe rejected window facts without recording identities, layers, titles or coordinates.
        internal fun mayKeepAttached(
            reason: Reason, prior: Target?, fresh: ScreenSnapshot?, legacy: ScreenBox, now: Long,
            attached: Boolean,
        ): Boolean {
            if (!attached || reason != Reason.SETTLING || prior == null || fresh == null) return false
            val old = prior.snapshot
            return now - old.observedAt in 0..500 && prior.box == legacy &&
                old.window == fresh.window && old.nodes == fresh.nodes
        }

        internal fun windowDiagnostic(selection: Selection, facts: List<WindowFacts>, empty: Boolean): String {
            val active = facts.singleOrNull { it.active }
            val higher = facts.filter { !it.active && !it.ownOutline && it.layer >= (active?.layer ?: Int.MAX_VALUE) }
            val reason = when {
                selection == Selection.SYSTEM -> "SYSTEM_UI"
                active == null -> "NO_UNIQUE_ACTIVE"
                !active.application -> "NON_APPLICATION"
                empty -> "EMPTY_CONTENT"
                facts.any { !it.active && it.focused } -> "OTHER_FOCUSED"
                else -> "OBSTRUCTED"
            }
            return "window=$reason count=${facts.size} systemOverlap=${higher.count { it.system && it.overlapsContent }} " +
                "edge=${higher.count { it.edgeShortcut }} other=${higher.count { !it.system }}" +
                if (selection == Selection.SYSTEM) {
                    " systemActive=${facts.any { it.system && it.active }}" +
                        " systemFocused=${facts.any { it.system && it.focused }}"
                } else ""
        }

        fun isEnabled(context: Context): Boolean {
            val manager = context.getSystemService(AccessibilityManager::class.java)
            val component = ComponentName(context, SettingsProbe::class.java)
            return manager.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
                .any { ComponentName.unflattenFromString(it.id) == component }
        }

        private const val FONT = 1
        private const val OTHER = 2
        private val spaces = Regex("[\\s\\p{Z}]+")

        internal fun normalize(text: CharSequence?): String =
            text?.toString().orEmpty().lowercase().replace("&", " and ").replace(spaces, " ").trim()

        internal fun classifyRoot(source: String?, self: String, sameWindow: Boolean, title: CharSequence?): Screen =
            when (source) {
                null, "" -> Screen.UNKNOWN
                self -> Screen.SELF
                SYSTEM_UI -> Screen.SYSTEM
                SETTINGS -> if (sameWindow) classifyTitle(title) else Screen.UNKNOWN
                else -> Screen.UNSUPPORTED
            }

        internal fun classifyTitle(title: CharSequence?): Screen = when (normalize(title)) {
            "" -> Screen.UNKNOWN
            in DISPLAY_TITLES -> Screen.DISPLAY
            in ALLOWED_TITLES -> Screen.FONT
            else -> Screen.UNSUPPORTED
        }

        private fun labelKind(node: AccessibilityNodeInfo): Int =
            labelKind(node.viewIdResourceName, node.text, node.contentDescription)

        internal fun labelKind(resource: String?, text: CharSequence?, description: CharSequence?): Int {
            val id = resource?.substringAfterLast('/')
            var kind = when (id) {
                "display_size", "display_size_seekbar", "display_size_slider" -> OTHER
                else -> 0
            }
            for (value in listOf(text, description)) {
                when (normalize(value).substringBefore(',').substringBefore(':').trim()) {
                    "font size" -> kind = kind or FONT
                    "display size", "brightness", "screen zoom" -> kind = kind or OTHER
                }
            }
            return kind
        }

        @Suppress("DEPRECATION")
        private fun linkedLabel(node: AccessibilityNodeInfo): Int {
            val label = node.labeledBy ?: return 0
            try {
                return if (label.packageName?.toString() == SETTINGS && label.isVisibleToUser)
                    labelKind(label) else 0
            } finally {
                releaseNode(label)
            }
        }

        @Suppress("DEPRECATION")
        private fun releaseNode(node: AccessibilityNodeInfo) {
            if (android.os.Build.VERSION.SDK_INT < 33) node.recycle()
        }
    }
}

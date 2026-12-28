package com.sahaj.mobile

import android.Manifest
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import okhttp3.Call
import org.json.JSONObject

// Keep UI and transport messages out of logcat, even when an unexpected caller supplies the reason.
internal fun stopCode(reason: String): String = when (reason) {
    "Window recovery expired." -> "RECOVERY_EXPIRED"
    "Timed out waiting for Display Settings." -> "LAUNCH_EXPIRED"
    "The two-minute test expired." -> "SESSION_EXPIRED"
    "Stop tapped in notification.", "Test notification dismissed." -> "NOTIFICATION_STOP"
    "Stopped from Sahaj." -> "USER_STOP"
    "The phone locked or the display turned off.", "The screen turned off." -> "LOCKED"
    "Unsupported app or Settings page." -> "UNSUPPORTED"
    "Returned to Sahaj." -> "RETURNED"
    "Android could not verify the font size control." -> "INSPECTION_FAILED"
    "The highlight could not be aligned.", "Android could not draw the accessibility highlight." -> "OVERLAY_FAILED"
    else -> "OTHER"
}

// Only fixed diagnostic categories, lifecycle reasons and numeric counters go here.
private var logBudget = 120
@Synchronized internal fun probeLog(message: String) {
    if (!ProbeSession.debugBuild) return
    if (logBudget > 0 || message.startsWith("session stop")) {
        logBudget--
        Log.i("SahajProbe", message)
    }
}

/** Process-local state. Services and bridge update it on Android's main thread. */
internal object ProbeSession {
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var app: Context
    private val player = GuidancePlayer(log = ::probeLog)
    private val life = ProbeLifecycle(SystemClock.elapsedRealtimeNanos()) {
        player.retire()
        try {
            closeVoicePress()
            microphone?.stopCapture()
        } finally {
            observer?.clearHighlight()
            invalidateGuidanceScreen()
        }
    }
    val generation get() = life.generation
    val active get() = life.active
    val observing get() = life.observing
    val verified get() = life.phase == Phase.VERIFIED_TARGET
    var debugBuild = false
    private var voiceToken: String? = null
    private var endpoint = VoiceEndpoint.USB
    private var hostedNetwork: Network? = null
    private var hostedExchange: Call? = null
    private var voiceCounter = 0L
    private var voicePress: SaarasPress? = null
    private var voiceTimeout: Runnable? = null
    private var transcript: String? = null
    private var guidance: GuidanceState? = null
    private var guidanceSocket: GuidanceConnection? = null
    private var guidanceReady = false
    private var guidanceRequest: Runnable? = null
    private var guidanceRevision = 0L
    val guidanceMode get() = guidance != null || endpoint.hosted
    private var mode = ProbeMode.DIAGNOSTIC
    private var textFlow: SettingsTextFlow? = null
    private var screenRevision = 0L
    val textOnly get() = textFlow != null
    private var reachedTarget = false
    private var inspected = 0
    private var message = "Ready to configure the test."
    var audioFrames = 0L
    var observer: SettingsProbe? = null
    var microphone: ProbeMicrophone? = null
        private set

    private val tick = object : Runnable {
        override fun run() {
            if (!active) return
            if (observing) observer?.inspect() ?: stop("Accessibility disconnected.")
            else validate()
            if (active) handler.postDelayed(this, 250)
        }
    }

    fun start(
        activity: Context, textOnly: Boolean = false, token: String? = null, guide: Boolean = false,
        voiceEndpoint: VoiceEndpoint = VoiceEndpoint.USB,
    ) {
        require(token == null || token.matches(Regex("[A-Za-z0-9]{24,128}"))) {
            if (voiceEndpoint.hosted) "Enter the hosted demo invite." else "Enter the USB test token."
        }
        require(!guide || token != null && !textOnly)
        require(!voiceEndpoint.hosted || guide)
        check(microphone == null && !RecorderLease.busy) { "The previous test is still stopping." }
        check(isUnlocked(activity)) { "Unlock the phone before starting." }
        check(SettingsProbe.isEnabled(activity)) { "Enable the accessibility service first." }
        val network = if (voiceEndpoint.hosted) {
            checkNotNull(activity.getSystemService(ConnectivityManager::class.java).activeNetwork) {
                "Connect to Wi-Fi before starting the hosted test."
            }
        } else null
        check(life.start(SystemClock.elapsedRealtime()))
        app = activity.applicationContext
        logBudget = 120
        endpoint = voiceEndpoint
        hostedNetwork = network
        voiceToken = if (endpoint.hosted) null else token
        voiceCounter = 0
        transcript = null
        mode = when {
            guide -> ProbeMode.GUIDANCE
            token != null -> ProbeMode.SAARAS
            textOnly -> ProbeMode.TEXT
            else -> ProbeMode.DIAGNOSTIC
        }
        textFlow = if (textOnly) SettingsTextFlow() else null
        screenRevision = 0
        reachedTarget = false
        inspected = 0
        audioFrames = 0
        message = "Waiting for the Stop notification."
        probeLog("session start mode=$mode counters reset")
        if (endpoint.hosted) {
            val session = generation
            hostedExchange = endpoint.exchange(checkNotNull(token)) { issued, error ->
                handler.post {
                    if (life.current(session) && validate()) {
                        hostedExchange = null
                        if (issued == null) stop(error ?: "Hosted demo unavailable. Start again.")
                        else {
                            voiceToken = issued
                            connectGuidance(issued)
                        }
                    }
                }
            }
        } else if (guide) connectGuidance(checkNotNull(token))
        handler.post(tick)
    }

    fun serviceReady(service: ProbeMicrophone, token: Long): Boolean {
        if (!life.current(token) || life.phase != Phase.STARTING) return false
        microphone = service
        probeLog("microphone foreground service ready")
        return validate()
    }

    // Read-only counterpart to validate. A diagnostic must never transition the session.
    fun permitsShadow(service: SettingsProbe, token: Long): Boolean =
        debugBuild && observer === service && observing && life.current(token) &&
            life.failure(SystemClock.elapsedRealtime(), isUnlocked(app), hasMicrophone(app),
                SettingsProbe.isEnabled(app), ProbeMicrophone.notificationsAllowed(app) &&
                    microphone?.hasStopAction() == true) == null

    fun validate(): Boolean {
        if (!active) return false
        return try {
            if (endpoint.hosted &&
                app.getSystemService(ConnectivityManager::class.java).activeNetwork != hostedNetwork) {
                stop("Network changed. Reconnect and start a new hosted session.")
                return false
            }
            val starting = life.phase == Phase.STARTING
            val posted = microphone?.hasStopAction() == true
            val reason = life.failure(
                SystemClock.elapsedRealtime(), isUnlocked(app), hasMicrophone(app),
                observer != null && SettingsProbe.isEnabled(app),
                ProbeMicrophone.notificationsAllowed(app) && (starting || posted),
            )
            if (reason != null) stop(reason)
            else if (starting && posted) {
                life.ready()
                message = if (guidanceMode && !guidanceReady) "Connecting to the 105B guidance gateway."
                else if (voiceToken != null) "Hold to connect. Speak when the panel says Listening."
                else if (textOnly) "Hold to submit the sample Font size request." else "Pull down the notification shade and expand Sahaj Settings test under silent notifications. If Stop is missing, stop here."
                probeLog("notification active with Stop")
            }
            active
        } catch (_: RuntimeException) {
            stop("Android could not verify test permissions or notification.")
            false
        }
    }

    fun visibleActivityLost() {
        textFlow?.cancelHeld()
        if (voicePress != null) cancelVoicePress("Voice input cancelled when Sahaj lost focus.")
        val flow = guidance
        if (life.phase == Phase.READY && flow?.intentPending == true) {
            sendGuidance("guidance.cancel", flow.retire())
            message = "Request cancelled. Hold to talk again."
        }
    }

    fun beginVoice(): Map<String, Long> {
        val token = checkNotNull(voiceToken)
        check(life.phase == Phase.READY && validate() && voicePress == null && (!guidanceMode || guidanceReady))
        val id = ++voiceCounter
        guidance?.let {
            player.retire()
            check(sendGuidance("guidance.cancel", it.beginTurn(id))) { "Restart the guidance test." }
        }
        val binding = VoicePress(1, id, id)
        val session = generation
        lateinit var press: SaarasPress
        press = SaarasPress(binding, onReady = {
            handler.post {
                if (life.current(session) && voicePress === press && validate()) {
                    if (microphone?.startCapture(press) == true) {
                        message = "Listening. Release to transcribe."
                        probeLog("voice recording turn=$id")
                    } else if (voicePress === press) {
                        cancelVoicePress("Microphone unavailable. Hold again to retry.")
                    }
                }
            }
        }, onFinal = { text ->
            handler.post {
                if (life.current(session) && voicePress === press && validate()) {
                    closeVoicePress()
                    val flow = guidance
                    if (flow != null) {
                        message = "105B is checking the Font size request."
                        sendGuidance("intent.request", flow.requestIntent(), JSONObject().put("text", text))
                    } else {
                        transcript = text
                        message = "Final transcript received. Hold again or tap Stop."
                    }
                    probeLog("voice final accepted turn=$id")
                }
            }
        }, onFailed = {
            handler.post {
                if (life.current(session) && voicePress === press) {
                    if (endpoint.hosted) stop("Hosted voice connection ended. Start a new session.")
                    else cancelVoicePress("Voice connection ended. Check the USB gateway and retry.")
                }
            }
        })
        transcript = null
        voicePress = press
        message = "Connecting to Saaras. Keep holding."
        val deadline = Runnable {
            if (voicePress === press) {
                if (endpoint.hosted) stop("Hosted voice turn timed out. Start a new session.")
                else cancelVoicePress("Voice turn timed out. Hold again to retry.")
            }
        }
        voiceTimeout = deadline
        handler.postDelayed(deadline, 27_000)
        press.connect(token, endpoint)
        return mapOf("session" to session, "epoch" to binding.epoch,
            "turn_id" to id, "stream_id" to id)
    }

    fun finishVoice(session: Long, binding: VoicePress, cancelled: Boolean) {
        val press = voicePress ?: return
        if (!life.current(session) || press.binding != binding || !validate()) return
        if (cancelled) {
            cancelVoicePress("Voice input cancelled.")
            return
        }
        microphone?.stopCapture()
        if (press.release()) {
            message = "Waiting for the final transcript."
            probeLog("voice released turn=${binding.turnId}")
        } else {
            cancelVoicePress("Hold until Listening, then speak before releasing.")
        }
    }

    private fun cancelVoicePress(reason: String) {
        closeVoicePress()
        microphone?.stopCapture()
        transcript = null
        message = reason
    }

    private fun closeVoicePress() {
        voiceTimeout?.let(handler::removeCallbacks)
        voiceTimeout = null
        voicePress?.let {
            it.close()
            probeLog("voice stream closed turn=${it.binding.turnId}")
        }
        voicePress = null
    }

    fun beginSample(): Map<String, Long> {
        check(life.phase == Phase.READY && validate())
        val press = checkNotNull(textFlow).begin()
        return mapOf("session" to generation, "epoch" to press.epoch,
            "turn_id" to press.turnId, "stream_id" to press.streamId)
    }

    fun finishSample(session: Long, press: VoicePress, cancelled: Boolean) {
        if (!life.current(session) || life.phase != Phase.READY || !validate()) return
        val flow = textFlow ?: return
        if (cancelled) {
            flow.cancel(press)
        } else if (flow.release(press)) {
            message = "Sample request: Increase Font size. Tap Open Display Settings."
            probeLog("sample goal=INCREASE_FONT_SIZE turn=${press.turnId} stream=${press.streamId}")
        }
    }

    private fun canOpenDisplay(): Boolean = mode.allowsDisplayNavigation(
        life.phase,
        sampleAccepted = textFlow?.command != null,
        guidanceConnected = guidanceReady,
        goalAccepted = guidance?.goalAccepted == true,
    )

    fun open(): Boolean {
        if (!canOpenDisplay() || !validate() || !life.open(SystemClock.elapsedRealtime())) return false
        message = "Waiting for Display Settings."
        checkNotNull(observer).expectDisplay()
        return true
    }

    fun rotation(service: SettingsProbe, token: Long) {
        if (observer !== service || !life.rotation(token, SystemClock.elapsedRealtime())) return
        probeLog("recovery reason=ROTATION")
        message = "Checking the active window. Microphone and highlight are off."
    }

    fun identify(screen: Screen): Boolean {
        val old = life.phase
        val scan = life.identify(screen, SystemClock.elapsedRealtime())
        if (old != life.phase) {
            probeLog("phase=$old -> ${life.phase} screen=$screen")
            when (life.phase) {
                Phase.STOPPING -> finish(if (screen == Screen.SELF) "Returned to Sahaj." else "Unsupported app or Settings page.")
                Phase.PAUSED_FOR_SYSTEM_UI -> {
                    observer?.reset()
                    message = "Paused for system controls. Stop the test before starting again."
                }
                Phase.RECOVERING -> message = "Checking the active window. Microphone and highlight are off."
                Phase.NAVIGATING -> message = "Find Font size in Display size & text."
                else -> Unit
            }
        }
        return scan
    }

    fun noteInspection() {
        inspected++
        if (inspected == 1 || inspected % 20 == 0) probeLog("inspections=$inspected")
    }

    private fun connectGuidance(token: String) {
        val flow = GuidanceState(generation.toString()) { ++guidanceRevision }
        guidance = flow
        guidanceSocket = GuidanceConnection(token, endpoint, Any(), player, opened = {
            handler.post {
                if (guidance === flow && active) {
                    guidanceReady = true
                    if (life.phase == Phase.READY) message = "Hold to ask to increase Font size."
                }
            }
        }, received = { reply ->
            handler.post {
                if (guidance === flow && validate()) applyGuidanceReply(flow, reply)
            }
        }, failed = {
            handler.post {
                if (guidance === flow) stop(
                    if (endpoint.hosted) "Hosted connection ended. Check the invite or Wi-Fi and start again."
                    else "The 105B guidance connection closed. Restart the test to retry."
                )
            }
        })
    }

    private fun applyGuidanceReply(flow: GuidanceState, reply: GuidanceReply) {
        when (reply.type) {
            "intent.result" -> {
                if (life.phase != Phase.READY || !flow.acceptIntent(reply.binding, checkNotNull(reply.decision))) return
                probeLog("105B intent accepted turn=${reply.binding.turn} decision=${reply.decision}")
                message = when (reply.decision) {
                    "INCREASE_FONT_SIZE" -> "Tap Open Display Settings."
                    "ASK_CLARIFICATION" -> "Do you mean text size or display size? Hold to say which one to increase."
                    else -> "This test supports increasing Font size. Hold to try again."
                }
            }
            "guidance.result" -> {
                if (!observing || !flow.acceptGuide(reply.binding, reply.instruction)) return
                if (reply.decision == "INCREASE_ONE_STEP") observer?.inspect()
                else message = "Waiting for the Font size control."
            }
            "guidance.error" -> if (flow.failed(reply.binding)) {
                message = "105B guidance is unavailable. Stop the test or retry the request in Sahaj."
            }
        }
    }

    private fun sendGuidance(kind: String, binding: GuidanceBinding, fields: JSONObject = JSONObject()): Boolean {
        if (guidanceReady && guidanceSocket?.send(kind, binding, fields) == true) return true
        stop("Could not send the 105B guidance request. Restart the test to retry.")
        return false
    }

    private fun invalidateGuidanceScreen() {
        val flow = guidance ?: return
        if (!flow.observe(null)) return
        cancelGuidanceWork(flow)
    }

    private fun cancelGuidanceWork(flow: GuidanceState) {
        player.retire()
        guidanceRequest?.let(handler::removeCallbacks)
        guidanceRequest = null
        val retired = flow.retire()
        if (active) sendGuidance("guidance.cancel", retired)
    }

    fun observeGuidanceTarget(window: Int, scale: Float, density: Int, visible: Boolean): Boolean {
        val flow = guidance ?: return false
        if (!flow.goalAccepted || !observeVerifiedFontScale(generation, scale, density)) return false
        val baseline = life.fontScaleBaseline ?: return false
        if (!scale.isFinite() || scale <= 0) {
            noTarget("Waiting for a valid Font size reading.")
            return false
        }
        val evidence = FontSizeEvidence(window, baseline, scale, density, visible)
        if (flow.observe(evidence)) {
            cancelGuidanceWork(flow)
            observer?.clearHighlight()
            if (!active) return false
            if (flow.progress == FontSizeProgress.COMPLETE) {
                probeLog("105B font size increase verified")
            } else if (visible && flow.progress == FontSizeProgress.INCREASE) {
                val request = Runnable {
                    guidanceRequest = null
                    if (!observing || guidance !== flow || flow.target != evidence || !validate()) return@Runnable
                    val binding = flow.requestGuide() ?: return@Runnable
                    message = "105B is preparing Font size guidance."
                    sendGuidance("guidance.request", binding, JSONObject().put("target_id", FONT_SIZE_TARGET)
                        .put("baseline_font_scale", evidence.baseline).put("font_scale", evidence.scale))
                }
                guidanceRequest = request
                handler.postDelayed(request, 300)
            }
            message = flow.caption ?: if (visible) "Checking the Font size control."
                else "Font size is covered. Move the shortcut away to resume."
        }
        return active && flow.caption != null
    }

    // The Settings window and semantic target were verified on this scan. An
    // occluded slider still provides evidence for the independent fontScale check.
    fun observeVerifiedFontScale(token: Long, scale: Float, densityDpi: Int): Boolean {
        if (!life.current(token) || !validate()) return false
        val hadBaseline = life.fontScaleBaseline != null
        val alreadyChanged = life.fontScaleChanged
        if (!life.observeVerifiedFontScale(token, scale)) {
            if (life.fontScaleBaseline == null) stop("Invalid font scale baseline.")
            return false
        }
        if (!hadBaseline) probeLog("fontScale baseline established")
        if (!alreadyChanged && life.fontScaleChanged) probeLog("font size change detected")
        textFlow?.let { flow ->
            val screen = SettingsVoiceScreen(++screenRevision, true, FONT_SIZE_TARGET, life.fontScaleBaseline, scale)
            val before = flow.progress
            val after = flow.observe(screen, densityDpi)
            if (!hadBaseline || before != after) {
                probeLog("text guidance progress=$after")
            }
        }
        return true
    }

    fun overlayCaption(): String? = if (guidanceMode) guidance?.caption else when (textFlow?.progress) {
        FontSizeProgress.INCREASE -> "Increase Font size one step."
        FontSizeProgress.DISPLAY_SIZE_CHANGED -> "Display size changed. Increase Font size."
        FontSizeProgress.FONT_SIZE_DECREASED -> "Font size decreased. Increase past the starting size."
        FontSizeProgress.COMPLETE -> "Font size increased. Use Stop when ready."
        null -> null
    }

    fun reportTarget(token: Long) {
        if (!life.current(token) || !validate() || !life.target(token, true)) return
        if (!reachedTarget) probeLog("target verified")
        reachedTarget = true
        message = overlayCaption() ?: if (life.fontScaleChanged) "Font size change detected." else "Font size found. Speak briefly and adjust the slider."
        guidance?.confirmOverlay()?.let {
            val connection = guidanceSocket ?: return
            player.arm(connection.source, it, ack = { stream, sequence ->
                connection.send("audio.output.ack", it, JSONObject().put("stream_id", stream).put("sequence", sequence))
            }, cancel = { stream ->
                connection.send("audio.output.cancel", it, JSONObject().put("stream_id", stream))
            })
            if (sendGuidance("guidance.accepted", it)) {
                probeLog("105B guidance rendered turn=${it.turn} screen=${it.screenRevision} frames=$audioFrames")
            }
        }
        if (mode.allowsCapture(false, life.phase)) microphone?.startCapture()
    }

    fun noTarget(reason: String = "Waiting for a verified font size control.") {
        life.target(generation, false)
        if (life.phase == Phase.NAVIGATING) message = reason
    }

    fun acceptedOverlayLost(): Boolean {
        if (guidance?.overlayAccepted != true) return false
        noTarget()
        return true
    }

    fun notificationStop(token: Long, dismissed: Boolean) {
        if (!life.notificationStop(token)) return
        finish(if (dismissed) "Test notification dismissed." else "Stop tapped in notification.")
    }

    fun stop(reason: String) {
        if (!active) return
        life.stop()
        finish(reason)
    }

    private fun finish(reason: String) {
        player.retire()
        handler.removeCallbacks(tick)
        closeVoicePress()
        val progress = guidance?.progress ?: textFlow?.progress
        guidanceRequest?.let(handler::removeCallbacks)
        guidanceRequest = null
        guidanceSocket?.close()
        guidanceSocket = null
        guidance = null
        guidanceReady = false
        voiceToken = null
        hostedExchange?.cancel()
        hostedExchange = null
        hostedNetwork = null
        endpoint = VoiceEndpoint.USB
        transcript = null
        try {
            observer?.reset()
        } finally {
            microphone?.removeNotification()
            app.stopService(Intent(app, ProbeMicrophone::class.java))
            message = reason
            probeLog("session stop reason=${stopCode(reason)} inspections=$inspected target=$reachedTarget changed=${life.fontScaleChanged} goalComplete=${progress == FontSizeProgress.COMPLETE} frames=$audioFrames")
            if (microphone == null) life.closed()
        }
    }

    fun destroyed(service: ProbeMicrophone) {
        if (microphone !== service) return
        microphone = null
        stop("The test service ended.")
        life.closed()
    }

    fun hasMicrophone(app: Context): Boolean =
        app.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    fun allowsCapture(voice: SaarasPress?): Boolean =
        mode.allowsCapture(voice != null, life.phase) && (voice == null || voicePress === voice)

    fun isUnlocked(app: Context): Boolean =
        app.getSystemService(PowerManager::class.java).isInteractive &&
            !app.getSystemService(KeyguardManager::class.java).isKeyguardLocked

    fun status(app: Context): Map<String, Any> = mapOf(
        "supported" to (Build.VERSION.SDK_INT >= 26),
        "accessibility" to (observer != null && SettingsProbe.isEnabled(app)),
        "microphonePermission" to hasMicrophone(app),
        "notifications" to ProbeMicrophone.notificationsAllowed(app),
        "active" to active,
        "ready" to canOpenDisplay(),
        "voiceMode" to (voiceToken != null || endpoint.hosted),
        "guidanceMode" to guidanceMode,
        "acceptsVoice" to (life.phase == Phase.READY && voiceToken != null && (!guidanceMode || guidanceReady)),
        "transcript" to (transcript ?: ""),
        "textOnly" to textOnly,
        "acceptsSample" to (life.phase == Phase.READY && textFlow?.let { it.command == null } == true),
        "goalComplete" to ((guidance?.progress ?: textFlow?.progress) == FontSizeProgress.COMPLETE),
        "targetVisible" to verified,
        "changeDetected" to life.fontScaleChanged,
        "inspections" to inspected,
        "audioFrames" to (microphone?.capturedFrames() ?: audioFrames),
        "message" to if (life.phase == Phase.STOPPING) "Stopping the test." else message,
    )
}

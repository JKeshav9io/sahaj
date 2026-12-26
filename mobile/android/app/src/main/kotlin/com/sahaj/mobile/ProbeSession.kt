package com.sahaj.mobile

import android.Manifest
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log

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
    private val life = ProbeLifecycle(SystemClock.elapsedRealtimeNanos()) {
        try {
            closeVoicePress()
            microphone?.stopCapture()
        } finally {
            observer?.clearHighlight()
        }
    }
    val generation get() = life.generation
    val active get() = life.active
    val observing get() = life.observing
    val verified get() = life.phase == Phase.VERIFIED_TARGET
    var debugBuild = false
    private var voiceToken: String? = null
    private var voiceCounter = 0L
    private var voicePress: SaarasPress? = null
    private var voiceTimeout: Runnable? = null
    private var transcript: String? = null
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

    fun start(activity: Context, textOnly: Boolean = false, token: String? = null) {
        require(token == null || token.matches(Regex("[A-Za-z0-9]{24,128}"))) { "Enter the USB test token." }
        check(microphone == null && !RecorderLease.busy) { "The previous test is still stopping." }
        check(isUnlocked(activity)) { "Unlock the phone before starting." }
        check(SettingsProbe.isEnabled(activity)) { "Enable the accessibility service first." }
        check(life.start(SystemClock.elapsedRealtime()))
        app = activity.applicationContext
        logBudget = 120
        voiceToken = token
        voiceCounter = 0
        transcript = null
        textFlow = if (textOnly) SettingsTextFlow() else null
        screenRevision = 0
        reachedTarget = false
        inspected = 0
        audioFrames = 0
        message = "Waiting for the Stop notification."
        probeLog("session start id=$generation sdk=${Build.VERSION.SDK_INT} counters reset")
        handler.post(tick)
    }

    fun serviceReady(service: ProbeMicrophone, token: Long): Boolean {
        if (!life.current(token) || life.phase != Phase.STARTING) return false
        microphone = service
        probeLog("microphone foreground service ready id=$token")
        return validate()
    }

    fun validate(): Boolean {
        if (!active) return false
        return try {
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
                message = if (voiceToken != null) "Hold to connect. Speak when the panel says Listening."
                else if (textOnly) "Hold to submit the sample Font size request." else "Pull down the notification shade and expand Sahaj Settings test under silent notifications. If Stop is missing, stop here."
                probeLog("notification active with Stop id=$generation")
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
    }

    fun beginVoice(): Map<String, Long> {
        val token = checkNotNull(voiceToken)
        check(life.phase == Phase.READY && validate() && voicePress == null)
        val id = ++voiceCounter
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
                    transcript = text
                    message = "Final transcript received. Hold again or tap Stop."
                    probeLog("voice final accepted turn=$id")
                }
            }
        }, onFailed = {
            handler.post {
                if (life.current(session) && voicePress === press) {
                    cancelVoicePress("Voice connection ended. Check the USB gateway and retry.")
                }
            }
        })
        transcript = null
        voicePress = press
        message = "Connecting to Saaras. Keep holding."
        val deadline = Runnable {
            if (voicePress === press) cancelVoicePress("Voice turn timed out. Hold again to retry.")
        }
        voiceTimeout = deadline
        handler.postDelayed(deadline, 27_000)
        press.connect(token)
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

    fun open(): Boolean {
        if (voiceToken != null) return false
        if (textFlow?.let { it.command == null } == true) return false
        if (!validate() || !life.open(SystemClock.elapsedRealtime())) return false
        message = "Waiting for Display Settings."
        checkNotNull(observer).expectDisplay()
        return true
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
        if (!hadBaseline) probeLog("fontScale baseline=$scale")
        if (!alreadyChanged && life.fontScaleChanged) probeLog("font size change detected fontScale=$scale")
        textFlow?.let { flow ->
            val screen = SettingsVoiceScreen(++screenRevision, true, FONT_SIZE_TARGET, life.fontScaleBaseline, scale)
            val before = flow.progress
            val after = flow.observe(screen, densityDpi)
            if (!hadBaseline || before != after) {
                probeLog("text guidance progress=$after baseline_font_scale=${screen.baselineFontScale} font_scale=$scale")
            }
        }
        return true
    }

    fun overlayCaption(): String? = when (textFlow?.progress) {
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
        if (!textOnly) microphone?.startCapture()
    }

    fun noTarget(reason: String = "Waiting for a verified font size control.") {
        life.target(generation, false)
        if (life.phase == Phase.NAVIGATING) message = reason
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
        handler.removeCallbacks(tick)
        closeVoicePress()
        voiceToken = null
        transcript = null
        try {
            observer?.reset()
        } finally {
            microphone?.removeNotification()
            app.stopService(Intent(app, ProbeMicrophone::class.java))
            message = reason
            probeLog("session stop reason=$reason inspections=$inspected target=$reachedTarget changed=${life.fontScaleChanged} goalComplete=${textFlow?.progress == FontSizeProgress.COMPLETE} frames=$audioFrames")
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

    fun isUnlocked(app: Context): Boolean =
        app.getSystemService(PowerManager::class.java).isInteractive &&
            !app.getSystemService(KeyguardManager::class.java).isKeyguardLocked

    fun status(app: Context): Map<String, Any> = mapOf(
        "supported" to (Build.VERSION.SDK_INT >= 26),
        "accessibility" to (observer != null && SettingsProbe.isEnabled(app)),
        "microphonePermission" to hasMicrophone(app),
        "notifications" to ProbeMicrophone.notificationsAllowed(app),
        "active" to active,
        "ready" to (voiceToken == null && life.phase == Phase.READY &&
            (textFlow?.let { it.command != null } ?: true)),
        "voiceMode" to (voiceToken != null),
        "acceptsVoice" to (life.phase == Phase.READY && voiceToken != null),
        "transcript" to (transcript ?: ""),
        "textOnly" to textOnly,
        "acceptsSample" to (life.phase == Phase.READY && textFlow?.let { it.command == null } == true),
        "goalComplete" to (textFlow?.progress == FontSizeProgress.COMPLETE),
        "targetVisible" to verified,
        "changeDetected" to life.fontScaleChanged,
        "inspections" to inspected,
        "audioFrames" to (microphone?.capturedFrames() ?: audioFrames),
        "message" to if (life.phase == Phase.STOPPING) "Stopping the test." else message,
    )
}

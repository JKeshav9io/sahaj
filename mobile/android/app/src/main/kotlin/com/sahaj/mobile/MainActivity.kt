package com.sahaj.mobile

import android.Manifest
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.os.Build
import android.provider.Settings
import io.flutter.embedding.android.FlutterActivity
import io.flutter.embedding.engine.FlutterEngine
import io.flutter.plugin.common.MethodChannel

class MainActivity : FlutterActivity() {
    override fun onPause() {
        if (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0) ProbeSession.visibleActivityLost(this)
        super.onPause()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus && applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0) {
            ProbeSession.visibleActivityLost(this)
        }
    }

    override fun configureFlutterEngine(flutterEngine: FlutterEngine) {
        super.configureFlutterEngine(flutterEngine)
        if (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE == 0) return
        MethodChannel(flutterEngine.dartExecutor.binaryMessenger, "com.sahaj.mobile/settings_probe")
            .setMethodCallHandler { call, result ->
                try {
                    when (call.method) {
                        "status" -> result.success(ProbeSession.status(this))
                        "accessibilitySettings" -> {
                            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                            result.success(null)
                        }
                        "requestPermissions" -> {
                            val permissions = mutableListOf(Manifest.permission.RECORD_AUDIO)
                            if (Build.VERSION.SDK_INT >= 33) {
                                permissions += Manifest.permission.POST_NOTIFICATIONS
                            }
                            requestPermissions(permissions.toTypedArray(), 1)
                            result.success(null)
                        }
                        "start", "startText", "startVoice", "startGuidance", "startHostedGuidance" -> {
                            check(hasWindowFocus()) { "Open Sahaj and try Start test again." }
                            check(Build.VERSION.SDK_INT >= 26) { "Use Android 8 or later." }
                            check(ProbeSession.hasMicrophone(this)) { "Allow microphone access first." }
                            check(ProbeMicrophone.notificationsAllowed(this)) {
                                "Allow notifications so Stop is available while Settings is open."
                            }
                            check(ProbeSession.observer != null) { "Enable Sahaj in Accessibility Settings first." }
                            val display = Intent(Settings.ACTION_DISPLAY_SETTINGS)
                            val target = display.resolveActivity(packageManager)
                            check(target?.packageName == "com.android.settings") {
                                "This phone does not expose the supported Android Display Settings app."
                            }
                            if (!ProbeSession.active) {
                                val hosted = call.method == "startHostedGuidance"
                                val guide = call.method == "startGuidance" || hosted
                                val endpoint = if (hosted) {
                                    VoiceEndpoint.fromBuildOrigin(call.argument<String>("origin").orEmpty())
                                } else VoiceEndpoint.USB
                                val token = if (call.method == "startVoice" || guide) {
                                    checkNotNull(call.argument<String>("token")) { "Enter the demo credential." }
                                } else null
                                ProbeSession.start(
                                    this, textOnly = call.method == "startText", token = token, guide = guide,
                                    voiceEndpoint = endpoint, v2 = guide && call.argument<Boolean>("v2") == true,
                                    overlayMicTest = intent.getBooleanExtra("sahaj_debug_overlay_mic", false),
                                )
                                try {
                                    startForegroundService(ProbeMicrophone.startIntent(this, ProbeSession.generation))
                                } catch (exception: RuntimeException) {
                                    ProbeSession.stop("Android refused to start the foreground service.")
                                    throw exception
                                }
                            }
                            result.success(null)
                        }
                        "sampleBegin" -> {
                            check(hasWindowFocus()) { "Hold the button inside Sahaj." }
                            result.success(ProbeSession.beginSample())
                        }
                        "voiceBegin" -> {
                            check(hasWindowFocus()) { "Hold the button inside Sahaj." }
                            result.success(ProbeSession.beginVoice(VoiceOrigin.ACTIVITY, this))
                        }
                        "sampleEnd", "sampleCancel", "voiceEnd", "voiceCancel" -> {
                            val args = checkNotNull(call.arguments as? Map<*, *>)
                            fun id(key: String) = when (val value = args[key]) {
                                is Int -> value.toLong()
                                is Long -> value
                                else -> error("Invalid voice press")
                            }
                            val press = VoicePress(id("epoch"), id("turn_id"), id("stream_id"))
                            val cancelled = call.method.endsWith("Cancel") || !hasWindowFocus()
                            if (call.method.startsWith("voice")) {
                                ProbeSession.finishVoice(id("session"), press, cancelled, VoiceOrigin.ACTIVITY, this)
                            } else {
                                ProbeSession.finishSample(id("session"), press, cancelled)
                            }
                            result.success(null)
                        }
                        "toggleAssistancePause" -> {
                            check(hasWindowFocus())
                            ProbeSession.toggleAssistancePause()
                            result.success(null)
                        }
                        "openDisplay" -> {
                            check(hasWindowFocus()) { "Return to Sahaj first." }
                            if (ProbeSession.observing) {
                                result.success(null)
                                return@setMethodCallHandler
                            }
                            check(ProbeSession.open()) { "Start the test and wait until Open Display Settings is ready." }
                            try {
                                startActivity(Intent(Settings.ACTION_DISPLAY_SETTINGS).setPackage("com.android.settings"))
                            } catch (exception: RuntimeException) {
                                ProbeSession.stop("Unable to open Display Settings.")
                                throw exception
                            }
                            result.success(null)
                        }
                        "stop" -> {
                            ProbeSession.stop("Stopped from Sahaj.")
                            result.success(null)
                        }
                        else -> result.notImplemented()
                    }
                } catch (exception: RuntimeException) {
                    result.error("probe", exception.message ?: "The Android test action failed.", null)
                }
            }
    }
}

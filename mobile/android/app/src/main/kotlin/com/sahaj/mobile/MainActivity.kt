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
                        "start" -> {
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
                                ProbeSession.start(this)
                                try {
                                    startForegroundService(ProbeMicrophone.startIntent(this, ProbeSession.generation))
                                } catch (exception: RuntimeException) {
                                    ProbeSession.stop("Android refused to start the foreground service.")
                                    throw exception
                                }
                            }
                            result.success(null)
                        }
                        "openDisplay" -> {
                            check(hasWindowFocus()) { "Return to Sahaj first." }
                            if (ProbeSession.observing) {
                                result.success(null)
                                return@setMethodCallHandler
                            }
                            check(ProbeSession.open()) { "Wait for the Stop notification before opening Settings." }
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

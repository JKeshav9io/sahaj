package com.sahaj.mobile

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import kotlin.concurrent.thread

// One observation per manual capture. Never retain a sample buffer.
internal class CaptureEvidence {
    private val activity = InputActivity()
    private var silenced: Boolean? = null
    var readFailed = false
        private set

    fun failedRead() {
        readFailed = true
    }

    fun accept(samples: ShortArray, count: Int, clientSilenced: Boolean?) {
        if (clientSilenced != null) silenced = silenced == true || clientSilenced
        activity.accept(samples, count)
    }

    fun summary() = "${activity.summary()} silenced=${silenced ?: "unknown"} readFailed=$readFailed"
}

// Serialize admission and the first cancellation across the audio worker and main thread.
// Only offsets from this press leave the capture. A late release is never clipped.
internal class CaptureTiming(
    private val pressStarted: Long,
    private val lease: RecorderLease,
    private val now: () -> Long,
) {
    private var lastAcceptedBlock: Long? = null
    private var cancellationRequested: Long? = null
    private var reason: String? = null

    private fun stop(at: Long, cause: String) {
        if (reason != null) return
        reason = cause
        cancellationRequested = at
        lease.cancel()
    }

    private fun allowed(at: Long): Boolean {
        if (at >= pressStarted + CAPTURE_LIMIT_MS) stop(at, "deadline")
        return lease.running
    }

    @Synchronized fun canRead(): Boolean = allowed(now())

    @Synchronized fun accept(count: Int): Boolean {
        val at = now()
        if (!allowed(at) || !lease.accept(count)) return false
        lastAcceptedBlock = at
        return true
    }

    @Synchronized fun cancel(cause: String): String {
        stop(now(), cause)
        return checkNotNull(reason)
    }

    @Synchronized fun releasedSummary(): String {
        val released = now()
        val last = lastAcceptedBlock?.minus(pressStarted) ?: "none"
        return "pressStarted=0 deadlineAt=$CAPTURE_LIMIT_MS lastAcceptedBlock=$last " +
            "cancellationRequested=${checkNotNull(cancellationRequested) - pressStarted} " +
            "recorderReleased=${released - pressStarted}"
    }
}

class FeasibilityMicrophone : Service() {
    private class Capture(val recorder: AudioRecord, val lease: RecorderLease, pressStarted: Long) {
        val timing = CaptureTiming(pressStarted, lease, SystemClock::elapsedRealtime)
        var reason = "input_ended"
    }

    private val main = Handler(Looper.getMainLooper())
    private var owner: ScreenFeasibilityProbe? = null
    private var capture: Capture? = null
    private var stopAction: PendingIntent? = null
    private val screenOff = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            owner?.stop("screen_off")
        }
    }

    override fun onCreate() {
        super.onCreate()
        registerReceiver(screenOff, IntentFilter(Intent.ACTION_SCREEN_OFF))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val token = intent?.getLongExtra("token", -1L) ?: -1L
        val probe = ScreenFeasibilityProbe.connected
        if (probe?.acceptsAudioService(token) != true) {
            if (owner == null) stopSelfResult(startId)
            return START_NOT_STICKY
        }
        if (intent?.action == STOP) {
            if (owner === probe) probe.stop("notification_stop")
            return START_NOT_STICKY
        }
        owner = probe
        try {
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(NotificationChannel(CHANNEL, "M0 microphone test", NotificationManager.IMPORTANCE_LOW))
            check(manager.getNotificationChannel(CHANNEL)?.importance != NotificationManager.IMPORTANCE_NONE)
            val cancel = Intent(this, FeasibilityMicrophone::class.java).setAction(STOP).putExtra("token", token)
            val stop = PendingIntent.getService(this, token.toInt(), cancel, PendingIntent.FLAG_IMMUTABLE)
            stopAction = stop
            val notification = Notification.Builder(this, CHANNEL)
                .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .setContentTitle("Sahaj M0 microphone test")
                .setContentText("Local capture while holding the M0 microphone button")
                .setOngoing(true)
                .setDeleteIntent(stop)
                .addAction(Notification.Action.Builder(null, "Stop", stop).build())
                .apply {
                    if (Build.VERSION.SDK_INT >= 31) setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
                }
                .build()
            if (Build.VERSION.SDK_INT >= 30) {
                startForeground(NOTIFICATION, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
            } else startForeground(NOTIFICATION, notification)
            probe.audioReady(this)
            Log.i(ScreenFeasibilityProbe.TAG, "microphone ready")
        } catch (_: RuntimeException) {
            probe.stop("microphone_service_refused")
            stopSelfResult(startId)
        }
        return START_NOT_STICKY
    }

    internal fun hasStopAction(): Boolean = getSystemService(NotificationManager::class.java).activeNotifications.any {
        it.id == NOTIFICATION && it.notification.actions?.any { action -> action.actionIntent == stopAction } == true
    }

    internal fun startCapture(pressStarted: Long): Boolean {
        if (owner == null || capture != null || !hasStopAction() || ProbeSession.active) return false
        val lease = RecorderLease.acquire() ?: return false
        var pending: AudioRecord? = null
        try {
            val minBytes = AudioRecord.getMinBufferSize(16_000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            check(minBytes > 0)
            val recorder = AudioRecord(
                MediaRecorder.AudioSource.MIC, 16_000, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT, maxOf(minBytes, 1280),
            )
            pending = recorder
            check(recorder.state == AudioRecord.STATE_INITIALIZED)
            recorder.startRecording()
            check(recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING)
            val current = Capture(recorder, lease, pressStarted)
            capture = current
            thread(name = "Sahaj M0 microphone") { measure(current) }
            Log.i(ScreenFeasibilityProbe.TAG, "microphone started")
            return true
        } catch (_: RuntimeException) {
            capture = null
            try {
                pending?.release()
            } finally {
                lease.cancel()
                lease.released()
            }
            Log.i(ScreenFeasibilityProbe.TAG, "microphone start failed")
            return false
        }
    }

    private fun measure(current: Capture) {
        val recorder = current.recorder
        val samples = ShortArray(320)
        val evidence = CaptureEvidence()
        try {
            while (current.timing.canRead()) {
                val count = recorder.read(samples, 0, samples.size)
                if (!current.timing.canRead()) break
                if (count <= 0) {
                    evidence.failedRead()
                    break
                }
                val silenced = if (Build.VERSION.SDK_INT >= 29) {
                    recorder.activeRecordingConfiguration?.isClientSilenced
                } else null
                // Either the read or the configuration query can straddle the deadline.
                if (!current.timing.accept(count)) break
                evidence.accept(samples, count, silenced)
                samples.fill(0)
            }
        } catch (_: RuntimeException) {
            if (current.timing.canRead()) evidence.failedRead()
        } finally {
            samples.fill(0)
            main.post {
                val wasRunning = capture === current
                if (wasRunning) stopCapture(if (evidence.readFailed) "read_failed" else "input_ended")
                try {
                    recorder.release()
                } finally {
                    current.lease.released()
                }
                val times = current.timing.releasedSummary()
                Log.i(ScreenFeasibilityProbe.TAG, "microphone released reason=${current.reason} ${evidence.summary()} $times")
                if (wasRunning) {
                    if (current.reason == "deadline") owner?.captureDeadline(this)
                    else owner?.stop("microphone_input_lost")
                }
            }
        }
    }

    internal fun stopCapture(reason: String) {
        val current = capture ?: return
        capture = null
        current.reason = current.timing.cancel(reason)
        try {
            current.recorder.stop()
        } catch (_: IllegalStateException) {
            // The audio worker may already have left read().
        }
    }

    override fun onDestroy() {
        unregisterReceiver(screenOff)
        stopCapture("service_destroyed")
        stopAction?.cancel()
        stopForeground(STOP_FOREGROUND_REMOVE)
        owner?.audioDestroyed(this)
        owner = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private companion object {
        const val CHANNEL = "m0_feasibility"
        const val NOTIFICATION = 30
        const val STOP = "com.sahaj.mobile.M0_STOP"
    }
}

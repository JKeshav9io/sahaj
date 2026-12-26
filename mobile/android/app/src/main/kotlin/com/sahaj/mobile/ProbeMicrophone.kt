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
import kotlin.concurrent.thread

class ProbeMicrophone : Service() {
    private val main = Handler(Looper.getMainLooper())
    private var capture: Capture? = null
    private val screenOff = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            ProbeSession.stop("The screen turned off.")
        }
    }

    override fun onCreate() {
        super.onCreate()
        registerReceiver(screenOff, IntentFilter(Intent.ACTION_SCREEN_OFF))
    }

    private var stopAction: PendingIntent? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val token = intent?.getLongExtra(TOKEN, -1L) ?: -1L
        if (!ProbeSession.active || token != ProbeSession.generation) {
            if (!ProbeSession.active) stopSelfResult(startId)
            return START_NOT_STICKY
        }
        val action = intent?.action
        if (action == STOP || action == DISMISSED) {
            ProbeSession.notificationStop(token, dismissed = action == DISMISSED)
            return START_NOT_STICKY
        }
        if (ProbeSession.microphone === this) return START_NOT_STICKY
        try {
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL, "Settings feasibility test", NotificationManager.IMPORTANCE_LOW),
            )
            check(notificationsAllowed(this))
            fun cancellation(actionName: String) = PendingIntent.getService(
                this, token.toInt(), startIntent(this, token).setAction(actionName),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            val stop = cancellation(STOP)
            stopAction = stop
            val builder = Notification.Builder(this, CHANNEL)
                .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .setContentTitle("Sahaj Settings test")
                .setContentText("Capture only on verified Font size. Expand to stop.")
                .setOngoing(true)
                .setDeleteIntent(cancellation(DISMISSED))
                .addAction(Notification.Action.Builder(null, "Stop", stop).build())
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                builder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
            }
            val notification = builder.build()
            if (Build.VERSION.SDK_INT >= 30) {
                startForeground(1, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
            } else {
                startForeground(1, notification)
            }
            probeLog("notification requested id=$token")
            if (!ProbeSession.serviceReady(this, token)) stopSelfResult(startId)
        } catch (failure: RuntimeException) {
            probeLog("foreground service failure=${failure.javaClass.simpleName}")
            ProbeSession.stop("Android refused to start the microphone service.")
            stopSelfResult(startId)
        }
        return START_NOT_STICKY
    }

    fun hasStopAction(): Boolean = getSystemService(NotificationManager::class.java).activeNotifications.any {
        it.id == 1 && it.notification.channelId == CHANNEL &&
            it.notification.actions?.any { action -> action.actionIntent == stopAction } == true
    }

    fun removeNotification() {
        stopForeground(STOP_FOREGROUND_REMOVE)
        probeLog("notification removal requested")
    }

    internal fun startCapture(voice: SaarasPress? = null): Boolean {
        if (ProbeSession.microphone !== this || capture != null) return false
        if (voice == null && !ProbeSession.verified) return false
        val lease = RecorderLease.acquire() ?: return false
        var recorder: AudioRecord? = null
        try {
            val minBytes = AudioRecord.getMinBufferSize(
                RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
            )
            check(minBytes > 0)
            val device = AudioRecord(
                MediaRecorder.AudioSource.MIC, RATE, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT, maxOf(minBytes, 1280),
            )
            recorder = device
            check(device.state == AudioRecord.STATE_INITIALIZED)
            probeLog("AudioRecord initialized")
            device.startRecording()
            check(device.recordingState == AudioRecord.RECORDSTATE_RECORDING)
            val current = Capture(device, lease)
            capture = current
            probeLog("AudioRecord recording")
            thread(name = "Sahaj probe audio") {
                val samples = ShortArray(320)
                try {
                    while (lease.running) {
                        val count = device.read(samples, 0, samples.size)
                        if (!lease.accept(count)) break
                        if (voice != null && !voice.offer(samples, count)) break
                        samples.fill(0)
                        if (lease.frames == count.toLong()) probeLog("AudioRecord first frames")
                    }
                } catch (failure: RuntimeException) {
                    probeLog("AudioRecord read failure=${failure.javaClass.simpleName}")
                } finally {
                    samples.fill(0)
                    main.post {
                        // Neither stop nor a new start may race release. The worker has left read().
                        if (capture === current && ProbeSession.microphone === this) {
                            ProbeSession.stop("The microphone stopped returning audio.")
                        }
                        release(device, lease)
                    }
                }
            }
        } catch (failure: RuntimeException) {
            probeLog("AudioRecord initialization failure=${failure.javaClass.simpleName}")
            capture = null
            release(recorder, lease)
            ProbeSession.stop("Unable to capture audio. Check microphone access and other apps.")
            return false
        }
        return true
    }

    private fun release(device: AudioRecord?, lease: RecorderLease) {
        device?.release()
        lease.released()
        probeLog("AudioRecord released")
    }

    fun stopCapture() {
        val current = capture ?: return
        val frames = current.lease.cancel()
        capture = null
        try {
            current.device.stop()
        } catch (_: IllegalStateException) {
            // The device can already be stopped after microphone loss.
        }
        ProbeSession.audioFrames += frames
        probeLog("AudioRecord stopped frames=${ProbeSession.audioFrames}")
    }

    fun capturedFrames(): Long? = capture?.let { ProbeSession.audioFrames + it.lease.frames }

    override fun onDestroy() {
        unregisterReceiver(screenOff)
        stopCapture()
        ProbeSession.destroyed(this)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private class Capture(val device: AudioRecord, val lease: RecorderLease)

    internal companion object {
        private const val RATE = 16_000
        private const val CHANNEL = "settings_probe"
        private const val STOP = "com.sahaj.mobile.STOP_SETTINGS_PROBE"
        private const val DISMISSED = "com.sahaj.mobile.DISMISS_SETTINGS_PROBE"
        private const val TOKEN = "generation"

        fun startIntent(context: Context, generation: Long) =
            Intent(context, ProbeMicrophone::class.java).putExtra(TOKEN, generation)

        fun notificationsAllowed(context: Context): Boolean {
            if (Build.VERSION.SDK_INT < 26) return false
            if (Build.VERSION.SDK_INT >= 33 &&
                context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) !=
                android.content.pm.PackageManager.PERMISSION_GRANTED) return false
            val manager = context.getSystemService(NotificationManager::class.java)
            return manager.areNotificationsEnabled() &&
                manager.getNotificationChannel(CHANNEL)?.importance != NotificationManager.IMPORTANCE_NONE
        }
    }
}

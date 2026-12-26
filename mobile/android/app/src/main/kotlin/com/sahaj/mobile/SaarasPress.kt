package com.sahaj.mobile

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString.Companion.toByteString
import org.json.JSONObject

/** Exactly one socket and PCM stream per press. The recorder is owned by ProbeMicrophone. */
internal class SaarasPress(
    val binding: VoicePress,
    private val onReady: () -> Unit,
    private val onFinal: (String) -> Unit,
    private val onFailed: () -> Unit,
) {
    private enum class Phase { CONNECTING, CAPTURING, RELEASED, CLOSED }

    private var phase = Phase.CONNECTING
    private var socket: WebSocket? = null
    private val pcm = ByteBuffer.allocate(VOICE_PCM_BYTES).order(ByteOrder.LITTLE_ENDIAN)
    private var sequence = 0L

    @Synchronized fun connect(token: String) {
        check(socket == null)
        val request = Request.Builder().url("ws://127.0.0.1:8765/ptt?language=auto")
            .header("Authorization", "Bearer $token").build()
        socket = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                synchronized(this@SaarasPress) {
                    if (phase != Phase.CONNECTING || !webSocket.send(control("turn.begin"))) {
                        webSocket.cancel()
                    }
                }
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                if (text.length > 8192) {
                    fail()
                    return
                }
                val message = try { JSONObject(text) } catch (_: org.json.JSONException) {
                    fail()
                    return
                }
                synchronized(this@SaarasPress) {
                    if (phase == Phase.CLOSED || !matches(message)) return
                    when (message.optString("type")) {
                        "turn.ready" -> if (phase == Phase.CONNECTING) {
                            phase = Phase.CAPTURING
                            onReady()
                        }
                        "transcript.final" -> {
                            val value = message.opt("text") as? String
                            if (phase == Phase.RELEASED && value != null &&
                                value.isNotBlank() && value.length <= 1024) {
                                close()
                                onFinal(value)
                            }
                        }
                    }
                }
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = fail()
            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) = fail()
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) = fail()
        })
    }

    private fun matches(message: JSONObject) = binding.matchesReply(
        message.opt("v"), message.opt("epoch"), message.opt("turn_id"), message.opt("stream_id"),
    )

    private fun control(kind: String) = JSONObject()
        .put("v", VOICE_VERSION).put("type", kind)
        .put("epoch", binding.epoch).put("turn_id", binding.turnId)
        .put("stream_id", binding.streamId).toString()

    @Synchronized fun offer(samples: ShortArray, count: Int): Boolean {
        if (phase != Phase.CAPTURING) return false
        val transport = socket ?: return false
        for (index in 0 until count) {
            pcm.putShort(samples[index])
            if (!pcm.hasRemaining()) {
                val packet = binding.audioHeader(sequence) + pcm.array()
                val sent = transport.queueSize() <= MAX_QUEUE_BYTES &&
                    sequence < MAX_FRAMES && transport.send(packet.toByteString())
                pcm.array().fill(0)
                pcm.clear()
                packet.fill(0)
                if (!sent) {
                    fail()
                    return false
                }
                sequence++
            }
        }
        return true
    }

    /** The caller stops the recorder first. Locking keeps turn.end after any last complete frame. */
    @Synchronized fun release(): Boolean {
        if (phase != Phase.CAPTURING || sequence == 0L) {
            close()
            return false
        }
        phase = Phase.RELEASED
        pcm.array().fill(0)
        return if (socket?.send(control("turn.end")) == true) true else {
            close()
            false
        }
    }

    @Synchronized fun close() {
        phase = Phase.CLOSED
        pcm.array().fill(0)
        socket?.cancel()
        socket = null
    }

    @Synchronized private fun fail() {
        if (phase == Phase.CLOSED) return
        close()
        onFailed()
    }

    private companion object {
        const val MAX_QUEUE_BYTES = 10L * (VOICE_HEADER_BYTES + VOICE_PCM_BYTES)
        const val MAX_FRAMES = 1000
        val client = OkHttpClient.Builder().connectTimeout(5, TimeUnit.SECONDS).build()
    }
}

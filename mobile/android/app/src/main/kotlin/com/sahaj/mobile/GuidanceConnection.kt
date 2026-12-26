package com.sahaj.mobile

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import java.util.concurrent.TimeUnit

internal data class GuidanceReply(val type: String, val binding: GuidanceBinding, val decision: String?)

/** Authentication and transport only. Session state is owned by the main thread. */
internal class GuidanceConnection(
    token: String,
    opened: () -> Unit,
    received: (GuidanceReply) -> Unit,
    failed: () -> Unit,
) {
    private val socket = client.newWebSocket(
        Request.Builder().url("ws://127.0.0.1:8765/guidance")
            .header("Authorization", "Bearer $token").build(),
        object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) = opened()

            override fun onMessage(webSocket: WebSocket, text: String) {
                val reply = if (text.length <= 8192) parse(text) else null
                if (reply == null) {
                    webSocket.cancel()
                    failed()
                } else received(reply)
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) = failed()
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = failed()
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) = failed()
        },
    )

    fun send(kind: String, binding: GuidanceBinding, fields: JSONObject = JSONObject()): Boolean {
        fields.put("v", 1).put("type", kind).put("session_id", binding.session)
            .put("epoch", binding.epoch).put("turn_id", binding.turn)
            .put("goal_revision", binding.goalRevision).put("screen_revision", binding.screenRevision)
            .put("generation", binding.generation)
        return socket.queueSize() <= 8192 && socket.send(fields.toString())
    }

    fun close() = socket.cancel()

    private companion object {
        val client = OkHttpClient.Builder().connectTimeout(5, TimeUnit.SECONDS)
            .followRedirects(false).followSslRedirects(false).build()

        fun parse(text: String): GuidanceReply? {
            val message = try { JSONObject(text) } catch (_: org.json.JSONException) { return null }
            fun integer(key: String): Long? = when (val value = message.opt(key)) {
                is Int -> value.toLong()
                is Long -> value
                else -> null
            }
            if (integer("v") != 1L) return null
            val binding = GuidanceBinding(
                message.opt("session_id") as? String ?: return null,
                integer("epoch") ?: return null,
                integer("turn_id") ?: return null,
                integer("goal_revision") ?: return null,
                integer("screen_revision") ?: return null,
                integer("generation") ?: return null,
            )
            val type = message.opt("type") as? String ?: return null
            val decision = message.opt("decision") as? String
            val extra = when (type) {
                "intent.result" -> {
                    if (decision !in setOf("INCREASE_FONT_SIZE", "ASK_CLARIFICATION", "OUT_OF_SCOPE")) return null
                    1
                }
                "guidance.result" -> {
                    val target = message.opt("target_id")
                    val outcome = message.opt("expected_outcome")
                    if (decision == "INCREASE_ONE_STEP") {
                        if (target != FONT_SIZE_TARGET || outcome != "FONT_SCALE_INCREASE") return null
                    } else if (decision != "WAIT" || target !== JSONObject.NULL || outcome !== JSONObject.NULL) {
                        return null
                    }
                    3
                }
                "guidance.error" -> 0
                else -> return null
            }
            if (message.length() != 8 + extra) return null
            return GuidanceReply(type, binding, decision)
        }
    }
}

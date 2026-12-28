package com.sahaj.mobile

import com.sahaj.mobile.assistance.AssistanceContract
import com.sahaj.mobile.assistance.AssistanceReply
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONObject

internal const val FONT_SIZE_INSTRUCTION = "Increase Font size one step."

internal data class GuidanceReply(
    val type: String, val binding: GuidanceBinding, val decision: String?, val instruction: String?,
)

/** Authentication and transport only. Session state is owned by the main thread. */
internal class GuidanceConnection(
    token: String,
    endpoint: VoiceEndpoint,
    val source: Any,
    player: GuidancePlayer,
    opened: () -> Unit,
    received: (GuidanceReply) -> Unit,
    failed: () -> Unit,
    private val assistance: ((AssistanceReply) -> Unit)? = null,
    private val ended: ((String) -> Unit)? = null,
) {
    private val socket = endpoint.client.newWebSocket(
        Request.Builder().url(if (assistance == null) endpoint.guidanceUrl else endpoint.assistanceUrl)
            .header("Authorization", "Bearer $token").build(),
        object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) = opened()

            override fun onMessage(webSocket: WebSocket, text: String) {
                if (assistance != null) {
                    val reply = AssistanceContract.decode(text)
                    if (reply is AssistanceReply.Audio) {
                        val message = parseObject(text)
                        if (message != null && audio(message, reply.binding, player, source)) return
                    } else if (reply != null) {
                        assistance.invoke(reply)
                        return
                    }
                    webSocket.cancel()
                    disconnected("schema")
                    return
                }
                val message = if (text.length <= 8192 && text.toByteArray().size <= 8192)
                    parseObject(text) else null
                val binding = message?.let(::binding)
                if (message != null && binding != null) {
                    if (audio(message, binding, player, source)) return
                    val reply = parse(message, binding)
                    if (reply != null) {
                        received(reply)
                        return
                    }
                }
                webSocket.cancel()
                disconnected()
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                if (bytes.size in 10..8192) {
                    player.binary(source, bytes.toByteArray())
                } else {
                    webSocket.cancel()
                    disconnected()
                }
            }

            private fun disconnected(category: String = "transport") {
                player.disconnected(source)
                if (ended != null) ended.invoke(category) else failed()
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) = disconnected(closeCategory(code))
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = disconnected(closeCategory(code))
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) =
                disconnected(response?.code?.let(::closeCategory) ?: "transport")
        },
    )

    fun send(kind: String, binding: GuidanceBinding, fields: JSONObject = JSONObject()): Boolean {
        fields.put("v", if (assistance == null) 1 else 2).put("type", kind).put("session_id", binding.session)
            .put("epoch", binding.epoch).put("turn_id", binding.turn)
            .put("goal_revision", binding.goalRevision).put("screen_revision", binding.screenRevision)
            .put("generation", binding.generation)
        val encoded = fields.toString()
        return encoded.toByteArray().size <= 8192 && socket.queueSize() <= 8192 && socket.send(encoded)
    }

    fun close() = socket.cancel()

    private companion object {
        fun closeCategory(code: Int) = when (code) {
            401, 403, 4401, 4403 -> "authorization"
            429, 4429 -> "limit"
            1002, 1003, 1007, 1009 -> "schema"
            else -> "remote_close"
        }

        fun parseObject(text: String) = try { JSONObject(text) } catch (_: org.json.JSONException) { null }

        fun JSONObject.integer(key: String): Long? = when (val value = opt(key)) {
            is Int -> value.toLong()
            is Long -> value
            else -> null
        }

        fun binding(message: JSONObject): GuidanceBinding? {
            if (message.integer("v") != 1L) return null
            return GuidanceBinding(
                message.opt("session_id") as? String ?: return null,
                message.integer("epoch") ?: return null,
                message.integer("turn_id") ?: return null,
                message.integer("goal_revision") ?: return null,
                message.integer("screen_revision") ?: return null,
                message.integer("generation") ?: return null,
            )
        }

        fun audio(message: JSONObject, binding: GuidanceBinding, player: GuidancePlayer, source: Any): Boolean {
            val id = message.integer("stream_id")?.takeIf { it in 1..0xffffffffL }
            when (message.opt("type")) {
                "audio.output.start" -> {
                    if (id == null || message.length() != 13 || message.opt("encoding") != "pcm_s16le" ||
                        message.integer("sample_rate") != 16000L || message.integer("channels") != 1L ||
                        message.integer("chunk_bytes") != OUTPUT_CHUNK_BYTES.toLong()
                    ) return false
                    player.start(source, binding, id)
                }
                "audio.output.end" -> {
                    val chunks = message.integer("chunks") ?: return false
                    val bytes = message.integer("pcm_bytes") ?: return false
                    if (id == null || message.length() != 11 || chunks !in 1..400L ||
                        bytes !in 2..OUTPUT_MAX_BYTES.toLong() || bytes % 2L != 0L
                    ) return false
                    player.end(source, binding, id, chunks.toInt(), bytes.toInt())
                }
                "audio.output.error" -> {
                    if (message.length() != 10 || (id == null && message.opt("stream_id") !== JSONObject.NULL) ||
                        message.opt("category") !in setOf("timeout", "provider")
                    ) return false
                    player.error(source, binding, id)
                }
                else -> return false
            }
            return true
        }

        fun parse(message: JSONObject, binding: GuidanceBinding): GuidanceReply? {
            val type = message.opt("type") as? String ?: return null
            val decision = message.opt("decision") as? String
            val instruction = message.opt("instruction") as? String
            val extra = when (type) {
                "intent.result" -> {
                    if (decision !in setOf("INCREASE_FONT_SIZE", "ASK_CLARIFICATION", "OUT_OF_SCOPE")) return null
                    1
                }
                "guidance.result" -> {
                    val target = message.opt("target_id")
                    val outcome = message.opt("expected_outcome")
                    if (decision == "INCREASE_ONE_STEP") {
                        if (target != FONT_SIZE_TARGET || outcome != "FONT_SCALE_INCREASE" ||
                            instruction != FONT_SIZE_INSTRUCTION
                        ) return null
                    } else if (decision != "WAIT" || target !== JSONObject.NULL || outcome !== JSONObject.NULL) {
                        return null
                    }
                    if (decision == "INCREASE_ONE_STEP") 4 else 3
                }
                "guidance.error" -> 0
                else -> return null
            }
            if (message.length() != 8 + extra) return null
            return GuidanceReply(type, binding, decision, instruction)
        }
    }
}

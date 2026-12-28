package com.sahaj.mobile

import java.io.IOException
import java.net.URI
import java.util.concurrent.TimeUnit
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONObject

internal class VoiceEndpoint private constructor(private val origin: String, val hosted: Boolean) {
    val client get() = if (hosted) hostedClient else usbClient
    val guidanceUrl get() = "$origin/guidance"
    val assistanceUrl get() = "$guidanceUrl/v2"
    val pressUrl get() = "$origin/ptt?language=auto"

    fun exchange(invite: String, completed: (String?, String?) -> Unit): Call {
        check(hosted)
        val request = Request.Builder().url("https://" + origin.removePrefix("wss://") + "/v1/auth/demo")
            .header("Authorization", "Bearer $invite")
            .post(ByteArray(0).toRequestBody())
            .build()
        return exchangeClient.newCall(request).also { call ->
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    completed(null, "Hosted service unavailable. Check Wi-Fi and start again.")
                }

                override fun onResponse(call: Call, response: Response) {
                    response.use {
                        val token = if (it.isSuccessful) runCatching {
                            val source = checkNotNull(it.body).source()
                            check(!source.request(1025))
                            JSONObject(source.readUtf8()).getString("token")
                                .takeIf { value -> value.matches(Regex("[A-Za-z0-9_.-]{1,1024}")) }
                        }.getOrNull() else null
                        val error = when (it.code) {
                            401 -> "Hosted invite rejected. Check the invite and start again."
                            429 -> "Hosted demo limit reached. Wait and start again."
                            else -> "Hosted service unavailable. Check Wi-Fi and start again."
                        }
                        completed(token, if (token == null) error else null)
                    }
                }
            })
        }
    }

    companion object {
        val USB = VoiceEndpoint("ws://127.0.0.1:8765", false)
        private val usbClient = OkHttpClient.Builder().connectTimeout(5, TimeUnit.SECONDS)
            .followRedirects(false).followSslRedirects(false).build()
        private val hostedClient = usbClient.newBuilder().retryOnConnectionFailure(false)
            .pingInterval(5, TimeUnit.SECONDS).build()
        private val exchangeClient = hostedClient.newBuilder().callTimeout(8, TimeUnit.SECONDS).build()

        fun fromBuildOrigin(origin: String): VoiceEndpoint {
            val uri = try { URI(origin) } catch (_: java.net.URISyntaxException) { null }
            val host = uri?.host
            require(uri?.scheme == "wss" && host != null && host == uri.rawAuthority &&
                host.contains('.') && host.any(Char::isLetter) && !host.endsWith('.') &&
                uri.rawPath.isEmpty() && uri.rawQuery == null && uri.rawFragment == null) {
                "Configure a hosted wss:// origin for this debug build."
            }
            return VoiceEndpoint("wss://$host", true)
        }
    }
}

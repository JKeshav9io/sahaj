package com.sahaj.mobile

import org.junit.Assert.assertEquals
import org.junit.Test

class VoiceEndpointTest {
    @Test fun hostedAndUsbUseTheirOwnRoutes() {
        val hosted = VoiceEndpoint.fromBuildOrigin("wss://demo.example.com")
        assertEquals("wss://demo.example.com/guidance", hosted.guidanceUrl)
        assertEquals("wss://demo.example.com/ptt?language=auto", hosted.pressUrl)
        assertEquals("ws://127.0.0.1:8765/guidance", VoiceEndpoint.USB.guidanceUrl)
        assertEquals("ws://127.0.0.1:8765/ptt?language=auto", VoiceEndpoint.USB.pressUrl)
    }

    @Test fun hostedOriginRejectsCleartextAndEmbeddedRequestDetails() {
        listOf(
            "ws://demo.example.com", "https://demo.example.com",
            "wss://user@demo.example.com", "wss://demo.example.com:443",
            "wss://demo.example.com/ptt", "wss://demo.example.com?token=x",
            "wss://demo.example.com#fragment",
        ).forEach { origin ->
            org.junit.Assert.assertThrows(IllegalArgumentException::class.java) {
                VoiceEndpoint.fromBuildOrigin(origin)
            }
        }
    }
}

package com.sahaj.mobile

internal enum class VoiceOrigin { ACTIVITY, OVERLAY }

internal class VoicePressOwner(val origin: VoiceOrigin, private val control: Any) {
    private var held = true

    fun matches(origin: VoiceOrigin, control: Any) = this.origin == origin && this.control === control

    fun admitsCapture(live: Boolean) = held && live

    fun release() { held = false }
}

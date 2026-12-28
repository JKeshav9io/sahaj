package com.sahaj.mobile

import com.sahaj.mobile.assistance.FontOutcome
import com.sahaj.mobile.assistance.OutcomeVerifier

import java.nio.ByteBuffer

internal const val VOICE_VERSION = 1
internal const val VOICE_PCM_BYTES = 640
internal const val VOICE_HEADER_BYTES = 17
internal const val FONT_SIZE_TARGET = "font_size"
internal const val MAX_VOICE_ID = 0xffffffffL

internal data class VoicePress(val epoch: Long, val turnId: Long, val streamId: Long) {
    init {
        require(epoch in 1..MAX_VOICE_ID && turnId in 1..MAX_VOICE_ID && streamId in 1..MAX_VOICE_ID)
    }

    fun matchesReply(version: Any?, epoch: Any?, turnId: Any?, streamId: Any?): Boolean {
        fun integer(value: Any?) = when (value) {
            is Int -> value.toLong()
            is Long -> value
            else -> null
        }
        return integer(version) == VOICE_VERSION.toLong() &&
            integer(epoch) == this.epoch && integer(turnId) == this.turnId &&
            integer(streamId) == this.streamId
    }

    fun audioHeader(sequence: Long): ByteArray {
        require(sequence in 0..MAX_VOICE_ID)
        return ByteBuffer.allocate(VOICE_HEADER_BYTES).put(VOICE_VERSION.toByte())
            .putInt(epoch.toInt()).putInt(turnId.toInt()).putInt(streamId.toInt())
            .putInt(sequence.toInt()).array()
    }
}

internal enum class GuidanceRejection { STALE_EPOCH, STALE_SCREEN, MISSING_TARGET, UNSAFE_SCREEN }

internal data class SettingsVoiceScreen(
    val revision: Long,
    val eligible: Boolean,
    val visibleTarget: String?,
    val baselineFontScale: Float?,
    val fontScale: Float?,
)

internal data class SettingsGuidance(val epoch: Long, val revision: Long, val target: String) {
    fun reject(currentEpoch: Long, screen: SettingsVoiceScreen): GuidanceRejection? = when {
        epoch != currentEpoch -> GuidanceRejection.STALE_EPOCH
        !screen.eligible -> GuidanceRejection.UNSAFE_SCREEN
        revision != screen.revision -> GuidanceRejection.STALE_SCREEN
        target != screen.visibleTarget -> GuidanceRejection.MISSING_TARGET
        else -> null
    }
}

internal enum class FontSizeProgress { INCREASE, DISPLAY_SIZE_CHANGED, FONT_SIZE_DECREASED, COMPLETE }

internal class FontSizeProgressCheck {
    private var previousDensity: Int? = null
    var progress = FontSizeProgress.INCREASE
        private set

    fun observe(baseline: Float, scale: Float, densityDpi: Int): FontSizeProgress {
        val outcome = OutcomeVerifier.fontScale(baseline, scale)
        if (outcome == FontOutcome.UNAVAILABLE) return progress
        val densityChanged = previousDensity?.let { it != densityDpi } == true
        previousDensity = densityDpi
        progress = when {
            progress == FontSizeProgress.COMPLETE || outcome == FontOutcome.INCREASED -> FontSizeProgress.COMPLETE
            outcome == FontOutcome.DECREASED -> FontSizeProgress.FONT_SIZE_DECREASED
            densityChanged -> FontSizeProgress.DISPLAY_SIZE_CHANGED
            progress == FontSizeProgress.DISPLAY_SIZE_CHANGED -> progress
            else -> FontSizeProgress.INCREASE
        }
        return progress
    }
}

internal class SettingsTextFlow {
    private var presses = 0L
    private var held: VoicePress? = null
    var command: VoicePress? = null
        private set
    private val progressCheck = FontSizeProgressCheck()
    val progress get() = progressCheck.progress

    fun begin(): VoicePress {
        check(held == null && command == null)
        val id = ++presses
        return VoicePress(id, id, id).also { held = it }
    }

    fun release(press: VoicePress): Boolean {
        if (held != press) return false
        held = null
        command = press
        return true
    }

    fun cancelHeld() { held = null }

    fun cancel(press: VoicePress) {
        if (held == press) held = null
    }

    fun observe(screen: SettingsVoiceScreen, densityDpi: Int): FontSizeProgress {
        if (command == null || !screen.eligible || screen.visibleTarget != FONT_SIZE_TARGET) return progress
        val baseline = screen.baselineFontScale ?: return progress
        val scale = screen.fontScale ?: return progress
        return progressCheck.observe(baseline, scale, densityDpi)
    }
}

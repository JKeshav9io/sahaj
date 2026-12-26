package com.sahaj.mobile

import java.util.Properties
import org.junit.Assert.*
import org.junit.Test

class SettingsVoiceContractTest {
    private val fixture = Properties().apply {
        checkNotNull(SettingsVoiceContractTest::class.java.getResourceAsStream("/voice-v1-shared.properties")).use(::load)
    }
    private fun number(key: String) = fixture.getProperty(key).toLong()
    private val press = VoicePress(number("epoch"), number("turn_id"), number("stream_id"))
    private val original = SettingsVoiceScreen(
        number("screen_revision"), true, fixture.getProperty("target_id"),
        fixture.getProperty("baseline_font_scale").toFloat(),
        fixture.getProperty("baseline_font_scale").toFloat(),
    )

    @Test fun headerMatchesSharedPythonFixture() {
        val hex = press.audioHeader(number("sequence")).joinToString("") { "%02x".format(it) }
        assertEquals(fixture.getProperty("header_hex"), hex)
        assertEquals(number("payload_bytes").toInt(), VOICE_PCM_BYTES)
    }

    @Test fun replyMustMatchTheExactCurrentPressBinding() {
        assertTrue(press.matchesReply(1, press.epoch, press.turnId, press.streamId))
        assertFalse(press.matchesReply(1, press.epoch, press.turnId - 1, press.streamId))
        assertFalse(press.matchesReply(1, press.epoch, press.turnId, press.streamId - 1))
        assertFalse(press.matchesReply(1, press.epoch.toString(), press.turnId, press.streamId))
        assertFalse(press.matchesReply(1, press.epoch, press.turnId, press.streamId.toDouble()))
    }

    @Test fun staleAndUnsafeGuidanceIsRejectedWithSharedReasons() {
        val proposal = SettingsGuidance(press.epoch, original.revision, FONT_SIZE_TARGET)
        assertNull(proposal.reject(press.epoch, original))
        assertEquals(fixture["stale_epoch"], proposal.reject(press.epoch + 1, original)?.name)
        assertEquals(fixture["stale_screen"], proposal.reject(press.epoch,
            original.copy(revision = original.revision + 1))?.name)
        assertEquals(fixture["missing_target"], proposal.reject(press.epoch,
            original.copy(visibleTarget = null))?.name)
        assertEquals(fixture["unsafe_screen"], proposal.reject(press.epoch,
            original.copy(eligible = false, visibleTarget = null))?.name)
    }

    @Test fun cancelledPressCannotCommitAnotherPress() {
        val flow = SettingsTextFlow()
        val first = flow.begin()
        flow.cancel(first)
        val second = flow.begin()
        assertNotEquals(first.streamId, second.streamId)
        assertFalse(flow.release(first))
        assertFalse(flow.release(second.copy(turnId = first.turnId)))
        assertTrue(flow.release(second))
        assertFalse(flow.release(second))
    }

    @Test fun displaySizeChangeKeepsFontSizeGoalPendingUntilVerifiedIncrease() {
        val flow = SettingsTextFlow()
        assertTrue(flow.release(flow.begin()))
        assertEquals(FontSizeProgress.INCREASE, flow.observe(original, 420))
        assertEquals(FontSizeProgress.DISPLAY_SIZE_CHANGED, flow.observe(original, 460))
        val changed = original.copy(fontScale = fixture.getProperty("font_scale").toFloat())
        assertEquals(FontSizeProgress.DISPLAY_SIZE_CHANGED, flow.observe(changed.copy(eligible = false), 460))
        assertEquals(FontSizeProgress.COMPLETE, flow.observe(changed, 460))
        assertEquals(FontSizeProgress.COMPLETE, flow.observe(original, 460))
    }

    @Test fun fontSizeDecreaseDoesNotCompleteIncrease() {
        val flow = SettingsTextFlow()
        assertTrue(flow.release(flow.begin()))
        assertEquals(FontSizeProgress.FONT_SIZE_DECREASED,
            flow.observe(original.copy(fontScale = 0.85f), 420))
        assertEquals(FontSizeProgress.INCREASE, flow.observe(original, 420))
    }
}

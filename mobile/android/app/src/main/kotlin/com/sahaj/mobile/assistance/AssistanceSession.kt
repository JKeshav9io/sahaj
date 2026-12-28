package com.sahaj.mobile.assistance

import com.sahaj.mobile.GuidanceBinding

/** Main-thread reducer. A target proposal commits only after its overlay attaches. */
internal class AssistanceSession(session: String) {
    private var binding = GuidanceBinding(session, 1, 0, 0, 0, 0)
    private data class SpeechKey(
        val turn: Long, val goal: String, val template: String, val language: String, val fact: String,
    )
    private var lastSpoken: SpeechKey? = null
    private var screenFact: String? = null
    private var awaiting = false
    var pending: Proposal? = null
        private set
    var goal = "none"
        private set
    var language = "en"
        private set
    var candidate = false
        private set

    fun request(turn: Long = binding.turn, screenChanged: Boolean = false): GuidanceBinding {
        pending = null
        screenFact = null
        awaiting = true
        binding = binding.copy(
            turn = turn, generation = binding.generation + 1,
            screenRevision = binding.screenRevision + if (screenChanged) 1 else 0,
        )
        return binding
    }

    fun retire(): GuidanceBinding {
        binding = binding.copy(epoch = binding.epoch + 1)
        request()
        awaiting = false
        candidate = false
        return binding
    }

    fun screen(visible: Boolean, fact: String = "none"): GuidanceBinding {
        candidate = visible
        return request(screenChanged = true).also { screenFact = fact }
    }

    fun receive(proposal: Proposal, inSettings: Boolean, verifiedIncrease: Boolean = false): Boolean {
        if (!awaiting || proposal.binding != binding) return false
        awaiting = false
        if (proposal.template !in settingsTemplates) return false
        if (proposal.goal !in setOf("none", "size", "font") ||
            proposal.revision != binding.goalRevision + (if (goal == proposal.goal) 0 else 1)
        ) return false
        if (proposal.target != null &&
            (!inSettings || !candidate || proposal.target != "font_size" || proposal.goal != "font")
        ) return false
        if (proposal.template == "open_settings" && (inSettings || proposal.goal != "font")) return false
        if (proposal.template == "increased" && (!inSettings || !verifiedIncrease)) return false
        pending = proposal
        return true
    }

    fun failed(reply: GuidanceBinding): Boolean {
        if (!awaiting || binding != reply) return false
        awaiting = false
        return true
    }

    private companion object {
        val settingsTemplates = setOf(
            "ask_size", "ask_direction", "open_settings", "open_font", "font",
            "decreased", "display_changed", "increased", "why_font", "reported",
            "unsupported", "cancel", "wait",
        )
    }

    private fun speechKey(step: Proposal): SpeechKey? = screenFact?.let {
        SpeechKey(step.binding.turn, step.goal, step.template, step.language, it)
    }

    fun shouldSpeak(step: Proposal): Boolean =
        step.template != "wait" && (speechKey(step) == null || speechKey(step) != lastSpoken)

    fun recordSpeech(step: Proposal) {
        lastSpoken = speechKey(step)
    }

    fun commit(): Proposal? {
        val result = pending ?: return null
        pending = null
        goal = result.goal
        language = result.language
        binding = binding.copy(goalRevision = result.revision)
        return result
    }
}

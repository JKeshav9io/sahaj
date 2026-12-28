package com.sahaj.mobile

internal data class GuidanceBinding(
    val session: String,
    val epoch: Long,
    val turn: Long,
    val goalRevision: Long,
    val screenRevision: Long,
    val generation: Long,
)

internal data class FontSizeEvidence(
    val window: Int,
    val baseline: Float,
    val scale: Float,
    val density: Int,
    val visible: Boolean,
)

/** Main-thread state. Only primitive screen evidence crosses an asynchronous boundary. */
internal class GuidanceState(private val session: String, private val nextRevision: () -> Long) {
    private var turn = 0L
    private var generation = 0L
    private var revision = 0L
    private var pending: GuidanceBinding? = null
    private var proposal: GuidanceBinding? = null
    private var instruction: String? = null
    private var acknowledged = false
    val overlayAccepted get() = acknowledged
    private var progressCheck = FontSizeProgressCheck()
    var target: FontSizeEvidence? = null
        private set
    var goalAccepted = false
        private set
    var intentPending = false
        private set
    val progress get() = progressCheck.progress
    val caption: String?
        get() = if (target?.visible != true) null else when (progress) {
            FontSizeProgress.INCREASE -> instruction
            FontSizeProgress.DISPLAY_SIZE_CHANGED -> "Display size changed. Increase Font size."
            FontSizeProgress.FONT_SIZE_DECREASED -> "Font size decreased. Increase past the starting size."
            FontSizeProgress.COMPLETE -> "Font size increased. Use Stop when ready."
        }

    fun beginTurn(turnId: Long): GuidanceBinding {
        check(turnId > turn)
        turn = turnId
        goalAccepted = false
        return retire()
    }

    fun complete() {
        goalAccepted = false
        clearProposal()
    }

    fun requestIntent(): GuidanceBinding = nextBinding().also {
        pending = it
        intentPending = true
    }

    fun observe(evidence: FontSizeEvidence?): Boolean {
        if (target == evidence) return false
        target = evidence
        revision = nextRevision()
        clearProposal()
        if (evidence != null) progressCheck.observe(evidence.baseline, evidence.scale, evidence.density)
        return true
    }

    fun retire(): GuidanceBinding {
        clearProposal()
        return nextBinding()
    }

    private fun clearProposal() {
        pending = null
        intentPending = false
        proposal = null
        instruction = null
        acknowledged = false
    }

    fun requestGuide(): GuidanceBinding? {
        if (!goalAccepted || target?.visible != true || progress != FontSizeProgress.INCREASE) return null
        return nextBinding().also { pending = it }
    }

    fun acceptIntent(binding: GuidanceBinding, decision: String): Boolean {
        if (!intentPending || binding != pending) return false
        pending = null
        intentPending = false
        goalAccepted = decision == "INCREASE_FONT_SIZE"
        if (goalAccepted) progressCheck = FontSizeProgressCheck()
        return true
    }

    fun acceptGuide(binding: GuidanceBinding, instruction: String?): Boolean {
        if (intentPending || binding != pending || target?.visible != true || !goalAccepted ||
            binding.screenRevision != revision || progress != FontSizeProgress.INCREASE) return false
        if (instruction != null && instruction != FONT_SIZE_INSTRUCTION) return false
        pending = null
        proposal = if (instruction != null) binding else null
        this.instruction = instruction
        return true
    }

    fun failed(binding: GuidanceBinding): Boolean {
        if (binding != pending) return false
        pending = null
        intentPending = false
        return true
    }

    fun confirmOverlay(): GuidanceBinding? {
        if (acknowledged || target?.visible != true) return null
        val current = proposal ?: return null
        acknowledged = true
        return current
    }

    private fun nextBinding() = GuidanceBinding(session, turn, turn, turn, revision, ++generation)
}

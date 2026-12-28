package com.sahaj.mobile.assistance

import com.sahaj.mobile.GuidanceBinding

internal data class Proposal(
    val binding: GuidanceBinding,
    val goal: String,
    val revision: Long,
    val template: String,
    val language: String,
    val target: String?,
    val outcome: String?,
)

internal sealed interface AssistanceReply {
    val binding: GuidanceBinding
    class Step(val proposal: Proposal) : AssistanceReply {
        override val binding get() = proposal.binding
    }
    class Error(override val binding: GuidanceBinding, val category: String) : AssistanceReply
    class Audio(override val binding: GuidanceBinding) : AssistanceReply
}

/**
 * Server frames are flat and contain only closed ASCII identifiers, unsigned decimal
 * integers and null. Check the wire tokens before Android's lenient JSONObject can
 * coerce numbers, replace duplicate keys or accept non-JSON syntax.
 */
internal object AssistanceContract {
    private val field = Regex("""[ \t\r\n]*"([a-z_]+)"[ \t\r\n]*:[ \t\r\n]*("[a-z0-9_.]+"|0|[1-9][0-9]*|null)[ \t\r\n]*([,}])""")
    private val session = Regex("[0-9]{1,20}")
    private val goals = setOf("none", "size", "font", "attachment", "document", "digit", "add", "equals", "calculate")
    private val languages = setOf("en", "hi", "hinglish")
    private val errors = setOf("timeout", "provider", "limit", "schema")
    private val targets = mapOf(
        "font" to ("font_size" to "font_increase"),
        "decreased" to ("font_size" to "font_increase"),
        "display_changed" to ("font_size" to "font_increase"),
        "digit" to ("digit" to "screen_change"),
        "start_sum" to ("digit" to "screen_change"),
        "add" to ("add" to "screen_change"),
        "equals" to ("equals" to "final"),
        "attach" to ("attach" to "menu"),
        "document" to ("document" to "private_picker"),
    )
    private val untargeted = setOf(
        "ask_size", "ask_direction", "ask_mode", "ask_again", "open_settings", "open_font", "increased",
        "why_font", "open_generic", "observed", "why_generic", "open_chat", "check_chat", "wrong_chat",
        "gallery", "why_document", "reported", "handoff", "unsupported", "pause", "stop", "cancel", "wait",
    )

    fun decode(raw: String): AssistanceReply? {
        if (raw.length !in 2..8192) return null
        val text = raw.trim(' ', '\t', '\r', '\n')
        if (!text.startsWith('{') || !text.endsWith('}')) return null
        val fields = mutableMapOf<String, String>()
        var pos = 1
        while (pos < text.length) {
            val match = field.matchAt(text, pos) ?: return null
            val (key, token, sep) = match.destructured
            if (fields.put(key, token) != null || fields.size > 14) return null
            pos = match.range.last + 1
            if ((sep == "}") != (pos == text.length)) return null
        }
        fun number(key: String) = fields[key]?.toLongOrNull()
        fun word(key: String) = fields[key]?.takeIf { it.startsWith('"') }?.drop(1)?.dropLast(1)
        if (number("v") != 2L) return null
        val binding = GuidanceBinding(
            word("session_id")?.takeIf(session::matches) ?: return null,
            number("epoch")?.takeIf { it > 0 } ?: return null,
            number("turn_id") ?: return null,
            number("goal_revision") ?: return null,
            number("screen_revision") ?: return null,
            number("generation")?.takeIf { it > 0 } ?: return null,
        )
        return when (word("type")) {
            "guidance.error" -> {
                if (fields.size != 9) return null
                AssistanceReply.Error(binding, word("category")?.takeIf(errors::contains) ?: return null)
            }
            "guidance.proposed" -> {
                if (fields.size != 14) return null
                val template = word("template") ?: return null
                val pair = targets[template]
                if (pair == null && template !in untargeted) return null
                if (pair == null) {
                    if (fields["target_id"] != "null" || fields["expected_outcome"] != "null") return null
                } else if (word("target_id") != pair.first || word("expected_outcome") != pair.second) return null
                val revision = number("next_goal_revision") ?: return null
                if (revision - binding.goalRevision !in 0L..1L) return null
                AssistanceReply.Step(Proposal(
                    binding, word("goal")?.takeIf(goals::contains) ?: return null, revision, template,
                    word("language")?.takeIf(languages::contains) ?: return null, pair?.first, pair?.second,
                ))
            }
            // Format, lengths and stream counters are checked by the common audio decoder.
            "audio.output.start", "audio.output.end", "audio.output.error" -> AssistanceReply.Audio(binding)
            else -> null
        }
    }
}

package com.sahaj.mobile

// Only classified evidence survives the native traversal. Bounds are live screen coordinates.
internal data class ScreenBox(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val valid get() = left >= 0 && top >= 0 && right > left && bottom > top
}

internal enum class Part { NONE, FONT_TITLE, OTHER_TITLE, FRAME, PLUS, MINUS, OTHER_BUTTON }

internal class Control(
    val part: Part = Part.NONE,
    val box: ScreenBox? = null,
    val range: Boolean = false,
    val labels: Int = 0,
    val children: List<Control> = emptyList(),
    val enabled: Boolean = true,
)

internal object FontTarget {
    private const val PREFIX = "com.android.settings:id/"

    fun part(id: String?, title: String, description: String): Part = when (id) {
        "android:id/title" -> if (title == "font size") Part.FONT_TITLE else Part.OTHER_TITLE
        PREFIX + "slider_frame" -> Part.FRAME
        PREFIX + "icon_start_frame" ->
            if (description == "decrease font size") Part.MINUS else Part.OTHER_BUTTON
        PREFIX + "icon_end_frame" ->
            if (description == "increase font size") Part.PLUS else Part.OTHER_BUTTON
        else -> Part.NONE
    }

    data class Result(
        val box: ScreenBox?, val method: String, val diagnostic: String,
        val needsLayoutNodes: Boolean,
    )

    fun resolve(root: Control, incomplete: Boolean): Result {
        val ranges = mutableListOf<Control>()
        val evidence = mutableListOf<Int>()
        val frames = mutableListOf<Control>()
        var titles = 0
        var plus = 0
        var minus = 0
        var conflict = false
        var rangeInFrame: Control? = null

        fun visit(node: Control, parent: Control?): Int {
            val first = ranges.size
            var labels = node.labels
            if (node.part == Part.FONT_TITLE) titles++
            if (node.part == Part.PLUS) plus++
            if (node.part == Part.MINUS) minus++
            if (node.range) {
                ranges += node
                evidence += labels
            }
            for (child in node.children) labels = labels or visit(child, node)
            val count = ranges.size - first
            if (parent != null && count == 1 && labels == 1) evidence[first] = labels
            if (node.part == Part.FRAME && parent != null) {
                val siblings = parent.children
                val hasTitle = siblings.any { it.part == Part.FONT_TITLE }
                val buttons = node.children.filter { it.part in buttonParts }
                if (hasTitle || buttons.any { it.part != Part.OTHER_BUTTON } || labels and 1 != 0) {
                    val paired = hasTitle && siblings.count { it.part == Part.FRAME } == 1 &&
                        siblings.none { it.part == Part.OTHER_TITLE } &&
                        buttons.size == 2 && buttons.any { it.part == Part.MINUS } &&
                        buttons.any { it.part == Part.PLUS } && buttons.any { it.enabled } &&
                        node.enabled && count <= 1 && labels and 2 == 0
                    if (paired) {
                        frames += node
                        if (count == 1) rangeInFrame = ranges[first]
                    } else if (buttons.isNotEmpty() || count == 0 || siblings.any { it.part == Part.OTHER_TITLE }) {
                        conflict = true
                    }
                }
            }
            return labels
        }
        visit(root, null)
        val matches = evidence.count { it == 1 }
        val range = evidence.indices.singleOrNull { evidence[it] == 1 }?.let { ranges[it] }
        val frame = frames.singleOrNull()
        val ambiguous = conflict || matches > 1 || titles > 1 || frames.size > 1 ||
            plus > 1 || minus > 1 || (range != null && frame != null && range !== rangeInFrame)
        val candidate = range ?: frame
        val valid = candidate?.box?.valid == true
        val method = when {
            incomplete || ambiguous || !valid || candidate?.enabled != true -> "none"
            range != null -> "range"
            else -> "semantic-container"
        }
        val details = "ranges=${ranges.size} matches=$matches containers=${frames.size} " +
            "fontTitles=$titles increase=$plus decrease=$minus incomplete=$incomplete " +
            "ambiguous=$ambiguous candidate=${candidate != null} boundsValid=$valid method=$method"
        val needsLayoutNodes = !incomplete && candidate == null && titles == 1 && plus == 1 && minus == 1 &&
            matches == 0 && !conflict
        return Result(if (method == "none") null else candidate?.box, method, details, needsLayoutNodes)
    }

    private val buttonParts = setOf(Part.PLUS, Part.MINUS, Part.OTHER_BUTTON)
}

internal class FontScaleCheck {
    var baseline: Float? = null
        private set
    var changed = false
        private set

    fun observe(scale: Float) {
        if (!scale.isFinite() || scale <= 0f) return
        val initial = baseline
        if (initial == null) baseline = scale
        else if (kotlin.math.abs(initial - scale) > 0.0001f) changed = true
    }
}

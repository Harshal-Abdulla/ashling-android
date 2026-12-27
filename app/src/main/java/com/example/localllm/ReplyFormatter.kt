package com.example.localllm

/**
 * Turns what the model wrote into the text of a reply.
 *
 * This removes things that are never part of an answer: end-of-turn tokens, the
 * private reasoning of DeepSeek, an echoed instruction, LaTeX commands. Markdown
 * is left in, because [Markdown] draws it properly on screen.
 */
object ReplyFormatter {

    private const val THOUGHT_MAX = 160

    /**
     * Tokens that mean "this turn is over".
     *
     * Some models print these as ordinary text and carry straight on, answering
     * and then inventing the next question. SmolLM does it on every reply.
     */
    private val STOP_MARKERS = listOf(
        "<end_of_turn>",
        "<start_of_turn>",
        "</s>"
    )

    /**
     * Any special token of the form <|...|>, including DeepSeek's full-width
     * bars and the malformed closing ones like </|user|> that these models
     * sometimes emit.
     *
     * Listing them individually was not enough. Every model family uses its own
     * names (im_start, user, assistant, system) and a new model brings new
     * ones. Matching the shape catches them all.
     */
    private val SPECIAL_TOKEN = Regex("""</?[|｜][a-zA-Z0-9_▁]+[|｜]>""")

    /** The start of one of those tokens at the very end of a half-written reply. */
    private val UNFINISHED_TOKEN = Regex("""<[/|｜]?[|｜]?[a-zA-Z0-9_▁]*[|｜]?$""")

    private val THINK_BLOCK = Regex("(?s)<think>.*?</think>")
    private val THINK_OPEN = Regex("(?s)<think>.*")

    const val SYSTEM_INSTRUCTION =
        "You are a helpful AI assistant. Answer questions directly and concisely."

    /**
     * True once the reply contains an end-of-turn marker after some real text.
     * Everything past that point is the model talking to itself, so the engine
     * uses this to stop early.
     */
    fun hasEnded(raw: String): Boolean = endOfTurn(raw) != null

    private fun endOfTurn(text: String): Int? {
        val cuts = STOP_MARKERS.map { text.indexOf(it) }.filter { it >= 0 } +
            listOfNotNull(SPECIAL_TOKEN.find(text)?.range?.first)
        return cuts.minOrNull()?.takeIf { text.substring(0, it).isNotBlank() }
    }

    /**
     * The last bit of what a reasoning model is thinking, while it has not
     * started answering. It can go on for half a minute, and a plain "Thinking"
     * for that long looks like the app has frozen.
     */
    fun thinking(raw: String): String {
        val text = raw.substringBefore("</think>").replace("<think>", "").replace(Regex("\\s+"), " ").trim()
        if (text.length <= THOUGHT_MAX) return text
        return "…" + text.takeLast(THOUGHT_MAX).substringAfter(' ')
    }

    /** What to show while the reply is still being written. */
    fun preview(raw: String, thinksFirst: Boolean = false): String =
        clean(UNFINISHED_TOKEN.replace(raw, ""), thinksFirst)

    /**
     * [thinksFirst] is for DeepSeek, where the prompt already opened the <think>
     * block. The reply may then contain only the closing tag, or no tag at all
     * if it is still thinking. An empty result means there is no answer yet.
     */
    fun clean(raw: String, thinksFirst: Boolean = false): String {
        var text = raw.trimStart()

        // A model that continues the text rather than answering it will repeat
        // the system line before it gets to the reply.
        text = text.removePrefix(SYSTEM_INSTRUCTION).trimStart()

        // Stop at whichever end-of-turn marker shows up first. If the reply
        // opens with one, cutting there would leave nothing, so just delete the
        // markers. An awkward answer is still better than an empty bubble.
        val cut = endOfTurn(text)
        text = if (cut != null) {
            text.substring(0, cut)
        } else {
            SPECIAL_TOKEN.replace(STOP_MARKERS.fold(text) { acc, m -> acc.replace(m, "") }, "")
        }

        if (thinksFirst && !text.contains("<think>")) text = "<think>$text"
        text = THINK_BLOCK.replace(text, "")
        text = THINK_OPEN.replace(text, "")

        // Code has its own meaning for backslashes, so only touch the rest.
        // Maths goes first, or \times would be read as a tab and then "imes".
        text = outsideCode(text) { realLineBreaks(plainLatex(it)) }

        text = text.replace(Regex("[ \\t]+\n"), "\n").replace(Regex("\n{3,}"), "\n\n")
        return text.trim()
    }

    /** Applies [change] to everything that is not inside a ``` block. */
    private fun outsideCode(text: String, change: (String) -> String): String =
        text.split("```").mapIndexed { i, part ->
            if (i % 2 == 0) change(part) else part
        }.joinToString("```")

    /**
     * Some models write the two characters backslash-n instead of an actual line
     * break, so the reply arrives as one long line with \n scattered through it.
     *
     * Only when there are no real line breaks, though. Otherwise this also eats
     * the start of maths like \nabla and \theta.
     */
    private fun realLineBreaks(text: String): String =
        if (text.trim().contains('\n')) text
        else text.replace("\\n", "\n").replace("\\t", " ").replace("\\\"", "\"")

    /** Rewrites the LaTeX these models actually use as plain characters. */
    private fun plainLatex(input: String): String {
        if (!input.contains('\\')) return input
        var text = input.replace(Regex("""\\(?:text|mathrm|mathbf|boxed)\{([^{}]*)\}"""), "$1")

        // Innermost first, so a fraction inside a fraction works too.
        val frac = Regex("""\\[dt]?frac\{([^{}]*)\}\{([^{}]*)\}""")
        repeat(4) {
            text = frac.replace(text) { m -> bracket(m.groupValues[1]) + "/" + bracket(m.groupValues[2]) }
        }
        text = text.replace(Regex("""\\sqrt\{([^{}]*)\}"""), "√($1)")
        // Again, because \boxed often wraps one of the fractions above.
        text = text.replace(Regex("""\\(?:text|boxed)\{([^{}]*)\}"""), "$1")

        // \div used to be turned into × along with the others, which quietly
        // changed every division in an answer into a multiplication.
        SYMBOLS.forEach { (command, symbol) ->
            text = text.replace(Regex("""\\$command(?![a-zA-Z])""")) { symbol }
        }
        return text.replace(Regex("""\\[()\[\]]"""), "").replace(Regex("""\\[,;! ]"""), " ")
            // \text{ km} brings its own space. Not at the start of a line,
            // where the spaces are indentation.
            .replace(Regex("""(?<=\S) {2,}"""), " ")
    }

    private fun bracket(part: String): String {
        val p = part.trim()
        return if (p.any { it in " +-*/×÷" }) "($p)" else p
    }

    private val SYMBOLS = mapOf(
        "times" to "×", "cdot" to "·", "div" to "÷", "pm" to "±",
        "approx" to "≈", "neq" to "≠", "leq" to "≤", "le" to "≤",
        "geq" to "≥", "ge" to "≥", "pi" to "π", "theta" to "θ",
        "degree" to "°", "circ" to "°", "infty" to "∞",
        "rightarrow" to "→", "to" to "→", "Rightarrow" to "⇒",
        "left" to "", "right" to "", "quad" to " "
    )
}

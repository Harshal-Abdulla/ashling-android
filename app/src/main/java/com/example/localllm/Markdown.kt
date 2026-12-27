package com.example.localllm

import android.graphics.Typeface
import android.text.SpannableString
import android.text.Spanned
import android.text.style.BackgroundColorSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.text.style.TypefaceSpan

/**
 * Draws the small amount of markdown these models use: headings, bold, bullets
 * and code. The app used to delete it all, which also deleted the underscores
 * from code like __init__ and left code looking like ordinary prose.
 *
 * [parse] does the work and knows nothing about Android, so it can be tested on
 * its own. [render] turns the result into something a TextView can show.
 */
object Markdown {

    enum class Style { BOLD, ITALIC, HEADING, CODE }

    data class Span(val start: Int, val end: Int, val style: Style)

    data class Parsed(val text: String, val spans: List<Span>)

    private val HEADING = Regex("""^\s{0,3}#{1,6}\s+(.*?)\s*#*\s*$""")
    private val BULLET = Regex("""^(\s*)[*+-]\s+(.*)$""")
    private val RULE = Regex("""^\s*([-*_])(\s*\1){2,}\s*$""")
    private val INLINE = Regex(
        """`([^`]+)`|\*\*\*(\S(?:.*?\S)?)\*\*\*|\*\*(\S(?:.*?\S)?)\*\*|(?<![\w*])\*([^\s*](?:[^*]*[^\s*])?)\*(?![\w*])"""
    )

    fun parse(source: String): Parsed {
        val out = StringBuilder()
        val spans = mutableListOf<Span>()
        var inCode = false
        var codeStart = 0

        fun closeCode() {
            // Leave the last line break outside the block.
            val end = if (out.endsWith("\n")) out.length - 1 else out.length
            if (end > codeStart) spans += Span(codeStart, end, Style.CODE)
        }

        for (line in source.lines()) {
            if (line.trimStart().startsWith("```")) {
                if (inCode) closeCode() else codeStart = out.length
                inCode = !inCode
                continue
            }
            if (inCode) {
                out.append(line).append('\n')
                continue
            }
            if (RULE.matches(line)) continue

            val heading = HEADING.matchEntire(line)
            val bullet = BULLET.matchEntire(line)
            val start = out.length
            when {
                heading != null -> {
                    inline(heading.groupValues[1], out, spans)
                    spans += Span(start, out.length, Style.HEADING)
                }
                bullet != null -> {
                    out.append(bullet.groupValues[1]).append("• ")
                    inline(bullet.groupValues[2], out, spans)
                }
                else -> inline(line, out, spans)
            }
            out.append('\n')
        }
        // A reply that is still arriving may not have closed its block yet.
        if (inCode) closeCode()

        val text = out.toString().trimEnd()
        return Parsed(
            text,
            spans.map { it.copy(end = minOf(it.end, text.length)) }.filter { it.start < it.end }
        )
    }

    private fun inline(line: String, out: StringBuilder, spans: MutableList<Span>) {
        var from = 0
        for (m in INLINE.findAll(line)) {
            out.append(line, from, m.range.first)
            val start = out.length
            val (code, boldItalic, bold, italic) = m.destructured
            out.append(code + boldItalic + bold + italic)
            val style = when {
                code.isNotEmpty() -> Style.CODE
                italic.isNotEmpty() -> Style.ITALIC
                else -> Style.BOLD
            }
            spans += Span(start, out.length, style)
            from = m.range.last + 1
        }
        out.append(line, from, line.length)
    }

    fun render(source: String, codeBackground: Int): CharSequence {
        val parsed = parse(source)
        if (parsed.spans.isEmpty()) return parsed.text
        val result = SpannableString(parsed.text)
        for (span in parsed.spans) {
            val effects: List<Any> = when (span.style) {
                Style.BOLD -> listOf(StyleSpan(Typeface.BOLD))
                Style.ITALIC -> listOf(StyleSpan(Typeface.ITALIC))
                Style.HEADING -> listOf(StyleSpan(Typeface.BOLD), RelativeSizeSpan(1.1f))
                Style.CODE -> listOf(
                    TypefaceSpan("monospace"),
                    RelativeSizeSpan(0.92f),
                    BackgroundColorSpan(codeBackground)
                )
            }
            effects.forEach {
                result.setSpan(it, span.start, span.end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
        return result
    }
}

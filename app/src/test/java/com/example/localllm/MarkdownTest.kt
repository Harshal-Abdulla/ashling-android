package com.example.localllm

import com.example.localllm.Markdown.Style
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MarkdownTest {

    /** Each styled piece of text, so the tests read like what is on screen. */
    private fun styled(source: String) = Markdown.parse(source).let { p ->
        p.spans.map { p.text.substring(it.start, it.end) to it.style }
    }

    private fun text(source: String) = Markdown.parse(source).text

    @Test fun boldItalicAndCode() {
        val s = "Use **bold**, *slanted* and `code` here"
        assertEquals("Use bold, slanted and code here", text(s))
        assertEquals(listOf("bold" to Style.BOLD, "slanted" to Style.ITALIC, "code" to Style.CODE), styled(s))
    }

    @Test fun headingAndBullets() {
        assertEquals("Title\n• one\n  • two", text("## Title\n* one\n  - two"))
        assertEquals(listOf("Title" to Style.HEADING), styled("## Title\n* one"))
    }

    @Test fun codeBlockKeepsItsContents() {
        val s = "Try:\n```python\ndef __init__(self):\n    a * b * c\n```\nDone"
        assertEquals("Try:\ndef __init__(self):\n    a * b * c\nDone", text(s))
        assertEquals(listOf("def __init__(self):\n    a * b * c" to Style.CODE), styled(s))
    }

    @Test fun unfinishedCodeBlockStillShows() =
        assertEquals(listOf("x = 1" to Style.CODE), styled("```\nx = 1"))

    @Test fun arithmeticIsNotItalic() {
        for (s in listOf("2 * 3 * 4", "2*3*4 = 24", "5 - 3")) {
            assertEquals(s, text(s))
            assertTrue(styled(s).isEmpty())
        }
    }

    @Test fun oddInputDoesNotCrash() {
        for (s in listOf("", "**", "***", "`", "```", "# ", "* ", "**a", "\n\n", "---")) Markdown.parse(s)
    }
}

package com.example.localllm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReplyFormatterTest {

    private fun clean(s: String) = ReplyFormatter.clean(s)

    @Test fun cutsWhereTheModelStartsTalkingToItself() {
        // What SmolLM really sends.
        val raw = "That is a pangram.<|im_end|>\n<|im_start|>user\nAnother question<|im_end|>"
        assertEquals("That is a pangram.", clean(raw))
        assertTrue(ReplyFormatter.hasEnded(raw))
    }

    @Test fun aMarkerAtTheStartDoesNotEmptyTheReply() {
        assertEquals("Hello", clean("<|im_start|>Hello"))
        assertFalse(ReplyFormatter.hasEnded("<|im_start|>Hello"))
    }

    @Test fun ordinaryTextHasNotEnded() = assertFalse(ReplyFormatter.hasEnded("if a < b || c > d then"))

    @Test fun divisionStaysDivision() {
        // This used to come out as 10 × 2.
        assertEquals("10 ÷ 2 = 5", clean("""\(10 \div 2 = 5\)"""))
        assertEquals("10 × 2 = 20", clean("""10 \times 2 = 20"""))
    }

    @Test fun fractionsAreReadable() {
        // From a real DeepSeek reply.
        assertEquals(
            "Speed = (60 km)/(0.75 hours) = 80 km/h",
            clean("""\text{Speed} = \frac{60 \text{ km}}{0.75 \text{ hours}} = 80 \text{ km/h}""")
        )
        assertEquals("3/4", clean("""\boxed{\frac{3}{4}}"""))
        assertEquals("(1/2)/3", clean("""\frac{\frac{1}{2}}{3}"""))
    }

    @Test fun boxedAnswer() =
        assertEquals("The speed is 80 kilometers per hour.", clean("""The speed is \(\boxed{80}\) kilometers per hour."""))

    @Test fun writtenOutLineBreaksBecomeRealOnes() = assertEquals("One\nTwo", clean("One\\nTwo"))

    @Test fun mathsIsNotMistakenForALineBreak() {
        val out = clean("Angle:\n\\theta and \\nabla")
        assertTrue(out, out.contains("θ") && out.contains("\\nabla"))
    }

    @Test fun codeIsLeftAlone() {
        val code = "Try:\n```python\nprint(\"a\\n\")\ndef __init__(self): pass\n```"
        assertEquals(code, clean(code))
    }

    @Test fun reasoningIsHidden() {
        assertEquals("18", ReplyFormatter.clean("<think>9 and 9</think>\n18", true))
        assertEquals("opening tag missing", "18", ReplyFormatter.clean("9 and 9</think>\n18", true))
        assertEquals("still thinking", "", ReplyFormatter.clean("Okay, so 9 and", true))
    }

    @Test fun showsTheEndOfALongThought() {
        assertEquals("9 and 9", ReplyFormatter.thinking("<think>\n9 and\n9"))
        val long = ReplyFormatter.thinking("word ".repeat(100) + "last")
        assertTrue(long, long.startsWith("…word") && long.endsWith("last") && long.length <= 161)
    }

    @Test fun halfAMarkerIsNotShownWhileStreaming() {
        assertEquals("Paris.", ReplyFormatter.preview("Paris.<|im_"))
        assertEquals("Paris.", ReplyFormatter.preview("Paris.<"))
        assertEquals("a < b", ReplyFormatter.preview("a < b"))
    }

    @Test fun cleaningTwiceChangesNothing() {
        for (s in listOf("## Hi\n**bold** `x`", "\\frac{1}{2}", "a\\nb", "```\nx\\ny\n```")) {
            assertEquals(clean(s), clean(clean(s)))
        }
    }
}

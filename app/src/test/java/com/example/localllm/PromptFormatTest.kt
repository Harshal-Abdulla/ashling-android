package com.example.localllm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PromptFormatTest {

    private val chat = listOf(
        ChatMessage("Hi, I am Harshal", true),
        ChatMessage("Hello!", false),
        ChatMessage("What is my name?", true)
    )

    // One "token" per character keeps the arithmetic easy to follow.
    private val perCharacter: (String) -> Int = { it.length }

    @Test fun chatMlLayout() = assertEquals(
        "<|im_start|>system\nSYS<|im_end|>\n" +
            "<|im_start|>user\nHi, I am Harshal<|im_end|>\n" +
            "<|im_start|>assistant\nHello!<|im_end|>\n" +
            "<|im_start|>user\nWhat is my name?<|im_end|>\n" +
            "<|im_start|>assistant\n",
        PromptFormat.CHATML.build(chat, "SYS")
    )

    @Test fun deepSeekUsesItsOwnTokensAndNotChatMl() {
        val prompt = PromptFormat.DEEPSEEK.build(chat, "SYS")
        assertEquals(
            "<｜User｜>Hi, I am Harshal<｜Assistant｜>Hello!<｜end▁of▁sentence｜>" +
                "<｜User｜>What is my name?<｜Assistant｜><think>\n",
            prompt
        )
        assertFalse(prompt.contains("im_start"))
    }

    @Test fun gemmaPutsTheInstructionInTheFirstQuestionOnly() {
        val prompt = PromptFormat.GEMMA.build(chat, "SYS")
        assertTrue(prompt.startsWith("<start_of_turn>user\nSYS\n\nHi, I am Harshal<end_of_turn>"))
        assertEquals(1, Regex("SYS").findAll(prompt).count())
    }

    @Test fun shortChatIsKeptWhole() {
        assertEquals(
            PromptFormat.CHATML.build(chat, "SYS"),
            PromptFormat.CHATML.fit(chat, "SYS", 5000, perCharacter)
        )
    }

    @Test fun longChatLosesItsOldestTurnsFirst() {
        val long = (1..50).flatMap { listOf(ChatMessage("question $it", true), ChatMessage("answer $it", false)) } +
            ChatMessage("newest", true)
        for (format in PromptFormat.entries) {
            val prompt = format.fit(long, "SYS", 1280, perCharacter)!!
            assertTrue("$format leaves no room", prompt.length <= 1280 - format.replyTokens)
            assertTrue("$format lost the question", prompt.contains("newest"))
            assertFalse("$format kept the oldest", prompt.contains("question 1<"))
        }
    }

    @Test fun whatIsLeftStartsWithAQuestion() {
        val messages = listOf(
            ChatMessage("x".repeat(750), true), ChatMessage("orphan answer", false), ChatMessage("newest", true)
        )
        val prompt = PromptFormat.CHATML.fit(messages, "SYS", 1280, perCharacter)!!
        assertFalse(prompt.contains("orphan answer"))
    }

    @Test fun aMessageThatCannotFitIsReportedAndNotSent() =
        assertNull(PromptFormat.CHATML.fit(listOf(ChatMessage("x".repeat(5000), true)), "SYS", 1280, perCharacter))
}

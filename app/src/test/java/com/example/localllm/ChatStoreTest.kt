package com.example.localllm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ChatStoreTest {

    @get:Rule val folder = TemporaryFolder()

    private fun file() = File(folder.root, "conversations.json")

    @Test fun savesAndLoads() {
        val chat = Conversation("1", "Hi", listOf(ChatMessage("Hi \"there\"\n€", true), ChatMessage("Hello", false)), 5)
        ChatStore(file()).save(listOf(chat))
        assertEquals(listOf(chat), ChatStore(file()).load())
    }

    @Test fun readsChatsFromVersion2() {
        // The welcome line was stored as a message, and unused chats were kept.
        file().writeText(
            """[{"id":"1","title":"What is gravity","updatedAt":1,"messages":[
                {"text":"Hi! I'm running locally on your device","isUser":false},
                {"text":"What is gravity","isUser":true},{"text":"A force.","isUser":false}]},
               {"id":"2","title":"New chat","updatedAt":2,"messages":[{"text":"Hi! I'm running","isUser":false}]}]"""
        )
        val chats = ChatStore(file()).load()
        assertEquals(1, chats.size)
        assertEquals("What is gravity", chats[0].messages.first().text)
        assertEquals(2, chats[0].messages.size)
    }

    @Test fun aDamagedFileIsKeptAside() {
        file().writeText("[{\"id\":\"1\",\"mess")
        val store = ChatStore(file())
        assertTrue(store.load().isEmpty())
        store.save(emptyList())
        assertEquals("[{\"id\":\"1\",\"mess", File(folder.root, "conversations.json.corrupt").readText())
    }

    @Test fun aReplyThatHasNotStartedIsNotSaved() {
        val json = ChatStore.toJson(listOf(Conversation("1", "Hi", listOf(ChatMessage("Hi", true), ChatMessage("", false)))))
        assertEquals(1, ChatStore.parse(json)[0].messages.size)
    }

    @Test fun titles() {
        assertEquals("Short one", ChatStore.titleFrom("  Short\n one "))
        assertTrue(ChatStore.titleFrom("word ".repeat(30)).length <= 81)
    }

    @Test fun sharedTextHasNoMarkdown() {
        val text = ChatStore.asText(Conversation("1", "t", listOf(ChatMessage("Q", true), ChatMessage("**A**", false))))
        assertEquals("You: Q\n\nAshling: A", text)
        assertFalse(text.contains("*"))
    }
}

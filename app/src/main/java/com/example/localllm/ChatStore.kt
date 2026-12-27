package com.example.localllm

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * One saved conversation.
 *
 * The title is the first thing the user said, shortened. That is usually enough
 * to recognise a chat in a list without asking anyone to name it.
 */
data class Conversation(
    val id: String,
    val title: String = "New chat",
    val messages: List<ChatMessage> = emptyList(),
    val updatedAt: Long = 0
)

/**
 * Saves conversations to a JSON file in the app's own storage.
 *
 * No database. There will be tens of these, not thousands, and the whole file
 * is small enough to read and write in one go. Room would be three more
 * dependencies and a migration story for something a text file does fine.
 */
class ChatStore(private val file: File) {

    fun load(): List<Conversation> {
        if (!file.exists()) return emptyList()
        return try {
            parse(file.readText())
        } catch (e: Exception) {
            // A corrupted file should not stop the app opening. Move it aside
            // rather than ignoring it, because the next save would otherwise
            // write over history that might still be recoverable.
            file.renameTo(File(file.path + ".corrupt"))
            emptyList()
        }
    }

    /**
     * Writes to a second file and then swaps it in. Writing straight over the
     * real one meant that being killed half way through a save lost every chat.
     */
    @Synchronized
    fun save(conversations: List<Conversation>) {
        try {
            val temp = File(file.path + ".new")
            temp.outputStream().use { out ->
                out.write(toJson(conversations).toByteArray())
                out.fd.sync()
            }
            temp.renameTo(file)
        } catch (e: java.io.IOException) {
            // Most likely the phone is full. The chat on screen still works,
            // and the previous save is still intact.
        }
    }

    companion object {
        private const val TITLE_MAX = 80

        fun parse(json: String): List<Conversation> {
            val root = JSONArray(json)
            return (0 until root.length()).map { i ->
                val obj = root.getJSONObject(i)
                val arr = obj.optJSONArray("messages") ?: JSONArray()
                val messages = (0 until arr.length()).map { j ->
                    val m = arr.getJSONObject(j)
                    ChatMessage(m.optString("text"), m.optBoolean("isUser"))
                }
                Conversation(
                    id = obj.optString("id"),
                    title = obj.optString("title", "Chat"),
                    // Versions before 3.0 saved the welcome text as if the model
                    // had said it. Nothing real can come before the first question.
                    messages = messages.dropWhile { !it.isUser },
                    updatedAt = obj.optLong("updatedAt")
                )
            }.filter { it.messages.isNotEmpty() }.sortedByDescending { it.updatedAt }
        }

        fun toJson(conversations: List<Conversation>): String {
            val root = JSONArray()
            conversations.forEach { c ->
                val messages = JSONArray()
                // An empty message is a reply that has not started yet.
                c.messages.filter { it.text.isNotEmpty() }.forEach { m ->
                    messages.put(JSONObject().put("text", m.text).put("isUser", m.isUser))
                }
                root.put(
                    JSONObject()
                        .put("id", c.id)
                        .put("title", c.title)
                        .put("updatedAt", c.updatedAt)
                        .put("messages", messages)
                )
            }
            return root.toString()
        }

        /** First thing the user said, trimmed to something that fits in the list. */
        fun titleFrom(text: String): String {
            val line = text.trim().replace(Regex("\\s+"), " ")
            return if (line.length <= TITLE_MAX) line else line.take(TITLE_MAX).trimEnd() + "…"
        }

        /** The whole chat as plain text, for sharing. */
        fun asText(chat: Conversation): String =
            chat.messages.filter { it.text.isNotEmpty() }.joinToString("\n\n") { m ->
                if (m.isUser) "You: ${m.text}" else "Ashling: ${Markdown.parse(m.text).text}"
            }
    }
}

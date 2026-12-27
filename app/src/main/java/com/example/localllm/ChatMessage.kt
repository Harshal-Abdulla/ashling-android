package com.example.localllm

data class ChatMessage(
    val text: String,
    val isUser: Boolean,
    /** What a reasoning model is mulling over before it answers. Never saved. */
    val thinking: String = ""
)

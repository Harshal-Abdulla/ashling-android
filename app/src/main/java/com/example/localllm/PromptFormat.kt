package com.example.localllm

/**
 * How to lay out a conversation for a particular model.
 *
 * Every model family was fine-tuned with its own chat template, and they are
 * not interchangeable. Sending Gemma's <start_of_turn> to a Qwen model means it
 * never sees a structure it recognises, so it does not answer the question.
 * It just carries on writing text, which is where the echoed prompts and the
 * invented follow-up questions were coming from.
 *
 * Getting this right matters far more than any amount of tidying up the reply
 * afterwards.
 */
enum class PromptFormat {
    /** Gemma: <start_of_turn>user … <end_of_turn> */
    GEMMA,

    /** ChatML, used by Qwen and SmolLM: <|im_start|>user … <|im_end|> */
    CHATML,

    /** Zephyr, used by TinyLlama: <|user|> … </s> <|assistant|> */
    ZEPHYR,

    /** Phi: <|user|> … <|end|><|assistant|> */
    PHI,

    /**
     * DeepSeek R1. It is distilled from Qwen, so it was being sent ChatML, but
     * its tokenizer does not have those tokens: <|im_start|> came out as six
     * separate pieces of text. Note the bars here are the full-width ｜, not |.
     */
    DEEPSEEK;

    /** True for models that write out their reasoning before the answer. */
    val thinksFirst: Boolean get() = this == DEEPSEEK

    /**
     * How much of the context window to keep free for the reply. A reasoning
     * model spends most of its reply thinking, so it needs more.
     */
    val replyTokens: Int get() = if (thinksFirst) 900 else 512

    /**
     * Builds the prompt. [history] is the recent turns, oldest first, and the
     * result ends part-way through the model's turn so it continues from there.
     */
    fun build(history: List<ChatMessage>, systemInstruction: String): String {
        val turns = history.filter { it.text.isNotBlank() }
        val sb = StringBuilder()

        when (this) {
            GEMMA -> {
                // Gemma has no system role, so the instruction goes in front of
                // the first thing the user said.
                val firstUser = turns.indexOfFirst { it.isUser }
                turns.forEachIndexed { i, m ->
                    val body = if (i == firstUser) "$systemInstruction\n\n${m.text}" else m.text
                    val role = if (m.isUser) "user" else "model"
                    sb.append("<start_of_turn>$role\n$body<end_of_turn>\n")
                }
                sb.append("<start_of_turn>model\n")
            }

            CHATML -> {
                sb.append("<|im_start|>system\n$systemInstruction<|im_end|>\n")
                turns.forEach { m ->
                    val role = if (m.isUser) "user" else "assistant"
                    sb.append("<|im_start|>$role\n${m.text}<|im_end|>\n")
                }
                sb.append("<|im_start|>assistant\n")
            }

            ZEPHYR -> {
                sb.append("<|system|>\n$systemInstruction</s>\n")
                turns.forEach { m ->
                    val role = if (m.isUser) "user" else "assistant"
                    sb.append("<|$role|>\n${m.text}</s>\n")
                }
                sb.append("<|assistant|>\n")
            }

            PHI -> {
                sb.append("<|system|>$systemInstruction<|end|>")
                turns.forEach { m ->
                    val role = if (m.isUser) "user" else "assistant"
                    sb.append("<|$role|>${m.text}<|end|>")
                }
                sb.append("<|assistant|>")
            }

            DEEPSEEK -> {
                // No system line: DeepSeek ask for everything to go in the user
                // turn. Opening the <think> block is also their advice, because
                // the model sometimes skips the reasoning otherwise.
                turns.forEach { m ->
                    if (m.isUser) sb.append("<｜User｜>${m.text}")
                    else sb.append("<｜Assistant｜>${m.text}<｜end▁of▁sentence｜>")
                }
                sb.append("<｜Assistant｜><think>\n")
            }
        }

        return sb.toString()
    }

    /**
     * Drops the oldest turns until the prompt leaves room for a reply.
     *
     * This used to be "the last ten messages", which is a guess: ten short
     * messages waste most of the window and ten long ones overflow it, and an
     * overflowing prompt makes the engine throw instead of answering. Counting
     * tokens is the real limit, so [countTokens] asks the model.
     *
     * Returns null if even the newest message is too long on its own.
     */
    fun fit(
        history: List<ChatMessage>,
        systemInstruction: String,
        contextTokens: Int,
        countTokens: (String) -> Int
    ): String? {
        var turns = history.dropWhile { !it.isUser }
        while (turns.isNotEmpty()) {
            val prompt = build(turns, systemInstruction)
            if (countTokens(prompt) <= contextTokens - replyTokens) return prompt
            // Remove the oldest question together with its answer, so the
            // conversation never starts with a reply to nothing.
            turns = turns.drop(1).dropWhile { !it.isUser }
        }
        return null
    }
}

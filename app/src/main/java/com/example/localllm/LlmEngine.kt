package com.example.localllm

import android.content.Context
import com.google.mediapipe.tasks.genai.llminference.LlmInference
import com.google.mediapipe.tasks.genai.llminference.LlmInferenceSession
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * The model itself. Loads it, asks it things, stops it.
 *
 * MediaPipe is C++ underneath, and closing a model while it is still writing
 * crashes the whole app rather than throwing something we can catch. So every
 * operation goes through one lock, and closing waits its turn like the rest.
 */
class LlmEngine(private val context: Context) {

    private val lock = Mutex()
    private var llm: LlmInference? = null

    /** Whether the last reply ended because somebody asked it to. */
    @Volatile var stopRequested = false
        private set

    suspend fun load(file: File) = withContext(Dispatchers.IO) {
        lock.withLock {
            // The user may have picked something else while this one waited.
            ensureActive()
            llm?.close()
            llm = null
            llm = LlmInference.createFromOptions(
                context,
                LlmInference.LlmInferenceOptions.builder()
                    .setModelPath(file.absolutePath)
                    .setMaxTokens(CONTEXT_TOKENS)
                    .build()
            )
        }
    }

    /**
     * Writes a reply, calling [onText] with everything so far as it grows, and
     * returns the full raw text.
     *
     * Streaming was tried before and dropped because "finished" never seemed to
     * arrive. It does. The small models were running past their end-of-turn
     * marker and talking to themselves until the window was full, which could
     * take minutes. Watching for the marker and cancelling there fixes it.
     *
     * MediaPipe calls back on its own thread. That callback only stores text;
     * the loop below does everything else, so nothing can call back into the
     * engine while the engine is calling us.
     */
    suspend fun reply(
        history: List<ChatMessage>,
        format: PromptFormat,
        onText: (String) -> Unit
    ): String = withContext(Dispatchers.IO) {
        lock.withLock {
            val model = llm ?: throw IllegalStateException("No model is loaded.")
            stopRequested = false

            val session = LlmInferenceSession.createFromOptions(
                model,
                LlmInferenceSession.LlmInferenceSessionOptions.builder()
                    .setTopK(40)
                    .setTopP(0.95f)
                    .setTemperature(0.7f)
                    .build()
            )
            var finished = false
            try {
                val prompt = format.fit(
                    history, ReplyFormatter.SYSTEM_INSTRUCTION, CONTEXT_TOKENS, session::sizeInTokens
                ) ?: throw MessageTooLong()

                val written = StringBuffer()
                session.addQueryChunk(prompt)
                val result = session.generateResponseAsync { part, _ -> if (part != null) written.append(part) }

                var cancelledAt = 0L
                var shown = 0
                while (!finished) {
                    try {
                        result.get(40, TimeUnit.MILLISECONDS)
                        finished = true
                    } catch (e: TimeoutException) {
                        // Still writing.
                    } catch (e: ExecutionException) {
                        finished = true
                        // Being cancelled can surface as a failure. Only a
                        // problem if we did not ask for it.
                        if (cancelledAt == 0L) throw e.cause ?: e
                    } catch (e: java.util.concurrent.CancellationException) {
                        finished = true
                    }

                    if (written.length > shown) {
                        shown = written.length
                        onText(written.toString())
                    }

                    val now = System.currentTimeMillis()
                    if (cancelledAt == 0L) {
                        if (!finished && (stopRequested || !isActive || ReplyFormatter.hasEnded(written.toString()))) {
                            cancelledAt = now
                            session.cancelGenerateResponseAsync()
                        }
                    } else if (!finished && now - cancelledAt > 15_000) {
                        // It is not going to let go. Abandon this model instead
                        // of closing it, because closing it now would crash.
                        llm = null
                        throw EngineStuck()
                    }
                }
                written.toString()
            } finally {
                if (finished || llm != null) session.close()
            }
        }
    }

    /** Asks the current reply to stop. Whatever was written so far is kept. */
    fun stop() {
        stopRequested = true
    }

    suspend fun close() = withContext(Dispatchers.IO) {
        lock.withLock {
            llm?.close()
            llm = null
        }
    }

    class MessageTooLong : Exception("That message is too long for this model. Try sending it in smaller parts.")
    class EngineStuck : Exception("The model stopped responding, so it is being reloaded.")

    companion object {
        /**
         * The size these model files were built for (the "ekv1280" in their
         * names). It was set to 512 before, which had to hold the conversation
         * and the reply together, so longer chats failed.
         */
        const val CONTEXT_TOKENS = 1280
    }
}

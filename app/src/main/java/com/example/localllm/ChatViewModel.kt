package com.example.localllm

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

sealed interface ModelStatus {
    data object NoneChosen : ModelStatus
    data class Loading(val name: String) : ModelStatus
    data class Ready(val name: String) : ModelStatus
    data class Problem(val message: String) : ModelStatus
}

/**
 * Everything behind the chat screen: the conversations, the model, and the reply
 * being written.
 *
 * Android destroys and rebuilds an Activity whenever the phone is rotated or
 * switches to dark mode. All of this used to live in the Activity, so a rotation
 * reloaded a gigabyte of model and lost the reply. A ViewModel survives that.
 */
class ChatViewModel(app: Application) : AndroidViewModel(app) {

    private val files = ModelFiles(app)
    private val engine = LlmEngine(app)
    private val store = ChatStore(File(app.filesDir, "conversations.json"))

    private val _conversations = MutableStateFlow(store.load())
    val conversations: StateFlow<List<Conversation>> = _conversations

    // A new chat is only an id until something is said in it, so unused ones
    // never pile up in the list.
    private val currentId = MutableStateFlow(_conversations.value.firstOrNull()?.id ?: newId())
    val current: StateFlow<Conversation> =
        combine(_conversations, currentId) { all, id -> all.firstOrNull { it.id == id } ?: Conversation(id) }
            .stateIn(viewModelScope, SharingStarted.Eagerly, _conversations.value.firstOrNull() ?: Conversation(currentId.value))

    private val _status = MutableStateFlow<ModelStatus>(ModelStatus.NoneChosen)
    val status: StateFlow<ModelStatus> = _status

    /** Id of the conversation being answered, or null when idle. */
    private val _answering = MutableStateFlow<String?>(null)
    val answering: StateFlow<String?> = _answering

    private val _notices = Channel<String>(Channel.BUFFERED)
    val notices = _notices.receiveAsFlow()

    private var wantedModel = ""
    private var loadJob: Job? = null

    // ── Model ──────────────────────────────────────────────────────────────

    /** Loads the chosen model if it is not the one already loaded. */
    fun refreshModel(retry: Boolean = false) {
        val chosen = files.active
        val file = files.file(chosen)

        if (chosen.isEmpty() || !file.isFile) {
            if (wantedModel.isNotEmpty()) {
                wantedModel = ""
                engine.stop()
                loadJob?.cancel()
                viewModelScope.launch { engine.close() }
            }
            _status.value = ModelStatus.NoneChosen
            return
        }
        if (chosen == wantedModel && !retry) return

        val name = ModelLibrary.find(chosen)?.displayName ?: chosen
        wantedModel = chosen

        if (files.loading == chosen && !retry) {
            _status.value = ModelStatus.Problem(
                "$name did not finish loading last time. It may be too big for this phone. " +
                    "Tap here to try again, or pick a smaller model."
            )
            return
        }

        _status.value = ModelStatus.Loading(name)
        engine.stop()
        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            val result = try {
                val failedBefore = files.loading == chosen
                withContext(Dispatchers.IO) { files.prepareToLoad(chosen, failedBefore) }
                files.loading = chosen
                engine.load(file)
                ModelStatus.Ready(name)
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                ModelStatus.Problem(e.message!!)
            } catch (e: Exception) {
                ModelStatus.Problem("$name could not be loaded. Tap here to try again. (${e.message?.lineSequence()?.first()?.take(160)})")
            } finally {
                // Not reached if the app went down with the model, which is the point.
                if (files.loading == chosen) files.loading = ""
            }
            if (wantedModel == chosen) _status.value = result
        }
    }

    // ── Conversations ──────────────────────────────────────────────────────

    fun open(chat: Conversation) {
        currentId.value = chat.id
    }

    fun newChat() {
        if (current.value.messages.isNotEmpty()) currentId.value = newId()
    }

    fun delete(chat: Conversation) {
        if (_answering.value == chat.id) engine.stop()
        _conversations.update { all -> all.filter { it.id != chat.id } }
        if (currentId.value == chat.id) currentId.value = _conversations.value.firstOrNull()?.id ?: newId()
        save()
    }

    // ── Asking ─────────────────────────────────────────────────────────────

    val canSend: Boolean
        get() = _status.value is ModelStatus.Ready && _answering.value == null

    fun send(text: String) {
        if (!canSend || text.isBlank()) return
        val id = currentId.value
        val format = ModelLibrary.find(wantedModel)?.promptFormat ?: PromptFormat.GEMMA
        val before = current.value
        val history = before.messages + ChatMessage(text, isUser = true)

        val chat = before.copy(
            title = if (before.messages.isEmpty()) ChatStore.titleFrom(text) else before.title,
            messages = history + ChatMessage("", isUser = false),
            updatedAt = System.currentTimeMillis()
        )
        _conversations.update { all -> listOf(chat) + all.filter { it.id != id } }
        _answering.value = id
        save()

        viewModelScope.launch {
            // Written by conversation id, never by position on screen. Opening
            // another chat mid-reply used to put the answer in the wrong one, or
            // crash if that chat was shorter.
            try {
                val raw = engine.reply(history, format) { soFar ->
                    val text = ReplyFormatter.preview(soFar, format.thinksFirst)
                    val thinking = if (format.thinksFirst && text.isEmpty()) ReplyFormatter.thinking(soFar) else ""
                    setReply(id, text, thinking)
                }
                val answer = ReplyFormatter.clean(raw, format.thinksFirst)
                setReply(id, answer)
                if (answer.isEmpty() && !engine.stopRequested) {
                    _notices.send(
                        if (format.thinksFirst && raw.isNotBlank()) "It ran out of room while thinking. Try a shorter or simpler question."
                        else "No answer that time. Try asking again."
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: LlmEngine.EngineStuck) {
                _notices.send(e.message!!)
                _answering.value = null
                refreshModel(retry = true)
            } catch (e: Exception) {
                _notices.send(e.message ?: "The model could not answer that.")
            } finally {
                dropEmptyReply(id)
                _answering.value = null
                save()
            }
        }
    }

    fun stop() = engine.stop()

    private fun setReply(id: String, text: String, thinking: String = "") = edit(id) { messages ->
        messages.dropLast(1) + ChatMessage(text, isUser = false, thinking)
    }

    private fun dropEmptyReply(id: String) = edit(id) { messages ->
        if (messages.lastOrNull()?.let { !it.isUser && it.text.isEmpty() } == true) messages.dropLast(1) else messages
    }

    private fun edit(id: String, change: (List<ChatMessage>) -> List<ChatMessage>) =
        _conversations.update { all -> all.map { if (it.id == id) it.copy(messages = change(it.messages)) else it } }

    private fun save() {
        background.launch(saving) { store.save(_conversations.value) }
    }

    override fun onCleared() {
        engine.stop()
        background.launch { engine.close() }
    }

    private companion object {
        // Outlives the screen, so a save or a close that has started gets to finish.
        val background = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        // One at a time, or an older save could land on top of a newer one.
        val saving = Dispatchers.IO.limitedParallelism(1)

        fun newId() = UUID.randomUUID().toString()
    }
}

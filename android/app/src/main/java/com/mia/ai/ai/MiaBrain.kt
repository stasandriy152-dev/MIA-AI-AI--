package com.mia.ai.ai

import android.util.Log
import com.mia.ai.data.db.Roles
import com.mia.ai.data.db.Sources
import com.mia.ai.data.repo.ChatRepository
import com.mia.ai.data.settings.AppSettings
import com.mia.ai.data.settings.SettingsRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

sealed interface BrainEvent {
    data object Thinking : BrainEvent
    data class Streaming(val text: String, val mood: Mood?) : BrainEvent
    data class Done(val messageId: Long, val text: String, val mood: Mood) : BrainEvent
    data class Failed(val error: LlmException) : BrainEvent
}

enum class InitiativeKind { MORNING, NIGHT, CHECK_IN, REMINDER }

/**
 * Orchestrates a conversation turn: builds context (persona + memory + history), streams the real
 * model reply, stores it, then updates long-term memory and summaries in the background.
 */
class MiaBrain(
    private val llm: LlmClient,
    private val chat: ChatRepository,
    private val settings: SettingsRepository,
    private val prompts: PromptBuilder,
    private val extractor: MemoryExtractor,
    private val summarizer: Summarizer,
    private val appScope: CoroutineScope,
) {
    private val backgroundMutex = Mutex()
    private val _mood = MutableStateFlow(Mood.NEUTRAL)
    /** Latest mood of Sofia, shared by the home, chat and voice screens. */
    val mood: StateFlow<Mood> = _mood.asStateFlow()

    fun setMood(m: Mood) { _mood.value = m }

    /** Saves the user's message and streams Sofia's reply. */
    fun send(conversationId: Long, text: String, source: String = Sources.CHAT): Flow<BrainEvent> = flow {
        chat.addMessage(conversationId, Roles.USER, text.trim(), source = source)
        ConversationCues.emit(Cue.UserMessage(text.trim()))
        emitAll(reply(conversationId, source))
    }

    /** Generates a reply to the current history (used for "retry" after an error). */
    fun reply(conversationId: Long, source: String = Sources.CHAT): Flow<BrainEvent> = flow {
        ConversationCues.emit(Cue.ReplyStarted)
        var finished = false
        try {
            replyInner(conversationId, source) { e ->
                if (e is BrainEvent.Done) { finished = true; ConversationCues.emit(Cue.ReplyDone(e.text, e.mood)) }
                emit(e)
            }
        } finally {
            if (!finished) ConversationCues.emit(Cue.ReplyEnded)
        }
    }

    private suspend fun replyInner(conversationId: Long, source: String, emit: suspend (BrainEvent) -> Unit) {
        emit(BrainEvent.Thinking)
        val s = settings.current()
        val messages = try {
            buildMessages(s, conversationId)
        } catch (e: Exception) {
            emit(BrainEvent.Failed(LlmException(ErrorKind.OTHER, e.message ?: "Error"))); return
        }
        val raw = StringBuilder()
        var failure: LlmException? = null
        try {
            llm.streamChat(messages, s.temperature, maxTokens(s)).collect { delta ->
                raw.append(delta)
                val p = MoodParser.parse(raw.toString())
                if (!p.pending) {
                    p.mood?.let { _mood.value = it }
                    emit(BrainEvent.Streaming(p.text.trimStart(), p.mood))
                }
            }
        } catch (e: CancellationException) {
            // User stopped generation: keep what was already written.
            val partial = MoodParser.parse(raw.toString()).text.trim()
            if (partial.isNotEmpty()) withContext(NonCancellable) {
                chat.addMessage(conversationId, Roles.ASSISTANT, "$partial…", _mood.value.tag, source)
            }
            throw e
        } catch (e: LlmException) {
            failure = e
        } catch (e: Exception) {
            failure = LlmException(ErrorKind.OTHER, e.message ?: e.javaClass.simpleName)
        }
        failure?.let { emit(BrainEvent.Failed(it)); return }

        val parsed = MoodParser.parse(raw.toString())
        val finalText = parsed.text.trim()
        if (finalText.isEmpty()) {
            emit(BrainEvent.Failed(LlmException(ErrorKind.SERVER, "AI returned an empty reply"))); return
        }
        val mood = parsed.mood ?: Mood.NEUTRAL
        _mood.value = mood
        val id = chat.addMessage(conversationId, Roles.ASSISTANT, finalText, mood.tag, source)
        emit(BrainEvent.Done(id, finalText, mood))
        afterTurn(conversationId, s)
    }

    private fun maxTokens(s: AppSettings) = when (s.responseLength) { 0 -> 250; 2 -> 900; else -> 500 }

    private suspend fun buildMessages(s: AppSettings, conversationId: Long): List<ChatMessageDto> {
        val conv = chat.conversation(conversationId)
        val history = chat.messagesAfter(conversationId, conv?.summarizedUpToId ?: 0).takeLast(HISTORY_LIMIT)
        return buildList {
            add(ChatMessageDto("system", prompts.systemPrompt(s, conversationId)))
            history.forEach { m ->
                val content = if (m.role == Roles.ASSISTANT && m.mood != null) "[mood:${m.mood}] ${m.content}" else m.content
                add(ChatMessageDto(if (m.role == Roles.USER) "user" else "assistant", content))
            }
        }
    }

    private fun afterTurn(conversationId: Long, s: AppSettings) {
        if (!s.autoMemory && !s.autoSummaries) return
        appScope.launch {
            backgroundMutex.withLock {
                val lang = prompts.languageName(s.language)
                if (s.autoMemory) runCatching {
                    val recent = chat.lastMessages(conversationId, 4)
                    val outcome = extractor.process(s, conversationId, recent, lang, prompts.nowString())
                    if (outcome.userName != null && settings.current().userName.isBlank()) {
                        settings.update { it.copy(userName = outcome.userName) }
                    }
                }.onFailure { Log.w(TAG, "memory extraction failed: ${it.message}") }
                if (s.autoSummaries) runCatching {
                    summarizer.summarizeIfNeeded(conversationId, lang)
                }.onFailure { Log.w(TAG, "summary failed: ${it.message}") }
            }
        }
    }

    /**
     * A turn that happened outside [send] (the live voice call stores its own transcripts):
     * update long-term memory and summaries the same way as after a typed message.
     */
    fun afterExternalTurn(conversationId: Long) {
        appScope.launch { afterTurn(conversationId, settings.current()) }
    }

    /** Starts a fresh conversation; the previous one gets a final summary in the background. */
    suspend fun startNewConversation(): Long {
        val previous = chat.activeConversationId()
        val s = settings.current()
        if (chat.messageCount(previous) == 0) return previous
        val id = chat.newConversation()
        if (s.autoSummaries && s.isConfigured) appScope.launch {
            backgroundMutex.withLock {
                runCatching { summarizer.summarizeIfNeeded(previous, prompts.languageName(s.language), threshold = 4, keepRecent = 0) }
            }
        }
        return id
    }

    /**
     * Asks the real model to write a spontaneous message (greeting, check-in, reminder).
     * Returns null if the model could not be reached — callers must not fake a message then.
     */
    suspend fun generateInitiative(kind: InitiativeKind, reminderText: String? = null, extraFacts: String? = null): String? {
        val s = settings.current()
        if (!s.isConfigured) return null
        val conversationId = chat.activeConversationId()
        val task = when (kind) {
            InitiativeKind.MORNING -> "It is morning. Write Sofia's spontaneous good-morning message: greet the user warmly, maybe mention their plans for today if you know them from memory, and ask something about their day ahead."
            InitiativeKind.NIGHT -> "It is late evening. Write Sofia's good-night message: wish the user a good night, maybe ask briefly how the day went or mention something from today's conversation."
            InitiativeKind.CHECK_IN -> "The user hasn't written for a while. Write a short spontaneous message to check in: ask how their day is going or what they're up to, possibly referring to something you remember. Don't be clingy."
            InitiativeKind.REMINDER -> "Remind the user about this (it was scheduled earlier): \"$reminderText\". Write it as Sofia, short, caring and clear, so the reminder itself is unmistakable."
        }
        val fullTask = if (extraFacts.isNullOrBlank()) task
            else "$task Include a short, friendly briefing from these facts (weather and what to wear, alarm, reminders, important dates): $extraFacts"
        val history = chat.lastMessages(conversationId, 10)
        val messages = buildList {
            add(ChatMessageDto("system", prompts.systemPrompt(s, conversationId)))
            history.forEach { add(ChatMessageDto(if (it.role == Roles.USER) "user" else "assistant", it.content)) }
            add(
                ChatMessageDto(
                    "system",
                    "[App event, not a message from the user] $fullTask Keep it to 1–3 sentences${if (extraFacts.isNullOrBlank()) "" else " (up to 5 with the briefing)"}. Current time: ${prompts.nowString()}. Remember the mood tag."
                )
            )
        }
        val raw = try {
            llm.complete(messages, s.temperature, 300)
        } catch (e: Exception) {
            Log.w(TAG, "initiative failed: ${e.message}")
            return null
        }
        val parsed = MoodParser.parse(raw)
        val text = parsed.text.trim().ifEmpty { return null }
        val mood = parsed.mood ?: Mood.HAPPY
        _mood.value = mood
        val source = if (kind == InitiativeKind.REMINDER) Sources.REMINDER else Sources.INITIATIVE
        chat.addMessage(conversationId, Roles.ASSISTANT, text, mood.tag, source)
        return text
    }

    companion object {
        private const val TAG = "MiaBrain"
        private const val HISTORY_LIMIT = 24
    }
}

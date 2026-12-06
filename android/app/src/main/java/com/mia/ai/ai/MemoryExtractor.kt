package com.mia.ai.ai

import com.mia.ai.data.db.MessageEntity
import com.mia.ai.data.db.Roles
import com.mia.ai.data.repo.MemoryRepository
import com.mia.ai.data.repo.ReminderRepository
import com.mia.ai.data.settings.AppSettings
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Selective long-term memory: after each exchange the model decides what (if anything) is worth
 * remembering, updates outdated facts, and detects explicit reminder requests.
 */
class MemoryExtractor(
    private val llm: LlmClient,
    private val memory: MemoryRepository,
    private val reminders: ReminderRepository,
) {
    @Serializable
    data class Extraction(
        @SerialName("user_name") val userName: String? = null,
        val add: List<NewFact> = emptyList(),
        val update: List<UpdatedFact> = emptyList(),
        val delete: List<Long> = emptyList(),
        val reminders: List<NewReminder> = emptyList(),
    )

    @Serializable data class NewFact(val category: String = "fact", val content: String = "", val importance: Int = 3)
    @Serializable data class UpdatedFact(val id: Long, val content: String? = null, val importance: Int? = null)
    @Serializable data class NewReminder(val text: String = "", @SerialName("when") val time: String = "")

    private val json = Json { ignoreUnknownKeys = true; isLenient = true; coerceInputValues = true }

    private fun instructions(language: String) = """
You are the memory module of an AI companion app. Read the recent exchange and decide what is worth saving to long-term memory about the USER.
Save only durable, genuinely useful information: the user's name, interests, hobbies, preferences and dislikes, important life facts (job, studies, city, pets, important people), goals and plans with dates, promises or agreements made between the user and Sofia.
Do NOT save: small talk, temporary moods, things Sofia said about herself, generic statements, duplicates of existing memories, passwords, card numbers or other secrets.
If a new message contradicts or refines an existing memory, put it in "update" (with the memory id). If the user asks to forget something, put its id in "delete".
Detect reminders ONLY when the user explicitly asks to be reminded or clearly agrees to a reminder with a time. Resolve relative times ("tomorrow at 9", "in 2 hours") using the current date/time; format "yyyy-MM-ddTHH:mm" (24h, local time).
Write memory contents as short third-person facts in $language (e.g. "Loves black coffee without sugar").
Importance: 5 = core identity (name, close people), 4 = important plans/agreements, 3 = stable preferences/interests, 1–2 = minor details.
Return ONLY a JSON object:
{"user_name": string or null, "add": [{"category": "name|interest|preference|fact|plan|agreement|person", "content": "...", "importance": 1-5}], "update": [{"id": number, "content": "...", "importance": 1-5}], "delete": [number], "reminders": [{"text": "...", "when": "yyyy-MM-ddTHH:mm"}]}
Use empty arrays when there is nothing to save. Most exchanges contain nothing worth saving.
""".trimIndent()

    data class Outcome(val userName: String?, val added: Int, val remindersCreated: Int)

    suspend fun process(settings: AppSettings, conversationId: Long, recent: List<MessageEntity>, languageName: String, now: String): Outcome {
        if (recent.none { it.role == Roles.USER }) return Outcome(null, 0, 0)
        val existing = memory.all()
        val existingText = if (existing.isEmpty()) "(none)" else existing.joinToString("\n") { "${it.id}: [${it.category}] ${it.content}" }
        val dialogue = recent.joinToString("\n") { (if (it.role == Roles.USER) "User: " else "Sofia: ") + it.content.take(1500) }
        val prompt = """
Current date/time: $now
Known user name: ${settings.userName.ifBlank { "unknown" }}
EXISTING MEMORIES:
$existingText

RECENT EXCHANGE:
$dialogue
""".trimIndent()

        val raw = llm.complete(
            listOf(ChatMessageDto("system", instructions(languageName)), ChatMessageDto("user", prompt)),
            temperature = 0.1f, maxTokens = 600, jsonMode = true,
        )
        val start = raw.indexOf('{')
        val end = raw.lastIndexOf('}')
        if (start < 0 || end <= start) return Outcome(null, 0, 0)
        val result = runCatching { json.decodeFromString(Extraction.serializer(), raw.substring(start, end + 1)) }
            .getOrNull() ?: return Outcome(null, 0, 0)

        val existingIds = existing.map { it.id }.toSet()
        val manualIds = existing.filter { it.manual }.map { it.id }.toSet()
        var added = 0
        result.add.take(5).forEach { f ->
            if (memory.add(f.category, f.content, f.importance, conversationId) != null) added++
        }
        result.update.filter { it.id in existingIds && it.id !in manualIds }.forEach { u ->
            memory.update(u.id, content = u.content, importance = u.importance)
        }
        result.delete.filter { it in existingIds }.forEach { memory.delete(it) }

        var created = 0
        if (settings.remindersEnabled) {
            val fmt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm", Locale.US)
            result.reminders.take(3).forEach { r ->
                val time: Date? = runCatching { fmt.parse(r.time.trim().take(16)) }.getOrNull()
                // Voice calls create reminders with a tool already: don't add a second one for the same time.
                val taken = time != null && reminders.pending().any { kotlin.math.abs(it.triggerAt - time.time) < 120_000 }
                if (time != null && r.text.isNotBlank() && !taken) {
                    if (reminders.add(r.text, time.time, createdByMia = true) != null) created++
                }
            }
        }
        return Outcome(result.userName?.trim()?.takeIf { it.isNotEmpty() && it.length < 40 }, added, created)
    }
}

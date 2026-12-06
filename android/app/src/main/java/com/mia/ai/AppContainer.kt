package com.mia.ai

import android.content.Context
import com.mia.ai.ai.LlmClient
import com.mia.ai.ai.MemoryExtractor
import com.mia.ai.ai.MiaBrain
import com.mia.ai.ai.PromptBuilder
import com.mia.ai.ai.Summarizer
import com.mia.ai.ai.apiConnection
import com.mia.ai.data.db.MiaDatabase
import com.mia.ai.data.repo.ChatRepository
import com.mia.ai.data.repo.MemoryRepository
import com.mia.ai.data.repo.ReminderRepository
import com.mia.ai.data.settings.SecureStore
import com.mia.ai.data.settings.SettingsRepository
import com.mia.ai.ui.common.StatusMonitor
import com.mia.ai.voice.TtsManager
import com.mia.ai.work.InitiativeScheduler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/** Manual dependency container (keeps the project free of DI frameworks). */
class AppContainer(context: Context) {
    val appContext: Context = context.applicationContext
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    val secureStore = SecureStore(appContext)
    val settings = SettingsRepository(appContext, secureStore)
    val database = MiaDatabase.build(appContext)

    val chat = ChatRepository(database.conversationDao(), database.messageDao())
    val memory = MemoryRepository(database.memoryDao())
    val scheduler = InitiativeScheduler(appContext)
    val reminders = ReminderRepository(appContext, database.reminderDao())

    val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()

    val llm = LlmClient(httpClient) { settings.apiConnection() }
    val promptBuilder = PromptBuilder(chat, memory)
    val memoryExtractor = MemoryExtractor(llm, memory, reminders)
    val summarizer = Summarizer(llm, chat)
    val brain = MiaBrain(llm, chat, settings, promptBuilder, memoryExtractor, summarizer, appScope)
    val tts = TtsManager(appContext, llm, settings, appScope)
    val status = StatusMonitor(llm, settings)
    val phone = com.mia.ai.phone.PhoneActions(appContext)
    val skills = com.mia.ai.skills.SofiaSkills(this)

    /** The live voice call lives here (not in a screen) so it can continue while another app is open. */
    val live by lazy { com.mia.ai.voice.live.LiveVoiceController(this, appScope) }

    /** Wipes every piece of personal data stored on the device. */
    suspend fun deleteAllData() {
        tts.stop()
        live.stop()
        scheduler.cancelAll()
        reminders.cancelAllScheduled()
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { database.clearAllTables() }
        settings.resetAll()
        appContext.getSharedPreferences("sofia_skills", Context.MODE_PRIVATE).edit().clear().apply()
        secureStore.clear()
        appContext.cacheDir.listFiles()?.forEach { it.deleteRecursively() }
    }
}

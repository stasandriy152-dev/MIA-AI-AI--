package com.mia.ai.ui.memory

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mia.ai.AppContainer
import com.mia.ai.data.db.ConversationEntity
import com.mia.ai.data.db.MemoryEntity
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class MemoryViewModel(private val c: AppContainer) : ViewModel() {
    val memories: StateFlow<List<MemoryEntity>> = c.memory.observeAll().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val summaries: StateFlow<List<ConversationEntity>> = c.chat.observeConversations()
        .map { list -> list.filter { !it.summary.isNullOrBlank() } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    fun add(category: String, content: String, importance: Int) {
        viewModelScope.launch { c.memory.add(category, content, importance, manual = true) }
    }

    fun update(id: Long, category: String, content: String, importance: Int) {
        viewModelScope.launch { c.memory.update(id, content, importance, category, manual = true) }
    }

    fun delete(id: Long) { viewModelScope.launch { c.memory.delete(id) } }
    fun editSummary(conversationId: Long, text: String) { viewModelScope.launch { c.chat.editSummary(conversationId, text) } }
    fun deleteSummary(conversationId: Long) { viewModelScope.launch { c.chat.clearSummary(conversationId) } }

    /** Forget everything: facts and conversation summaries (chat history is kept). */
    fun clearAll() {
        viewModelScope.launch {
            c.memory.clear()
            c.chat.clearAllSummaries()
        }
    }
}

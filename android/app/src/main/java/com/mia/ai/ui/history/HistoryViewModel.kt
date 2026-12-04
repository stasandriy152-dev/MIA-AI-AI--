package com.mia.ai.ui.history

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mia.ai.AppContainer
import com.mia.ai.data.db.ConversationEntity
import com.mia.ai.data.db.MessageSearchResult
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

@OptIn(FlowPreview::class, kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class HistoryViewModel(private val c: AppContainer) : ViewModel() {
    val conversations: StateFlow<List<ConversationEntity>> =
        c.chat.observeConversations().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val query = MutableStateFlow("")

    val results: StateFlow<List<MessageSearchResult>> = query
        .debounce(250)
        .mapLatest { c.chat.search(it) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    fun delete(id: Long) { viewModelScope.launch { c.chat.deleteConversation(id) } }
}

package com.mia.ai.ui.reminders

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mia.ai.AppContainer
import com.mia.ai.data.db.ReminderEntity
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class RemindersViewModel(private val c: AppContainer) : ViewModel() {
    val reminders: StateFlow<List<ReminderEntity>> = c.reminders.observeAll().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    fun add(text: String, time: Long, onResult: (Boolean) -> Unit) {
        viewModelScope.launch { onResult(c.reminders.add(text, time, createdByMia = false) != null) }
    }

    fun delete(id: Long) { viewModelScope.launch { c.reminders.delete(id) } }
}

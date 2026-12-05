package com.mia.ai.ui.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mia.ai.AppContainer
import com.mia.ai.ai.Mood
import com.mia.ai.data.settings.AppSettings
import com.mia.ai.ui.common.ConnectionStatus
import com.mia.ai.voice.LipFrame
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class HomeViewModel(private val c: AppContainer) : ViewModel() {
    val settings: StateFlow<AppSettings> = c.settings.settings.stateIn(viewModelScope, SharingStarted.Eagerly, AppSettings())
    val status: StateFlow<ConnectionStatus> = c.status.status
    val mood: StateFlow<Mood> = c.brain.mood
    val speaking: StateFlow<Boolean> = c.tts.speaking
    val memoryCount: StateFlow<Int> = c.memory.observeCount().stateIn(viewModelScope, SharingStarted.Eagerly, 0)

    /** Mouth state from the real speech audio, read by the 3D avatar every frame. */
    val lipSync: () -> LipFrame = c.tts::lipFrame

    fun refresh() { viewModelScope.launch { c.status.refresh() } }
}

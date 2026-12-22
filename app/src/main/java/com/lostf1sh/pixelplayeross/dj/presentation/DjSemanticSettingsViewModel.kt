package com.lostf1sh.pixelplayeross.dj.presentation

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.lostf1sh.pixelplayeross.dj.data.semantic.DjSemanticRepository
import com.lostf1sh.pixelplayeross.dj.data.semantic.SemanticEnrichmentState
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

@HiltViewModel
class DjSemanticSettingsViewModel @Inject constructor(
    private val semanticRepository: DjSemanticRepository
) : ViewModel() {

    val state: StateFlow<SemanticEnrichmentState> = semanticRepository
        .observeEnrichmentState()
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = SemanticEnrichmentState()
        )

    val savedApiKey: StateFlow<String> = semanticRepository.configFlow
        .map { it.apiKey }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = ""
        )

    fun saveConfig(apiKey: String, baseUrl: String, model: String) {
        viewModelScope.launch {
            semanticRepository.setApiKey(apiKey)
            semanticRepository.setBaseUrl(baseUrl)
            semanticRepository.setModel(model)
        }
    }

    fun startTagging(forceRefresh: Boolean = false) {
        semanticRepository.triggerEnrichment(forceRefresh = forceRefresh)
    }

    fun clearCachedTags() {
        viewModelScope.launch {
            semanticRepository.clearCachedTags()
        }
    }
}

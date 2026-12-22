package com.lostf1sh.pixelplayeross.dj.presentation

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.lostf1sh.pixelplayeross.data.preferences.UserPreferencesRepository
import com.lostf1sh.pixelplayeross.dj.data.mix.DjMixConfig
import com.lostf1sh.pixelplayeross.dj.data.mix.DjMixPreferences
import com.lostf1sh.pixelplayeross.dj.data.semantic.DjSemanticRepository
import com.lostf1sh.pixelplayeross.dj.data.semantic.SemanticEnrichmentState
import com.lostf1sh.pixelplayeross.dj.data.semantic.VibePlaylistGenerator
import com.lostf1sh.pixelplayeross.dj.domain.TransitionPreset
import com.lostf1sh.pixelplayeross.dj.domain.VibePreset
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class VibePlaylistBuildUiState(
    val isBuilding: Boolean = false,
    val statusMessage: String? = null,
    val isError: Boolean = false
)

@HiltViewModel
class DjSemanticSettingsViewModel @Inject constructor(
    private val semanticRepository: DjSemanticRepository,
    private val vibePlaylistGenerator: VibePlaylistGenerator,
    private val djMixPreferences: DjMixPreferences,
    private val userPreferencesRepository: UserPreferencesRepository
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

    val mixConfig: StateFlow<DjMixConfig> = djMixPreferences.configFlow
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = DjMixConfig()
        )

    private val _playlistBuildState = MutableStateFlow(VibePlaylistBuildUiState())
    val playlistBuildState: StateFlow<VibePlaylistBuildUiState> = _playlistBuildState.asStateFlow()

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

    fun buildVibePlaylists() {
        if (_playlistBuildState.value.isBuilding) return
        viewModelScope.launch {
            _playlistBuildState.value = VibePlaylistBuildUiState(isBuilding = true)
            val result = vibePlaylistGenerator.buildOrUpdateVibePlaylists()
            result.onSuccess { summary ->
                if (summary.totalTracksPlaced == 0) {
                    _playlistBuildState.value = VibePlaylistBuildUiState(
                        isBuilding = false,
                        statusMessage = "No tagged or analyzed tracks found yet.",
                        isError = false
                    )
                } else {
                    val breakdown = listOf(
                        "Late Night" to (summary.countsByPreset[VibePreset.LATE_NIGHT] ?: 0),
                        "Focus" to (summary.countsByPreset[VibePreset.FOCUS] ?: 0),
                        "Groove" to (summary.countsByPreset[VibePreset.GROOVE] ?: 0),
                        "Peak" to (summary.countsByPreset[VibePreset.PEAK] ?: 0)
                    ).filter { it.second > 0 }.joinToString(", ") { "${it.first} ${it.second}" }
                    val skippedNote = if (summary.skippedNonMusicCount > 0) {
                        " · ${summary.skippedNonMusicCount} non-music skipped"
                    } else {
                        ""
                    }
                    _playlistBuildState.value = VibePlaylistBuildUiState(
                        isBuilding = false,
                        statusMessage = "Saved ${summary.countsByPreset.size} playlists (${summary.totalTracksPlaced} tracks: $breakdown$skippedNote)",
                        isError = false
                    )
                }
            }.onFailure { error ->
                _playlistBuildState.value = VibePlaylistBuildUiState(
                    isBuilding = false,
                    statusMessage = error.message ?: "Failed to build vibe playlists.",
                    isError = true
                )
            }
        }
    }

    fun setAutoMixEnabled(enabled: Boolean) {
        viewModelScope.launch {
            djMixPreferences.setAutoMixEnabled(enabled)
            if (enabled) {
                userPreferencesRepository.setCrossfadeEnabled(true)
            }
        }
    }

    fun setTransitionPreset(preset: TransitionPreset) {
        viewModelScope.launch { djMixPreferences.setTransitionPreset(preset) }
    }

    fun setBassSwapEnabled(enabled: Boolean) {
        viewModelScope.launch { djMixPreferences.setBassSwapEnabled(enabled) }
    }

    fun setLufsMatchEnabled(enabled: Boolean) {
        viewModelScope.launch { djMixPreferences.setLufsMatchEnabled(enabled) }
    }
}

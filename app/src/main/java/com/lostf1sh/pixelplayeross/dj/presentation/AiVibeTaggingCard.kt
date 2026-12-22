package com.lostf1sh.pixelplayeross.dj.presentation

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.lostf1sh.pixelplayeross.dj.data.semantic.DeepSeekConfig
import com.lostf1sh.pixelplayeross.dj.data.semantic.SemanticScanStatus
import com.lostf1sh.pixelplayeross.dj.domain.TransitionPreset

@Composable
fun AiVibeTaggingCard(
    viewModel: DjSemanticSettingsViewModel,
    modifier: Modifier = Modifier
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val savedApiKey by viewModel.savedApiKey.collectAsStateWithLifecycle()
    val playlistBuildState by viewModel.playlistBuildState.collectAsStateWithLifecycle()
    val mixConfig by viewModel.mixConfig.collectAsStateWithLifecycle()

    var apiKeyDraft by rememberSaveable { mutableStateOf("") }
    var baseUrlDraft by rememberSaveable { mutableStateOf(DeepSeekConfig.DEFAULT_BASE_URL) }
    var modelDraft by rememberSaveable { mutableStateOf(DeepSeekConfig.DEFAULT_MODEL) }
    var showKey by rememberSaveable { mutableStateOf(false) }
    var showAdvanced by rememberSaveable { mutableStateOf(false) }
    var syncedApiKey by rememberSaveable { mutableStateOf(false) }
    var syncedEndpoint by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(savedApiKey) {
        if (!syncedApiKey && savedApiKey.isNotEmpty()) {
            apiKeyDraft = savedApiKey
            syncedApiKey = true
        }
    }

    LaunchedEffect(state.baseUrl, state.model) {
        if (
            !syncedEndpoint &&
            (state.baseUrl != DeepSeekConfig.DEFAULT_BASE_URL || state.model != DeepSeekConfig.DEFAULT_MODEL)
        ) {
            baseUrlDraft = state.baseUrl
            modelDraft = state.model
            syncedEndpoint = true
        }
    }

    val hasUsableKey = state.hasApiKey || apiKeyDraft.trim().isNotEmpty()

    val statusText = when {
        state.isActive && state.total > 0 -> "Tagging ${state.done} / ${state.total} tracks..."
        state.isActive -> "Preparing DeepSeek scan..."
        state.status == SemanticScanStatus.FAILED -> "Scan paused · ${state.cachedCount} cached"
        state.cachedCount > 0 -> "${state.cachedCount} tracks tagged offline"
        state.hasApiKey -> "Key saved · ready to tag library"
        else -> "Optional one-time scan for genre, mood & clip cleanup"
    }

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp),
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.AutoAwesome,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "AI Vibe Tagging (DeepSeek)",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = statusText,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            if (state.isActive) {
                if (state.total > 0) {
                    val fraction = (state.done.toFloat() / state.total.toFloat()).coerceIn(0f, 1f)
                    LinearProgressIndicator(
                        progress = { fraction },
                        modifier = Modifier.fillMaxWidth()
                    )
                } else {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
            }

            val errorMsg = state.errorMessage
            if (state.status == SemanticScanStatus.FAILED && !errorMsg.isNullOrBlank()) {
                Text(
                    text = errorMsg,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }

            OutlinedTextField(
                value = apiKeyDraft,
                onValueChange = { apiKeyDraft = it },
                label = { Text("DeepSeek API Key") },
                placeholder = { Text("sk-...") },
                singleLine = true,
                visualTransformation = if (showKey) {
                    VisualTransformation.None
                } else {
                    PasswordVisualTransformation()
                },
                trailingIcon = {
                    IconButton(onClick = { showKey = !showKey }) {
                        Icon(
                            imageVector = if (showKey) {
                                Icons.Rounded.VisibilityOff
                            } else {
                                Icons.Rounded.Visibility
                            },
                            contentDescription = if (showKey) "Hide key" else "Show key"
                        )
                    }
                },
                modifier = Modifier.fillMaxWidth()
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                TextButton(onClick = { showAdvanced = !showAdvanced }) {
                    Text("Endpoint & Model")
                    Spacer(Modifier.width(4.dp))
                    Icon(
                        imageVector = if (showAdvanced) {
                            Icons.Rounded.ExpandLess
                        } else {
                            Icons.Rounded.ExpandMore
                        },
                        contentDescription = null
                    )
                }
                OutlinedButton(
                    onClick = {
                        viewModel.saveConfig(
                            apiKey = apiKeyDraft,
                            baseUrl = baseUrlDraft,
                            model = modelDraft
                        )
                    }
                ) {
                    Text("Save")
                }
            }

            AnimatedVisibility(visible = showAdvanced) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = baseUrlDraft,
                        onValueChange = { baseUrlDraft = it },
                        label = { Text("Base URL") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = modelDraft,
                        onValueChange = { modelDraft = it },
                        label = { Text("Model") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Button(
                    onClick = {
                        if (apiKeyDraft.trim().isNotEmpty()) {
                            viewModel.saveConfig(
                                apiKey = apiKeyDraft,
                                baseUrl = baseUrlDraft,
                                model = modelDraft
                            )
                        }
                        viewModel.startTagging(forceRefresh = false)
                    },
                    enabled = !state.isActive && hasUsableKey,
                    modifier = Modifier.weight(1f)
                ) {
                    Text(if (state.cachedCount > 0) "Tag New Tracks" else "Tag Library")
                }

                if (state.cachedCount > 0) {
                    OutlinedButton(
                        onClick = {
                            if (apiKeyDraft.trim().isNotEmpty()) {
                                viewModel.saveConfig(
                                    apiKey = apiKeyDraft,
                                    baseUrl = baseUrlDraft,
                                    model = modelDraft
                                )
                            }
                            viewModel.startTagging(forceRefresh = true)
                        },
                        enabled = !state.isActive && hasUsableKey
                    ) {
                        Text("Re-tag All")
                    }
                }
            }

            if (state.cachedCount > 0) {
                OutlinedButton(
                    onClick = { viewModel.buildVibePlaylists() },
                    enabled = !state.isActive && !playlistBuildState.isBuilding,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        if (playlistBuildState.isBuilding) {
                            "Building Vibe Playlists..."
                        } else {
                            "Auto-Build 4 Vibe Playlists"
                        }
                    )
                }

                val playlistMsg = playlistBuildState.statusMessage
                if (!playlistMsg.isNullOrBlank()) {
                    Text(
                        text = playlistMsg,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (playlistBuildState.isError) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        }
                    )
                }
            }

            if (state.cachedCount > 0 && !state.isActive) {
                Spacer(Modifier.height(2.dp))
                TextButton(onClick = { viewModel.clearCachedTags() }) {
                    Text(
                        text = "Clear Cached AI Tags",
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            HorizontalDivider()

            Text(
                text = "Auto-Mix & Transitions",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text("Cue-Aligned Auto-Mix")
                Switch(
                    checked = mixConfig.autoMixEnabled,
                    onCheckedChange = { viewModel.setAutoMixEnabled(it) }
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                TransitionPreset.entries.forEach { preset ->
                    FilterChip(
                        selected = mixConfig.transitionPreset == preset,
                        onClick = { viewModel.setTransitionPreset(preset) },
                        label = {
                            Text(
                                preset.name.lowercase().replaceFirstChar { it.uppercase() }
                            )
                        }
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text("DJ Bass-Swap Crossfade")
                Switch(
                    checked = mixConfig.bassSwapEnabled,
                    onCheckedChange = { viewModel.setBassSwapEnabled(it) }
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text("LUFS Loudness Match")
                Switch(
                    checked = mixConfig.lufsMatchEnabled,
                    onCheckedChange = { viewModel.setLufsMatchEnabled(it) }
                )
            }
        }
    }
}

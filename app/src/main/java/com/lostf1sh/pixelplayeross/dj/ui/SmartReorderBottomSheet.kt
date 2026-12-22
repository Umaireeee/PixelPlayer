package com.lostf1sh.pixelplayeross.dj.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.lostf1sh.pixelplayeross.data.model.Song
import com.lostf1sh.pixelplayeross.dj.data.analysis.DjScanState
import com.lostf1sh.pixelplayeross.dj.data.analysis.DjScanStatus
import com.lostf1sh.pixelplayeross.dj.domain.FlowMode
import com.lostf1sh.pixelplayeross.dj.domain.SmartReorderConfig
import com.lostf1sh.pixelplayeross.dj.domain.TrackAudioProfile

private data class FlowModeOption(
    val mode: FlowMode,
    val title: String,
    val description: String
)

private val flowModeOptions = listOf(
    FlowModeOption(
        mode = FlowMode.SMOOTH,
        title = "Smooth",
        description = "Harmonic blends near a steady energy level."
    ),
    FlowModeOption(
        mode = FlowMode.BUILD,
        title = "Build",
        description = "Starts calm and climbs to peak energy."
    ),
    FlowModeOption(
        mode = FlowMode.WIND_DOWN,
        title = "Wind-Down",
        description = "Opens hot and eases down to a chill close."
    ),
    FlowModeOption(
        mode = FlowMode.WAVE_ARC,
        title = "Wave Arc",
        description = "Hook, build, peak, breather, then a higher peak."
    )
)

private val ScanBannerContainer = Color(0xFFFFF3E0)
private val ScanBannerContent = Color(0xFF6D4C00)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SmartReorderBottomSheet(
    songs: List<Song>,
    profiles: Map<String, TrackAudioProfile>,
    scanState: DjScanState = DjScanState(),
    onDismiss: () -> Unit,
    onScanUnanalyzed: () -> Unit,
    onApply: (SmartReorderConfig, Boolean) -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var selectedMode by remember { mutableStateOf(FlowMode.SMOOTH) }
    var anchorFirst by remember { mutableStateOf(false) }

    val unanalyzedCount = remember(songs, profiles) {
        songs.count { song ->
            val profile = profiles[song.id]
            profile == null ||
                !profile.bpm.isFinite() ||
                profile.bpm <= 0f ||
                profile.camelotKey == null
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = "Smart Reorder",
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = "Sequence this playlist with harmonic and BPM-aware flow.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            if (unanalyzedCount > 0) {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = ScanBannerContainer,
                    contentColor = ScanBannerContent
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = "$unanalyzedCount of ${songs.size} tracks lack BPM/Key data",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )
                        when {
                            scanState.isActive -> {
                                val done = scanState.done.coerceIn(0, scanState.total.coerceAtLeast(0))
                                Text(
                                    text = if (scanState.total > 0) {
                                        "Scanning tracks… ($done/${scanState.total})"
                                    } else {
                                        "Scanning tracks…"
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    fontWeight = FontWeight.SemiBold
                                )
                                if (scanState.total > 0) {
                                    LinearProgressIndicator(
                                        progress = {
                                            (done.toFloat() / scanState.total.toFloat())
                                                .coerceIn(0f, 1f)
                                        },
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                } else {
                                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                                }
                            }
                            scanState.status == DjScanStatus.FAILED -> {
                                val error = scanState.errorMessage
                                    ?.trim()
                                    ?.takeIf { it.isNotEmpty() }
                                    ?.take(140)
                                    ?: "Scan failed. Try again."
                                Text(
                                    text = "Scan failed: $error",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error
                                )
                            }
                            else -> {
                                Text(
                                    text = "Scan unanalyzed tracks to unlock accurate mixing.",
                                    style = MaterialTheme.typography.bodySmall
                                )
                            }
                        }
                        TextButton(
                            onClick = onScanUnanalyzed,
                            enabled = !scanState.isActive,
                            modifier = Modifier.align(Alignment.End)
                        ) {
                            Text(if (scanState.isActive) "Scanning…" else "Scan Unanalyzed Tracks")
                        }
                    }
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                flowModeOptions.forEach { option ->
                    val selected = option.mode == selectedMode
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                            .clickable { selectedMode = option.mode },
                        shape = RoundedCornerShape(16.dp),
                        color = if (selected) {
                            MaterialTheme.colorScheme.secondaryContainer
                        } else {
                            MaterialTheme.colorScheme.surfaceContainerHigh
                        }
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(
                                selected = selected,
                                onClick = { selectedMode = option.mode }
                            )
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(start = 4.dp)
                            ) {
                                Text(
                                    text = option.title,
                                    style = MaterialTheme.typography.titleMedium,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = option.description,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "Anchor first song",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Switch(
                    checked = anchorFirst,
                    onCheckedChange = { anchorFirst = it }
                )
            }

            Spacer(Modifier.height(4.dp))

            Button(
                onClick = {
                    onApply(SmartReorderConfig(flowMode = selectedMode), anchorFirst)
                },
                enabled = songs.isNotEmpty(),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Apply Smart Reorder")
            }
        }
    }
}

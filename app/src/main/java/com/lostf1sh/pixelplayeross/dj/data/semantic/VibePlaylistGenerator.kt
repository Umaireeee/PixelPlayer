package com.lostf1sh.pixelplayeross.dj.data.semantic

import com.lostf1sh.pixelplayeross.data.preferences.PlaylistPreferencesRepository
import com.lostf1sh.pixelplayeross.dj.data.analysis.DjAnalysisRepository
import com.lostf1sh.pixelplayeross.dj.domain.TrackVibeCandidate
import com.lostf1sh.pixelplayeross.dj.domain.VibePlaylistPartitioner
import com.lostf1sh.pixelplayeross.dj.domain.VibePreset
import com.lostf1sh.pixelplayeross.dj.domain.toVibeCandidate
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class VibePlaylistsBuildSummary(
    val countsByPreset: Map<VibePreset, Int>,
    val totalTracksPlaced: Int,
    val skippedNonMusicCount: Int
)

@Singleton
class VibePlaylistGenerator @Inject constructor(
    private val djAnalysisRepository: DjAnalysisRepository,
    private val djSemanticRepository: DjSemanticRepository,
    private val playlistPreferencesRepository: PlaylistPreferencesRepository
) {
    suspend fun buildOrUpdateVibePlaylists(): Result<VibePlaylistsBuildSummary> =
        withContext(Dispatchers.IO) {
            runCatching {
                val localSongs = djAnalysisRepository.getLocalSongs()
                if (localSongs.isEmpty()) {
                    return@runCatching VibePlaylistsBuildSummary(
                        countsByPreset = emptyMap(),
                        totalTracksPlaced = 0,
                        skippedNonMusicCount = 0
                    )
                }

                val songIds = localSongs.map { it.id }
                val audioProfiles = djAnalysisRepository.getProfilesForSongs(songIds)
                val semanticProfiles = djSemanticRepository.getSemanticProfilesForSongs(songIds)

                val candidates = localSongs.mapNotNull { song ->
                    val audio = audioProfiles[song.id]
                    val semantic = semanticProfiles[song.id]
                    when {
                        audio != null -> audio.toVibeCandidate(
                            artist = song.artist,
                            title = song.title,
                            semantic = semantic
                        )
                        semantic != null -> TrackVibeCandidate(
                            songId = song.id,
                            artist = semantic.cleanArtist.ifBlank { song.artist },
                            title = semantic.cleanTitle.ifBlank { song.title },
                            durationMs = song.duration,
                            hasSemantic = true,
                            language = semantic.language,
                            genre = semantic.genre,
                            subgenre = semantic.subgenre,
                            moodTags = semantic.moodTags,
                            isMusicTrack = semantic.isMusicTrack,
                            lateNightScore = semantic.lateNightScore,
                            focusScore = semantic.focusScore,
                            grooveScore = semantic.grooveScore,
                            peakScore = semantic.peakScore
                        )
                        else -> null
                    }
                }

                val partition = VibePlaylistPartitioner.partition(
                    candidates = candidates,
                    audioProfilesById = audioProfiles,
                    semanticBySongId = semanticProfiles
                )

                val existingById = playlistPreferencesRepository
                    .getPlaylistsOnce()
                    .associateBy { it.id }

                val counts = LinkedHashMap<VibePreset, Int>()
                for (preset in VibePreset.entries) {
                    val orderedIds = partition.playlists[preset].orEmpty()
                    if (orderedIds.isEmpty()) continue
                    val stableId = preset.stablePlaylistId()
                    val displayName = preset.playlistDisplayName()
                    val existing = existingById[stableId]
                    if (existing != null) {
                        playlistPreferencesRepository.updatePlaylist(
                            existing.copy(name = displayName, songIds = orderedIds)
                        )
                    } else {
                        playlistPreferencesRepository.createPlaylist(
                            name = displayName,
                            songIds = orderedIds,
                            customId = stableId
                        )
                    }
                    counts[preset] = orderedIds.size
                }

                VibePlaylistsBuildSummary(
                    countsByPreset = counts,
                    totalTracksPlaced = counts.values.sum(),
                    skippedNonMusicCount = partition.skippedNonMusicCount
                )
            }
        }

    private fun VibePreset.stablePlaylistId(): String = when (this) {
        VibePreset.LATE_NIGHT -> "euphoria_vibe_late_night"
        VibePreset.FOCUS -> "euphoria_vibe_focus"
        VibePreset.GROOVE -> "euphoria_vibe_groove"
        VibePreset.PEAK -> "euphoria_vibe_peak"
    }

    private fun VibePreset.playlistDisplayName(): String = when (this) {
        VibePreset.LATE_NIGHT -> "Euphoria · Late Night"
        VibePreset.FOCUS -> "Euphoria · Focus"
        VibePreset.GROOVE -> "Euphoria · Groove"
        VibePreset.PEAK -> "Euphoria · Peak"
    }
}

package com.lostf1sh.pixelplayeross.dj.domain

data class VibePartitionResult(
    val playlists: Map<VibePreset, List<String>>,
    val skippedNonMusicCount: Int
)

/**
 * Pure-Kotlin offline partitioner that splits a user's music library into 4 non-overlapping,
 * smoothly ordered vibe playlists (Late Night, Focus, Groove, Peak) while excluding non-music clips.
 */
object VibePlaylistPartitioner {

    fun partition(
        candidates: List<TrackVibeCandidate>,
        audioProfilesById: Map<String, TrackAudioProfile> = emptyMap(),
        semanticBySongId: Map<String, TrackSemanticProfile> = emptyMap()
    ): VibePartitionResult {
        if (candidates.isEmpty()) {
            return VibePartitionResult(emptyMap(), skippedNonMusicCount = 0)
        }

        val distinct = candidates.filter { it.songId.isNotBlank() }.distinctBy { it.songId }
        val nonMusicCount = distinct.count { it.hasSemantic && !it.isMusicTrack }
        val musicOnly = distinct.filter { !it.hasSemantic || it.isMusicTrack }
        val deduped = VibeQueueEngine.deduplicateCandidates(musicOnly)
        if (deduped.isEmpty()) {
            return VibePartitionResult(emptyMap(), skippedNonMusicCount = nonMusicCount)
        }

        val buckets = linkedMapOf<VibePreset, MutableList<TrackVibeCandidate>>(
            VibePreset.LATE_NIGHT to mutableListOf(),
            VibePreset.FOCUS to mutableListOf(),
            VibePreset.GROOVE to mutableListOf(),
            VibePreset.PEAK to mutableListOf()
        )

        for (candidate in deduped) {
            val preset = chooseBucket(candidate, deduped)
            buckets.getValue(preset).add(candidate)
        }

        val orderedPlaylists = LinkedHashMap<VibePreset, List<String>>()
        for ((preset, items) in buckets) {
            if (items.isEmpty()) continue
            val sortedByAffinity = items.sortedWith(
                compareByDescending<TrackVibeCandidate> { it.scoreFor(preset) }
                    .thenBy { it.songId }
            )
            val profiles = sortedByAffinity.map { item ->
                audioProfilesById[item.songId] ?: TrackAudioProfile(
                    songId = item.songId,
                    bpm = item.bpm,
                    camelotKey = item.camelotKey,
                    energy = item.energy,
                    lufs = -14f,
                    durationMs = item.durationMs,
                    introEndMs = 0L,
                    outroStartMs = 0L,
                    peakDropMs = 0L,
                    artist = item.artist,
                    title = item.title,
                    brightness = item.brightness,
                    punch = item.punch,
                    analysisVersion = item.analysisVersion
                )
            }
            val orderedIds = SmartReorderEngine.reorder(
                tracks = profiles,
                config = SmartReorderConfig(flowMode = FlowMode.SMOOTH),
                anchorFirstTrack = false,
                semanticBySongId = semanticBySongId
            ).orderedSongIds
            orderedPlaylists[preset] = orderedIds
        }

        return VibePartitionResult(
            playlists = orderedPlaylists,
            skippedNonMusicCount = nonMusicCount
        )
    }

    private fun chooseBucket(
        candidate: TrackVibeCandidate,
        pool: List<TrackVibeCandidate>
    ): VibePreset {
        if (!candidate.hasSemantic) {
            return VibeQueueEngine.bestPresetByAudio(candidate, pool)
        }

        val focusBoost = if (
            VibeQueueEngine.hasFocusSignatureTag(candidate.moodTags) &&
            candidate.focusScore >= 0.55f
        ) {
            0.14f
        } else {
            0f
        }

        val scores = listOf(
            VibePreset.FOCUS to (candidate.focusScore + focusBoost),
            VibePreset.LATE_NIGHT to candidate.lateNightScore,
            VibePreset.GROOVE to candidate.grooveScore,
            VibePreset.PEAK to candidate.peakScore
        )
        return scores.maxByOrNull { it.second }?.first ?: VibePreset.LATE_NIGHT
    }
}

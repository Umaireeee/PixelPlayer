package com.lostf1sh.pixelplayeross.dj

import com.lostf1sh.pixelplayeross.dj.domain.CamelotKey
import com.lostf1sh.pixelplayeross.dj.domain.CamelotMode
import com.lostf1sh.pixelplayeross.dj.domain.FlowMode
import com.lostf1sh.pixelplayeross.dj.domain.SmartReorderConfig
import com.lostf1sh.pixelplayeross.dj.domain.SmartReorderEngine
import com.lostf1sh.pixelplayeross.dj.domain.TrackAudioProfile
import com.lostf1sh.pixelplayeross.dj.domain.TrackSemanticProfile
import com.lostf1sh.pixelplayeross.dj.domain.TrackVibeCandidate
import com.lostf1sh.pixelplayeross.dj.domain.VibePlaylistPartitioner
import com.lostf1sh.pixelplayeross.dj.domain.VibePreset
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class VibePlaylistPartitionerTest {

    @Test
    fun `partition splits music exclusively into 4 vibe buckets and skips non-music clips`() {
        val lateNight = TrackVibeCandidate(
            songId = "ln1",
            artist = "Bayaan",
            title = "Nahin Milta",
            bpm = 84f,
            energy = 0.30f,
            hasSemantic = true,
            language = "Urdu",
            genre = "Indie Rock",
            moodTags = listOf("melancholic", "late-night"),
            lateNightScore = 0.92f,
            focusScore = 0.55f,
            grooveScore = 0.25f,
            peakScore = 0.10f
        )
        val focus = TrackVibeCandidate(
            songId = "f1",
            artist = "Shiloh Dynasty",
            title = "Novacaine",
            bpm = 92f,
            energy = 0.32f,
            hasSemantic = true,
            language = "English",
            genre = "Lo-Fi",
            moodTags = listOf("lo-fi", "atmospheric", "chill"),
            lateNightScore = 0.80f,
            focusScore = 0.78f,
            grooveScore = 0.20f,
            peakScore = 0.05f
        )
        val groove = TrackVibeCandidate(
            songId = "g1",
            artist = "JAWNY",
            title = "Honeypie",
            bpm = 108f,
            energy = 0.65f,
            hasSemantic = true,
            language = "English",
            genre = "Indie Pop",
            moodTags = listOf("groovy", "upbeat"),
            lateNightScore = 0.22f,
            focusScore = 0.25f,
            grooveScore = 0.89f,
            peakScore = 0.60f
        )
        val peak = TrackVibeCandidate(
            songId = "p1",
            artist = "Vishal-Shekhar",
            title = "Chammak Challo",
            bpm = 132f,
            energy = 0.90f,
            hasSemantic = true,
            language = "Hindi",
            genre = "Bollywood Dance",
            moodTags = listOf("energetic", "upbeat"),
            lateNightScore = 0.08f,
            focusScore = 0.05f,
            grooveScore = 0.72f,
            peakScore = 0.94f
        )
        val clip = TrackVibeCandidate(
            songId = "clip1",
            artist = "<unknown>",
            title = "BTRecv03",
            bpm = 80f,
            energy = 0.20f,
            hasSemantic = true,
            isMusicTrack = false,
            lateNightScore = 0.95f
        )

        val result = VibePlaylistPartitioner.partition(listOf(lateNight, focus, groove, peak, clip))

        assertEquals(1, result.skippedNonMusicCount)
        assertEquals(listOf("ln1"), result.playlists[VibePreset.LATE_NIGHT])
        assertEquals(listOf("f1"), result.playlists[VibePreset.FOCUS])
        assertEquals(listOf("g1"), result.playlists[VibePreset.GROOVE])
        assertEquals(listOf("p1"), result.playlists[VibePreset.PEAK])
        val allIds = result.playlists.values.flatten()
        assertEquals(allIds.distinct().size, allIds.size)
        assertTrue("clip1" !in allIds)
    }

    @Test
    fun `smart reorder uses semantic profiles to keep matching genres together at identical BPM`() {
        val key = CamelotKey(8, CamelotMode.A)
        fun profile(id: String) = TrackAudioProfile(
            songId = id,
            bpm = 100f,
            camelotKey = key,
            energy = 0.50f,
            lufs = -14f,
            durationMs = 200_000L,
            introEndMs = 8_000L,
            outroStartMs = 185_000L,
            peakDropMs = 60_000L
        )
        val tracks = listOf(profile("a1"), profile("club1"), profile("a2"))
        val semantics = mapOf(
            "a1" to TrackSemanticProfile(
                songId = "a1",
                language = "Urdu",
                genre = "Indie Acoustic",
                moodTags = listOf("melancholic", "late-night"),
                lateNightScore = 0.88f,
                peakScore = 0.12f
            ),
            "a2" to TrackSemanticProfile(
                songId = "a2",
                language = "Hindi",
                genre = "Indie Acoustic",
                moodTags = listOf("melancholic", "late-night"),
                lateNightScore = 0.86f,
                peakScore = 0.14f
            ),
            "club1" to TrackSemanticProfile(
                songId = "club1",
                language = "English",
                genre = "EDM Club",
                moodTags = listOf("energetic", "upbeat"),
                lateNightScore = 0.10f,
                peakScore = 0.92f
            )
        )

        val reordered = SmartReorderEngine.reorder(
            tracks = tracks,
            config = SmartReorderConfig(flowMode = FlowMode.SMOOTH),
            anchorFirstTrack = true,
            semanticBySongId = semantics
        )

        assertEquals(listOf("a1", "a2", "club1"), reordered.orderedSongIds)
    }
}

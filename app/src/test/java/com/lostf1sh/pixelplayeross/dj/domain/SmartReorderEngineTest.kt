package com.lostf1sh.pixelplayeross.dj.domain

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SmartReorderEngineTest {

    private fun track(
        id: String,
        bpm: Float = 120f,
        key: CamelotKey? = CamelotKey(8, CamelotMode.A),
        energy: Float = 0.5f
    ): TrackAudioProfile = TrackAudioProfile(
        songId = id,
        bpm = bpm,
        camelotKey = key,
        energy = energy,
        lufs = -14f,
        durationMs = 240_000L,
        introEndMs = 8_000L,
        outroStartMs = 232_000L,
        peakDropMs = 60_000L
    )

    private fun chainCost(
        ids: List<String>,
        tracks: List<TrackAudioProfile>,
        config: SmartReorderConfig
    ): Float {
        val byId = tracks.associateBy { it.songId }
        var total = 0f
        for (i in 0 until ids.size - 1) {
            total += SmartReorderEngine.transitionCost(
                byId.getValue(ids[i]),
                byId.getValue(ids[i + 1]),
                config
            )
        }
        return total
    }

    @Test
    fun `empty single and two track lists are handled safely`() {
        val empty = SmartReorderEngine.reorder(emptyList())
        assertTrue(empty.orderedSongIds.isEmpty())
        assertTrue(empty.pairScores.isEmpty())
        assertEquals(1f, empty.averageTransitionScore)

        val one = SmartReorderEngine.reorder(listOf(track("only")))
        assertEquals(listOf("only"), one.orderedSongIds)
        assertTrue(one.pairScores.isEmpty())
        assertEquals(1f, one.averageTransitionScore)

        val twoTracks = listOf(track("a", bpm = 120f), track("b", bpm = 124f))
        val two = SmartReorderEngine.reorder(twoTracks)
        assertEquals(2, two.orderedSongIds.size)
        assertEquals(setOf("a", "b"), two.orderedSongIds.toSet())
        assertEquals(1, two.pairScores.size)
        assertTrue(two.averageTransitionScore in 0f..1f)
    }

    @Test
    fun `reorder is deterministic and preserves all song ids without duplicates`() {
        val tracks = listOf(
            track("s1", bpm = 120f, key = CamelotKey(8, CamelotMode.A), energy = 0.55f),
            track("s2", bpm = 124f, key = CamelotKey(9, CamelotMode.A), energy = 0.70f),
            track("s3", bpm = 122f, key = CamelotKey(8, CamelotMode.B), energy = 0.40f),
            track("s4", bpm = 128f, key = CamelotKey(10, CamelotMode.A), energy = 0.85f),
            track("s5", bpm = 118f, key = CamelotKey(7, CamelotMode.A), energy = 0.30f),
            track("s6", bpm = 126f, key = CamelotKey(9, CamelotMode.B), energy = 0.65f),
            track("s7", bpm = 110f, key = CamelotKey(5, CamelotMode.B), energy = 0.50f)
        )

        FlowMode.values().forEach { mode ->
            val config = SmartReorderConfig(flowMode = mode)
            val first = SmartReorderEngine.reorder(tracks, config)
            val second = SmartReorderEngine.reorder(tracks, config)

            assertEquals(first, second)
            assertEquals(tracks.size, first.orderedSongIds.size)
            assertEquals(tracks.map { it.songId }.toSet(), first.orderedSongIds.toSet())
            assertEquals(tracks.size - 1, first.pairScores.size)
            assertTrue(first.averageTransitionScore in 0f..1f)
            assertTrue(first.pairScores.all { it in 0f..1f })
        }
    }

    @Test
    fun `smooth mode beats random order on harmonic and bpm cost`() {
        val tracks = listOf(
            track("a", bpm = 120f, key = CamelotKey(8, CamelotMode.A), energy = 0.50f),
            track("b", bpm = 121f, key = CamelotKey(8, CamelotMode.B), energy = 0.52f),
            track("c", bpm = 122f, key = CamelotKey(8, CamelotMode.A), energy = 0.54f),
            track("d", bpm = 123f, key = CamelotKey(8, CamelotMode.B), energy = 0.56f),
            track("outlier", bpm = 80f, key = CamelotKey(3, CamelotMode.A), energy = 0.50f)
        )
        val config = SmartReorderConfig(flowMode = FlowMode.SMOOTH)
        val smooth = SmartReorderEngine.reorder(tracks, config)
        val randomOrder = listOf("a", "outlier", "c", "b", "d")

        val smoothCost = chainCost(smooth.orderedSongIds, tracks, config)
        val randomCost = chainCost(randomOrder, tracks, config)

        assertTrue(
            smoothCost < randomCost,
            "Expected SMOOTH cost $smoothCost to beat random cost $randomCost"
        )
    }

    @Test
    fun `build mode trends upward in energy`() {
        val tracks = listOf(
            track("e1", energy = 0.15f),
            track("e2", energy = 0.90f),
            track("e3", energy = 0.35f),
            track("e4", energy = 0.70f),
            track("e5", energy = 0.20f),
            track("e6", energy = 0.55f)
        )
        val config = SmartReorderConfig(flowMode = FlowMode.BUILD)
        val result = SmartReorderEngine.reorder(tracks, config)
        val byId = tracks.associateBy { it.songId }
        val energies = result.orderedSongIds.map { byId.getValue(it).energy }
        val firstHalf = energies.take(energies.size / 2).average()
        val secondHalf = energies.drop(energies.size / 2).average()

        assertTrue(secondHalf > firstHalf, "Expected ascending BUILD energies: $energies")
        assertTrue(energies.last() > energies.first(), "Expected last energy above first: $energies")
    }

    @Test
    fun `wind down mode trends downward in energy`() {
        val tracks = listOf(
            track("e1", energy = 0.15f),
            track("e2", energy = 0.90f),
            track("e3", energy = 0.35f),
            track("e4", energy = 0.70f),
            track("e5", energy = 0.20f),
            track("e6", energy = 0.55f)
        )
        val config = SmartReorderConfig(flowMode = FlowMode.WIND_DOWN)
        val result = SmartReorderEngine.reorder(tracks, config)
        val byId = tracks.associateBy { it.songId }
        val energies = result.orderedSongIds.map { byId.getValue(it).energy }
        val firstHalf = energies.take(energies.size / 2).average()
        val secondHalf = energies.drop(energies.size / 2).average()

        assertTrue(secondHalf < firstHalf, "Expected descending WIND_DOWN energies: $energies")
        assertTrue(energies.last() < energies.first(), "Expected last energy below first: $energies")
    }

    @Test
    fun `wave arc creates a peak breather peak dip`() {
        val tracks = listOf(
            track("hook", energy = 0.50f),
            track("build", energy = 0.72f),
            track("peak", energy = 0.95f),
            track("breather", energy = 0.35f),
            track("higher", energy = 1.00f)
        )
        val config = SmartReorderConfig(flowMode = FlowMode.WAVE_ARC)
        val result = SmartReorderEngine.reorder(tracks, config)
        val byId = tracks.associateBy { it.songId }
        val energies = result.orderedSongIds.map { byId.getValue(it).energy }

        assertEquals(5, energies.size)
        assertTrue(
            energies[2] > energies[3] && energies[4] > energies[3],
            "Expected peak-breather-peak dip, got $energies"
        )
    }

    @Test
    fun `anchor first track preserves index zero in every flow mode`() {
        val tracks = listOf(
            track("first", bpm = 85f, key = CamelotKey(2, CamelotMode.B), energy = 0.95f),
            track("second", bpm = 120f, key = CamelotKey(8, CamelotMode.A), energy = 0.20f),
            track("third", bpm = 122f, key = CamelotKey(8, CamelotMode.B), energy = 0.50f),
            track("fourth", bpm = 124f, key = CamelotKey(9, CamelotMode.A), energy = 0.80f)
        )

        FlowMode.values().forEach { mode ->
            val result = SmartReorderEngine.reorder(
                tracks = tracks,
                config = SmartReorderConfig(flowMode = mode),
                anchorFirstTrack = true
            )
            assertEquals("first", result.orderedSongIds.first(), "Mode $mode moved the anchored track")
            assertEquals(tracks.size, result.orderedSongIds.size)
            assertEquals(tracks.map { it.songId }.toSet(), result.orderedSongIds.toSet())
        }
    }

    @Test
    fun `unanalyzed tracks are handled softly without NaN`() {
        val tracks = listOf(
            track("good1", bpm = 120f, energy = 0.5f),
            track("zero", bpm = 0f, key = null, energy = 0.4f),
            track("negative", bpm = -10f, key = null, energy = 0.3f),
            track("nan", bpm = Float.NaN, key = null, energy = 0.6f),
            track("good2", bpm = 122f, energy = 0.7f)
        )

        FlowMode.values().forEach { mode ->
            val result = SmartReorderEngine.reorder(tracks, SmartReorderConfig(flowMode = mode))
            assertEquals(tracks.size, result.orderedSongIds.size)
            assertEquals(tracks.map { it.songId }.toSet(), result.orderedSongIds.toSet())
            assertFalse(result.averageTransitionScore.isNaN())
            assertTrue(result.pairScores.none { it.isNaN() || it.isInfinite() })
        }
    }

    @Test
    fun `transition cost prefers the candidate closer to target energy`() {
        val from = track("from", energy = 0.50f)
        val low = track("low", energy = 0.20f)
        val high = track("high", energy = 0.90f)
        val config = SmartReorderConfig()

        val costToLow = SmartReorderEngine.transitionCost(from, low, config, targetEnergy = 0.20f)
        val costToHigh = SmartReorderEngine.transitionCost(from, high, config, targetEnergy = 0.20f)

        assertNotNull(costToLow)
        assertTrue(costToLow < costToHigh)
    }

    @Test
    fun `mix guardrails bypass album long tracks and spoken content`() {
        assertTrue(
            MixGuardrails.shouldBypassMix(
                PlaybackContext(isAlbumOrder = true, folderPath = null, genre = null, durationMs = 200_000L)
            )
        )
        assertTrue(
            MixGuardrails.shouldBypassMix(
                PlaybackContext(isAlbumOrder = false, folderPath = null, genre = null, durationMs = 900_001L)
            )
        )
        assertFalse(
            MixGuardrails.shouldBypassMix(
                PlaybackContext(isAlbumOrder = false, folderPath = null, genre = null, durationMs = 900_000L)
            )
        )
        assertTrue(
            MixGuardrails.shouldBypassMix(
                PlaybackContext(
                    isAlbumOrder = false,
                    folderPath = "Podcasts/My Show",
                    genre = null,
                    durationMs = 200_000L
                )
            )
        )
        assertTrue(
            MixGuardrails.shouldBypassMix(
                PlaybackContext(
                    isAlbumOrder = false,
                    folderPath = null,
                    genre = "AUDIOBOOK",
                    durationMs = 200_000L
                )
            )
        )
        assertTrue(
            MixGuardrails.shouldBypassMix(
                PlaybackContext(
                    isAlbumOrder = false,
                    folderPath = null,
                    genre = "Spoken Word",
                    durationMs = 200_000L
                )
            )
        )
        assertTrue(
            MixGuardrails.shouldBypassMix(
                PlaybackContext(
                    isAlbumOrder = false,
                    folderPath = "Speech",
                    genre = null,
                    durationMs = 200_000L
                )
            )
        )
        assertFalse(
            MixGuardrails.shouldBypassMix(
                PlaybackContext(
                    isAlbumOrder = false,
                    folderPath = "Music/Electronic",
                    genre = "House",
                    durationMs = 240_000L
                )
            )
        )
        assertFalse(
            MixGuardrails.shouldBypassMix(
                PlaybackContext(
                    isAlbumOrder = false,
                    folderPath = null,
                    genre = null,
                    durationMs = 180_000L
                )
            )
        )
    }
}

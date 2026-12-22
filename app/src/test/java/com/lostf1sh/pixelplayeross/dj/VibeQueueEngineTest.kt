package com.lostf1sh.pixelplayeross.dj

import com.lostf1sh.pixelplayeross.dj.domain.CamelotKey
import com.lostf1sh.pixelplayeross.dj.domain.CamelotMode
import com.lostf1sh.pixelplayeross.dj.domain.DJ_ANALYSIS_VERSION
import com.lostf1sh.pixelplayeross.dj.domain.TrackVibeCandidate
import com.lostf1sh.pixelplayeross.dj.domain.VibePreset
import com.lostf1sh.pixelplayeross.dj.domain.VibeQueueEngine
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class VibeQueueEngineTest {

    private val key8A = CamelotKey(8, CamelotMode.A)

    private fun track(
        id: String,
        artist: String = "Artist $id",
        title: String = id,
        bpm: Float = 100f,
        energy: Float = 0.5f,
        brightness: Float = 0.5f,
        punch: Float = 0.5f,
        key: CamelotKey? = key8A,
        analysisVersion: Int = DJ_ANALYSIS_VERSION,
        hasSemantic: Boolean = false,
        language: String = "",
        genre: String = "",
        subgenre: String = "",
        moodTags: List<String> = emptyList(),
        isMusicTrack: Boolean = true,
        lateNightScore: Float = 0.5f,
        focusScore: Float = 0.5f,
        grooveScore: Float = 0.5f,
        peakScore: Float = 0.5f
    ): TrackVibeCandidate = TrackVibeCandidate(
        songId = id,
        artist = artist,
        title = title,
        bpm = bpm,
        camelotKey = key,
        energy = energy,
        brightness = brightness,
        punch = punch,
        analysisVersion = analysisVersion,
        hasSemantic = hasSemantic,
        language = language,
        genre = genre,
        subgenre = subgenre,
        moodTags = moodTags,
        isMusicTrack = isMusicTrack,
        lateNightScore = lateNightScore,
        focusScore = focusScore,
        grooveScore = grooveScore,
        peakScore = peakScore
    )

    private fun normalizedArtist(value: String): String =
        value.trim().lowercase().replace(Regex("\\s+"), " ")

    @Test
    fun `low energy warm seed never pulls peak tracks ahead of matching chill tracks`() {
        val seed = track(
            id = "seed",
            artist = "Seed Artist",
            bpm = 82f,
            energy = 0.20f,
            brightness = 0.20f,
            punch = 0.22f
        )
        val chill1 = track(
            id = "chill1",
            bpm = 84f,
            energy = 0.22f,
            brightness = 0.24f,
            punch = 0.25f,
            key = CamelotKey(8, CamelotMode.B)
        )
        val chill2 = track(
            id = "chill2",
            bpm = 80f,
            energy = 0.18f,
            brightness = 0.22f,
            punch = 0.20f,
            key = CamelotKey(9, CamelotMode.A)
        )
        val chill3 = track(
            id = "chill3",
            bpm = 86f,
            energy = 0.26f,
            brightness = 0.26f,
            punch = 0.28f,
            key = CamelotKey(7, CamelotMode.A)
        )
        val peak = track(
            id = "peak",
            bpm = 132f,
            energy = 0.92f,
            brightness = 0.86f,
            punch = 0.90f
        )

        val queue = VibeQueueEngine.buildSeedQueue(
            seed = seed,
            pool = listOf(peak, chill2, chill1, chill3),
            maxTracks = 10
        )

        assertEquals("seed", queue.first())
        assertEquals(setOf("seed", "chill1", "chill2", "chill3", "peak"), queue.toSet())
        val peakIndex = queue.indexOf("peak")
        listOf("chill1", "chill2", "chill3").forEach { id ->
            val index = queue.indexOf(id)
            assertTrue(
                index in 0 until peakIndex,
                "Expected $id before peak, queue=$queue"
            )
        }
    }

    @Test
    fun `artist cooldown separates repeated normalized artists when alternatives exist`() {
        val seed = track(
            id = "seed",
            artist = "Seed Artist",
            bpm = 100f,
            energy = 0.50f,
            brightness = 0.50f,
            punch = 0.50f
        )
        val same1 = track(
            id = "same1",
            artist = "Same Artist",
            bpm = 101f,
            energy = 0.52f,
            brightness = 0.50f,
            punch = 0.50f
        )
        val same2 = track(
            id = "same2",
            artist = "  same   ARTIST ",
            bpm = 102f,
            energy = 0.53f,
            brightness = 0.50f,
            punch = 0.50f
        )
        val other1 = track(
            id = "other1",
            artist = "Other B",
            bpm = 112f,
            energy = 0.58f,
            brightness = 0.54f,
            punch = 0.55f
        )
        val other2 = track(
            id = "other2",
            artist = "Other C",
            bpm = 95f,
            energy = 0.45f,
            brightness = 0.45f,
            punch = 0.42f
        )
        val other3 = track(
            id = "other3",
            artist = "Other D",
            bpm = 107f,
            energy = 0.56f,
            brightness = 0.52f,
            punch = 0.52f
        )

        val queue = VibeQueueEngine.buildSeedQueue(
            seed = seed,
            pool = listOf(same1, same2, other1, other2, other3),
            maxTracks = 10
        )
        assertEquals(6, queue.size)

        val byId = mapOf(
            "seed" to "Seed Artist",
            "same1" to "Same Artist",
            "same2" to "  same   ARTIST ",
            "other1" to "Other B",
            "other2" to "Other C",
            "other3" to "Other D"
        )
        val artists = queue.map { normalizedArtist(byId.getValue(it)) }
        for (i in artists.indices) {
            val limit = minOf(artists.lastIndex, i + 3)
            for (j in i + 1..limit) {
                assertTrue(
                    artists[i] != artists[j],
                    "Artist repeated inside 3-track cooldown at $i/$j, queue=$queue artists=$artists"
                )
            }
        }
    }

    @Test
    fun `all four presets rank matching synthetic tracks above mismatched ones`() {
        val pool = listOf(
            track("late1", bpm = 78f, energy = 0.18f, brightness = 0.20f, punch = 0.20f),
            track("late2", bpm = 84f, energy = 0.24f, brightness = 0.26f, punch = 0.24f),
            track("focus1", bpm = 98f, energy = 0.38f, brightness = 0.40f, punch = 0.14f),
            track("focus2", bpm = 104f, energy = 0.44f, brightness = 0.44f, punch = 0.20f),
            track("groove1", bpm = 102f, energy = 0.60f, brightness = 0.54f, punch = 0.60f),
            track("groove2", bpm = 110f, energy = 0.66f, brightness = 0.58f, punch = 0.66f),
            track("peak1", bpm = 128f, energy = 0.88f, brightness = 0.82f, punch = 0.88f),
            track("peak2", bpm = 138f, energy = 0.92f, brightness = 0.86f, punch = 0.92f)
        )

        val expectedByPreset = mapOf(
            VibePreset.LATE_NIGHT to setOf("late1", "late2"),
            VibePreset.FOCUS to setOf("focus1", "focus2"),
            VibePreset.GROOVE to setOf("groove1", "groove2"),
            VibePreset.PEAK to setOf("peak1", "peak2")
        )

        expectedByPreset.forEach { (preset, matchingIds) ->
            val queue = VibeQueueEngine.buildPresetQueue(preset, pool, maxTracks = pool.size)
            assertEquals(pool.map { it.songId }.toSet(), queue.toSet(), "Preset $preset dropped tracks")
            val lastMatchingIndex = queue.indexOfLast { it in matchingIds }
            val firstMismatchedIndex = queue.indexOfFirst { it !in matchingIds }
            assertTrue(
                lastMatchingIndex in 0 until firstMismatchedIndex,
                "Preset $preset did not rank matching tracks first, queue=$queue"
            )
        }
    }

    @Test
    fun `empty single unanalyzed and blank artist pools never throw`() {
        val seed = track(
            id = "seed",
            artist = "",
            bpm = 0f,
            energy = 0f,
            brightness = -1f,
            punch = -1f,
            analysisVersion = 1
        )

        assertTrue(VibeQueueEngine.buildPresetQueue(VibePreset.LATE_NIGHT, emptyList()).isEmpty())
        assertEquals(listOf("seed"), VibeQueueEngine.buildSeedQueue(seed, emptyList()))
        assertEquals(listOf("seed"), VibeQueueEngine.buildSeedQueue(seed, listOf(seed)))
        assertTrue(VibeQueueEngine.buildSeedQueue(seed, emptyList(), maxTracks = 0).isEmpty())
        assertTrue(VibeQueueEngine.buildPresetQueue(VibePreset.PEAK, emptyList(), maxTracks = 0).isEmpty())

        val single = track("single", artist = "   ", bpm = 120f, energy = 0.7f, brightness = 0.6f, punch = 0.7f)
        assertEquals(listOf("single"), VibeQueueEngine.buildPresetQueue(VibePreset.GROOVE, listOf(single)))

        val unanalyzed = listOf(
            track("legacy1", artist = "", bpm = 0f, energy = 0f, brightness = -1f, punch = -1f, analysisVersion = 1),
            track("legacy2", artist = "  ", bpm = Float.NaN, energy = Float.NaN, brightness = -1f, punch = -1f, analysisVersion = 1)
        )
        val seedFallback = VibeQueueEngine.buildSeedQueue(seed, unanalyzed, maxTracks = 10)
        assertEquals("seed", seedFallback.first())
        assertTrue(seedFallback.size in 1..3)
        assertTrue(seedFallback.all { it in setOf("seed", "legacy1", "legacy2") })

        val presetFallback = VibeQueueEngine.buildPresetQueue(VibePreset.FOCUS, unanalyzed, maxTracks = 10)
        assertEquals(listOf("legacy1", "legacy2"), presetFallback)

        val blankArtists = listOf(
            track("blank1", artist = "", bpm = 110f, energy = 0.6f, brightness = 0.55f, punch = 0.6f),
            track("blank2", artist = "   ", bpm = 112f, energy = 0.62f, brightness = 0.56f, punch = 0.62f)
        )
        val blankQueue = VibeQueueEngine.buildPresetQueue(VibePreset.GROOVE, blankArtists, maxTracks = 10)
        assertEquals(setOf("blank1", "blank2"), blankQueue.toSet())
    }

    @Test
    fun `late night excludes warm bass heavy high energy track once enough chill tracks exist`() {
        val chillTracks = (0 until 12).map { index ->
            track(
                id = "chill$index",
                bpm = 80f + index,
                energy = 0.22f,
                brightness = 0.24f,
                punch = 0.24f
            )
        }
        val hotTrack = track(
            id = "bassHeavyHot",
            bpm = 128f,
            energy = 0.85f,
            brightness = 0.55f,
            punch = 0.82f
        )

        val queue = VibeQueueEngine.buildPresetQueue(
            preset = VibePreset.LATE_NIGHT,
            pool = chillTracks + hotTrack,
            maxTracks = 35
        )

        assertEquals(12, queue.size, "Expected queue to stop after quality minTracks, queue=$queue")
        assertTrue("bassHeavyHot" !in queue, "Hot track should be excluded from LATE_NIGHT, queue=$queue")
        assertEquals(chillTracks.map { it.songId }.toSet(), queue.toSet())
    }

    @Test
    fun `dark mellow seed keeps mellow matches ahead of bright pop and stops before mismatched padding`() {
        val seed = track(
            id = "seed",
            artist = "Seed Artist",
            bpm = 88f,
            energy = 0.26f,
            brightness = 0.18f,
            punch = 0.42f
        )
        val mellowTracks = (0 until 11).map { index ->
            track(
                id = "mellow$index",
                bpm = 88f + index,
                energy = 0.26f + index * 0.002f,
                brightness = 0.18f + index * 0.002f,
                punch = 0.42f + index * 0.002f
            )
        }
        val brightPopTracks = (0 until 3).map { index ->
            track(
                id = "pop$index",
                bpm = 126f + index,
                energy = 0.82f,
                brightness = 0.74f,
                punch = 0.84f
            )
        }

        val queue = VibeQueueEngine.buildSeedQueue(
            seed = seed,
            pool = mellowTracks + brightPopTracks,
            maxTracks = 35
        )

        assertEquals("seed", queue.first())
        assertEquals(12, queue.size, "Expected seed plus 11 mellow tracks without mismatched padding, queue=$queue")
        assertEquals(setOf("seed") + mellowTracks.map { it.songId }.toSet(), queue.toSet())

        assertTrue(brightPopTracks.none { it.songId in queue }, "Bright pop tracks should not pad dark seed queue, queue=$queue")
        val lastMellowIndex = queue.indexOfLast { it.startsWith("mellow") }
        assertTrue(lastMellowIndex < queue.size, "Mellow tracks should rank ahead of pop tracks, queue=$queue")
    }

    @Test
    fun `selection seed and excluded first song rotate preset opener`() {
        val pool = (0 until 6).map { index ->
            track(
                id = "v$index",
                bpm = 104f,
                energy = 0.62f,
                brightness = 0.55f,
                punch = 0.62f
            )
        }

        val deterministic = VibeQueueEngine.buildPresetQueue(
            preset = VibePreset.GROOVE,
            pool = pool,
            maxTracks = 10
        )
        assertEquals(6, deterministic.size)
        val defaultOpener = deterministic.first()

        val rotatedOpeners = (1L..40L).map { seed ->
            VibeQueueEngine.buildPresetQueue(
                preset = VibePreset.GROOVE,
                pool = pool,
                maxTracks = 10,
                selectionSeed = seed
            ).first()
        }.toSet()
        assertTrue(
            rotatedOpeners.size > 1 || rotatedOpeners.first() != defaultOpener,
            "Expected selectionSeed to rotate opening track, openers=$rotatedOpeners default=$defaultOpener"
        )

        val excludedQueue = VibeQueueEngine.buildPresetQueue(
            preset = VibePreset.GROOVE,
            pool = pool,
            maxTracks = 10,
            selectionSeed = 1L,
            excludeFirstSongId = defaultOpener
        )
        assertEquals(6, excludedQueue.size)
        assertTrue(
            excludedQueue.first() != defaultOpener,
            "Expected excludeFirstSongId to avoid $defaultOpener, queue=$excludedQueue"
        )
    }

    @Test
    fun `duplicate canonical titles with different song ids never appear together`() {
        val cornfieldA = track(
            id = "cornA",
            title = "Cornfield Chase",
            bpm = 100f,
            energy = 0.55f,
            brightness = 0.50f,
            punch = 0.55f
        )
        val cornfieldB = track(
            id = "cornB",
            title = "02. y2mate.com - Cornfield Chase (Official Audio).mp3",
            bpm = 100f,
            energy = 0.55f,
            brightness = 0.50f,
            punch = 0.55f
        )
        val saaiyaanOfficial = track(
            id = "saaiOfficial",
            title = "Saaiyaan (Official Video)",
            bpm = 100f,
            energy = 0.58f,
            brightness = 0.52f,
            punch = 0.58f
        )
        val saaiyaanPlain = track(
            id = "saaiPlain",
            title = "Saaiyaan",
            bpm = 100f,
            energy = 0.58f,
            brightness = 0.52f,
            punch = 0.58f
        )
        val fillers = (0 until 6).map { index ->
            track(
                id = "filler$index",
                title = "Filler Track $index",
                bpm = 100f,
                energy = 0.52f,
                brightness = 0.50f,
                punch = 0.52f
            )
        }
        val pool = listOf(cornfieldA, cornfieldB, saaiyaanOfficial, saaiyaanPlain) + fillers

        val presetQueue = VibeQueueEngine.buildPresetQueue(
            preset = VibePreset.GROOVE,
            pool = pool,
            maxTracks = 35
        )
        assertTrue(
            presetQueue.count { it == "cornA" || it == "cornB" } <= 1,
            "Duplicate Cornfield Chase copies both appeared: $presetQueue"
        )
        assertTrue(
            presetQueue.count { it == "saaiOfficial" || it == "saaiPlain" } <= 1,
            "Duplicate Saaiyaan copies both appeared: $presetQueue"
        )

        val seedQueue = VibeQueueEngine.buildSeedQueue(
            seed = saaiyaanPlain,
            pool = pool,
            maxTracks = 35
        )
        assertEquals("saaiPlain", seedQueue.first())
        assertTrue(
            "saaiOfficial" !in seedQueue,
            "Seed title duplicate should be dropped from seed queue: $seedQueue"
        )
        assertTrue(
            seedQueue.count { it == "cornA" || it == "cornB" } <= 1,
            "Duplicate Cornfield Chase copies both appeared in seed queue: $seedQueue"
        )

        val otherSeedQueue = VibeQueueEngine.buildSeedQueue(
            seed = cornfieldB,
            pool = pool,
            maxTracks = 35
        )
        assertEquals("cornB", otherSeedQueue.first())
        assertTrue(
            "cornA" !in otherSeedQueue,
            "Seed id must win over duplicate title in seed queue: $otherSeedQueue"
        )
        assertTrue(
            otherSeedQueue.count { it == "saaiOfficial" || it == "saaiPlain" } <= 1,
            "Duplicate Saaiyaan copies both appeared in seed queue: $otherSeedQueue"
        )
    }

    @Test
    fun `deduplication prefers analyzed and cleaner title over messy duplicate`() {
        val messy = track(
            id = "saaiMessy",
            title = "02. y2mate.com - Saaiyaan (Full Video Song) (320 kbps).mp3",
            bpm = 0f,
            energy = 0f,
            brightness = -1f,
            punch = -1f,
            analysisVersion = 1
        )
        val clean = track(
            id = "saaiClean",
            title = "Saaiyaan",
            bpm = 104f,
            energy = 0.60f,
            brightness = 0.55f,
            punch = 0.60f
        )
        val fillers = (0 until 4).map { index ->
            track(
                id = "fill$index",
                title = "Groove Track $index",
                bpm = 104f,
                energy = 0.58f,
                brightness = 0.54f,
                punch = 0.58f
            )
        }
        val pool = listOf(messy, clean) + fillers

        val queue = VibeQueueEngine.buildPresetQueue(
            preset = VibePreset.GROOVE,
            pool = pool,
            maxTracks = 20
        )
        assertTrue("saaiClean" in queue, "Expected analyzed clean duplicate to be kept: $queue")
        assertTrue("saaiMessy" !in queue, "Expected unanalyzed messy duplicate to be dropped: $queue")
    }

    @Test
    fun `library-relative percentile normalization separates clustered raw features`() {
        val pool = (0 until 30).map { i ->
            val frac = i / 29f
            track(
                id = "t$i",
                title = "Track $i",
                bpm = 84f + 50f * frac,
                energy = 0.62f + 0.20f * frac,
                brightness = 0.42f + 0.24f * frac,
                punch = 0.40f + 0.28f * frac
            )
        }

        val lateNight = VibeQueueEngine.buildPresetQueue(
            preset = VibePreset.LATE_NIGHT,
            pool = pool,
            maxTracks = 12
        )
        val peak = VibeQueueEngine.buildPresetQueue(
            preset = VibePreset.PEAK,
            pool = pool,
            maxTracks = 12
        )

        assertEquals(12, lateNight.size)
        assertEquals(12, peak.size)
        assertTrue(
            lateNight.intersect(peak.toSet()).isEmpty(),
            "Expected Late Night and Peak queues to be disjoint: late=$lateNight peak=$peak"
        )
        assertTrue(
            lateNight.all { it.removePrefix("t").toInt() < 15 },
            "Expected Late Night to pick lower half of clustered library: $lateNight"
        )
        assertTrue(
            peak.all { it.removePrefix("t").toInt() >= 15 },
            "Expected Peak to pick upper half of clustered library: $peak"
        )
    }

    @Test
    fun `semantic profiles exclude non-music clips and keep stadium rock out of Late Night`() {
        val stadiumRock = TrackVibeCandidate(
            songId = "rock",
            artist = "Queen",
            title = "We Will Rock You",
            bpm = 81f,
            camelotKey = key8A,
            energy = 0.34f,
            brightness = 0.28f,
            punch = 0.34f,
            hasSemantic = true,
            language = "English",
            genre = "Arena Rock",
            moodTags = listOf("anthemic", "energetic"),
            isMusicTrack = true,
            lateNightScore = 0.08f,
            focusScore = 0.10f,
            grooveScore = 0.45f,
            peakScore = 0.88f
        )
        val rawClip = TrackVibeCandidate(
            songId = "clip",
            artist = "<unknown>",
            title = "BTRecv03",
            bpm = 82f,
            camelotKey = key8A,
            energy = 0.25f,
            brightness = 0.25f,
            punch = 0.25f,
            hasSemantic = true,
            isMusicTrack = false,
            lateNightScore = 0.90f,
            focusScore = 0.90f
        )
        val chillTracks = (0 until 12).map { i ->
            TrackVibeCandidate(
                songId = "chill$i",
                artist = "Chill Artist $i",
                title = "Chill Song $i",
                bpm = 82f + (i % 5),
                camelotKey = key8A,
                energy = 0.30f,
                brightness = 0.30f,
                punch = 0.28f,
                hasSemantic = true,
                language = "Urdu",
                genre = "Indie Acoustic",
                moodTags = listOf("chill", "melancholic", "late-night"),
                isMusicTrack = true,
                lateNightScore = 0.88f,
                focusScore = 0.65f,
                grooveScore = 0.30f,
                peakScore = 0.12f
            )
        }

        val queue = VibeQueueEngine.buildPresetQueue(
            preset = VibePreset.LATE_NIGHT,
            pool = listOf(stadiumRock, rawClip) + chillTracks,
            maxTracks = 20
        )

        assertTrue("rock" !in queue, "Arena rock should stay out of Late Night: $queue")
        assertTrue("clip" !in queue, "Non-music clip should be filtered out: $queue")
        assertEquals(12, queue.size)
    }

    @Test
    fun `semantic seed matching keeps Hindi-Urdu melancholic tracks together over dance pop`() {
        val seed = TrackVibeCandidate(
            songId = "balli",
            artist = "Talha Anjum",
            title = "Balli Aur Mein",
            bpm = 96f,
            camelotKey = key8A,
            energy = 0.52f,
            brightness = 0.45f,
            punch = 0.48f,
            hasSemantic = true,
            language = "Urdu",
            genre = "Desi Hip-Hop",
            subgenre = "Melodic Sad Rap",
            moodTags = listOf("melancholic", "introspective", "late-night", "soulful"),
            isMusicTrack = true,
            lateNightScore = 0.86f,
            focusScore = 0.52f,
            grooveScore = 0.42f,
            peakScore = 0.18f
        )
        val indieMatches = (0 until 12).map { i ->
            TrackVibeCandidate(
                songId = "indie$i",
                artist = "Indie Artist $i",
                title = "Chor Style $i",
                bpm = 94f + (i % 4),
                camelotKey = key8A,
                energy = 0.48f,
                brightness = 0.42f,
                punch = 0.44f,
                hasSemantic = true,
                language = "Hindi",
                genre = "Indie Pop",
                subgenre = "Acoustic Sad",
                moodTags = listOf("melancholic", "late-night", "acoustic"),
                isMusicTrack = true,
                lateNightScore = 0.84f,
                focusScore = 0.56f,
                grooveScore = 0.38f,
                peakScore = 0.16f
            )
        }
        val dancePop = (0 until 8).map { i ->
            TrackVibeCandidate(
                songId = "dance$i",
                artist = "Pop Artist $i",
                title = "Jehda Nasha Style $i",
                bpm = 102f,
                camelotKey = key8A,
                energy = 0.58f,
                brightness = 0.52f,
                punch = 0.54f,
                hasSemantic = true,
                language = "Punjabi",
                genre = "Dance Pop",
                subgenre = "Club",
                moodTags = listOf("upbeat", "energetic", "groovy"),
                isMusicTrack = true,
                lateNightScore = 0.20f,
                focusScore = 0.15f,
                grooveScore = 0.80f,
                peakScore = 0.88f
            )
        }

        val queue = VibeQueueEngine.buildSeedQueue(
            seed = seed,
            pool = listOf(seed) + indieMatches + dancePop,
            maxTracks = 20
        )

        assertEquals("balli", queue.first())
        assertTrue(
            queue.any { it.startsWith("indie") },
            "Expected Hindi melancholic indie tracks to match Urdu seed: $queue"
        )
        assertTrue(
            queue.none { it.startsWith("dance") },
            "Expected upbeat dance pop tracks to be excluded: $queue"
        )
    }

    @Test
    fun `focus preset prefers lo-fi study tracks over emotional late-night ballads`() {
        val studyTracks = (0 until 14).map { i ->
            TrackVibeCandidate(
                songId = "study$i",
                artist = "Study Artist $i",
                title = "Lo-Fi Study $i",
                bpm = 96f + (i % 5),
                camelotKey = key8A,
                energy = 0.38f,
                brightness = 0.42f,
                punch = 0.20f,
                hasSemantic = true,
                language = "Instrumental",
                genre = "Lo-Fi",
                moodTags = listOf("lo-fi", "atmospheric", "chill"),
                isMusicTrack = true,
                lateNightScore = 0.72f,
                focusScore = 0.88f,
                grooveScore = 0.28f,
                peakScore = 0.08f
            )
        }
        val sadBallads = (0 until 14).map { i ->
            TrackVibeCandidate(
                songId = "ballad$i",
                artist = "Ballad Artist $i",
                title = "Sad Ghazal $i",
                bpm = 86f,
                camelotKey = key8A,
                energy = 0.34f,
                brightness = 0.36f,
                punch = 0.24f,
                hasSemantic = true,
                language = "Urdu",
                genre = "Ghazal",
                moodTags = listOf("melancholic", "nostalgic", "late-night"),
                isMusicTrack = true,
                lateNightScore = 0.92f,
                focusScore = 0.56f,
                grooveScore = 0.18f,
                peakScore = 0.05f
            )
        }

        val focusQueue = VibeQueueEngine.buildPresetQueue(
            preset = VibePreset.FOCUS,
            pool = studyTracks + sadBallads,
            maxTracks = 35
        )

        assertTrue(focusQueue.all { it.startsWith("study") }, "Focus should not pad with late-night ballads: $focusQueue")
    }

    @Test
    fun `adaptUpcomingQueueAfterSkip keeps next track locked and pushes skipped vibe back`() {
        val skipped = TrackVibeCandidate(
            songId = "skip1",
            artist = "Party Artist",
            title = "Loud Track",
            bpm = 128f,
            energy = 0.85f,
            brightness = 0.80f,
            punch = 0.85f,
            hasSemantic = true,
            language = "Punjabi",
            genre = "Dance Pop",
            moodTags = listOf("upbeat", "energetic"),
            lateNightScore = 0.12f,
            focusScore = 0.10f,
            grooveScore = 0.78f,
            peakScore = 0.90f
        )
        val lockedNext = TrackVibeCandidate(
            songId = "nowPlaying",
            artist = "Bridge Artist",
            title = "Bridge Track",
            bpm = 104f,
            energy = 0.55f,
            hasSemantic = true,
            language = "Urdu",
            genre = "Indie Pop",
            moodTags = listOf("chill", "groovy"),
            lateNightScore = 0.50f,
            focusScore = 0.50f,
            grooveScore = 0.65f,
            peakScore = 0.40f
        )
        val sameVibeAsSkipped = TrackVibeCandidate(
            songId = "clone1",
            artist = "Party Artist",
            title = "Another Loud Track",
            bpm = 130f,
            energy = 0.86f,
            brightness = 0.82f,
            punch = 0.86f,
            hasSemantic = true,
            language = "Punjabi",
            genre = "Dance Pop",
            moodTags = listOf("upbeat", "energetic"),
            lateNightScore = 0.10f,
            focusScore = 0.10f,
            grooveScore = 0.80f,
            peakScore = 0.92f
        )
        val freshChill = TrackVibeCandidate(
            songId = "fresh1",
            artist = "Indie Acoustic",
            title = "Warm Track",
            bpm = 92f,
            energy = 0.36f,
            brightness = 0.34f,
            punch = 0.30f,
            hasSemantic = true,
            language = "Urdu",
            genre = "Indie Acoustic",
            moodTags = listOf("melancholic", "chill", "late-night"),
            lateNightScore = 0.86f,
            focusScore = 0.60f,
            grooveScore = 0.32f,
            peakScore = 0.12f
        )

        val adapted = VibeQueueEngine.adaptUpcomingQueueAfterSkip(
            skippedTrack = skipped,
            upcoming = listOf(lockedNext, sameVibeAsSkipped, freshChill)
        )

        assertEquals(listOf("nowPlaying", "fresh1", "clone1"), adapted)
    }
}

package com.lostf1sh.pixelplayeross.dj.domain

import kotlin.math.abs
import kotlin.random.Random

/**
 * Lightweight mood candidate consumed by [VibeQueueEngine]. Pure Kotlin, no Android imports.
 */
data class TrackVibeCandidate(
    val songId: String,
    val artist: String = "",
    val title: String = "",
    val bpm: Float = 0f,
    val camelotKey: CamelotKey? = null,
    val energy: Float = 0f,
    val brightness: Float = 0f,
    val punch: Float = 0f,
    val analysisVersion: Int = DJ_ANALYSIS_VERSION,
    val durationMs: Long = 0L,
    val hasSemantic: Boolean = false,
    val language: String = "",
    val genre: String = "",
    val subgenre: String = "",
    val moodTags: List<String> = emptyList(),
    val isMusicTrack: Boolean = true,
    val lateNightScore: Float = 0.5f,
    val focusScore: Float = 0.5f,
    val grooveScore: Float = 0.5f,
    val peakScore: Float = 0.5f
) {
    fun scoreFor(preset: VibePreset): Float = when (preset) {
        VibePreset.LATE_NIGHT -> lateNightScore
        VibePreset.FOCUS -> focusScore
        VibePreset.GROOVE -> grooveScore
        VibePreset.PEAK -> peakScore
    }.let { if (it.isFinite()) it.coerceIn(0f, 1f) else 0.5f }
}

/** Converts an analyzed audio profile into a vibe candidate for Pass 2B queue building. */
fun TrackAudioProfile.toVibeCandidate(
    artist: String = this.artist,
    title: String = this.title,
    semantic: TrackSemanticProfile? = null
): TrackVibeCandidate = TrackVibeCandidate(
    songId = songId,
    artist = semantic?.cleanArtist?.takeIf { it.isNotBlank() } ?: artist,
    title = semantic?.cleanTitle?.takeIf { it.isNotBlank() } ?: title,
    bpm = bpm,
    camelotKey = camelotKey,
    energy = energy,
    brightness = brightness,
    punch = punch,
    analysisVersion = analysisVersion,
    durationMs = durationMs,
    hasSemantic = semantic != null,
    language = semantic?.language.orEmpty(),
    genre = semantic?.genre.orEmpty(),
    subgenre = semantic?.subgenre.orEmpty(),
    moodTags = semantic?.moodTags.orEmpty(),
    isMusicTrack = semantic?.isMusicTrack ?: true,
    lateNightScore = semantic?.lateNightScore ?: 0.5f,
    focusScore = semantic?.focusScore ?: 0.5f,
    grooveScore = semantic?.grooveScore ?: 0.5f,
    peakScore = semantic?.peakScore ?: 0.5f
)

/**
 * Target vibe envelopes. Each preset biases energy, brightness (warmth), punch and BPM.
 */
enum class VibePreset(
    val targetEnergy: Float,
    val targetBrightness: Float,
    val targetPunch: Float,
    val targetBpm: Float,
    val bpmTolerance: Float
) {
    /** Low energy, warm/dark, soft transients, slow tempo. */
    LATE_NIGHT(
        targetEnergy = 0.26f,
        targetBrightness = 0.28f,
        targetPunch = 0.28f,
        targetBpm = 82f,
        bpmTolerance = 28f
    ),

    /** Steady low-to-mid energy, smooth texture, low punch, moderate tempo. */
    FOCUS(
        targetEnergy = 0.40f,
        targetBrightness = 0.42f,
        targetPunch = 0.18f,
        targetBpm = 100f,
        bpmTolerance = 30f
    ),

    /** Mid energy, balanced warmth/rhythm, punchy groove in the ~90-120 BPM sweet spot. */
    GROOVE(
        targetEnergy = 0.62f,
        targetBrightness = 0.55f,
        targetPunch = 0.62f,
        targetBpm = 105f,
        bpmTolerance = 20f
    ),

    /** High energy, bright, heavy punch, upbeat tempo. */
    PEAK(
        targetEnergy = 0.88f,
        targetBrightness = 0.80f,
        targetPunch = 0.88f,
        targetBpm = 132f,
        bpmTolerance = 26f
    )
}

/**
 * Offline vibe-aware queue builder. Keeps chill seeds chill, separates texture clusters,
 * enforces an artist cooldown, and orders the chosen tracks with gentle transitions.
 */
object VibeQueueEngine {

    private const val COOLDOWN_WINDOW = 3
    private const val MIN_TRACKS = 12
    private const val PRESET_COST_CUTOFF = 0.42f
    private const val SEED_COST_CUTOFF = 0.35f
    private const val SEED_BPM_TOLERANCE = 16f
    private const val TRANSITION_BPM_TOLERANCE = 14f
    private const val OPENER_CANDIDATE_LIMIT = 10
    private const val ORDER_JITTER_RANGE = 0.03f

    private const val SMOOTH_TRANSITION_WEIGHT = 0.62f
    private const val VIBE_BIAS_WEIGHT = 0.38f

    private const val NULL_KEY_COST = 0.30f
    private const val CANONICAL_TITLE_MIN_LENGTH = 4

    /**
     * Builds a mood-matched queue anchored on [seed]. The seed is always first.
     * Unanalyzed tracks are skipped when analyzed alternatives exist; otherwise the pool order
     * is used as a safe fallback.
     */
    fun buildSeedQueue(
        seed: TrackVibeCandidate,
        pool: List<TrackVibeCandidate>,
        maxTracks: Int = 35
    ): List<String> {
        if (maxTracks <= 0 || seed.songId.isBlank()) return emptyList()

        val seedTitleKey = canonicalTitleKey(seed.title)
            ?.takeIf { it.length >= CANONICAL_TITLE_MIN_LENGTH }
        val others = deduplicateByCanonicalTitle(
            candidates = excludeNonMusic(
                pool.asSequence()
                    .filter { it.songId.isNotBlank() && it.songId != seed.songId }
                    .distinctBy { it.songId }
                    .toList()
            ),
            seedTitleKey = seedTitleKey
        )
        val analyzed = others.filter { it.isAnalyzed() }

        if (analyzed.isEmpty()) {
            val fallback = ArrayList<String>(maxTracks)
            fallback.add(seed.songId)
            for (candidate in others) {
                if (fallback.size >= maxTracks) break
                fallback.add(candidate.songId)
            }
            return fallback
        }

        val musicAnalyzed = analyzed.filter { !it.hasSemantic || it.isMusicTrack }
        val activePool = if (musicAnalyzed.size >= 6) musicAnalyzed else analyzed
        val normalizer = FeatureNormalizer(if (seed.isAnalyzed()) activePool + seed else activePool)
        val selected = selectForSeed(seed, activePool, maxTracks - 1, normalizer)
        val ordered = orderSmoothly(seed, selected, normalizer) { candidate ->
            seedCost(seed, candidate, normalizer)
        }
        return ordered.take(maxTracks).map { it.songId }
    }

    /**
     * Builds a queue that best matches [preset]'s target envelope, with the same artist
     * cooldown and smooth ordering guarantees.
     */
    fun buildPresetQueue(
        preset: VibePreset,
        pool: List<TrackVibeCandidate>,
        maxTracks: Int = 35,
        selectionSeed: Long = 0L,
        excludeFirstSongId: String? = null
    ): List<String> {
        if (maxTracks <= 0) return emptyList()

        val distinct = deduplicateByCanonicalTitle(
            candidates = excludeNonMusic(
                pool.asSequence()
                    .filter { it.songId.isNotBlank() }
                    .distinctBy { it.songId }
                    .toList()
            ),
            seedTitleKey = null
        )
        if (distinct.isEmpty()) return emptyList()

        val analyzed = distinct.filter { it.isAnalyzed() }
        if (analyzed.isEmpty()) {
            return distinct.take(maxTracks).map { it.songId }
        }

        val musicAnalyzed = analyzed.filter { !it.hasSemantic || it.isMusicTrack }
        val activePool = if (musicAnalyzed.size >= 6) musicAnalyzed else analyzed
        val normalizer = FeatureNormalizer(activePool)
        val selected = selectForPreset(preset, activePool, maxTracks, normalizer)
        if (selected.isEmpty()) return emptyList()
        val ordered = if (selectionSeed == 0L) {
            orderSmoothly(selected.first(), selected.drop(1), normalizer) { candidate ->
                presetCost(preset, candidate, normalizer)
            }
        } else {
            val random = Random(selectionSeed)
            val topCandidates = selected
                .sortedWith(
                    compareBy<TrackVibeCandidate> { presetCost(preset, it, normalizer) }
                        .thenBy { it.songId }
                )
                .take(minOf(OPENER_CANDIDATE_LIMIT, selected.size))
            val withoutExcluded = topCandidates.filter { it.songId != excludeFirstSongId }
            val openerPool = if (withoutExcluded.isNotEmpty()) withoutExcluded else topCandidates
            val opener = openerPool[random.nextInt(openerPool.size)]
            val rest = selected.filter { it.songId != opener.songId }
            orderSmoothly(opener, rest, normalizer, selectionSeed) { candidate ->
                presetCost(preset, candidate, normalizer)
            }
        }
        return ordered.take(maxTracks).map { it.songId }
    }

    /**
     * Canonicalizes a title for duplicate detection: lowercases, strips track-number and
     * download-site prefixes, file extensions and common bracketed suffixes, then keeps only
     * alphanumeric characters.
     */
    fun canonicalTitleKey(title: String): String? {
        var value = title.trim().lowercase()
        if (value.isEmpty()) return null
        var previous: String
        do {
            previous = value
            value = value.replace(TRACK_NUMBER_PREFIX_REGEX, "")
            value = value.replace(JUNK_PREFIX_REGEX, "")
            value = value.replace(FILE_EXTENSION_REGEX, "")
            value = value.replace(BRACKET_SUFFIX_REGEX, " ")
            value = value.trim()
        } while (value != previous)
        val collapsed = value.replace(NON_ALPHANUMERIC_REGEX, "")
        return collapsed.ifEmpty { null }
    }

    private fun deduplicateByCanonicalTitle(
        candidates: List<TrackVibeCandidate>,
        seedTitleKey: String?
    ): List<TrackVibeCandidate> {
        val bestByKey = HashMap<String, TrackVibeCandidate>()
        for (candidate in candidates) {
            val key = canonicalTitleKey(candidate.title)
                ?.takeIf { it.length >= CANONICAL_TITLE_MIN_LENGTH }
                ?: continue
            if (key == seedTitleKey) continue
            val current = bestByKey[key]
            if (current == null || isBetterDuplicate(candidate, current)) {
                bestByKey[key] = candidate
            }
        }
        val emittedKeys = HashSet<String>()
        val result = ArrayList<TrackVibeCandidate>(candidates.size)
        for (candidate in candidates) {
            val key = canonicalTitleKey(candidate.title)
                ?.takeIf { it.length >= CANONICAL_TITLE_MIN_LENGTH }
            if (key == null) {
                result.add(candidate)
            } else if (key != seedTitleKey && emittedKeys.add(key)) {
                result.add(bestByKey.getValue(key))
            }
        }
        return result
    }

    private fun isBetterDuplicate(
        candidate: TrackVibeCandidate,
        incumbent: TrackVibeCandidate
    ): Boolean {
        val candidateAnalyzed = candidate.isAnalyzed()
        val incumbentAnalyzed = incumbent.isAnalyzed()
        if (candidateAnalyzed != incumbentAnalyzed) return candidateAnalyzed
        if (candidate.analysisVersion != incumbent.analysisVersion) {
            return candidate.analysisVersion > incumbent.analysisVersion
        }
        val candidateLen = candidate.title.trim().length
        val incumbentLen = incumbent.title.trim().length
        if (candidateLen != incumbentLen) return candidateLen < incumbentLen
        return false
    }

    private fun selectForSeed(
        seed: TrackVibeCandidate,
        candidates: List<TrackVibeCandidate>,
        count: Int,
        normalizer: FeatureNormalizer
    ): List<TrackVibeCandidate> {
        if (count <= 0) return emptyList()
        val remaining = candidates.toMutableList()
        val selected = ArrayList<TrackVibeCandidate>(minOf(count, candidates.size))
        val history = mutableListOf(seed)

        while (selected.size < count && remaining.isNotEmpty()) {
            val eligible = eligibleWithCooldown(remaining, recentArtists(history))
            val best = eligible.minWithOrNull(
                compareBy<TrackVibeCandidate> { seedCost(seed, it, normalizer) }
                    .thenBy { it.songId }
            ) ?: break
            if (selected.size + 1 >= MIN_TRACKS &&
                seedCost(seed, best, normalizer) > SEED_COST_CUTOFF
            ) {
                break
            }
            selected.add(best)
            remaining.remove(best)
            history.add(best)
            if (history.size > COOLDOWN_WINDOW) history.removeAt(0)
        }
        return selected
    }

    private fun selectForPreset(
        preset: VibePreset,
        candidates: List<TrackVibeCandidate>,
        count: Int,
        normalizer: FeatureNormalizer
    ): List<TrackVibeCandidate> {
        val remaining = candidates.toMutableList()
        val selected = ArrayList<TrackVibeCandidate>(minOf(count, candidates.size))
        val history = mutableListOf<TrackVibeCandidate>()

        while (selected.size < count && remaining.isNotEmpty()) {
            val eligible = eligibleWithCooldown(remaining, recentArtists(history))
            val best = eligible.minWithOrNull(
                compareBy<TrackVibeCandidate> { presetCost(preset, it, normalizer) }
                    .thenBy { it.songId }
            ) ?: break
            if (selected.size >= MIN_TRACKS &&
                presetCost(preset, best, normalizer) > PRESET_COST_CUTOFF
            ) {
                break
            }
            selected.add(best)
            remaining.remove(best)
            history.add(best)
            if (history.size > COOLDOWN_WINDOW) history.removeAt(0)
        }
        return selected
    }

    /**
     * Greedy transition ordering that keeps [first] pinned and blends smoothness with the
     * caller's vibe bias. The artist cooldown is enforced whenever a non-colliding alternative
     * still exists.
     */
    private fun orderSmoothly(
        first: TrackVibeCandidate,
        rest: List<TrackVibeCandidate>,
        normalizer: FeatureNormalizer,
        selectionSeed: Long = 0L,
        bias: (TrackVibeCandidate) -> Float
    ): List<TrackVibeCandidate> {
        val ordered = ArrayList<TrackVibeCandidate>(rest.size + 1)
        val history = ArrayList<TrackVibeCandidate>(rest.size + 1)
        ordered.add(first)
        history.add(first)
        val remaining = rest.toMutableList()
        val jitterBySongId: Map<String, Float> = if (selectionSeed == 0L) {
            emptyMap()
        } else {
            val jitterRandom = Random(selectionSeed xor ORDER_JITTER_SEED_SALT)
            rest.associate { candidate ->
                candidate.songId to (jitterRandom.nextFloat() * 2f - 1f) * ORDER_JITTER_RANGE
            }
        }

        while (remaining.isNotEmpty()) {
            val eligible = eligibleWithCooldown(remaining, recentArtists(history))
            val last = ordered.last()
            val next = eligible.minWithOrNull(
                compareBy<TrackVibeCandidate> { candidate ->
                    SMOOTH_TRANSITION_WEIGHT * transitionCost(last, candidate, normalizer) +
                        VIBE_BIAS_WEIGHT * bias(candidate) +
                        (jitterBySongId[candidate.songId] ?: 0f)
                }.thenBy { it.songId }
            ) ?: eligible.first()
            ordered.add(next)
            history.add(next)
            if (history.size > COOLDOWN_WINDOW) history.removeAt(0)
            remaining.remove(next)
        }
        return ordered
    }

    private fun recentArtists(history: List<TrackVibeCandidate>): Set<String> {
        val recent = history.takeLast(COOLDOWN_WINDOW)
        if (recent.isEmpty()) return emptySet()
        val artists = HashSet<String>(recent.size)
        for (track in recent) {
            normalizedArtist(track.artist)?.let { artists.add(it) }
        }
        return artists
    }

    private fun eligibleWithCooldown(
        remaining: List<TrackVibeCandidate>,
        recentArtists: Set<String>
    ): List<TrackVibeCandidate> {
        if (recentArtists.isEmpty()) return remaining
        val nonColliding = remaining.filter { candidate ->
            val artist = normalizedArtist(candidate.artist)
            artist == null || artist !in recentArtists
        }
        return nonColliding.ifEmpty { remaining }
    }

    private fun excludeNonMusic(candidates: List<TrackVibeCandidate>): List<TrackVibeCandidate> {
        val music = candidates.filterNot { it.hasSemantic && !it.isMusicTrack }
        return music.ifEmpty { candidates }
    }

    private fun normalizedArtist(raw: String): String? {
        val cleaned = raw.trim().lowercase().replace(WHITESPACE_REGEX, " ")
        if (cleaned.isEmpty()) return null
        if (cleaned == "<unknown>" || cleaned == "unknown" || cleaned == "unknown artist") {
            return null
        }
        return cleaned
    }

    /** Penalizes a single-dimension mismatch so matches elsewhere cannot mask it. */
    fun outlierPenalty(delta: Float, threshold: Float = 0.22f): Float {
        if (!delta.isFinite() || delta <= threshold) return 0f
        val scaled = (delta - threshold) * 2.2f
        return scaled * scaled
    }

    /** Lower cost = closer match. Blends semantic profile (when cached) with DSP physics. */
    private fun seedCost(
        seed: TrackVibeCandidate,
        candidate: TrackVibeCandidate,
        normalizer: FeatureNormalizer
    ): Float {
        val energyDist = abs(normalizer.energy(seed) - normalizer.energy(candidate))
        val brightnessDist = abs(normalizer.brightness(seed) - normalizer.brightness(candidate))
        val punchDist = abs(normalizer.punch(seed) - normalizer.punch(candidate))
        val keyCost = harmonicCost(seed.camelotKey, candidate.camelotKey)
        val allowHalfDoubleTime =
            energyDist <= 0.20f && brightnessDist <= 0.22f && punchDist <= 0.22f
        val tempoCost = CamelotWheel.normalizedBpmCost(
            fromBpm = seed.bpm,
            toBpm = candidate.bpm,
            maxBpmDelta = SEED_BPM_TOLERANCE,
            allowHalfDoubleTime = allowHalfDoubleTime
        )
        val dspCost = 0.30f * energyDist +
            outlierPenalty(energyDist) +
            0.20f * brightnessDist +
            outlierPenalty(brightnessDist) +
            0.18f * punchDist +
            outlierPenalty(punchDist) +
            0.14f * keyCost +
            0.18f * tempoCost
        if (!(seed.hasSemantic && candidate.hasSemantic)) return dspCost
        val semDist = semanticTrackDistance(seed, candidate)
        return 0.55f * semDist +
            outlierPenalty(semDist, threshold = 0.38f) +
            0.45f * dspCost
    }

    /** Lower cost = closer match to the preset's target envelope + semantic affinity. */
    private fun presetCost(
        preset: VibePreset,
        candidate: TrackVibeCandidate,
        normalizer: FeatureNormalizer
    ): Float {
        val energy = normalizer.energy(candidate)
        val brightness = normalizer.brightness(candidate)
        val punch = normalizer.punch(candidate)
        val energyDist = abs(energy - preset.targetEnergy)
        val brightnessDist = abs(brightness - preset.targetBrightness)
        val punchDist = abs(punch - preset.targetPunch)
        val bpm = sanitizeBpm(candidate.bpm)
        val tempoCost = if (bpm <= 0f) {
            1f
        } else {
            (abs(bpm - preset.targetBpm) / preset.bpmTolerance.coerceAtLeast(1f))
                .coerceIn(0f, 2f)
        }
        val boundaryPenalty = when (preset) {
            VibePreset.LATE_NIGHT -> {
                steepBoundaryPenalty(energy - 0.48f) +
                    steepBoundaryPenalty(punch - 0.45f) +
                    if (bpm > 0f) {
                        steepBoundaryPenalty((bpm - 112f) / preset.bpmTolerance.coerceAtLeast(1f))
                    } else {
                        0f
                    }
            }
            VibePreset.FOCUS -> {
                steepBoundaryPenalty(punch - 0.38f) +
                    steepBoundaryPenalty(energy - 0.62f)
            }
            VibePreset.PEAK -> {
                steepBoundaryPenalty(0.58f - energy) +
                    steepBoundaryPenalty(0.52f - punch)
            }
            VibePreset.GROOVE -> {
                gentleBoundaryPenalty(0.35f - energy) +
                    gentleBoundaryPenalty(0.25f - punch)
            }
        }
        val dspCost = 0.32f * energyDist +
            0.22f * brightnessDist +
            0.24f * punchDist +
            0.22f * tempoCost +
            boundaryPenalty
        if (!candidate.hasSemantic) return dspCost
        val affinity = candidate.scoreFor(preset)
        val semanticDist = 1f - affinity
        val semanticPenalty = steepBoundaryPenalty(0.46f - affinity)
        val contrastAdjustment = when (preset) {
            VibePreset.FOCUS -> {
                val balladBleed = (candidate.lateNightScore - candidate.focusScore - 0.08f)
                    .coerceAtLeast(0f)
                val studyBonus = if (hasFocusSignatureTag(candidate.moodTags) && candidate.focusScore >= 0.55f) {
                    -0.06f
                } else {
                    0f
                }
                0.45f * balladBleed + studyBonus
            }
            VibePreset.LATE_NIGHT -> {
                val otherPeak = maxOf(candidate.grooveScore, candidate.peakScore)
                val upbeatBleed = (otherPeak - candidate.lateNightScore - 0.08f).coerceAtLeast(0f)
                0.35f * upbeatBleed
            }
            else -> 0f
        }
        return (0.55f * semanticDist + 0.45f * dspCost + semanticPenalty + contrastAdjustment)
            .coerceAtLeast(0f)
    }

    /** Public semantic distance shared by VibeQueueEngine and SmartReorderEngine. */
    fun semanticProfileDistance(a: TrackSemanticProfile, b: TrackSemanticProfile): Float {
        return computeSemanticDistance(
            lateNightA = a.lateNightScore,
            focusA = a.focusScore,
            grooveA = a.grooveScore,
            peakA = a.peakScore,
            genreA = a.genre,
            subA = a.subgenre,
            moodTagsA = a.moodTags,
            langA = a.language,
            lateNightB = b.lateNightScore,
            focusB = b.focusScore,
            grooveB = b.grooveScore,
            peakB = b.peakScore,
            genreB = b.genre,
            subB = b.subgenre,
            moodTagsB = b.moodTags,
            langB = b.language
        )
    }

    /**
     * Live Spotify-style skip adaptation: keeps upcoming.first() (now playing) locked at index 0
     * and re-ranks upcoming.drop(1) so tracks closely matching early-skipped track(s) move back.
     */
    fun adaptUpcomingQueueAfterSkip(
        skippedTrack: TrackVibeCandidate,
        upcoming: List<TrackVibeCandidate>,
        previouslySkipped: List<TrackVibeCandidate> = emptyList()
    ): List<String> {
        if (upcoming.size <= 2) return upcoming.map { it.songId }

        val lockedNext = upcoming.first()
        val tail = upcoming.drop(1)
        val skippedChain = (listOf(skippedTrack) + previouslySkipped)
            .distinctBy { it.songId }
            .take(4)
        val normalizer = FeatureNormalizer(upcoming + skippedChain)
        val tailDenom = (tail.size - 1).coerceAtLeast(1).toFloat()

        val scored = tail.mapIndexed { idx, candidate ->
            val positionBias = 0.22f * (idx.toFloat() / tailDenom)
            var penalty = 0f
            for ((skipIdx, skipped) in skippedChain.withIndex()) {
                val recencyWeight = if (skipIdx == 0) 1.0f else 0.65f
                val skippedArtist = normalizedArtist(skipped.artist)
                val candArtist = normalizedArtist(candidate.artist)
                val artistPenalty = if (skippedArtist != null && skippedArtist == candArtist) 0.55f else 0f

                val similarity = if (skipped.hasSemantic && candidate.hasSemantic) {
                    1f - semanticTrackDistance(skipped, candidate)
                } else {
                    val dspDist = (
                        abs(normalizer.energy(skipped) - normalizer.energy(candidate)) +
                            abs(normalizer.brightness(skipped) - normalizer.brightness(candidate)) +
                            abs(normalizer.punch(skipped) - normalizer.punch(candidate))
                        ) / 3f
                    (1f - dspDist).coerceIn(0f, 1f)
                }
                val simPenalty = ((similarity - 0.45f).coerceAtLeast(0f) / 0.55f) * 0.75f
                penalty = maxOf(penalty, recencyWeight * (artistPenalty + simPenalty))
            }
            Triple(candidate, positionBias + penalty, idx)
        }.sortedWith(
            compareBy<Triple<TrackVibeCandidate, Float, Int>> { it.second }
                .thenBy { it.third }
        )

        val reorderedTail = ArrayList<TrackVibeCandidate>(tail.size)
        val remaining = scored.map { it.first }.toMutableList()
        val recentArtists = ArrayDeque<String>()
        normalizedArtist(lockedNext.artist)?.let { recentArtists.addLast(it) }

        while (remaining.isNotEmpty()) {
            val pickIdx = remaining.indexOfFirst { cand ->
                val a = normalizedArtist(cand.artist)
                a == null || a !in recentArtists
            }.let { if (it >= 0) it else 0 }
            val chosen = remaining.removeAt(pickIdx)
            reorderedTail.add(chosen)
            normalizedArtist(chosen.artist)?.let { a ->
                recentArtists.addLast(a)
                if (recentArtists.size > COOLDOWN_WINDOW) recentArtists.removeFirst()
            }
        }

        return listOf(lockedNext.songId) + reorderedTail.map { it.songId }
    }

    internal fun deduplicateCandidates(candidates: List<TrackVibeCandidate>): List<TrackVibeCandidate> {
        return deduplicateByCanonicalTitle(
            candidates = candidates.filter { it.songId.isNotBlank() }.distinctBy { it.songId },
            seedTitleKey = null
        )
    }

    internal fun bestPresetByAudio(
        candidate: TrackVibeCandidate,
        pool: List<TrackVibeCandidate>
    ): VibePreset {
        val analyzed = pool.filter { it.isAnalyzed() }
        val normalizer = FeatureNormalizer(if (analyzed.isNotEmpty()) analyzed else listOf(candidate))
        return VibePreset.entries.minByOrNull { preset ->
            presetCost(preset, candidate.copy(hasSemantic = false), normalizer)
        } ?: VibePreset.GROOVE
    }

    internal fun hasFocusSignatureTag(moodTags: List<String>): Boolean {
        return moodTags.any { tag ->
            val clean = tag.trim().lowercase()
            clean == "lo-fi" || clean == "atmospheric" || clean == "dreamy"
        }
    }

    private fun steepBoundaryPenalty(excess: Float): Float {
        if (excess <= 0f) return 0f
        return excess * 20f + excess * excess * 40f
    }

    private fun gentleBoundaryPenalty(excess: Float): Float {
        if (excess <= 0f) return 0f
        return excess * 1.5f + excess * excess * 4f
    }

    /** Lower cost = smoother blend from [from] into [to]. */
    private fun transitionCost(
        from: TrackVibeCandidate,
        to: TrackVibeCandidate,
        normalizer: FeatureNormalizer
    ): Float {
        val energyDist = abs(normalizer.energy(from) - normalizer.energy(to))
        val brightnessDist = abs(normalizer.brightness(from) - normalizer.brightness(to))
        val punchDist = abs(normalizer.punch(from) - normalizer.punch(to))
        val allowHalfDoubleTime =
            energyDist <= 0.20f && brightnessDist <= 0.22f && punchDist <= 0.22f
        val tempoCost = CamelotWheel.normalizedBpmCost(
            fromBpm = from.bpm,
            toBpm = to.bpm,
            maxBpmDelta = TRANSITION_BPM_TOLERANCE,
            allowHalfDoubleTime = allowHalfDoubleTime
        )
        val keyCost = harmonicCost(from.camelotKey, to.camelotKey)
        val dspCost = 0.26f * tempoCost +
            0.18f * keyCost +
            0.24f * energyDist +
            0.16f * brightnessDist +
            0.16f * punchDist
        if (!(from.hasSemantic && to.hasSemantic)) return dspCost
        return 0.30f * semanticTrackDistance(from, to) + 0.70f * dspCost
    }

    private fun semanticTrackDistance(a: TrackVibeCandidate, b: TrackVibeCandidate): Float {
        return computeSemanticDistance(
            lateNightA = a.lateNightScore,
            focusA = a.focusScore,
            grooveA = a.grooveScore,
            peakA = a.peakScore,
            genreA = a.genre,
            subA = a.subgenre,
            moodTagsA = a.moodTags,
            langA = a.language,
            lateNightB = b.lateNightScore,
            focusB = b.focusScore,
            grooveB = b.grooveScore,
            peakB = b.peakScore,
            genreB = b.genre,
            subB = b.subgenre,
            moodTagsB = b.moodTags,
            langB = b.language
        )
    }

    private fun computeSemanticDistance(
        lateNightA: Float,
        focusA: Float,
        grooveA: Float,
        peakA: Float,
        genreA: String,
        subA: String,
        moodTagsA: List<String>,
        langA: String,
        lateNightB: Float,
        focusB: Float,
        grooveB: Float,
        peakB: Float,
        genreB: String,
        subB: String,
        moodTagsB: List<String>,
        langB: String
    ): Float {
        val profileDist = (
            abs(lateNightA - lateNightB) +
                abs(focusA - focusB) +
                abs(grooveA - grooveB) +
                abs(peakA - peakB)
            ) / 4f

        val cleanGenreA = genreA.trim().lowercase()
        val cleanGenreB = genreB.trim().lowercase()
        val cleanSubA = subA.trim().lowercase()
        val cleanSubB = subB.trim().lowercase()
        val genreDist = when {
            cleanGenreA.isEmpty() || cleanGenreB.isEmpty() -> 0.35f
            cleanGenreA == cleanGenreB && cleanSubA.isNotEmpty() && cleanSubA == cleanSubB -> 0.0f
            cleanGenreA == cleanGenreB -> 0.15f
            cleanGenreA in cleanGenreB || cleanGenreB in cleanGenreA -> 0.25f
            else -> {
                val tokensA = (cleanGenreA + " " + cleanSubA).split(' ', '-', '/').filter { it.length > 2 }.toSet()
                val tokensB = (cleanGenreB + " " + cleanSubB).split(' ', '-', '/').filter { it.length > 2 }.toSet()
                if (tokensA.intersect(tokensB).isNotEmpty()) 0.35f else 0.65f
            }
        }

        val tagsA = moodTagsA.map { it.trim().lowercase() }.filter { it.isNotEmpty() }.toSet()
        val tagsB = moodTagsB.map { it.trim().lowercase() }.filter { it.isNotEmpty() }.toSet()
        val moodDist = if (tagsA.isEmpty() || tagsB.isEmpty()) {
            0.35f
        } else {
            val unionSize = tagsA.union(tagsB).size
            1f - (tagsA.intersect(tagsB).size.toFloat() / unionSize.coerceAtLeast(1))
        }

        val canonicalLangA = canonicalLanguageFamily(langA)
        val canonicalLangB = canonicalLanguageFamily(langB)
        val langDist = when {
            canonicalLangA.isEmpty() || canonicalLangB.isEmpty() -> 0.15f
            canonicalLangA == canonicalLangB -> 0.0f
            (canonicalLangA == "hindi-urdu" && canonicalLangB == "punjabi") ||
                (canonicalLangA == "punjabi" && canonicalLangB == "hindi-urdu") -> 0.12f
            else -> 0.25f
        }

        return (0.52f * profileDist + 0.22f * genreDist + 0.18f * moodDist + 0.08f * langDist)
            .coerceIn(0f, 1f)
    }

    private fun canonicalLanguageFamily(raw: String): String {
        val clean = raw.trim().lowercase()
        if (clean.isEmpty()) return ""
        return when {
            "urdu" in clean || "hindi" in clean || "hindustani" in clean -> "hindi-urdu"
            "punjabi" in clean -> "punjabi"
            "english" in clean -> "english"
            else -> clean
        }
    }

    /**
     * Blends each raw feature with its percentile rank inside the analyzed library once the pool
     * is large enough for percentile estimates to be meaningful. Small pools use raw values so
     * absolute vibe targets and deterministic unit tests stay stable.
     */
    private class FeatureNormalizer(analyzed: List<TrackVibeCandidate>) {
        private companion object {
            const val MIN_LIBRARY_POOL_SIZE = 25
            const val PERCENTILE_WEIGHT = 0.65f
            const val RAW_WEIGHT = 0.35f
        }

        private val enabled = analyzed.size >= MIN_LIBRARY_POOL_SIZE
        private val sortedEnergy: FloatArray
        private val sortedBrightness: FloatArray
        private val sortedPunch: FloatArray

        init {
            if (enabled) {
                sortedEnergy = FloatArray(analyzed.size) { safeUnit(analyzed[it].energy) }
                    .also { it.sort() }
                sortedBrightness = FloatArray(analyzed.size) { safeTexture(analyzed[it].brightness) }
                    .also { it.sort() }
                sortedPunch = FloatArray(analyzed.size) { safeTexture(analyzed[it].punch) }
                    .also { it.sort() }
            } else {
                sortedEnergy = FloatArray(0)
                sortedBrightness = FloatArray(0)
                sortedPunch = FloatArray(0)
            }
        }

        fun energy(candidate: TrackVibeCandidate): Float =
            blend(safeUnit(candidate.energy), sortedEnergy)

        fun brightness(candidate: TrackVibeCandidate): Float =
            blend(safeTexture(candidate.brightness), sortedBrightness)

        fun punch(candidate: TrackVibeCandidate): Float =
            blend(safeTexture(candidate.punch), sortedPunch)

        private fun blend(rawValue: Float, sorted: FloatArray): Float {
            if (!enabled) return rawValue
            val rank = percentileRank(rawValue, sorted)
            return (PERCENTILE_WEIGHT * rank + RAW_WEIGHT * rawValue).coerceIn(0f, 1f)
        }

        private fun percentileRank(value: Float, sorted: FloatArray): Float {
            if (sorted.isEmpty()) return 0f
            var lo = 0
            var hi = sorted.size
            while (lo < hi) {
                val mid = (lo + hi) ushr 1
                if (sorted[mid] < value) lo = mid + 1 else hi = mid
            }
            val firstEqual = lo
            lo = 0
            hi = sorted.size
            while (lo < hi) {
                val mid = (lo + hi) ushr 1
                if (sorted[mid] <= value) lo = mid + 1 else hi = mid
            }
            val afterEqual = lo
            val equalCount = afterEqual - firstEqual
            return ((firstEqual + 0.5f * equalCount) / sorted.size).coerceIn(0f, 1f)
        }

        private fun safeUnit(value: Float): Float =
            if (value.isFinite()) value.coerceIn(0f, 1f) else 0f

        private fun safeTexture(value: Float): Float =
            if (value.isFinite() && value >= 0f) value.coerceIn(0f, 1f) else 0f
    }

    private fun harmonicCost(from: CamelotKey?, to: CamelotKey?): Float {
        if (from == null || to == null) return NULL_KEY_COST
        return CamelotWheel.normalizedKeyCost(from, to)
    }

    private fun TrackVibeCandidate.isAnalyzed(): Boolean =
        hasAnalyzedAudio() || hasSemantic

    private fun TrackVibeCandidate.hasAnalyzedAudio(): Boolean {
        if (analysisVersion < DJ_ANALYSIS_VERSION) return false
        if (!bpm.isFinite() || bpm <= 0f) return false
        if (!energy.isFinite()) return false
        if (!brightness.isFinite() || brightness < 0f) return false
        if (!punch.isFinite() || punch < 0f) return false
        return true
    }

    private fun sanitizeUnit(value: Float): Float =
        if (value.isFinite()) value.coerceIn(0f, 1f) else 0f

    private fun sanitizeTexture(value: Float): Float =
        if (value.isFinite() && value >= 0f) value.coerceIn(0f, 1f) else 0f

    private fun sanitizeBpm(bpm: Float): Float =
        if (bpm.isFinite() && bpm > 0f) bpm else 0f

    private const val ORDER_JITTER_SEED_SALT = 0x5DEECE66DL
    private val WHITESPACE_REGEX = Regex("\\s+")
    private val TRACK_NUMBER_PREFIX_REGEX = Regex("""^\d+\s*[.\-_]\s*""")
    private val JUNK_PREFIX_REGEX = Regex("""^(?:y2mate\.[a-z]+|y2meta\.com|www\.[a-z0-9.-]+\.com)\s*-\s*""")
    private val FILE_EXTENSION_REGEX = Regex("""\.(?:mp3|wav|m4a|flac|ogg|opus|aac|webm)$""")
    private val BRACKET_SUFFIX_REGEX = Regex(
        """\s*[\(\[][^)\]]*(?:official|video|audio|lyrics?|visuali[sz]er|remaster\w*|hd|hq|4k|mv|full\s*(?:song|video|audio)|\d+\s*kbps|mp3)[^)\]]*[\)\]]"""
    )
    private val NON_ALPHANUMERIC_REGEX = Regex("[^a-z0-9]+")
}

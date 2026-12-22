package com.lostf1sh.pixelplayeross.dj.domain

import kotlin.math.abs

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
    val durationMs: Long = 0L
)

/** Converts an analyzed audio profile into a vibe candidate for Pass 2B queue building. */
fun TrackAudioProfile.toVibeCandidate(
    artist: String = this.artist,
    title: String = this.title
): TrackVibeCandidate = TrackVibeCandidate(
    songId = songId,
    artist = artist,
    title = title,
    bpm = bpm,
    camelotKey = camelotKey,
    energy = energy,
    brightness = brightness,
    punch = punch,
    analysisVersion = analysisVersion,
    durationMs = durationMs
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
    private const val SEED_BPM_TOLERANCE = 16f
    private const val TRANSITION_BPM_TOLERANCE = 14f

    private const val SMOOTH_TRANSITION_WEIGHT = 0.62f
    private const val VIBE_BIAS_WEIGHT = 0.38f

    private const val NULL_KEY_COST = 0.30f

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

        val others = pool.asSequence()
            .filter { it.songId.isNotBlank() && it.songId != seed.songId }
            .distinctBy { it.songId }
            .toList()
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

        val selected = selectForSeed(seed, analyzed, maxTracks - 1)
        val ordered = orderSmoothly(seed, selected) { candidate ->
            seedCost(seed, candidate)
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
        maxTracks: Int = 35
    ): List<String> {
        if (maxTracks <= 0) return emptyList()

        val distinct = pool.asSequence()
            .filter { it.songId.isNotBlank() }
            .distinctBy { it.songId }
            .toList()
        if (distinct.isEmpty()) return emptyList()

        val analyzed = distinct.filter { it.isAnalyzed() }
        if (analyzed.isEmpty()) {
            return distinct.take(maxTracks).map { it.songId }
        }

        val selected = selectForPreset(preset, analyzed, maxTracks)
        if (selected.isEmpty()) return emptyList()
        val ordered = orderSmoothly(selected.first(), selected.drop(1)) { candidate ->
            presetCost(preset, candidate)
        }
        return ordered.take(maxTracks).map { it.songId }
    }

    private fun selectForSeed(
        seed: TrackVibeCandidate,
        candidates: List<TrackVibeCandidate>,
        count: Int
    ): List<TrackVibeCandidate> {
        if (count <= 0) return emptyList()
        val remaining = candidates.toMutableList()
        val selected = ArrayList<TrackVibeCandidate>(minOf(count, candidates.size))
        val history = mutableListOf(seed)

        while (selected.size < count && remaining.isNotEmpty()) {
            val eligible = eligibleWithCooldown(remaining, recentArtists(history))
            val best = eligible.minWithOrNull(
                compareBy<TrackVibeCandidate> { seedCost(seed, it) }
                    .thenBy { it.songId }
            ) ?: break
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
        count: Int
    ): List<TrackVibeCandidate> {
        val remaining = candidates.toMutableList()
        val selected = ArrayList<TrackVibeCandidate>(minOf(count, candidates.size))
        val history = mutableListOf<TrackVibeCandidate>()

        while (selected.size < count && remaining.isNotEmpty()) {
            val eligible = eligibleWithCooldown(remaining, recentArtists(history))
            val best = eligible.minWithOrNull(
                compareBy<TrackVibeCandidate> { presetCost(preset, it) }
                    .thenBy { it.songId }
            ) ?: break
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
        bias: (TrackVibeCandidate) -> Float
    ): List<TrackVibeCandidate> {
        val ordered = ArrayList<TrackVibeCandidate>(rest.size + 1)
        val history = ArrayList<TrackVibeCandidate>(rest.size + 1)
        ordered.add(first)
        history.add(first)
        val remaining = rest.toMutableList()

        while (remaining.isNotEmpty()) {
            val eligible = eligibleWithCooldown(remaining, recentArtists(history))
            val last = ordered.last()
            val next = eligible.minWithOrNull(
                compareBy<TrackVibeCandidate> { candidate ->
                    SMOOTH_TRANSITION_WEIGHT * transitionCost(last, candidate) +
                        VIBE_BIAS_WEIGHT * bias(candidate)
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

    private fun normalizedArtist(raw: String): String? {
        val cleaned = raw.trim().lowercase().replace(WHITESPACE_REGEX, " ")
        if (cleaned.isEmpty()) return null
        if (cleaned == "<unknown>" || cleaned == "unknown" || cleaned == "unknown artist") {
            return null
        }
        return cleaned
    }

    /** Lower cost = closer match. Blends energy, brightness, punch, harmony and tempo. */
    private fun seedCost(seed: TrackVibeCandidate, candidate: TrackVibeCandidate): Float {
        val energyDist = abs(sanitizeUnit(seed.energy) - sanitizeUnit(candidate.energy))
        val brightnessDist = abs(sanitizeTexture(seed.brightness) - sanitizeTexture(candidate.brightness))
        val punchDist = abs(sanitizeTexture(seed.punch) - sanitizeTexture(candidate.punch))
        val keyCost = harmonicCost(seed.camelotKey, candidate.camelotKey)
        val tempoCost = CamelotWheel.normalizedBpmCost(
            fromBpm = seed.bpm,
            toBpm = candidate.bpm,
            maxBpmDelta = SEED_BPM_TOLERANCE,
            allowHalfDoubleTime = true
        )
        return 0.30f * energyDist +
            0.20f * brightnessDist +
            0.18f * punchDist +
            0.14f * keyCost +
            0.18f * tempoCost
    }

    /** Lower cost = closer match to the preset's target energy/brightness/punch/BPM envelope. */
    private fun presetCost(preset: VibePreset, candidate: TrackVibeCandidate): Float {
        val energyDist = abs(sanitizeUnit(candidate.energy) - preset.targetEnergy)
        val brightnessDist = abs(sanitizeTexture(candidate.brightness) - preset.targetBrightness)
        val punchDist = abs(sanitizeTexture(candidate.punch) - preset.targetPunch)
        val bpm = sanitizeBpm(candidate.bpm)
        val tempoCost = if (bpm <= 0f) {
            1f
        } else {
            (abs(bpm - preset.targetBpm) / preset.bpmTolerance.coerceAtLeast(1f))
                .coerceIn(0f, 1f)
        }
        return 0.32f * energyDist +
            0.22f * brightnessDist +
            0.24f * punchDist +
            0.22f * tempoCost
    }

    /** Lower cost = smoother blend from [from] into [to]. */
    private fun transitionCost(from: TrackVibeCandidate, to: TrackVibeCandidate): Float {
        val tempoCost = CamelotWheel.normalizedBpmCost(
            fromBpm = from.bpm,
            toBpm = to.bpm,
            maxBpmDelta = TRANSITION_BPM_TOLERANCE,
            allowHalfDoubleTime = true
        )
        val keyCost = harmonicCost(from.camelotKey, to.camelotKey)
        val energyDist = abs(sanitizeUnit(from.energy) - sanitizeUnit(to.energy))
        val brightnessDist = abs(sanitizeTexture(from.brightness) - sanitizeTexture(to.brightness))
        val punchDist = abs(sanitizeTexture(from.punch) - sanitizeTexture(to.punch))
        return 0.26f * tempoCost +
            0.18f * keyCost +
            0.24f * energyDist +
            0.16f * brightnessDist +
            0.16f * punchDist
    }

    private fun harmonicCost(from: CamelotKey?, to: CamelotKey?): Float {
        if (from == null || to == null) return NULL_KEY_COST
        return CamelotWheel.normalizedKeyCost(from, to)
    }

    private fun TrackVibeCandidate.isAnalyzed(): Boolean {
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

    private val WHITESPACE_REGEX = Regex("\\s+")
}

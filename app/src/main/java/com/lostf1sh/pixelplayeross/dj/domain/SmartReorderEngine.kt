package com.lostf1sh.pixelplayeross.dj.domain

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos

data class ReorderedResult(
    val orderedSongIds: List<String>,
    val averageTransitionScore: Float,
    val pairScores: List<Float>
)

object SmartReorderEngine {

    private const val MAX_REFINEMENT_ITERATIONS = 200

    fun transitionCost(
        from: TrackAudioProfile,
        to: TrackAudioProfile,
        config: SmartReorderConfig,
        targetEnergy: Float? = null
    ): Float {
        val bpmCost = CamelotWheel.normalizedBpmCost(
            fromBpm = from.bpm,
            toBpm = to.bpm,
            maxBpmDelta = config.maxBpmDelta,
            allowHalfDoubleTime = config.allowHalfDoubleTime
        )
        val keyCost = CamelotWheel.normalizedKeyCost(from.camelotKey, to.camelotKey)

        val fromEnergy = sanitizeEnergy(from.energy)
        val toEnergy = sanitizeEnergy(to.energy)
        val energyDelta = if (targetEnergy != null && targetEnergy.isFinite()) {
            abs(toEnergy - sanitizeEnergy(targetEnergy))
        } else {
            abs(fromEnergy - toEnergy)
        }
        val energyCost = energyDelta.coerceIn(0f, 1f)

        val cost = config.bpmWeight * bpmCost +
            config.keyWeight * keyCost +
            config.energyWeight * energyCost
        return if (cost.isFinite()) cost.coerceAtLeast(0f) else 0.5f
    }

    fun reorder(
        tracks: List<TrackAudioProfile>,
        config: SmartReorderConfig = SmartReorderConfig(),
        anchorFirstTrack: Boolean = false
    ): ReorderedResult {
        if (tracks.isEmpty()) {
            return ReorderedResult(emptyList(), 1f, emptyList())
        }
        if (tracks.size == 1) {
            return ReorderedResult(listOf(tracks.first().songId), 1f, emptyList())
        }

        val ordered = orderTracks(tracks, config, anchorFirstTrack)
        val pairCosts = ordered.zipWithNext { a, b -> transitionCost(a, b, config) }
        val pairScores = pairCosts.map { (1f - it).coerceIn(0f, 1f) }
        val averageScore = if (pairCosts.isEmpty()) {
            1f
        } else {
            (1f - pairCosts.average().toFloat()).coerceIn(0f, 1f)
        }

        return ReorderedResult(
            orderedSongIds = ordered.map { it.songId },
            averageTransitionScore = averageScore,
            pairScores = pairScores
        )
    }

    private fun orderTracks(
        tracks: List<TrackAudioProfile>,
        config: SmartReorderConfig,
        anchorFirstTrack: Boolean
    ): List<TrackAudioProfile> {
        if (anchorFirstTrack) {
            val first = tracks.first()
            val rest = tracks.drop(1)
            val analyzedRest = rest.filter { isAnalyzed(it) }
            val unanalyzedRest = rest.filterNot { isAnalyzed(it) }
            val orderedAnalyzed = orderAnalyzed(
                analyzed = analyzedRest,
                config = config,
                pinnedFirst = first
            )
            return orderedAnalyzed + unanalyzedRest
        }

        val analyzed = tracks.filter { isAnalyzed(it) }
        val unanalyzed = tracks.filterNot { isAnalyzed(it) }
        val orderedAnalyzed = orderAnalyzed(
            analyzed = analyzed,
            config = config,
            pinnedFirst = null
        )
        return orderedAnalyzed + unanalyzed
    }

    private fun orderAnalyzed(
        analyzed: List<TrackAudioProfile>,
        config: SmartReorderConfig,
        pinnedFirst: TrackAudioProfile?
    ): List<TrackAudioProfile> {
        if (analyzed.isEmpty()) {
            return if (pinnedFirst != null) listOf(pinnedFirst) else emptyList()
        }
        if (analyzed.size == 1) {
            return if (pinnedFirst != null) {
                listOf(pinnedFirst, analyzed.first())
            } else {
                analyzed
            }
        }

        if (pinnedFirst != null) {
            return when (config.flowMode) {
                FlowMode.SMOOTH -> {
                    val greedy = greedyOrder(
                        first = pinnedFirst,
                        candidates = analyzed,
                        config = config,
                        targetProvider = null
                    )
                    refineWithSwaps(greedy, config, fixedPrefix = 1)
                }

                FlowMode.BUILD -> {
                    val curve = linearTargetProvider(0.2f, 0.95f)
                    greedyOrder(
                        first = pinnedFirst,
                        candidates = analyzed,
                        config = config,
                        targetProvider = curve
                    )
                }

                FlowMode.WIND_DOWN -> {
                    val curve = linearTargetProvider(0.95f, 0.15f)
                    greedyOrder(
                        first = pinnedFirst,
                        candidates = analyzed,
                        config = config,
                        targetProvider = curve
                    )
                }

                FlowMode.WAVE_ARC -> {
                    val curve = waveArcTargetProvider()
                    greedyOrder(
                        first = pinnedFirst,
                        candidates = analyzed,
                        config = config,
                        targetProvider = curve
                    )
                }
            }
        }

        return when (config.flowMode) {
            FlowMode.SMOOTH -> {
                val start = medianEnergyTrack(analyzed)
                val greedy = greedyOrder(
                    first = start,
                    candidates = analyzed.filterNot { it === start },
                    config = config,
                    targetProvider = null
                )
                refineWithSwaps(greedy, config, fixedPrefix = 0)
            }

            FlowMode.BUILD -> {
                val start = lowestEnergyTrack(analyzed)
                val curve = linearTargetProvider(0.2f, 0.95f)
                greedyOrder(
                    first = start,
                    candidates = analyzed.filterNot { it === start },
                    config = config,
                    targetProvider = curve
                )
            }

            FlowMode.WIND_DOWN -> {
                val start = highestEnergyTrack(analyzed)
                val curve = linearTargetProvider(0.95f, 0.15f)
                greedyOrder(
                    first = start,
                    candidates = analyzed.filterNot { it === start },
                    config = config,
                    targetProvider = curve
                )
            }

            FlowMode.WAVE_ARC -> {
                val curve = waveArcTargetProvider()
                val hookTarget = curve(0, analyzed.size)
                val start = closestEnergyTrack(analyzed, hookTarget)
                greedyOrder(
                    first = start,
                    candidates = analyzed.filterNot { it === start },
                    config = config,
                    targetProvider = curve
                )
            }
        }
    }

    private fun greedyOrder(
        first: TrackAudioProfile,
        candidates: List<TrackAudioProfile>,
        config: SmartReorderConfig,
        targetProvider: ((position: Int, total: Int) -> Float)?
    ): List<TrackAudioProfile> {
        val result = ArrayList<TrackAudioProfile>(candidates.size + 1)
        result.add(first)
        val remaining = candidates.toMutableList()
        val total = candidates.size + 1

        while (remaining.isNotEmpty()) {
            val position = result.size
            val target = targetProvider?.invoke(position, total)
            var bestIndex = 0
            var bestCost = Float.MAX_VALUE

            for (index in remaining.indices) {
                val candidate = remaining[index]
                val cost = transitionCost(result.last(), candidate, config, target)
                val isBetter = cost < bestCost - EPSILON ||
                    (abs(cost - bestCost) <= EPSILON && candidate.songId < remaining[bestIndex].songId)
                if (isBetter) {
                    bestCost = cost
                    bestIndex = index
                }
            }

            result.add(remaining.removeAt(bestIndex))
        }

        return result
    }

    private fun refineWithSwaps(
        ordered: List<TrackAudioProfile>,
        config: SmartReorderConfig,
        fixedPrefix: Int
    ): List<TrackAudioProfile> {
        if (ordered.size <= fixedPrefix + 1) return ordered

        val current = ordered.toMutableList()
        var iterations = 0

        while (iterations < MAX_REFINEMENT_ITERATIONS) {
            iterations++
            var bestI = -1
            var bestJ = -1
            var bestCost = totalChainCost(current, config)

            for (i in fixedPrefix until current.size - 1) {
                for (j in i + 1 until current.size) {
                    val candidate = current.toMutableList()
                    val tmp = candidate[i]
                    candidate[i] = candidate[j]
                    candidate[j] = tmp

                    val cost = totalChainCost(candidate, config)
                    if (cost < bestCost - EPSILON) {
                        bestCost = cost
                        bestI = i
                        bestJ = j
                    }
                }
            }

            if (bestI < 0) break
            val tmp = current[bestI]
            current[bestI] = current[bestJ]
            current[bestJ] = tmp
        }

        return current
    }

    private fun totalChainCost(
        tracks: List<TrackAudioProfile>,
        config: SmartReorderConfig
    ): Float {
        var total = 0f
        for (i in 0 until tracks.size - 1) {
            total += transitionCost(tracks[i], tracks[i + 1], config)
        }
        return total
    }

    private fun linearTargetProvider(
        start: Float,
        end: Float
    ): (position: Int, total: Int) -> Float = { position, total ->
        if (total <= 1) {
            end
        } else {
            val t = (position.toFloat() / (total - 1).toFloat()).coerceIn(0f, 1f)
            start + (end - start) * t
        }
    }

    private fun waveArcTargetProvider(): (position: Int, total: Int) -> Float =
        { position, total -> waveArcTargetEnergy(position, total) }

    private fun waveArcTargetEnergy(position: Int, total: Int): Float {
        val anchors = floatArrayOf(0.50f, 0.72f, 0.95f, 0.35f, 1.00f)
        if (total <= 1) return anchors[0]

        val t = (position.toFloat() / (total - 1).toFloat()).coerceIn(0f, 1f)
        val scaled = t * (anchors.size - 1)
        val segment = scaled.toInt().coerceIn(0, anchors.size - 2)
        val fraction = (scaled - segment).coerceIn(0f, 1f)
        val smooth = ((1.0 - cos(fraction * PI)) * 0.5).toFloat()
        return anchors[segment] + (anchors[segment + 1] - anchors[segment]) * smooth
    }

    private fun medianEnergyTrack(tracks: List<TrackAudioProfile>): TrackAudioProfile {
        val sorted = tracks.sortedWith(
            compareBy<TrackAudioProfile> { sanitizeEnergy(it.energy) }
                .thenBy { it.songId }
        )
        return sorted[sorted.size / 2]
    }

    private fun lowestEnergyTrack(tracks: List<TrackAudioProfile>): TrackAudioProfile =
        tracks.minWithOrNull(
            compareBy<TrackAudioProfile> { sanitizeEnergy(it.energy) }
                .thenBy { it.songId }
        ) ?: tracks.first()

    private fun highestEnergyTrack(tracks: List<TrackAudioProfile>): TrackAudioProfile =
        tracks.minWithOrNull(
            compareByDescending<TrackAudioProfile> { sanitizeEnergy(it.energy) }
                .thenBy { it.songId }
        ) ?: tracks.first()

    private fun closestEnergyTrack(
        tracks: List<TrackAudioProfile>,
        targetEnergy: Float
    ): TrackAudioProfile =
        tracks.minWithOrNull(
            compareBy<TrackAudioProfile> { abs(sanitizeEnergy(it.energy) - targetEnergy) }
                .thenBy { it.songId }
        ) ?: tracks.first()

    private fun isAnalyzed(track: TrackAudioProfile): Boolean =
        track.bpm.isFinite() && track.bpm > 0f

    private fun sanitizeEnergy(energy: Float): Float =
        if (energy.isFinite()) energy.coerceIn(0f, 1f) else 0f

    private const val EPSILON = 1e-6f
}

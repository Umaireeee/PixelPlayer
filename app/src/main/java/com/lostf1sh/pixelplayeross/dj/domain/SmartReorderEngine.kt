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

    private const val MAX_REFINEMENT_ITERATIONS = 50
    private const val LARGE_LIBRARY_THRESHOLD = 40
    private const val LARGE_BPM_JUMP_THRESHOLD = 12f
    private const val LARGE_BPM_JUMP_PENALTY = 0.75f
    private const val LARGE_BPM_JUMP_PENALTY_SLOPE = 0.25f
    private const val HALF_DOUBLE_TIME_PENALTY = 0.45f
    private const val SMALL_ENERGY_DIFF = 0.08f
    private const val SMALL_LUFS_DIFF = 1.5f
    private const val CANDIDATE_WINDOW_SIZE = 32
    private const val BOUNDED_SWAP_WINDOW = 8
    private const val BOUNDED_REFINEMENT_PASSES = 2
    private const val SEMANTIC_TRANSITION_WEIGHT = 0.28f

    private class SemanticDistanceLookup(
        semanticBySongId: Map<String, TrackSemanticProfile>
    ) {
        private val indexBySongId: Map<String, Int>
        private val profiles: Array<TrackSemanticProfile>
        private val pairCache = HashMap<Long, Float>()

        init {
            val entries = semanticBySongId.entries.toList()
            val map = HashMap<String, Int>(entries.size * 2)
            profiles = Array(entries.size) { idx ->
                map[entries[idx].key] = idx
                entries[idx].value
            }
            indexBySongId = map
        }

        fun distance(fromId: String, toId: String): Float {
            if (profiles.isEmpty()) return 0f
            val i = indexBySongId[fromId] ?: return 0f
            val j = indexBySongId[toId] ?: return 0f
            if (i == j) return 0f
            val low = minOf(i, j)
            val high = maxOf(i, j)
            val key = (low.toLong() shl 32) or (high.toLong() and 0xFFFFFFFFL)
            return pairCache.getOrPut(key) {
                VibeQueueEngine.semanticProfileDistance(profiles[low], profiles[high])
            }
        }
    }

    /**
     * Read-only display fallback: when the artist tag is blank or a placeholder, derive
     * "Artist" and "Title" from an "Artist - Title" filename without changing stored metadata.
     */
    fun parseArtistTitleFromFileName(filePath: String): Pair<String, String>? {
        if (filePath.isBlank()) return null
        val baseName = filePath
            .substringAfterLast('/')
            .substringAfterLast('\\')
            .substringBeforeLast('.')
            .trim()
        if (baseName.isBlank()) return null
        val separator = baseName.indexOf(" - ")
        if (separator <= 0) return null
        val artist = baseName.substring(0, separator).trim()
        val title = baseName.substring(separator + 3).trim()
        if (artist.isEmpty() || title.isEmpty()) return null
        return artist to title
    }

    fun resolvedDisplayArtist(track: TrackAudioProfile): String {
        val rawArtist = track.artist.trim()
        if (!isUnknownArtistPlaceholder(rawArtist)) return rawArtist
        return parseArtistTitleFromFileName(track.filePath)?.first ?: rawArtist
    }

    fun resolvedDisplayTitle(track: TrackAudioProfile): String {
        val rawTitle = track.title.trim()
        if (!isUnknownTitlePlaceholder(rawTitle)) return rawTitle
        return parseArtistTitleFromFileName(track.filePath)?.second ?: rawTitle
    }

    /** Read-only label used for display; falls back to the filename's "Artist - Title". */
    fun displayLabel(track: TrackAudioProfile): String {
        val parsed = parseArtistTitleFromFileName(track.filePath)
        val rawArtist = track.artist.trim()
        val rawTitle = track.title.trim()
        val artist = resolvedDisplayArtist(track)
        val title = if (isUnknownTitlePlaceholder(rawTitle) && parsed != null && isUnknownArtistPlaceholder(rawArtist)) {
            parsed.second
        } else {
            resolvedDisplayTitle(track)
        }
        return when {
            artist.isNotBlank() && title.isNotBlank() -> "$artist - $title"
            artist.isNotBlank() -> artist
            title.isNotBlank() -> title
            parsed != null -> "${parsed.first} - ${parsed.second}"
            else -> track.songId
        }
    }

    fun transitionCost(
        from: TrackAudioProfile,
        to: TrackAudioProfile,
        config: SmartReorderConfig,
        targetEnergy: Float? = null,
        fromSemantic: TrackSemanticProfile? = null,
        toSemantic: TrackSemanticProfile? = null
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

        val rawBpmDelta = rawBpmDelta(from.bpm, to.bpm)
        val largeJumpPenalty = if (rawBpmDelta != null && rawBpmDelta > LARGE_BPM_JUMP_THRESHOLD) {
            LARGE_BPM_JUMP_PENALTY + LARGE_BPM_JUMP_PENALTY_SLOPE *
                ((rawBpmDelta - LARGE_BPM_JUMP_THRESHOLD) / LARGE_BPM_JUMP_THRESHOLD)
                    .coerceIn(0f, 1f)
        } else {
            0f
        }
        val energyDiff = abs(fromEnergy - toEnergy)
        val lufsDiff = abs(sanitizeLufs(from.lufs) - sanitizeLufs(to.lufs))
        val halfDoublePenalty = if (
            isHalfDoubleTimeTransition(from.bpm, to.bpm) &&
            !(energyDiff <= SMALL_ENERGY_DIFF && lufsDiff <= SMALL_LUFS_DIFF)
        ) {
            HALF_DOUBLE_TIME_PENALTY
        } else {
            0f
        }

        val semanticPenalty = if (fromSemantic != null && toSemantic != null) {
            SEMANTIC_TRANSITION_WEIGHT * VibeQueueEngine.semanticProfileDistance(fromSemantic, toSemantic)
        } else {
            0f
        }
        val cost = config.bpmWeight * bpmCost +
            config.keyWeight * keyCost +
            config.energyWeight * energyCost +
            largeJumpPenalty +
            halfDoublePenalty +
            semanticPenalty
        return if (cost.isFinite()) cost.coerceAtLeast(0f) else 0.5f
    }

    fun reorder(
        tracks: List<TrackAudioProfile>,
        config: SmartReorderConfig = SmartReorderConfig(),
        anchorFirstTrack: Boolean = false,
        semanticBySongId: Map<String, TrackSemanticProfile> = emptyMap()
    ): ReorderedResult {
        if (tracks.isEmpty()) {
            return ReorderedResult(emptyList(), 1f, emptyList())
        }
        if (tracks.size == 1) {
            return ReorderedResult(listOf(tracks.first().songId), 1f, emptyList())
        }

        val semanticLookup = SemanticDistanceLookup(semanticBySongId)
        val ordered = orderTracks(tracks, config, anchorFirstTrack, semanticLookup)
        val pairCosts = ordered.zipWithNext { a, b ->
            pairTransitionCost(a, b, config, null, semanticLookup)
        }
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

    private fun pairTransitionCost(
        from: TrackAudioProfile,
        to: TrackAudioProfile,
        config: SmartReorderConfig,
        targetEnergy: Float?,
        semanticLookup: SemanticDistanceLookup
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

        val rawBpmDelta = rawBpmDelta(from.bpm, to.bpm)
        val largeJumpPenalty = if (rawBpmDelta != null && rawBpmDelta > LARGE_BPM_JUMP_THRESHOLD) {
            LARGE_BPM_JUMP_PENALTY + LARGE_BPM_JUMP_PENALTY_SLOPE *
                ((rawBpmDelta - LARGE_BPM_JUMP_THRESHOLD) / LARGE_BPM_JUMP_THRESHOLD)
                    .coerceIn(0f, 1f)
        } else {
            0f
        }
        val energyDiff = abs(fromEnergy - toEnergy)
        val lufsDiff = abs(sanitizeLufs(from.lufs) - sanitizeLufs(to.lufs))
        val halfDoublePenalty = if (
            isHalfDoubleTimeTransition(from.bpm, to.bpm) &&
            !(energyDiff <= SMALL_ENERGY_DIFF && lufsDiff <= SMALL_LUFS_DIFF)
        ) {
            HALF_DOUBLE_TIME_PENALTY
        } else {
            0f
        }

        val semanticPenalty = SEMANTIC_TRANSITION_WEIGHT *
            semanticLookup.distance(from.songId, to.songId)
        val cost = config.bpmWeight * bpmCost +
            config.keyWeight * keyCost +
            config.energyWeight * energyCost +
            largeJumpPenalty +
            halfDoublePenalty +
            semanticPenalty
        return if (cost.isFinite()) cost.coerceAtLeast(0f) else 0.5f
    }

    private fun orderTracks(
        tracks: List<TrackAudioProfile>,
        config: SmartReorderConfig,
        anchorFirstTrack: Boolean,
        semanticLookup: SemanticDistanceLookup
    ): List<TrackAudioProfile> {
        val bounded = tracks.size > LARGE_LIBRARY_THRESHOLD
        if (anchorFirstTrack) {
            val first = tracks.first()
            val rest = tracks.drop(1)
            val analyzedRest = rest.filter { isAnalyzed(it) }
            val unanalyzedRest = rest.filterNot { isAnalyzed(it) }
            val orderedAnalyzed = orderAnalyzed(
                analyzed = analyzedRest,
                config = config,
                pinnedFirst = first,
                bounded = bounded,
                semanticLookup = semanticLookup
            )
            return orderedAnalyzed + unanalyzedRest
        }

        val analyzed = tracks.filter { isAnalyzed(it) }
        val unanalyzed = tracks.filterNot { isAnalyzed(it) }
        val orderedAnalyzed = orderAnalyzed(
            analyzed = analyzed,
            config = config,
            pinnedFirst = null,
            bounded = bounded,
            semanticLookup = semanticLookup
        )
        return orderedAnalyzed + unanalyzed
    }

    private fun orderAnalyzed(
        analyzed: List<TrackAudioProfile>,
        config: SmartReorderConfig,
        pinnedFirst: TrackAudioProfile?,
        bounded: Boolean,
        semanticLookup: SemanticDistanceLookup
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
                    val greedy = greedy(
                        first = pinnedFirst,
                        candidates = analyzed,
                        config = config,
                        targetProvider = null,
                        bounded = bounded,
                        semanticLookup = semanticLookup
                    )
                    refine(greedy, config, fixedPrefix = 1, bounded = bounded, semanticLookup = semanticLookup)
                }

                FlowMode.BUILD -> {
                    val curve = linearTargetProvider(0.2f, 0.95f)
                    greedy(
                        first = pinnedFirst,
                        candidates = analyzed,
                        config = config,
                        targetProvider = curve,
                        bounded = bounded,
                        semanticLookup = semanticLookup
                    )
                }

                FlowMode.WIND_DOWN -> {
                    val curve = linearTargetProvider(0.95f, 0.15f)
                    greedy(
                        first = pinnedFirst,
                        candidates = analyzed,
                        config = config,
                        targetProvider = curve,
                        bounded = bounded,
                        semanticLookup = semanticLookup
                    )
                }

                FlowMode.WAVE_ARC -> {
                    val curve = waveArcTargetProvider()
                    greedy(
                        first = pinnedFirst,
                        candidates = analyzed,
                        config = config,
                        targetProvider = curve,
                        bounded = bounded,
                        semanticLookup = semanticLookup
                    )
                }
            }
        }

        return when (config.flowMode) {
            FlowMode.SMOOTH -> {
                val start = medianEnergyTrack(analyzed)
                val greedy = greedy(
                    first = start,
                    candidates = analyzed.filterNot { it === start },
                    config = config,
                    targetProvider = null,
                    bounded = bounded,
                    semanticLookup = semanticLookup
                )
                refine(greedy, config, fixedPrefix = 0, bounded = bounded, semanticLookup = semanticLookup)
            }

            FlowMode.BUILD -> {
                val start = lowestEnergyTrack(analyzed)
                val curve = linearTargetProvider(0.2f, 0.95f)
                greedy(
                    first = start,
                    candidates = analyzed.filterNot { it === start },
                    config = config,
                    targetProvider = curve,
                    bounded = bounded,
                    semanticLookup = semanticLookup
                )
            }

            FlowMode.WIND_DOWN -> {
                val start = highestEnergyTrack(analyzed)
                val curve = linearTargetProvider(0.95f, 0.15f)
                greedy(
                    first = start,
                    candidates = analyzed.filterNot { it === start },
                    config = config,
                    targetProvider = curve,
                    bounded = bounded,
                    semanticLookup = semanticLookup
                )
            }

            FlowMode.WAVE_ARC -> {
                val curve = waveArcTargetProvider()
                val hookTarget = curve(0, analyzed.size)
                val start = closestEnergyTrack(analyzed, hookTarget)
                greedy(
                    first = start,
                    candidates = analyzed.filterNot { it === start },
                    config = config,
                    targetProvider = curve,
                    bounded = bounded,
                    semanticLookup = semanticLookup
                )
            }
        }
    }

    private fun greedy(
        first: TrackAudioProfile,
        candidates: List<TrackAudioProfile>,
        config: SmartReorderConfig,
        targetProvider: ((position: Int, total: Int) -> Float)?,
        bounded: Boolean,
        semanticLookup: SemanticDistanceLookup
    ): List<TrackAudioProfile> {
        return if (bounded) {
            greedyOrderBounded(first, candidates, config, targetProvider, semanticLookup)
        } else {
            greedyOrder(first, candidates, config, targetProvider, semanticLookup)
        }
    }

    private fun refine(
        ordered: List<TrackAudioProfile>,
        config: SmartReorderConfig,
        fixedPrefix: Int,
        bounded: Boolean,
        semanticLookup: SemanticDistanceLookup
    ): List<TrackAudioProfile> {
        return if (bounded) {
            refineWithBoundedSwaps(ordered, config, fixedPrefix, semanticLookup)
        } else {
            refineWithSwaps(ordered, config, fixedPrefix, semanticLookup)
        }
    }

    private fun greedyOrder(
        first: TrackAudioProfile,
        candidates: List<TrackAudioProfile>,
        config: SmartReorderConfig,
        targetProvider: ((position: Int, total: Int) -> Float)?,
        semanticLookup: SemanticDistanceLookup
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
                val cost = pairTransitionCost(
                    result.last(),
                    candidate,
                    config,
                    target,
                    semanticLookup
                )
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

    /**
     * Bounded greedy search for large libraries: each step considers candidates nearest the
     * current track in BPM and nearest the target/current energy instead of all remaining tracks.
     */
    private fun greedyOrderBounded(
        first: TrackAudioProfile,
        candidates: List<TrackAudioProfile>,
        config: SmartReorderConfig,
        targetProvider: ((position: Int, total: Int) -> Float)?,
        semanticLookup: SemanticDistanceLookup
    ): List<TrackAudioProfile> {
        val result = ArrayList<TrackAudioProfile>(candidates.size + 1)
        result.add(first)
        if (candidates.isEmpty()) return result

        val count = candidates.size
        val byBpm = (0 until count).sortedWith(
            compareBy<Int> { sanitizeBpm(candidates[it].bpm) }
                .thenBy { candidates[it].songId }
        )
        val byEnergy = (0 until count).sortedWith(
            compareBy<Int> { sanitizeEnergy(candidates[it].energy) }
                .thenBy { candidates[it].songId }
        )
        val used = BooleanArray(count)
        val seen = BooleanArray(count)
        val selected = ArrayList<Int>(CANDIDATE_WINDOW_SIZE + CANDIDATE_WINDOW_SIZE / 2)
        val total = count + 1
        var last = first

        for (position in 1 until total) {
            val target = targetProvider?.invoke(position, total)
            selected.clear()
            val anchorBpm = sanitizeBpm(last.bpm)
            val anchorEnergy = target?.let(::sanitizeEnergy) ?: sanitizeEnergy(last.energy)

            collectNearest(
                order = byBpm,
                targetValue = anchorBpm,
                used = used,
                seen = seen,
                selected = selected,
                limit = CANDIDATE_WINDOW_SIZE / 2,
                keyOf = { index -> sanitizeBpm(candidates[index].bpm) }
            )
            collectNearest(
                order = byEnergy,
                targetValue = anchorEnergy,
                used = used,
                seen = seen,
                selected = selected,
                limit = CANDIDATE_WINDOW_SIZE,
                keyOf = { index -> sanitizeEnergy(candidates[index].energy) }
            )

            if (selected.isEmpty()) {
                var fallback = 0
                while (fallback < count && used[fallback]) fallback++
                if (fallback < count) selected.add(fallback)
            }
            if (selected.isEmpty()) break

            var bestIndex = selected[0]
            var bestCost = Float.MAX_VALUE
            for (index in selected) {
                val candidate = candidates[index]
                val cost = pairTransitionCost(
                    last,
                    candidate,
                    config,
                    target,
                    semanticLookup
                )
                val isBetter = cost < bestCost - EPSILON ||
                    (abs(cost - bestCost) <= EPSILON &&
                        candidate.songId < candidates[bestIndex].songId)
                if (isBetter) {
                    bestCost = cost
                    bestIndex = index
                }
            }
            for (index in selected) seen[index] = false
            used[bestIndex] = true
            last = candidates[bestIndex]
            result.add(last)
        }

        return result
    }

    private inline fun collectNearest(
        order: List<Int>,
        targetValue: Float,
        used: BooleanArray,
        seen: BooleanArray,
        selected: MutableList<Int>,
        limit: Int,
        keyOf: (Int) -> Float
    ) {
        var low = 0
        var high = order.size
        while (low < high) {
            val mid = (low + high) ushr 1
            if (keyOf(order[mid]) < targetValue) {
                low = mid + 1
            } else {
                high = mid
            }
        }
        var left = low - 1
        var right = low
        var added = 0
        while (added < limit && (left >= 0 || right < order.size)) {
            val pickLeft = when {
                left < 0 -> false
                right >= order.size -> true
                else -> {
                    val leftDelta = abs(keyOf(order[left]) - targetValue)
                    val rightDelta = abs(keyOf(order[right]) - targetValue)
                    leftDelta <= rightDelta
                }
            }
            val index = if (pickLeft) order[left--] else order[right++]
            if (used[index] || seen[index]) continue
            seen[index] = true
            selected.add(index)
            added++
        }
    }

    private fun refineWithSwaps(
        ordered: List<TrackAudioProfile>,
        config: SmartReorderConfig,
        fixedPrefix: Int,
        semanticLookup: SemanticDistanceLookup
    ): List<TrackAudioProfile> {
        if (ordered.size <= fixedPrefix + 1) return ordered

        val current = ordered.toMutableList()
        var iterations = 0

        while (iterations < MAX_REFINEMENT_ITERATIONS) {
            iterations++
            var bestI = -1
            var bestJ = -1
            var bestDelta = -EPSILON

            for (i in fixedPrefix until current.size - 1) {
                for (j in i + 1 until current.size) {
                    val affected = affectedEdges(i, j, current.size)
                    var oldCost = 0f
                    for (edge in affected) {
                        oldCost += pairTransitionCost(current[edge], current[edge + 1], config, null, semanticLookup)
                    }
                    swap(current, i, j)
                    var newCost = 0f
                    for (edge in affected) {
                        newCost += pairTransitionCost(current[edge], current[edge + 1], config, null, semanticLookup)
                    }
                    swap(current, i, j)
                    val delta = newCost - oldCost
                    if (delta < bestDelta) {
                        bestDelta = delta
                        bestI = i
                        bestJ = j
                    }
                }
            }

            if (bestI < 0) break
            swap(current, bestI, bestJ)
        }

        return current
    }

    /**
     * Bounded swap refinement for large libraries: only nearby swaps are evaluated and only
     * the affected neighbor edges are re-scored, keeping refinement O(n * window).
     */
    private fun refineWithBoundedSwaps(
        ordered: List<TrackAudioProfile>,
        config: SmartReorderConfig,
        fixedPrefix: Int,
        semanticLookup: SemanticDistanceLookup
    ): List<TrackAudioProfile> {
        if (ordered.size <= fixedPrefix + 1) return ordered
        val current = ordered.toMutableList()
        var pass = 0
        while (pass < BOUNDED_REFINEMENT_PASSES) {
            pass++
            var improved = false
            for (i in fixedPrefix until current.size - 1) {
                var bestJ = -1
                var bestDelta = -EPSILON
                val maxJ = minOf(i + BOUNDED_SWAP_WINDOW, current.size - 1)
                for (j in i + 1..maxJ) {
                    val affected = affectedEdges(i, j, current.size)
                    var oldCost = 0f
                    for (edge in affected) {
                        oldCost += pairTransitionCost(
                            current[edge],
                            current[edge + 1],
                            config,
                            null,
                            semanticLookup
                        )
                    }
                    swap(current, i, j)
                    var newCost = 0f
                    for (edge in affected) {
                        newCost += pairTransitionCost(
                            current[edge],
                            current[edge + 1],
                            config,
                            null,
                            semanticLookup
                        )
                    }
                    swap(current, i, j)
                    val delta = newCost - oldCost
                    if (delta < bestDelta) {
                        bestDelta = delta
                        bestJ = j
                    }
                }
                if (bestJ >= 0) {
                    swap(current, i, bestJ)
                    improved = true
                }
            }
            if (!improved) break
        }
        return current
    }

    private fun affectedEdges(i: Int, j: Int, size: Int): IntArray {
        val edges = IntArray(4)
        var count = 0
        fun add(edge: Int) {
            if (edge < 0 || edge >= size - 1) return
            for (index in 0 until count) {
                if (edges[index] == edge) return
            }
            edges[count++] = edge
        }
        add(i - 1)
        add(i)
        add(j - 1)
        add(j)
        return edges.copyOf(count)
    }

    private fun swap(list: MutableList<TrackAudioProfile>, i: Int, j: Int) {
        val tmp = list[i]
        list[i] = list[j]
        list[j] = tmp
    }

    private fun totalChainCost(
        tracks: List<TrackAudioProfile>,
        config: SmartReorderConfig,
        semanticBySongId: Map<String, TrackSemanticProfile>
    ): Float {
        var total = 0f
        for (i in 0 until tracks.size - 1) {
            total += transitionCost(
                tracks[i],
                tracks[i + 1],
                config,
                fromSemantic = semanticBySongId[tracks[i].songId],
                toSemantic = semanticBySongId[tracks[i + 1].songId]
            )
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

    private fun sanitizeBpm(bpm: Float): Float =
        if (bpm.isFinite() && bpm > 0f) bpm else 0f

    private fun sanitizeLufs(lufs: Float): Float =
        if (lufs.isFinite()) lufs else -14f

    private fun rawBpmDelta(fromBpm: Float, toBpm: Float): Float? {
        if (!fromBpm.isFinite() || !toBpm.isFinite() || fromBpm <= 0f || toBpm <= 0f) return null
        return abs(fromBpm - toBpm)
    }

    private fun isHalfDoubleTimeTransition(fromBpm: Float, toBpm: Float): Boolean {
        if (!fromBpm.isFinite() || !toBpm.isFinite() || fromBpm <= 0f || toBpm <= 0f) return false
        val direct = abs(fromBpm - toBpm)
        val halfDouble = minOf(abs(fromBpm - 2f * toBpm), abs(fromBpm - 0.5f * toBpm))
        return halfDouble + EPSILON < direct && halfDouble <= LARGE_BPM_JUMP_THRESHOLD
    }

    private fun isUnknownArtistPlaceholder(value: String): Boolean {
        val trimmed = value.trim()
        return trimmed.isEmpty() ||
            trimmed.equals("<unknown>", ignoreCase = true) ||
            trimmed.equals("unknown", ignoreCase = true) ||
            trimmed.equals("unknown artist", ignoreCase = true)
    }

    private fun isUnknownTitlePlaceholder(value: String): Boolean {
        val trimmed = value.trim()
        return trimmed.isEmpty() ||
            trimmed.equals("<unknown>", ignoreCase = true) ||
            trimmed.equals("unknown", ignoreCase = true) ||
            trimmed.equals("unknown title", ignoreCase = true)
    }

    private const val EPSILON = 1e-6f
}

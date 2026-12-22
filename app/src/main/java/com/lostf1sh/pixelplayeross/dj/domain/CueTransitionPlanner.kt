package com.lostf1sh.pixelplayeross.dj.domain

import com.lostf1sh.pixelplayeross.data.model.Curve
import com.lostf1sh.pixelplayeross.data.model.TransitionMode
import com.lostf1sh.pixelplayeross.data.model.TransitionSettings
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.math.sin

data class CueTransitionPlan(
    val settings: TransitionSettings,
    val transitionPointMs: Long,
    val incomingStartPositionMs: Long,
    val resolvedPreset: TransitionPreset,
    val useBassSwap: Boolean,
    val useEqualPower: Boolean = false,
    val useRideTakeover: Boolean = false,
    val takeoverProgress: Float = 0.55f,
    val incomingTempoRatio: Float = 1f,
    val incomingGainScale: Float?
)

data class DjMixFrame(
    val volOut: Float,
    val volIn: Float,
    val outHighPassMix: Float,
    val inHighPassMix: Float
)

/**
 * Pure 3-stage DJ "Ride & Takeover" curve evaluator:
 * - Stage 1 (Ride Together): incoming glides in under a strong outgoing track (incoming sub-bass tucked).
 * - Stage 2 (The Takeover): incoming lifts to 100% right on its drop while bass swaps smoothly and outgoing steps back.
 * - Stage 3 (Gentle Tail Glide): incoming owns the stage at 100% while outgoing glides smoothly to 0%.
 */
object DjMixCurve {

    const val MAX_HIGH_PASS_MIX = 0.95f

    fun evaluate(
        progress: Float,
        takeoverProgress: Float = 0.55f,
        bassSwap: Boolean = true
    ): DjMixFrame {
        val p = progress.coerceIn(0f, 1f)
        val takeover = takeoverProgress.coerceIn(0.35f, 0.72f)
        val rideEnd = (takeover - 0.12f).coerceIn(0.20f, 0.58f)
        val takeoverEnd = (takeover + 0.10f).coerceIn(rideEnd + 0.14f, 0.85f)

        val volIn = when {
            p <= rideEnd -> {
                val u = (p / rideEnd).coerceIn(0f, 1f)
                (0.78 * sin(u * PI * 0.5)).toFloat()
            }
            p <= takeoverEnd -> {
                val u = ((p - rideEnd) / (takeoverEnd - rideEnd)).coerceIn(0f, 1f)
                0.78f + 0.22f * smoothstep(u)
            }
            else -> 1f
        }.coerceIn(0f, 1f)

        val volOut = when {
            p <= rideEnd -> {
                val u = (p / rideEnd).coerceIn(0f, 1f)
                1f - 0.14f * smoothstep(u)
            }
            p <= takeoverEnd -> {
                val u = ((p - rideEnd) / (takeoverEnd - rideEnd)).coerceIn(0f, 1f)
                0.86f - 0.36f * smoothstep(u)
            }
            else -> {
                val u = ((p - takeoverEnd) / (1f - takeoverEnd)).coerceIn(0f, 1f)
                (0.50 * cos(u * PI * 0.5)).toFloat()
            }
        }.coerceIn(0f, 1f)

        val outHp: Float
        val inHp: Float
        if (!bassSwap) {
            outHp = 0f
            inHp = 0f
        } else when {
            p <= rideEnd -> {
                outHp = 0f
                inHp = MAX_HIGH_PASS_MIX
            }
            p >= takeoverEnd -> {
                outHp = MAX_HIGH_PASS_MIX
                inHp = 0f
            }
            else -> {
                val t = ((p - rideEnd) / (takeoverEnd - rideEnd)).coerceIn(0f, 1f)
                val angle = t * (PI * 0.5)
                outHp = (1.0 - cos(angle)).toFloat() * MAX_HIGH_PASS_MIX
                inHp = (1.0 - sin(angle)).toFloat() * MAX_HIGH_PASS_MIX
            }
        }

        return DjMixFrame(
            volOut = volOut,
            volIn = volIn,
            outHighPassMix = outHp.coerceIn(0f, MAX_HIGH_PASS_MIX),
            inHighPassMix = inHp.coerceIn(0f, MAX_HIGH_PASS_MIX)
        )
    }

    private fun smoothstep(x: Float): Float {
        val c = x.coerceIn(0f, 1f)
        return c * c * (3f - 2f * c)
    }
}

/**
 * Pure cue-aligned transition planner. Uses v4 3-zone intro/outro cues (audioStartMs, introEndMs,
 * outroStartMs, audioEndMs, kick beat phases) plus BPM, Camelot key, energy, and LUFS to build
 * phrase-locked Ride & Takeover blends with optional pitch-preserved tempo sync.
 */
object CueTransitionPlanner {

    const val TARGET_LUFS = -14.0f
    private const val MAX_LUFS_ATTENUATION_DB = -6.0f
    private const val LUFS_DEADBAND_DB = -0.3f

    private const val MIN_TEMPO_RATIO = 0.94f
    private const val MAX_TEMPO_RATIO = 1.06f
    private const val TEMPO_DEADBAND = 0.005f

    private const val MAX_PHRASE_BLEND_MS = 11_000L
    private const val MAX_FADE_PRESET_MS = 8_500L
    private const val MAX_TRACK_FADE_FRACTION = 0.25f
    private const val BEATS_PER_BAR = 4

    fun plan(
        outgoing: TrackAudioProfile?,
        incoming: TrackAudioProfile?,
        baseSettings: TransitionSettings,
        trackDurationMs: Long,
        preset: TransitionPreset,
        minFadeMs: Long,
        guardWindowMs: Long,
        bassSwapEnabled: Boolean,
        lufsMatchEnabled: Boolean
    ): CueTransitionPlan? {
        if (outgoing == null && incoming == null) return null
        if (trackDurationMs < minFadeMs + guardWindowMs) return null

        val resolvedPreset = if (preset == TransitionPreset.AUTO) {
            resolveAutoPreset(outgoing, incoming)
        } else {
            preset
        }

        val outProfile = outgoing
        val inProfile = incoming
        val outgoingHasV4 = outgoing != null && outgoing.analysisVersion >= DJ_ANALYSIS_VERSION
        val incomingHasV4 = incoming != null && incoming.analysisVersion >= DJ_ANALYSIS_VERSION

        val effectiveEndMs = resolveEffectiveEndMs(outgoing, outgoingHasV4, trackDurationMs)
        val incomingStartMs = resolveIncomingStartMs(incoming, incomingHasV4)
        val incomingIntroMs = if (incomingHasV4 && incoming != null && incoming.introEndMs > incomingStartMs) {
            (incoming.introEndMs - incomingStartMs).coerceIn(0L, 14_000L)
        } else {
            0L
        }
        val outgoingOutroMs = if (
            outgoingHasV4 &&
            outgoing.outroStartMs > 0L &&
            outgoing.outroStartMs < effectiveEndMs
        ) {
            (effectiveEndMs - outgoing.outroStartMs).coerceIn(0L, 16_000L)
        } else {
            0L
        }

        val tempoRatio = computeIncomingTempoRatio(outgoing?.bpm, incoming?.bpm, resolvedPreset)

        val maxFadeByDuration = (effectiveEndMs - guardWindowMs).coerceAtLeast(minFadeMs)
        val maxFadeByFraction = (trackDurationMs * MAX_TRACK_FADE_FRACTION)
            .roundToLong()
            .coerceAtLeast(minFadeMs)
        val presetMaxFade = when (resolvedPreset) {
            TransitionPreset.BLEND, TransitionPreset.RISE -> MAX_PHRASE_BLEND_MS
            TransitionPreset.FADE, TransitionPreset.AUTO -> MAX_FADE_PRESET_MS
            TransitionPreset.SLAM -> 1_200L
        }
        val maxFadeMs = minOf(presetMaxFade, maxFadeByDuration, maxFadeByFraction)

        val rawFadeMs = targetFadeDurationMs(
            preset = resolvedPreset,
            outgoing = outgoing,
            outgoingOutroMs = outgoingOutroMs,
            incomingIntroMs = incomingIntroMs
        )
        val fadeMs = rawFadeMs.coerceIn(minFadeMs, maxFadeMs)

        val (curveIn, curveOut) = when (resolvedPreset) {
            TransitionPreset.BLEND -> Curve.S_CURVE to Curve.S_CURVE
            TransitionPreset.RISE -> Curve.S_CURVE to Curve.S_CURVE
            TransitionPreset.FADE -> Curve.S_CURVE to Curve.S_CURVE
            TransitionPreset.SLAM -> Curve.LOG to Curve.EXP
            TransitionPreset.AUTO -> Curve.S_CURVE to Curve.S_CURVE
        }

        val useRideTakeover = resolvedPreset != TransitionPreset.SLAM && fadeMs >= 2_200L
        val useEqualPower = !useRideTakeover &&
            (resolvedPreset == TransitionPreset.BLEND || resolvedPreset == TransitionPreset.RISE)

        val takeoverProgress = computeTakeoverProgress(
            incomingIntroMs = incomingIntroMs,
            outgoingOutroMs = outgoingOutroMs,
            fadeMs = fadeMs,
            tempoRatio = tempoRatio
        )

        val baseTransitionPointMs = (effectiveEndMs - fadeMs)
            .coerceIn(0L, (trackDurationMs - fadeMs - guardWindowMs).coerceAtLeast(0L))

        val transitionPointMs = if (
            useRideTakeover &&
            (resolvedPreset == TransitionPreset.BLEND || resolvedPreset == TransitionPreset.RISE) &&
            outProfile != null && inProfile != null &&
            outgoingHasV4 && incomingHasV4
        ) {
            alignTransitionPointToBeat(
                baseTransitionPointMs = baseTransitionPointMs,
                outgoing = outProfile,
                incoming = inProfile,
                incomingStartMs = incomingStartMs,
                tempoRatio = tempoRatio,
                minAllowedMs = (effectiveEndMs - maxFadeMs).coerceAtLeast(0L),
                maxAllowedMs = (trackDurationMs - fadeMs - guardWindowMs).coerceAtLeast(0L)
            )
        } else {
            baseTransitionPointMs
        }

        val useBassSwap = bassSwapEnabled &&
            (resolvedPreset == TransitionPreset.BLEND || resolvedPreset == TransitionPreset.RISE) &&
            fadeMs >= 2_000L

        val incomingGainScale = if (lufsMatchEnabled) {
            computeTargetGainScale(incoming?.lufs)
        } else {
            null
        }

        return CueTransitionPlan(
            settings = baseSettings.copy(
                mode = TransitionMode.OVERLAP,
                durationMs = fadeMs.toInt(),
                curveIn = curveIn,
                curveOut = curveOut
            ),
            transitionPointMs = transitionPointMs,
            incomingStartPositionMs = incomingStartMs,
            resolvedPreset = resolvedPreset,
            useBassSwap = useBassSwap,
            useEqualPower = useEqualPower,
            useRideTakeover = useRideTakeover,
            takeoverProgress = takeoverProgress,
            incomingTempoRatio = tempoRatio,
            incomingGainScale = incomingGainScale
        )
    }

    internal fun resolveAutoPreset(
        outgoing: TrackAudioProfile?,
        incoming: TrackAudioProfile?
    ): TransitionPreset {
        val outEnergy = outgoing?.energy?.takeIf { it.isFinite() } ?: 0.5f
        val inEnergy = incoming?.energy?.takeIf { it.isFinite() } ?: 0.5f
        val maxEnergy = maxOf(outEnergy, inEnergy)

        if (maxEnergy < 0.32f) {
            return TransitionPreset.FADE
        }

        val bpmDist = foldedBpmDistance(outgoing?.bpm, incoming?.bpm)
        val keyCost = CamelotWheel.normalizedKeyCost(outgoing?.camelotKey, incoming?.camelotKey)

        if (inEnergy - outEnergy >= 0.22f && (bpmDist == null || bpmDist <= 0.14f)) {
            return TransitionPreset.RISE
        }

        if (bpmDist != null && bpmDist <= 0.10f && keyCost <= 0.55f) {
            return TransitionPreset.BLEND
        }

        if (bpmDist != null && bpmDist > 0.16f && maxEnergy >= 0.74f) {
            return TransitionPreset.SLAM
        }

        return TransitionPreset.FADE
    }

    internal fun computeIncomingTempoRatio(
        outgoingBpm: Float?,
        incomingBpm: Float?,
        preset: TransitionPreset
    ): Float {
        if (preset != TransitionPreset.BLEND && preset != TransitionPreset.RISE) return 1f
        if (outgoingBpm == null || incomingBpm == null) return 1f
        if (!outgoingBpm.isFinite() || !incomingBpm.isFinite()) return 1f
        if (outgoingBpm !in 65f..170f || incomingBpm !in 65f..170f) return 1f

        val rawRatio = outgoingBpm / incomingBpm
        val octaves = (ln(rawRatio.toDouble()) / ln(2.0)).roundToInt()
        val foldedRatio = (rawRatio / 2.0.pow(octaves)).toFloat()
        if (!foldedRatio.isFinite() || foldedRatio !in MIN_TEMPO_RATIO..MAX_TEMPO_RATIO) return 1f
        if (abs(foldedRatio - 1f) < TEMPO_DEADBAND) return 1f
        return foldedRatio
    }

    private fun resolveEffectiveEndMs(
        outgoing: TrackAudioProfile?,
        outgoingHasV4: Boolean,
        trackDurationMs: Long
    ): Long {
        if (!outgoingHasV4 || outgoing == null) return trackDurationMs
        val audioEnd = outgoing.audioEndMs
        val minEnd = maxOf((trackDurationMs * 0.70f).roundToLong(), trackDurationMs - 24_000L)
            .coerceAtLeast(0L)
        if (audioEnd !in minEnd..trackDurationMs) return trackDurationMs
        return audioEnd
    }

    private fun resolveIncomingStartMs(
        incoming: TrackAudioProfile?,
        incomingHasV4: Boolean
    ): Long {
        if (!incomingHasV4 || incoming == null) return 0L
        val maxTrim = if (incoming.durationMs > 0L) {
            minOf(8_000L, incoming.durationMs / 6L)
        } else {
            8_000L
        }
        val start = incoming.audioStartMs
        return if (start in 1L..maxTrim) start else 0L
    }

    private fun targetFadeDurationMs(
        preset: TransitionPreset,
        outgoing: TrackAudioProfile?,
        outgoingOutroMs: Long,
        incomingIntroMs: Long
    ): Long {
        if (preset == TransitionPreset.SLAM) return 1_000L

        val hasRealPhraseEdges = outgoingOutroMs >= 3_000L && incomingIntroMs >= 2_500L
        val hasOutroEdge = outgoingOutroMs >= 3_500L
        val hasIntroEdge = incomingIntroMs >= 3_500L

        val desiredMs = when (preset) {
            TransitionPreset.BLEND -> when {
                hasRealPhraseEdges -> maxOf(outgoingOutroMs, incomingIntroMs + 2_500L)
                    .coerceIn(5_000L, MAX_PHRASE_BLEND_MS)
                hasOutroEdge -> minOf(outgoingOutroMs, 6_500L).coerceAtLeast(4_200L)
                hasIntroEdge -> minOf(incomingIntroMs + 1_500L, 6_500L).coerceAtLeast(4_200L)
                else -> 4_400L
            }
            TransitionPreset.RISE -> when {
                hasRealPhraseEdges -> maxOf(outgoingOutroMs, incomingIntroMs + 2_000L)
                    .coerceIn(4_000L, 9_000L)
                hasOutroEdge || hasIntroEdge -> 4_800L
                else -> 3_400L
            }
            TransitionPreset.FADE, TransitionPreset.AUTO -> when {
                hasRealPhraseEdges -> minOf(maxOf(outgoingOutroMs, incomingIntroMs + 2_000L), MAX_FADE_PRESET_MS)
                    .coerceAtLeast(4_500L)
                hasOutroEdge -> minOf(outgoingOutroMs, 6_000L).coerceAtLeast(3_800L)
                hasIntroEdge -> minOf(incomingIntroMs + 1_200L, 6_000L).coerceAtLeast(3_800L)
                else -> 3_800L
            }
            TransitionPreset.SLAM -> 1_000L
        }

        if (preset != TransitionPreset.BLEND && preset != TransitionPreset.RISE) {
            return desiredMs
        }

        val bpm = outgoing?.bpm?.takeIf { it.isFinite() && it in 65f..170f } ?: return desiredMs
        val barMs = BEATS_PER_BAR * 60_000.0 / bpm
        val maxBars = if (hasRealPhraseEdges) 6 else 3
        val bars = (desiredMs / barMs).roundToInt().coerceIn(1, maxBars)
        return (bars * barMs).roundToLong().coerceIn(3_200L, MAX_PHRASE_BLEND_MS)
    }

    private fun computeTakeoverProgress(
        incomingIntroMs: Long,
        outgoingOutroMs: Long,
        fadeMs: Long,
        tempoRatio: Float
    ): Float {
        if (fadeMs <= 0L) return 0.55f
        if (incomingIntroMs >= 2_000L) {
            val safeRatio = tempoRatio.coerceIn(MIN_TEMPO_RATIO, MAX_TEMPO_RATIO)
            val wallIntroMs = incomingIntroMs.toDouble() / safeRatio.toDouble()
            return (wallIntroMs / fadeMs.toDouble()).toFloat().coerceIn(0.38f, 0.72f)
        }
        return if (outgoingOutroMs >= 3_500L) 0.44f else 0.52f
    }

    private fun alignTransitionPointToBeat(
        baseTransitionPointMs: Long,
        outgoing: TrackAudioProfile,
        incoming: TrackAudioProfile,
        incomingStartMs: Long,
        tempoRatio: Float,
        minAllowedMs: Long,
        maxAllowedMs: Long
    ): Long {
        if (outgoing.outroBeatPhaseMs < 0L || incoming.introBeatPhaseMs < 0L) {
            return baseTransitionPointMs
        }
        if (!outgoing.bpm.isFinite() || outgoing.bpm !in 65f..170f) return baseTransitionPointMs
        if (!incoming.bpm.isFinite() || incoming.bpm !in 65f..170f) return baseTransitionPointMs

        val outPeriodMs = 60_000.0 / outgoing.bpm.toDouble()
        val inPeriodMs = 60_000.0 / incoming.bpm.toDouble()
        val safeRatio = tempoRatio.coerceIn(MIN_TEMPO_RATIO, MAX_TEMPO_RATIO).toDouble()

        val waitInTrackMs = ((incoming.introBeatPhaseMs - incomingStartMs) % inPeriodMs + inPeriodMs) % inPeriodMs
        val waitInWallMs = waitInTrackMs / safeRatio

        val desiredMod = ((outgoing.outroBeatPhaseMs - waitInWallMs) % outPeriodMs + outPeriodMs) % outPeriodMs
        val baseMod = ((baseTransitionPointMs % outPeriodMs) + outPeriodMs) % outPeriodMs

        var delta = desiredMod - baseMod
        if (delta > outPeriodMs * 0.5) delta -= outPeriodMs
        if (delta < -outPeriodMs * 0.5) delta += outPeriodMs

        val aligned = baseTransitionPointMs + delta.roundToLong()
        if (maxAllowedMs < minAllowedMs) return baseTransitionPointMs
        return aligned.coerceIn(minAllowedMs, maxAllowedMs)
    }

    fun computeTargetGainScale(trackLufs: Float?): Float? {
        if (trackLufs == null || !trackLufs.isFinite()) return null
        if (trackLufs !in -35f..-2f) return null

        val deltaDb = (TARGET_LUFS - trackLufs).coerceIn(MAX_LUFS_ATTENUATION_DB, 0f)
        if (deltaDb >= LUFS_DEADBAND_DB) return null
        return 10f.pow(deltaDb / 20f).coerceIn(0.50f, 1.0f)
    }

    private fun foldedBpmDistance(fromBpm: Float?, toBpm: Float?): Float? {
        if (fromBpm == null || toBpm == null) return null
        if (!fromBpm.isFinite() || !toBpm.isFinite() || fromBpm <= 0f || toBpm <= 0f) return null
        val ratio = fromBpm / toBpm
        val octaves = (ln(ratio.toDouble()) / ln(2.0)).roundToInt()
        val folded = (ratio / 2.0.pow(octaves)).toFloat()
        return abs(folded - 1f)
    }
}

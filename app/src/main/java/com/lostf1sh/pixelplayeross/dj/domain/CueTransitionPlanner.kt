package com.lostf1sh.pixelplayeross.dj.domain

import com.lostf1sh.pixelplayeross.data.model.Curve
import com.lostf1sh.pixelplayeross.data.model.TransitionMode
import com.lostf1sh.pixelplayeross.data.model.TransitionSettings
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.roundToLong

data class CueTransitionPlan(
    val settings: TransitionSettings,
    val transitionPointMs: Long,
    val incomingStartPositionMs: Long,
    val resolvedPreset: TransitionPreset,
    val useBassSwap: Boolean,
    val useEqualPower: Boolean = false,
    val incomingGainScale: Float?
)

/**
 * Pure cue-aligned transition planner. Combines cached v3 DSP metrics (BPM, Camelot key,
 * energy, LUFS, and validated tail cues) with the user's chosen TransitionPreset to shape
 * tight, musical, loudness-matched transitions without cutting songs short.
 */
object CueTransitionPlanner {

    const val TARGET_LUFS = -14.0f
    private const val MAX_LUFS_ATTENUATION_DB = -6.0f
    private const val LUFS_DEADBAND_DB = -0.3f

    private const val MIN_VALID_OUTRO_RATIO = 0.88f
    private const val MAX_VALID_OUTRO_RATIO = 0.985f
    private const val MAX_OUTRO_LEAD_MS = 10_000L
    private const val MAX_FADE_MS = 5_500L
    private const val MAX_TRACK_FADE_FRACTION = 0.20f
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

        val maxFadeByDuration = (trackDurationMs - guardWindowMs).coerceAtLeast(minFadeMs)
        val maxFadeByFraction = (trackDurationMs * MAX_TRACK_FADE_FRACTION)
            .roundToLong()
            .coerceAtLeast(minFadeMs)
        val maxFadeMs = minOf(MAX_FADE_MS, maxFadeByDuration, maxFadeByFraction)

        val rawFadeMs = targetFadeDurationMs(resolvedPreset, outgoing)
        val fadeMs = rawFadeMs.coerceIn(minFadeMs, maxFadeMs)

        val (curveIn, curveOut) = when (resolvedPreset) {
            TransitionPreset.BLEND -> Curve.S_CURVE to Curve.S_CURVE
            TransitionPreset.RISE -> Curve.S_CURVE to Curve.S_CURVE
            TransitionPreset.FADE -> Curve.S_CURVE to Curve.S_CURVE
            TransitionPreset.SLAM -> Curve.LOG to Curve.EXP
            TransitionPreset.AUTO -> Curve.S_CURVE to Curve.S_CURVE
        }

        val useEqualPower = resolvedPreset == TransitionPreset.BLEND ||
            resolvedPreset == TransitionPreset.RISE

        val defaultTransitionPoint = (trackDurationMs - fadeMs).coerceAtLeast(0L)
        val transitionPointMs = resolveTransitionPointMs(
            outgoing = outgoing,
            trackDurationMs = trackDurationMs,
            fadeMs = fadeMs,
            guardWindowMs = guardWindowMs,
            fallbackPointMs = defaultTransitionPoint
        )

        // AndroidPcmDecoder decodes a mid-track slice for tracks > 25s, so cached introEndMs
        // cannot be trusted to trim song openings. Always preserve incoming track intros from 0ms.
        val incomingStartMs = 0L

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

        if (maxEnergy < 0.38f) {
            return TransitionPreset.FADE
        }

        val bpmDist = foldedBpmDistance(outgoing?.bpm, incoming?.bpm)
        val keyCost = CamelotWheel.normalizedKeyCost(outgoing?.camelotKey, incoming?.camelotKey)

        if (inEnergy - outEnergy >= 0.22f && (bpmDist == null || bpmDist <= 0.14f)) {
            return TransitionPreset.RISE
        }

        if (bpmDist != null && bpmDist <= 0.08f && keyCost <= 0.45f) {
            return TransitionPreset.BLEND
        }

        if (bpmDist != null && bpmDist > 0.14f && maxEnergy >= 0.72f) {
            return TransitionPreset.SLAM
        }

        return TransitionPreset.FADE
    }

    private fun targetFadeDurationMs(
        preset: TransitionPreset,
        outgoing: TrackAudioProfile?
    ): Long {
        val (baseMs, minMs, maxMs, maxBars) = when (preset) {
            TransitionPreset.BLEND -> Quad(4_200L, 3_200L, 5_500L, 3)
            TransitionPreset.RISE -> Quad(3_200L, 2_400L, 4_000L, 2)
            TransitionPreset.FADE -> Quad(3_400L, 2_800L, 4_200L, 0)
            TransitionPreset.SLAM -> Quad(1_000L, 800L, 1_200L, 0)
            TransitionPreset.AUTO -> Quad(3_400L, 2_800L, 4_200L, 0)
        }

        if (maxBars <= 0) return baseMs
        val bpm = outgoing?.bpm?.takeIf { it.isFinite() && it in 60f..200f } ?: return baseMs

        val barMs = BEATS_PER_BAR * 60_000.0 / bpm
        val bars = (baseMs / barMs).roundToInt().coerceIn(1, maxBars)
        return (bars * barMs).roundToLong().coerceIn(minMs, maxMs)
    }

    private fun resolveTransitionPointMs(
        outgoing: TrackAudioProfile?,
        trackDurationMs: Long,
        fadeMs: Long,
        guardWindowMs: Long,
        fallbackPointMs: Long
    ): Long {
        val outroStart = outgoing?.outroStartMs ?: return fallbackPointMs
        if (outroStart <= 0L || outroStart >= trackDurationMs) return fallbackPointMs

        // Reject legacy mid-slice 2/3-clamped outro values and any suspiciously early cues
        // so songs never cut off tens of seconds before their real ending.
        val minAllowed = maxOf(
            (trackDurationMs * MIN_VALID_OUTRO_RATIO).roundToLong(),
            trackDurationMs - MAX_OUTRO_LEAD_MS
        )
        val maxAllowed = minOf(
            (trackDurationMs * MAX_VALID_OUTRO_RATIO).roundToLong(),
            trackDurationMs - fadeMs - guardWindowMs
        ).coerceAtLeast(0L)

        if (outroStart < minAllowed || maxAllowed < minAllowed) return fallbackPointMs
        return outroStart.coerceIn(minAllowed, maxAllowed)
            .coerceAtMost(trackDurationMs - fadeMs)
            .coerceAtLeast(0L)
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

    private data class Quad(
        val baseMs: Long,
        val minMs: Long,
        val maxMs: Long,
        val maxBars: Int
    )
}

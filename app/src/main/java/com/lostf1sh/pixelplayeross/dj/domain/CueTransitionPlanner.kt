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
    val incomingGainScale: Float?
)

/**
 * Pure cue-aligned transition planner. Combines cached v3 DSP cues (outroStartMs, introEndMs,
 * BPM, Camelot key, energy, LUFS) with the user's chosen TransitionPreset to shape musical,
 * loudness-matched transitions.
 */
object CueTransitionPlanner {

    private const val MIN_VALID_CUE_RATIO = 0.55f
    private const val MAX_VALID_OUTRO_RATIO = 0.97f
    private const val MAX_INCOMING_LEAD_TRIM_MS = 12_000L
    private const val MAX_FADE_MS = 12_000L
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

        val maxFadeMs = (trackDurationMs - guardWindowMs).coerceAtLeast(minFadeMs)
        val rawFadeMs = targetFadeDurationMs(resolvedPreset, outgoing, baseSettings.durationMs.toLong())
        val fadeMs = rawFadeMs.coerceIn(minFadeMs, minOf(MAX_FADE_MS, maxFadeMs))

        val (curveIn, curveOut) = when (resolvedPreset) {
            TransitionPreset.BLEND -> Curve.S_CURVE to Curve.S_CURVE
            TransitionPreset.RISE -> Curve.EXP to Curve.S_CURVE
            TransitionPreset.FADE -> Curve.S_CURVE to Curve.LOG
            TransitionPreset.SLAM -> Curve.LINEAR to Curve.LINEAR
            TransitionPreset.AUTO -> Curve.S_CURVE to Curve.S_CURVE
        }

        val defaultTransitionPoint = (trackDurationMs - fadeMs).coerceAtLeast(0L)
        val transitionPointMs = resolveTransitionPointMs(
            outgoing = outgoing,
            trackDurationMs = trackDurationMs,
            fadeMs = fadeMs,
            guardWindowMs = guardWindowMs,
            fallbackPointMs = defaultTransitionPoint
        )

        val incomingStartMs = resolveIncomingStartMs(
            incoming = incoming,
            fadeMs = fadeMs,
            preset = resolvedPreset
        )

        val useBassSwap = bassSwapEnabled &&
            (resolvedPreset == TransitionPreset.BLEND || resolvedPreset == TransitionPreset.RISE) &&
            fadeMs >= 2_500L

        val incomingGainScale = if (lufsMatchEnabled) {
            computeIncomingGainScale(outgoing?.lufs, incoming?.lufs)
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

        if (maxEnergy < 0.36f) {
            return TransitionPreset.FADE
        }

        if (inEnergy - outEnergy >= 0.22f) {
            return TransitionPreset.RISE
        }

        val bpmDist = foldedBpmDistance(outgoing?.bpm, incoming?.bpm)
        val keyCost = CamelotWheel.normalizedKeyCost(outgoing?.camelotKey, incoming?.camelotKey)

        if (bpmDist != null && bpmDist <= 0.06f && keyCost <= 0.40f) {
            return TransitionPreset.BLEND
        }

        if (bpmDist != null && bpmDist > 0.14f && maxEnergy >= 0.72f) {
            return TransitionPreset.SLAM
        }

        return TransitionPreset.BLEND
    }

    private fun targetFadeDurationMs(
        preset: TransitionPreset,
        outgoing: TrackAudioProfile?,
        baseDurationMs: Long
    ): Long {
        val targetMs = when (preset) {
            TransitionPreset.BLEND -> maxOf(baseDurationMs, 6_000L).coerceAtMost(9_500L)
            TransitionPreset.RISE -> 4_000L
            TransitionPreset.FADE -> maxOf(baseDurationMs, 4_500L).coerceAtMost(6_500L)
            TransitionPreset.SLAM -> 1_200L
            TransitionPreset.AUTO -> baseDurationMs
        }

        val bpm = outgoing?.bpm?.takeIf { it.isFinite() && it in 60f..200f } ?: return targetMs
        if (preset == TransitionPreset.SLAM) return targetMs

        val barMs = BEATS_PER_BAR * 60_000.0 / bpm
        val bars = (targetMs / barMs).roundToInt().coerceIn(1, 4)
        return (bars * barMs).roundToLong()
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

        val minAllowed = (trackDurationMs * MIN_VALID_CUE_RATIO).roundToLong()
        val maxAllowed = minOf(
            (trackDurationMs * MAX_VALID_OUTRO_RATIO).roundToLong(),
            trackDurationMs - fadeMs - guardWindowMs
        ).coerceAtLeast(0L)

        if (outroStart < minAllowed || maxAllowed <= 0L) return fallbackPointMs
        return outroStart.coerceIn(minAllowed, maxOf(minAllowed, maxAllowed))
            .coerceAtMost(trackDurationMs - fadeMs)
            .coerceAtLeast(0L)
    }

    private fun resolveIncomingStartMs(
        incoming: TrackAudioProfile?,
        fadeMs: Long,
        preset: TransitionPreset
    ): Long {
        if (preset == TransitionPreset.FADE) return 0L
        val introEnd = incoming?.introEndMs ?: return 0L
        val duration = incoming.durationMs
        if (introEnd <= 0L || (duration > 0L && introEnd >= duration / 2L)) return 0L

        val leadIn = introEnd - fadeMs
        if (leadIn < 1_500L) return 0L
        return leadIn.coerceIn(0L, MAX_INCOMING_LEAD_TRIM_MS)
    }

    internal fun computeIncomingGainScale(outgoingLufs: Float?, incomingLufs: Float?): Float? {
        if (outgoingLufs == null || incomingLufs == null) return null
        if (!outgoingLufs.isFinite() || !incomingLufs.isFinite()) return null
        if (outgoingLufs !in -35f..-2f || incomingLufs !in -35f..-2f) return null

        val deltaDb = (outgoingLufs - incomingLufs).coerceIn(-6f, 0f)
        if (deltaDb >= -0.3f) return null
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

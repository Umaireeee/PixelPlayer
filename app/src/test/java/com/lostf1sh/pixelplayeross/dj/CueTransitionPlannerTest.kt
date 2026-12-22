package com.lostf1sh.pixelplayeross.dj

import com.lostf1sh.pixelplayeross.data.model.TransitionSettings
import com.lostf1sh.pixelplayeross.dj.domain.CamelotKey
import com.lostf1sh.pixelplayeross.dj.domain.CamelotMode
import com.lostf1sh.pixelplayeross.dj.domain.CueTransitionPlanner
import com.lostf1sh.pixelplayeross.dj.domain.DJ_ANALYSIS_VERSION
import com.lostf1sh.pixelplayeross.dj.domain.DjMixCurve
import com.lostf1sh.pixelplayeross.dj.domain.TrackAudioProfile
import com.lostf1sh.pixelplayeross.dj.domain.TransitionPreset
import kotlin.math.abs
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CueTransitionPlannerTest {

    private fun track(
        id: String,
        bpm: Float = 120f,
        key: CamelotKey = CamelotKey(8, CamelotMode.A),
        energy: Float = 0.65f,
        lufs: Float = -14f,
        durationMs: Long = 200_000L,
        introEndMs: Long = 10_000L,
        outroStartMs: Long = 192_000L,
        analysisVersion: Int = DJ_ANALYSIS_VERSION,
        audioStartMs: Long = 0L,
        audioEndMs: Long = 0L,
        introBeatPhaseMs: Long = -1L,
        outroBeatPhaseMs: Long = -1L
    ) = TrackAudioProfile(
        songId = id,
        bpm = bpm,
        camelotKey = key,
        energy = energy,
        lufs = lufs,
        durationMs = durationMs,
        introEndMs = introEndMs,
        outroStartMs = outroStartMs,
        peakDropMs = 60_000L,
        analysisVersion = analysisVersion,
        audioStartMs = audioStartMs,
        audioEndMs = audioEndMs,
        introBeatPhaseMs = introBeatPhaseMs,
        outroBeatPhaseMs = outroBeatPhaseMs
    )

    @Test
    fun `AUTO chooses phrase-locked Ride and Takeover BLEND with bass swap and tempo sync`() {
        val outgoing = track(id = "a", bpm = 120f, energy = 0.65f, outroStartMs = 192_000L)
        val incoming = track(id = "b", bpm = 122f, energy = 0.68f, introEndMs = 12_000L)

        val plan = CueTransitionPlanner.plan(
            outgoing = outgoing,
            incoming = incoming,
            baseSettings = TransitionSettings(durationMs = 9000),
            trackDurationMs = 200_000L,
            preset = TransitionPreset.AUTO,
            minFadeMs = 500L,
            guardWindowMs = 150L,
            bassSwapEnabled = true,
            lufsMatchEnabled = true
        )

        assertNotNull(plan)
        assertEquals(TransitionPreset.BLEND, plan!!.resolvedPreset)
        assertTrue(plan.useBassSwap)
        assertTrue(plan.useRideTakeover)
        assertFalse(plan.useEqualPower)
        assertTrue(plan.settings.durationMs in 5_000..11_000, "Unexpected fadeMs=${plan.settings.durationMs}")
        assertEquals(
            200_000L - plan.settings.durationMs.toLong() - 150L,
            plan.transitionPointMs
        )
        assertEquals(0L, plan.incomingStartPositionMs)
        assertTrue(abs(plan.incomingTempoRatio - (120f / 122f)) < 0.0005f)
        assertTrue(abs(plan.takeoverProgress - 0.72f) < 0.0005f)
        assertNull(plan.incomingGainScale)
    }

    @Test
    fun `legacy 2-3 clamped outro cue is rejected so songs never cut off early`() {
        // 2:18 song (138,000 ms) with legacy v3 mid-slice 2/3 outroStartMs (92,000 ms = 1:32)
        val outgoing = track(
            id = "short218",
            bpm = 120f,
            energy = 0.65f,
            durationMs = 138_000L,
            outroStartMs = 92_000L,
            analysisVersion = DJ_ANALYSIS_VERSION - 1
        )
        val incoming = track(id = "next", bpm = 121f, energy = 0.65f)

        val plan = CueTransitionPlanner.plan(
            outgoing = outgoing,
            incoming = incoming,
            baseSettings = TransitionSettings(durationMs = 4000),
            trackDurationMs = 138_000L,
            preset = TransitionPreset.AUTO,
            minFadeMs = 500L,
            guardWindowMs = 150L,
            bassSwapEnabled = true,
            lufsMatchEnabled = true
        )

        assertNotNull(plan)
        val expectedFallback = 138_000L - plan!!.settings.durationMs.toLong() - 150L
        assertEquals(expectedFallback, plan.transitionPointMs)
        assertTrue(plan.transitionPointMs >= 131_000L, "Song cut off too early at ${plan.transitionPointMs}")
    }

    @Test
    fun `AUTO chooses FADE without bass swap for quiet acoustic tracks and mismatched keys`() {
        val quietOut = track(id = "a", bpm = 82f, energy = 0.25f)
        val quietIn = track(id = "b", bpm = 84f, energy = 0.28f)

        val quietPlan = CueTransitionPlanner.plan(
            outgoing = quietOut,
            incoming = quietIn,
            baseSettings = TransitionSettings(durationMs = 3000),
            trackDurationMs = 200_000L,
            preset = TransitionPreset.AUTO,
            minFadeMs = 500L,
            guardWindowMs = 150L,
            bassSwapEnabled = true,
            lufsMatchEnabled = true
        )

        assertNotNull(quietPlan)
        assertEquals(TransitionPreset.FADE, quietPlan!!.resolvedPreset)
        assertFalse(quietPlan.useBassSwap)
        assertFalse(quietPlan.useEqualPower)
        assertEquals(0L, quietPlan.incomingStartPositionMs)
        assertEquals(1f, quietPlan.incomingTempoRatio)

        val clashOut = track(id = "c1", bpm = 95f, key = CamelotKey(1, CamelotMode.A), energy = 0.60f)
        val clashIn = track(id = "c2", bpm = 112f, key = CamelotKey(7, CamelotMode.B), energy = 0.62f)
        val clashPlan = CueTransitionPlanner.plan(
            outgoing = clashOut,
            incoming = clashIn,
            baseSettings = TransitionSettings(durationMs = 4000),
            trackDurationMs = 200_000L,
            preset = TransitionPreset.AUTO,
            minFadeMs = 500L,
            guardWindowMs = 150L,
            bassSwapEnabled = true,
            lufsMatchEnabled = true
        )
        assertNotNull(clashPlan)
        assertEquals(TransitionPreset.FADE, clashPlan!!.resolvedPreset)
        assertFalse(clashPlan.useBassSwap)
        assertEquals(1f, clashPlan.incomingTempoRatio)
    }

    @Test
    fun `LUFS match uses fixed -14 LUFS target without staircasing or digital boost`() {
        val quietOut = track(id = "q", lufs = -16f)
        val loudOut = track(id = "l8a", lufs = -8f)
        val loudIn8 = track(id = "l8", lufs = -8f)
        val loudIn10 = track(id = "l10", lufs = -10f)
        val nearTarget = track(id = "near", lufs = -13.8f)

        val quietToLoud = CueTransitionPlanner.plan(
            outgoing = quietOut,
            incoming = loudIn8,
            baseSettings = TransitionSettings(durationMs = 4000),
            trackDurationMs = 200_000L,
            preset = TransitionPreset.BLEND,
            minFadeMs = 500L,
            guardWindowMs = 150L,
            bassSwapEnabled = true,
            lufsMatchEnabled = true
        )
        val loudToLoud = CueTransitionPlanner.plan(
            outgoing = loudOut,
            incoming = loudIn8,
            baseSettings = TransitionSettings(durationMs = 4000),
            trackDurationMs = 200_000L,
            preset = TransitionPreset.BLEND,
            minFadeMs = 500L,
            guardWindowMs = 150L,
            bassSwapEnabled = true,
            lufsMatchEnabled = true
        )
        assertNotNull(quietToLoud?.incomingGainScale)
        assertEquals(quietToLoud!!.incomingGainScale, loudToLoud!!.incomingGainScale)
        assertTrue(quietToLoud.incomingGainScale!! in 0.49f..0.52f)

        val loud10Plan = CueTransitionPlanner.plan(
            outgoing = loudOut,
            incoming = loudIn10,
            baseSettings = TransitionSettings(durationMs = 4000),
            trackDurationMs = 200_000L,
            preset = TransitionPreset.BLEND,
            minFadeMs = 500L,
            guardWindowMs = 150L,
            bassSwapEnabled = true,
            lufsMatchEnabled = true
        )
        assertNotNull(loud10Plan?.incomingGainScale)
        assertTrue(loud10Plan!!.incomingGainScale!! in 0.62f..0.64f)

        val quieterInPlan = CueTransitionPlanner.plan(
            outgoing = loudOut,
            incoming = quietOut,
            baseSettings = TransitionSettings(durationMs = 4000),
            trackDurationMs = 200_000L,
            preset = TransitionPreset.BLEND,
            minFadeMs = 500L,
            guardWindowMs = 150L,
            bassSwapEnabled = true,
            lufsMatchEnabled = true
        )
        assertNull(quieterInPlan?.incomingGainScale)

        val deadbandPlan = CueTransitionPlanner.plan(
            outgoing = loudOut,
            incoming = nearTarget,
            baseSettings = TransitionSettings(durationMs = 4000),
            trackDurationMs = 200_000L,
            preset = TransitionPreset.BLEND,
            minFadeMs = 500L,
            guardWindowMs = 150L,
            bassSwapEnabled = true,
            lufsMatchEnabled = true
        )
        assertNull(deadbandPlan?.incomingGainScale)
    }

    @Test
    fun `DjMixCurve rides incoming then takes over with synced bass swap`() {
        val start = DjMixCurve.evaluate(progress = 0f, takeoverProgress = 0.55f, bassSwap = true)
        assertTrue(abs(start.volIn) < 0.001f)
        assertTrue(abs(start.volOut - 1f) < 0.001f)
        assertTrue(abs(start.outHighPassMix) < 0.001f)
        assertTrue(abs(start.inHighPassMix - DjMixCurve.MAX_HIGH_PASS_MIX) < 0.001f)

        val takeover = DjMixCurve.evaluate(progress = 0.65f, takeoverProgress = 0.55f, bassSwap = true)
        assertTrue(abs(takeover.volIn - 1f) < 0.001f)
        assertTrue(abs(takeover.volOut - 0.50f) < 0.001f)
        assertTrue(abs(takeover.outHighPassMix - DjMixCurve.MAX_HIGH_PASS_MIX) < 0.001f)
        assertTrue(abs(takeover.inHighPassMix) < 0.001f)

        val end = DjMixCurve.evaluate(progress = 1f, takeoverProgress = 0.55f, bassSwap = true)
        assertTrue(abs(end.volIn - 1f) < 0.001f)
        assertTrue(abs(end.volOut) < 0.001f)
        assertTrue(abs(end.outHighPassMix - DjMixCurve.MAX_HIGH_PASS_MIX) < 0.001f)
        assertTrue(abs(end.inHighPassMix) < 0.001f)

        val noSwap = DjMixCurve.evaluate(progress = 0.3f, takeoverProgress = 0.55f, bassSwap = false)
        assertTrue(abs(noSwap.outHighPassMix) < 0.001f)
        assertTrue(abs(noSwap.inHighPassMix) < 0.001f)
    }

    @Test
    fun `tempo sync stays inside pitch-preserved six percent window and folds octaves`() {
        assertTrue(abs(CueTransitionPlanner.computeIncomingTempoRatio(120f, 120f, TransitionPreset.BLEND) - 1f) < 0.0001f)
        assertTrue(abs(CueTransitionPlanner.computeIncomingTempoRatio(126f, 120f, TransitionPreset.BLEND) - 1.05f) < 0.0005f)
        assertTrue(abs(CueTransitionPlanner.computeIncomingTempoRatio(130f, 120f, TransitionPreset.BLEND) - 1f) < 0.0001f)
        assertTrue(abs(CueTransitionPlanner.computeIncomingTempoRatio(126f, 120f, TransitionPreset.FADE) - 1f) < 0.0001f)
        assertTrue(abs(CueTransitionPlanner.computeIncomingTempoRatio(153f, 75f, TransitionPreset.RISE) - 1.02f) < 0.0005f)
        assertTrue(abs(CueTransitionPlanner.computeIncomingTempoRatio(63f, 60f, TransitionPreset.BLEND) - 1f) < 0.0001f)
    }

    @Test
    fun `v4 audio edges trim silence and kick phases align the transition point`() {
        val outgoing = track(
            id = "out",
            bpm = 120f,
            outroStartMs = 192_000L,
            audioEndMs = 198_000L,
            outroBeatPhaseMs = 250L
        )
        val incoming = track(
            id = "in",
            bpm = 120f,
            introEndMs = 10_000L,
            audioStartMs = 3_000L,
            introBeatPhaseMs = 3_100L
        )

        val plan = CueTransitionPlanner.plan(
            outgoing = outgoing,
            incoming = incoming,
            baseSettings = TransitionSettings(durationMs = 9000),
            trackDurationMs = 200_000L,
            preset = TransitionPreset.BLEND,
            minFadeMs = 500L,
            guardWindowMs = 150L,
            bassSwapEnabled = true,
            lufsMatchEnabled = false
        )

        assertNotNull(plan)
        assertEquals(3_000L, plan!!.incomingStartPositionMs)
        assertEquals(10_000, plan.settings.durationMs)
        // 198000 - 10000 = 188000 (mod 500 = 0); phase difference 250 - (3100 - 3000) = 150.
        assertEquals(188_150L, plan.transitionPointMs)
        assertTrue(abs(plan.takeoverProgress - 0.70f) < 0.01f)

        val overTrimmed = track(id = "trim", audioStartMs = 20_000L)
        val noTrimPlan = CueTransitionPlanner.plan(
            outgoing = outgoing,
            incoming = overTrimmed,
            baseSettings = TransitionSettings(durationMs = 9000),
            trackDurationMs = 200_000L,
            preset = TransitionPreset.BLEND,
            minFadeMs = 500L,
            guardWindowMs = 150L,
            bassSwapEnabled = true,
            lufsMatchEnabled = false
        )
        assertEquals(0L, noTrimPlan!!.incomingStartPositionMs)
    }
}

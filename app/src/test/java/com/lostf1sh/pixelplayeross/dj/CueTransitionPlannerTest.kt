package com.lostf1sh.pixelplayeross.dj

import com.lostf1sh.pixelplayeross.data.model.TransitionSettings
import com.lostf1sh.pixelplayeross.dj.domain.CamelotKey
import com.lostf1sh.pixelplayeross.dj.domain.CamelotMode
import com.lostf1sh.pixelplayeross.dj.domain.CueTransitionPlanner
import com.lostf1sh.pixelplayeross.dj.domain.TrackAudioProfile
import com.lostf1sh.pixelplayeross.dj.domain.TransitionPreset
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
        outroStartMs: Long = 192_000L
    ) = TrackAudioProfile(
        songId = id,
        bpm = bpm,
        camelotKey = key,
        energy = energy,
        lufs = lufs,
        durationMs = durationMs,
        introEndMs = introEndMs,
        outroStartMs = outroStartMs,
        peakDropMs = 60_000L
    )

    @Test
    fun `AUTO chooses equal-power BLEND with bass swap and preserves incoming intro`() {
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
        assertTrue(plan.useEqualPower)
        assertTrue(plan.settings.durationMs in 3_200..5_500, "Unexpected fadeMs=${plan.settings.durationMs}")
        assertEquals(192_000L, plan.transitionPointMs)
        assertEquals(0L, plan.incomingStartPositionMs)
    }

    @Test
    fun `legacy 2-3 clamped outro cue is rejected so songs never cut off early`() {
        // 2:18 song (138,000 ms) with legacy mid-slice 2/3 outroStartMs (92,000 ms = 1:32)
        val outgoing = track(
            id = "short218",
            bpm = 120f,
            energy = 0.65f,
            durationMs = 138_000L,
            outroStartMs = 92_000L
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
        val expectedFallback = 138_000L - plan!!.settings.durationMs.toLong()
        assertEquals(expectedFallback, plan.transitionPointMs)
        assertTrue(plan.transitionPointMs >= 132_000L, "Song cut off too early at ${plan.transitionPointMs}")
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
}

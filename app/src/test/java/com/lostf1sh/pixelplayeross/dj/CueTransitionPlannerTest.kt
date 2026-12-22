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
        outroStartMs: Long = 185_000L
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
    fun `AUTO chooses BLEND with bass swap and cue alignment for compatible tracks`() {
        val outgoing = track(id = "a", bpm = 120f, energy = 0.65f, outroStartMs = 182_000L)
        val incoming = track(id = "b", bpm = 122f, energy = 0.68f, introEndMs = 12_000L)

        val plan = CueTransitionPlanner.plan(
            outgoing = outgoing,
            incoming = incoming,
            baseSettings = TransitionSettings(durationMs = 4000),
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
        assertEquals(182_000L, plan.transitionPointMs)
        assertTrue(plan.incomingStartPositionMs > 0L, "Expected intro lead-in trim: ${plan.incomingStartPositionMs}")
    }

    @Test
    fun `AUTO chooses FADE without bass swap for quiet acoustic tracks`() {
        val outgoing = track(id = "a", bpm = 82f, energy = 0.25f, outroStartMs = 188_000L)
        val incoming = track(id = "b", bpm = 84f, energy = 0.28f, introEndMs = 12_000L)

        val plan = CueTransitionPlanner.plan(
            outgoing = outgoing,
            incoming = incoming,
            baseSettings = TransitionSettings(durationMs = 3000),
            trackDurationMs = 200_000L,
            preset = TransitionPreset.AUTO,
            minFadeMs = 500L,
            guardWindowMs = 150L,
            bassSwapEnabled = true,
            lufsMatchEnabled = true
        )

        assertNotNull(plan)
        assertEquals(TransitionPreset.FADE, plan!!.resolvedPreset)
        assertFalse(plan.useBassSwap)
        assertEquals(0L, plan.incomingStartPositionMs)
    }

    @Test
    fun `LUFS match uses fixed -14 LUFS target without boosting quiet tracks`() {
        fun gainScale(outgoingLufs: Float, incomingLufs: Float): Float? {
            val plan = CueTransitionPlanner.plan(
                outgoing = track(id = "out", lufs = outgoingLufs),
                incoming = track(id = "in", lufs = incomingLufs),
                baseSettings = TransitionSettings(durationMs = 4000),
                trackDurationMs = 200_000L,
                preset = TransitionPreset.BLEND,
                minFadeMs = 500L,
                guardWindowMs = 150L,
                bassSwapEnabled = true,
                lufsMatchEnabled = true
            )
            return plan?.incomingGainScale
        }

        val l8AgainstQuiet = gainScale(outgoingLufs = -16f, incomingLufs = -8f)
        val l8AgainstLoud = gainScale(outgoingLufs = -8f, incomingLufs = -8f)
        assertNotNull(l8AgainstQuiet)
        assertNotNull(l8AgainstLoud)
        assertEquals(l8AgainstQuiet!!, l8AgainstLoud!!, 1e-6f)
        assertTrue(l8AgainstQuiet!! in 0.49f..0.52f, "Expected -6 dB attenuation, got $l8AgainstQuiet")

        val l10 = gainScale(outgoingLufs = -16f, incomingLufs = -10f)
        assertNotNull(l10)
        assertTrue(l10!! in 0.62f..0.64f, "Expected ~0.631 gain scale, got $l10")

        assertNull(gainScale(outgoingLufs = -8f, incomingLufs = -16f))
        assertNull(gainScale(outgoingLufs = -8f, incomingLufs = -13.8f))
    }
}

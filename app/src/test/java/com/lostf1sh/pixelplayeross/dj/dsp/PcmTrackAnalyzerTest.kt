package com.lostf1sh.pixelplayeross.dj.dsp

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sin

class PcmTrackAnalyzerTest {

    private val sampleRate = 22_050

    @Test
    fun `detects 120 BPM click track within 3 BPM`() {
        val seconds = 20
        val pcm = FloatArray(sampleRate * seconds)
        val beatInterval = (60.0 / 120.0 * sampleRate).roundToInt()
        val clickLength = (sampleRate * 0.02).roundToInt()

        var position = 0
        while (position < pcm.size) {
            for (i in 0 until clickLength) {
                val idx = position + i
                if (idx >= pcm.size) break
                val t = i.toDouble() / sampleRate
                val envelope = exp(-t / 0.004)
                pcm[idx] += (0.8 * envelope * sin(2.0 * PI * 1000.0 * t)).toFloat()
            }
            position += beatInterval
        }

        val result = PcmTrackAnalyzer().analyze(pcm, sampleRate, seconds * 1000L)

        assertEquals(120f, result.bpm, 3f)
        assertTrue(result.bpm.isFinite())
    }

    @Test
    fun `detects C major triad as 8B`() {
        val seconds = 10
        val pcm = FloatArray(sampleRate * seconds)
        val c4 = 261.63
        val e4 = 329.63
        val g4 = 392.00
        for (i in pcm.indices) {
            val t = i.toDouble() / sampleRate
            val sample = 0.2 * sin(2.0 * PI * c4 * t) +
                0.2 * sin(2.0 * PI * e4 * t) +
                0.2 * sin(2.0 * PI * g4 * t)
            pcm[i] = sample.toFloat()
        }

        val result = PcmTrackAnalyzer().analyze(pcm, sampleRate, seconds * 1000L)

        assertNotNull(result.camelotKey)
        assertEquals("8B", result.camelotKey?.label)
    }

    @Test
    fun `detects intro end outro start and 200 waveform peaks`() {
        val durationMs = 20_000L
        val totalSamples = (sampleRate * durationMs / 1000L).toInt()
        val pcm = FloatArray(totalSamples)
        val introSamples = sampleRate * 5
        val outroSamples = sampleRate * 5
        val loudEnd = totalSamples - outroSamples

        for (i in introSamples until loudEnd) {
            val t = i.toDouble() / sampleRate
            pcm[i] = (0.8 * sin(2.0 * PI * 440.0 * t)).toFloat()
        }

        val result = PcmTrackAnalyzer().analyze(pcm, sampleRate, durationMs)

        assertTrue(abs(5_000L - result.introEndMs) <= 1_000L, "introEndMs=${result.introEndMs}")
        assertTrue(
            abs((durationMs - 5_000L) - result.outroStartMs) <= 1_000L,
            "outroStartMs=${result.outroStartMs}"
        )
        assertEquals(200, result.waveformPeaks.size)
        assertTrue(result.waveformPeaks.all { it.isFinite() && it in 0f..1f })
        assertTrue(result.energy in 0f..1f)
        assertTrue(result.lufs in -40f..-3f)
        assertTrue(result.peakDropMs in 0L..durationMs)
    }

    @Test
    fun `empty silent and very short inputs return safe finite defaults`() {
        val analyzer = PcmTrackAnalyzer()

        val empty = analyzer.analyze(FloatArray(0), sampleRate, 0L)
        assertSafeDefaults(empty)
        assertEquals(0f, empty.bpm)
        assertNull(empty.camelotKey)
        assertEquals(-14f, empty.lufs, 0.001f)
        assertEquals(200, empty.waveformPeaks.size)
        assertTrue(empty.waveformPeaks.all { it == 0f })

        val silent = analyzer.analyze(FloatArray(sampleRate), sampleRate, 1_000L)
        assertSafeDefaults(silent)
        assertEquals(0f, silent.bpm)
        assertNull(silent.camelotKey)
        assertEquals(-14f, silent.lufs, 0.001f)
        assertEquals(0f, silent.energy, 0.0001f)
        assertEquals(200, silent.waveformPeaks.size)
        assertTrue(silent.waveformPeaks.all { it == 0f && it.isFinite() })

        val veryShort = analyzer.analyze(
            FloatArray(200) { i -> (0.5 * sin(2.0 * PI * 440.0 * i / sampleRate)).toFloat() },
            sampleRate,
            9L
        )
        assertSafeDefaults(veryShort)
        assertEquals(200, veryShort.waveformPeaks.size)
    }

    @Test
    fun `brightness and punch separate warm smooth from bright beat driven tracks`() {
        val seconds = 5
        val totalSamples = sampleRate * seconds
        val warmPcm = FloatArray(totalSamples) { i ->
            (0.4 * sin(2.0 * PI * 180.0 * i / sampleRate)).toFloat()
        }
        val brightPcm = FloatArray(totalSamples) { i ->
            (0.4 * sin(2.0 * PI * 3200.0 * i / sampleRate)).toFloat()
        }
        val beatPcm = FloatArray(totalSamples)
        val beatInterval = (60.0 / 120.0 * sampleRate).roundToInt()
        val clickLength = (sampleRate * 0.02).roundToInt()
        var position = 0
        while (position < beatPcm.size) {
            for (i in 0 until clickLength) {
                val idx = position + i
                if (idx >= beatPcm.size) break
                val t = i.toDouble() / sampleRate
                beatPcm[idx] += (0.8 * exp(-t / 0.004) * sin(2.0 * PI * 1000.0 * t)).toFloat()
            }
            position += beatInterval
        }

        val analyzer = PcmTrackAnalyzer()
        val warm = analyzer.analyze(warmPcm, sampleRate, seconds * 1000L)
        val bright = analyzer.analyze(brightPcm, sampleRate, seconds * 1000L)
        val beat = analyzer.analyze(beatPcm, sampleRate, seconds * 1000L)

        assertTrue(warm.brightness in 0f..1f && bright.brightness in 0f..1f)
        assertTrue(warm.punch in 0f..1f && beat.punch in 0f..1f)
        assertTrue(
            warm.brightness + 0.25f < bright.brightness,
            "warm=${warm.brightness}, bright=${bright.brightness}"
        )
        assertTrue(
            warm.punch + 0.20f < beat.punch,
            "smooth=${warm.punch}, beat=${beat.punch}"
        )
        assertEquals(2, warm.analysisVersion)
        assertEquals(2, beat.analysisVersion)
    }

    private fun assertSafeDefaults(result: RawAudioAnalysis) {
        assertFalse(result.bpm.isNaN() || result.bpm.isInfinite())
        assertTrue(result.bpm >= 0f)
        assertFalse(result.energy.isNaN() || result.energy.isInfinite())
        assertTrue(result.energy in 0f..1f)
        assertFalse(result.lufs.isNaN() || result.lufs.isInfinite())
        assertTrue(result.lufs in -40f..-3f)
        assertTrue(result.introEndMs >= 0L)
        assertTrue(result.outroStartMs >= 0L)
        assertTrue(result.peakDropMs >= 0L)
        assertTrue(result.waveformPeaks.all { it.isFinite() && abs(it) >= 0f })
    }
}

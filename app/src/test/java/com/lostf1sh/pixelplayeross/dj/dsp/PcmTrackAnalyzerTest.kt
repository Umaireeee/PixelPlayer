package com.lostf1sh.pixelplayeross.dj.dsp

import com.lostf1sh.pixelplayeross.dj.domain.DJ_ANALYSIS_VERSION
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
        val durationMs = 30_000L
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
        assertEquals(DJ_ANALYSIS_VERSION, warm.analysisVersion)
        assertEquals(DJ_ANALYSIS_VERSION, beat.analysisVersion)
    }

    @Test
    fun `sustained rhythmic punch beats a single quiet to loud jump`() {
        val sr = 11_025
        val seconds = 6
        val totalSamples = sr * seconds
        val jumpPcm = FloatArray(totalSamples) { i ->
            val amplitude = if (i < totalSamples / 2) 0.05 else 0.8
            (amplitude * sin(2.0 * PI * 440.0 * i / sr)).toFloat()
        }
        val beatPcm = FloatArray(totalSamples)
        val beatInterval = (60.0 / 120.0 * sr).roundToInt()
        val clickLength = (sr * 0.02).roundToInt()
        var position = 0
        while (position < beatPcm.size) {
            for (i in 0 until clickLength) {
                val idx = position + i
                if (idx >= beatPcm.size) break
                val t = i.toDouble() / sr
                beatPcm[idx] += (0.8 * exp(-t / 0.004) * sin(2.0 * PI * 1000.0 * t)).toFloat()
            }
            position += beatInterval
        }

        val analyzer = PcmTrackAnalyzer()
        val jump = analyzer.analyze(jumpPcm, sr, seconds * 1000L)
        val beat = analyzer.analyze(beatPcm, sr, seconds * 1000L)

        assertTrue(
            beat.punch > jump.punch + 0.15f,
            "Expected steady beat punch to beat single jump: jump=${jump.punch}, beat=${beat.punch}"
        )
    }

    @Test
    fun `loud pure sine scores lower energy than loud rhythmic broadband signal`() {
        val sr = 11_025
        val seconds = 6
        val totalSamples = sr * seconds
        val sinePcm = FloatArray(totalSamples) { i ->
            (0.8 * sin(2.0 * PI * 440.0 * i / sr)).toFloat()
        }

        val rhythmPcm = FloatArray(totalSamples)
        val beatInterval = sr / 2
        val burstLength = (sr * 0.09).toInt()
        var noiseState = 0x12345678L
        fun nextNoise(): Float {
            noiseState = (noiseState * 1664525L + 1013904223L) and 0xFFFFFFFFL
            return ((noiseState shr 8).toInt() and 0xFFFF) / 32768f - 1f
        }
        var position = 0
        while (position < totalSamples) {
            for (i in 0 until burstLength) {
                val idx = position + i
                if (idx >= totalSamples) break
                val t = i.toDouble() / sr
                val envelope = exp(-t / 0.025)
                val tone = sin(2.0 * PI * 180.0 * t)
                rhythmPcm[idx] = ((0.75 * nextNoise() + 0.35 * tone) * envelope).toFloat()
            }
            position += beatInterval
        }

        val analyzer = PcmTrackAnalyzer()
        val sine = analyzer.analyze(sinePcm, sr, seconds * 1000L)
        val rhythm = analyzer.analyze(rhythmPcm, sr, seconds * 1000L)

        assertTrue(sine.energy in 0f..1f && rhythm.energy in 0f..1f)
        assertTrue(
            rhythm.energy > sine.energy + 0.20f,
            "Expected rhythmic broadband energy above pure sine: sine=${sine.energy}, rhythm=${rhythm.energy}"
        )
    }

    @Test
    fun `bass-heavy broadband groove keeps higher energy than pure low-mid tone`() {
        val sr = 11_025
        val seconds = 6
        val totalSamples = sr * seconds
        val tonePcm = FloatArray(totalSamples) { i ->
            (0.75 * sin(2.0 * PI * 300.0 * i / sr)).toFloat()
        }

        val groovePcm = FloatArray(totalSamples) { i ->
            (0.65 * sin(2.0 * PI * 80.0 * i / sr)).toFloat()
        }
        val beatInterval = sr / 2
        val burstLength = (sr * 0.08).toInt()
        var noiseState = 0x2468ACE1L
        fun nextNoise(): Float {
            noiseState = (noiseState * 1664525L + 1013904223L) and 0xFFFFFFFFL
            return ((noiseState shr 8).toInt() and 0xFFFF) / 32768f - 1f
        }
        var position = 0
        while (position < groovePcm.size) {
            for (i in 0 until burstLength) {
                val idx = position + i
                if (idx >= groovePcm.size) break
                val t = i.toDouble() / sr
                val envelope = exp(-t / 0.025)
                val highHit = sin(2.0 * PI * 1800.0 * t)
                groovePcm[idx] = (
                    groovePcm[idx] + ((0.45 * nextNoise() + 0.30 * highHit) * envelope).toFloat()
                ).coerceIn(-1f, 1f)
            }
            position += beatInterval
        }

        val analyzer = PcmTrackAnalyzer()
        val tone = analyzer.analyze(tonePcm, sr, seconds * 1000L)
        val groove = analyzer.analyze(groovePcm, sr, seconds * 1000L)

        assertTrue(
            groove.energy > tone.energy + 0.20f,
            "Expected bass-heavy groove energy above pure tone: tone=${tone.energy}, groove=${groove.energy}"
        )
    }

    @Test
    fun `three zone edge slices detect silence trim, intro drop, outro wind-down, and real audio end`() {
        val sr = 11_025
        val durationMs = 180_000L
        val bodyPcm = FloatArray(sr * 18) { i ->
            val t = i.toDouble() / sr
            (0.7 * sin(2.0 * PI * 440.0 * t)).toFloat()
        }
        val introPcm = FloatArray(sr * 16) { i ->
            val t = i.toDouble() / sr
            when {
                t < 1.5 -> 0f
                t < 8.0 -> (0.18 * sin(2.0 * PI * 220.0 * t)).toFloat()
                else -> (0.7 * sin(2.0 * PI * 440.0 * t)).toFloat()
            }
        }
        val outroPcm = FloatArray(sr * 28) { i ->
            val t = i.toDouble() / sr
            when {
                t < 14.0 -> (0.7 * sin(2.0 * PI * 440.0 * t)).toFloat()
                t < 23.0 -> (0.22 * sin(2.0 * PI * 330.0 * t)).toFloat()
                else -> 0f
            }
        }

        val analysis = PcmTrackAnalyzer().analyze(
            monoPcm = bodyPcm,
            sampleRate = sr,
            durationMs = durationMs,
            introPcm = introPcm,
            introSliceStartMs = 0L,
            outroPcm = outroPcm,
            outroSliceStartMs = 152_000L
        )

        assertTrue(
            analysis.audioStartMs in 1_200L..1_900L,
            "audioStartMs=${analysis.audioStartMs}"
        )
        assertTrue(
            analysis.introEndMs in 7_400L..8_800L,
            "introEndMs=${analysis.introEndMs}"
        )
        assertTrue(
            analysis.outroStartMs in 164_500L..167_500L,
            "outroStartMs=${analysis.outroStartMs}"
        )
        assertTrue(
            analysis.audioEndMs in 174_500L..176_000L,
            "audioEndMs=${analysis.audioEndMs}"
        )
        assertEquals(DJ_ANALYSIS_VERSION, analysis.analysisVersion)
    }

    @Test
    fun `beat phase aligns consistently on 120 BPM kick trains across intro and outro slices`() {
        val sr = 11_025
        val durationMs = 120_000L
        fun fillKicks(pcm: FloatArray) {
            val kickLength = (sr * 0.18).roundToInt()
            var beat = 0L
            while (true) {
                val startSample = (((200L + beat * 500L) * sr) / 1000L).toInt()
                if (startSample >= pcm.size) break
                for (i in 0 until kickLength) {
                    val idx = startSample + i
                    if (idx >= pcm.size) break
                    val t = i.toDouble() / sr
                    val envelope = exp(-t / 0.045)
                    pcm[idx] += (0.9 * envelope * sin(2.0 * PI * 90.0 * t)).toFloat()
                }
                beat++
            }
        }

        val bodyPcm = FloatArray(sr * 18).also(::fillKicks)
        val introPcm = FloatArray(sr * 16).also(::fillKicks)
        val outroPcm = FloatArray(sr * 28).also(::fillKicks)

        val analysis = PcmTrackAnalyzer().analyze(
            monoPcm = bodyPcm,
            sampleRate = sr,
            durationMs = durationMs,
            introPcm = introPcm,
            introSliceStartMs = 0L,
            outroPcm = outroPcm,
            outroSliceStartMs = 92_000L
        )

        assertEquals(120f, analysis.bpm, 1.5f)
        assertTrue(
            analysis.introBeatPhaseMs >= 0L,
            "introBeatPhaseMs=${analysis.introBeatPhaseMs}"
        )
        assertTrue(
            analysis.outroBeatPhaseMs >= 0L,
            "outroBeatPhaseMs=${analysis.outroBeatPhaseMs}"
        )

        val periodMs = 60_000.0 / analysis.bpm.toDouble()
        val expectedIntroBeatPhase = ((5_200.0 % periodMs) + periodMs) % periodMs
        val expectedOutroBeatPhase = ((114_200.0 % periodMs) + periodMs) % periodMs
        assertTrue(
            circularDistanceDouble(analysis.introBeatPhaseMs.toDouble(), expectedIntroBeatPhase, periodMs) <= 35.0,
            "bpm=${analysis.bpm}, introPhase=${analysis.introBeatPhaseMs}, expected=$expectedIntroBeatPhase"
        )
        assertTrue(
            circularDistanceDouble(analysis.outroBeatPhaseMs.toDouble(), expectedOutroBeatPhase, periodMs) <= 35.0,
            "bpm=${analysis.bpm}, outroPhase=${analysis.outroBeatPhaseMs}, expected=$expectedOutroBeatPhase"
        )
    }

    private fun circularDistanceDouble(a: Double, b: Double, period: Double): Double {
        val diff = ((a - b) % period + period) % period
        return minOf(diff, period - diff)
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

package com.lostf1sh.pixelplayeross.dj.dsp

import com.lostf1sh.pixelplayeross.dj.domain.CamelotKey
import com.lostf1sh.pixelplayeross.dj.domain.CamelotMode
import javax.inject.Inject
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Summary of a single mono PCM track analysis pass.
 */
data class RawAudioAnalysis(
    val bpm: Float,
    val camelotKey: CamelotKey?,
    val energy: Float,
    val lufs: Float,
    val introEndMs: Long,
    val outroStartMs: Long,
    val peakDropMs: Long,
    val waveformPeaks: List<Float>
)

/**
 * Pure-Kotlin PCM DSP analyzer. Consumes downsampled mono PCM in -1f..1f plus sample rate
 * (typically 22050 Hz). Contains no Android imports so it can be unit-tested on the JVM.
 */
class PcmTrackAnalyzer @Inject constructor() {

    fun analyze(
        monoPcm: FloatArray,
        sampleRate: Int,
        durationMs: Long,
        peakBins: Int = 200
    ): RawAudioAnalysis {
        val bins = peakBins.coerceAtLeast(0)
        val safeSampleRate = sampleRate.coerceAtLeast(0)
        val effectiveDurationMs = resolveDurationMs(monoPcm, safeSampleRate, durationMs)

        if (monoPcm.isEmpty() || safeSampleRate <= 0) {
            return RawAudioAnalysis(
                bpm = 0f,
                camelotKey = null,
                energy = 0f,
                lufs = DEFAULT_LUFS,
                introEndMs = 0L,
                outroStartMs = effectiveDurationMs,
                peakDropMs = 0L,
                waveformPeaks = List(bins) { 0f }
            )
        }

        val lufs = computeLufs(monoPcm)
        val energy = computeEnergy(monoPcm, lufs)
        val bpm = detectBpm(monoPcm, safeSampleRate)
        val camelotKey = detectCamelotKey(monoPcm, safeSampleRate)
        val cues = computeCuePoints(monoPcm, safeSampleRate, effectiveDurationMs)
        val peaks = computeWaveformPeaks(monoPcm, bins)

        return RawAudioAnalysis(
            bpm = if (bpm.isFinite()) bpm else 0f,
            camelotKey = camelotKey,
            energy = energy,
            lufs = lufs,
            introEndMs = cues.first,
            outroStartMs = cues.second,
            peakDropMs = cues.third,
            waveformPeaks = peaks
        )
    }

    private fun resolveDurationMs(monoPcm: FloatArray, sampleRate: Int, durationMs: Long): Long {
        if (durationMs > 0L) return durationMs
        if (monoPcm.isEmpty() || sampleRate <= 0) return 0L
        return (monoPcm.size.toLong() * 1000L / sampleRate).coerceAtLeast(1L)
    }

    // ---------------------------------------------------------------------------------------------
    // BPM detection: spectral flux onset envelope -> autocorrelation -> parabolic interpolation
    // ---------------------------------------------------------------------------------------------
    private fun detectBpm(monoPcm: FloatArray, sampleRate: Int): Float {
        if (monoPcm.size < BPM_FRAME_SIZE * 2 || sampleRate <= 0) return 0f

        val frameCount = (monoPcm.size - BPM_FRAME_SIZE) / BPM_HOP + 1
        if (frameCount < 8) return 0f

        val halfBins = BPM_FRAME_SIZE / 2 + 1
        val prevMag = DoubleArray(halfBins)
        val frameReal = DoubleArray(BPM_FRAME_SIZE)
        val frameImag = DoubleArray(BPM_FRAME_SIZE)
        val hann = FftMath.hannWindow(BPM_FRAME_SIZE)
        val onset = DoubleArray(frameCount)

        for (f in 0 until frameCount) {
            val start = f * BPM_HOP
            for (i in 0 until BPM_FRAME_SIZE) {
                val sample = monoPcm[start + i]
                frameReal[i] = if (sample.isFinite()) sample.toDouble() else 0.0
                frameImag[i] = 0.0
            }
            FftMath.applyWindow(frameReal, hann)
            FftMath.fft(frameReal, frameImag)

            var flux = 0.0
            for (k in 1 until halfBins) {
                val mag = hypot(frameReal[k], frameImag[k])
                if (!mag.isFinite()) continue
                val diff = mag - prevMag[k]
                if (diff > 0.0) flux += diff
                prevMag[k] = mag
            }
            onset[f] = if (flux.isFinite()) flux else 0.0
        }

        var maxOnset = 0.0
        var sum = 0.0
        for (v in onset) {
            if (v > maxOnset) maxOnset = v
            sum += v
        }
        if (maxOnset <= 1e-9) return 0f
        val mean = sum / frameCount

        var variance = 0.0
        for (v in onset) {
            val d = v - mean
            variance += d * d
        }
        if (variance <= 1e-12) return 0f

        val frameRate = sampleRate.toDouble() / BPM_HOP.toDouble()
        val minLag = floor(60.0 * frameRate / MAX_BPM_SEARCH).toInt().coerceAtLeast(1)
        val maxLag = ceil(60.0 * frameRate / MIN_BPM_SEARCH).toInt()
            .coerceAtMost(frameCount - 2)
        if (maxLag <= minLag + 1) return 0f

        val acf = DoubleArray(maxLag + 2)
        for (lag in 1..maxLag + 1) {
            val limit = frameCount - lag
            if (limit <= 0) break
            var acc = 0.0
            for (i in 0 until limit) {
                acc += (onset[i] - mean) * (onset[i + lag] - mean)
            }
            acf[lag] = acc / limit
        }

        var bestLag = -1
        var bestScore = Double.NEGATIVE_INFINITY
        for (lag in minLag..maxLag) {
            val raw = acf[lag]
            if (!raw.isFinite() || raw <= 0.0) continue
            val candidateBpm = 60.0 * frameRate / lag
            var score = raw * tempoPrior(candidateBpm)

            // A 1.5x faster pulse means this lag is a 2:3 triplet alias (e.g. 83 BPM
            // mistaken for 124 BPM). Gently penalize it when the duple pulse is strong.
            val dupleLag = lag * (2.0 / 3.0)
            if (dupleLag >= minLag && dupleLag <= maxLag) {
                val dupleAcf = interpolateAcf(acf, dupleLag)
                if (dupleAcf > 0.0 && dupleAcf >= raw * TRIPLET_ALIAS_MIN_RATIO) {
                    score *= TRIPLET_ALIAS_PENALTY
                }
            }

            if (score > bestScore) {
                bestScore = score
                bestLag = lag
            }
        }
        val bestValue = if (bestLag >= 0) acf[bestLag] else Double.NEGATIVE_INFINITY
        if (bestLag < 0 || !bestValue.isFinite() || bestValue <= 0.0) return 0f

        val y0 = acf[bestLag - 1]
        val y1 = acf[bestLag]
        val y2 = acf[bestLag + 1]
        val denom = y0 - 2.0 * y1 + y2
        val delta = if (abs(denom) > 1e-12) {
            (0.5 * (y0 - y2) / denom).coerceIn(-1.0, 1.0)
        } else {
            0.0
        }
        val refinedLag = bestLag + delta
        if (!refinedLag.isFinite() || refinedLag <= 0.0) return 0f

        var bpm = 60.0 * frameRate / refinedLag
        if (!bpm.isFinite() || bpm <= 0.0) return 0f

        // Octave-fold into the DJ-friendly 75..165 BPM window.
        var guard = 0
        while (bpm < MIN_OUTPUT_BPM && guard++ < 8) bpm *= 2.0
        guard = 0
        while (bpm > MAX_OUTPUT_BPM && guard++ < 8) bpm /= 2.0

        return bpm.toFloat()
    }

    /**
     * Light perceptual tempo prior: flat across the DJ-friendly 70..145 BPM plateau,
     * tapering smoothly (never hard-rejecting) above it.
     */
    private fun tempoPrior(bpm: Double): Double {
        if (bpm in MIN_PREFERRED_BPM..MAX_PREFERRED_BPM) return 1.0
        if (bpm > MAX_PREFERRED_BPM) {
            val span = (MAX_BPM_SEARCH - MAX_PREFERRED_BPM).coerceAtLeast(1.0)
            val excess = ((bpm - MAX_PREFERRED_BPM) / span).coerceIn(0.0, 1.0)
            return 1.0 - (1.0 - HIGH_TEMPO_PRIOR_MIN) * excess
        }
        val span = MIN_PREFERRED_BPM.coerceAtLeast(1.0)
        val deficit = ((MIN_PREFERRED_BPM - bpm) / span).coerceIn(0.0, 1.0)
        return 1.0 - (1.0 - LOW_TEMPO_PRIOR_MIN) * deficit
    }

    private fun interpolateAcf(acf: DoubleArray, lag: Double): Double {
        val lo = floor(lag).toInt()
        val hi = ceil(lag).toInt()
        if (lo < 0 || hi >= acf.size) return 0.0
        if (lo == hi) return acf[lo]
        val frac = lag - lo
        return acf[lo] * (1.0 - frac) + acf[hi] * frac
    }

    // ---------------------------------------------------------------------------------------------
    // Camelot key detection: 4096-point FFT chroma + Krumhansl-Schmuckler correlation
    // ---------------------------------------------------------------------------------------------
    private fun detectCamelotKey(monoPcm: FloatArray, sampleRate: Int): CamelotKey? {
        if (monoPcm.size < MIN_KEY_SAMPLES || sampleRate <= 0) return null

        val totalSamples = monoPcm.size
        val regionStart = (totalSamples * 0.20).toInt().coerceIn(0, totalSamples - 1)
        val regionEnd = (totalSamples * 0.80).toInt().coerceIn(regionStart + 1, totalSamples)
        val regionLength = regionEnd - regionStart

        val hopSamples = max(
            KEY_FFT_SIZE / 2,
            (sampleRate.toLong() * KEY_HOP_MS / 1000L).toInt()
        )
        val frameCount = if (regionLength <= KEY_FFT_SIZE) {
            1
        } else {
            min(
                KEY_MAX_FRAMES,
                max(1, (regionLength - KEY_FFT_SIZE) / hopSamples + 1)
            )
        }

        val chroma = DoubleArray(12)
        val real = DoubleArray(KEY_FFT_SIZE)
        val imag = DoubleArray(KEY_FFT_SIZE)
        val magnitudes = DoubleArray(KEY_FFT_SIZE / 2 + 1)
        val hann = FftMath.hannWindow(KEY_FFT_SIZE)

        val minBin = max(1, ceil(MIN_KEY_FREQ * KEY_FFT_SIZE / sampleRate.toDouble()).toInt())
        val maxBin = min(
            KEY_FFT_SIZE / 2 - 1,
            floor(MAX_KEY_FREQ * KEY_FFT_SIZE / sampleRate.toDouble()).toInt()
        )

        for (frame in 0 until frameCount) {
            val base = if (frameCount == 1 || regionLength <= KEY_FFT_SIZE) {
                regionStart
            } else {
                regionStart + frame * hopSamples
            }
            for (i in 0 until KEY_FFT_SIZE) {
                val idx = base + i
                val sample = if (idx < regionEnd && idx < totalSamples) monoPcm[idx] else 0f
                real[i] = if (sample.isFinite()) sample.toDouble() else 0.0
                imag[i] = 0.0
            }
            FftMath.applyWindow(real, hann)
            FftMath.fft(real, imag)

            for (k in 0..KEY_FFT_SIZE / 2) {
                val mag = hypot(real[k], imag[k])
                magnitudes[k] = if (mag.isFinite()) mag else 0.0
            }

            for (k in minBin..maxBin) {
                val mag = magnitudes[k]
                if (mag <= 0.0) continue
                // Keep only spectral local maxima so Hann-window leakage does not smear pitch classes.
                if (mag < magnitudes[k - 1] || mag < magnitudes[k + 1]) continue

                val freq = k.toDouble() * sampleRate.toDouble() / KEY_FFT_SIZE.toDouble()
                if (freq < MIN_KEY_FREQ || freq > MAX_KEY_FREQ) continue
                val midi = (69.0 + 12.0 * ln(freq / 440.0) / ln(2.0)).roundToInt()
                val pitchClass = ((midi % 12) + 12) % 12
                chroma[pitchClass] += mag
            }
        }

        var totalChroma = 0.0
        for (v in chroma) totalChroma += v
        if (!totalChroma.isFinite() || totalChroma <= 1e-9) return null

        var bestCorrelation = -Double.MAX_VALUE
        var bestRoot = 0
        var bestMajor = true
        val rotated = DoubleArray(12)

        for (root in 0 until 12) {
            for (modeIndex in 0 until 2) {
                val major = modeIndex == 0
                val profile = if (major) MAJOR_PROFILE else MINOR_PROFILE
                for (p in 0 until 12) {
                    rotated[p] = profile[(p - root + 12) % 12]
                }
                val corr = pearsonCorrelation(chroma, rotated)
                if (corr.isFinite() && corr > bestCorrelation) {
                    bestCorrelation = corr
                    bestRoot = root
                    bestMajor = major
                }
            }
        }

        if (bestCorrelation == -Double.MAX_VALUE) return null
        val number = if (bestMajor) {
            MAJOR_CAMELOT_BY_PITCH_CLASS[bestRoot]
        } else {
            MINOR_CAMELOT_BY_PITCH_CLASS[bestRoot]
        }
        val mode = if (bestMajor) CamelotMode.B else CamelotMode.A
        return CamelotKey(number, mode)
    }

    private fun pearsonCorrelation(a: DoubleArray, b: DoubleArray): Double {
        val n = a.size
        if (n == 0 || n != b.size) return 0.0
        var meanA = 0.0
        var meanB = 0.0
        for (i in 0 until n) {
            meanA += a[i]
            meanB += b[i]
        }
        meanA /= n
        meanB /= n

        var num = 0.0
        var denA = 0.0
        var denB = 0.0
        for (i in 0 until n) {
            val da = a[i] - meanA
            val db = b[i] - meanB
            num += da * db
            denA += da * da
            denB += db * db
        }
        val den = sqrt(denA * denB)
        return if (!den.isFinite() || den <= 1e-12) 0.0 else num / den
    }

    // ---------------------------------------------------------------------------------------------
    // Loudness & energy
    // ---------------------------------------------------------------------------------------------
    private fun computeLufs(monoPcm: FloatArray): Float {
        if (monoPcm.isEmpty()) return DEFAULT_LUFS
        var sumSquares = 0.0
        for (sample in monoPcm) {
            if (!sample.isFinite()) continue
            val v = sample.toDouble()
            sumSquares += v * v
        }
        if (sumSquares <= SILENCE_THRESHOLD) return DEFAULT_LUFS
        val rms = sqrt(sumSquares / monoPcm.size)
        if (!rms.isFinite() || rms <= 0.0) return DEFAULT_LUFS
        val lufs = 20.0 * log10(rms) - 0.691
        if (!lufs.isFinite()) return DEFAULT_LUFS
        return lufs.toFloat().coerceIn(MIN_LUFS, MAX_LUFS)
    }

    private fun computeEnergy(monoPcm: FloatArray, lufs: Float): Float {
        if (monoPcm.isEmpty()) return 0f
        var sumSquares = 0.0
        for (sample in monoPcm) {
            if (!sample.isFinite()) continue
            val v = sample.toDouble()
            sumSquares += v * v
        }
        if (sumSquares <= SILENCE_THRESHOLD) return 0f
        if (!lufs.isFinite()) return 0f
        return ((lufs - MIN_LUFS) / (MAX_LUFS - MIN_LUFS)).coerceIn(0f, 1f)
    }

    // ---------------------------------------------------------------------------------------------
    // Cue points: intro end, outro start, 8-second peak drop
    // ---------------------------------------------------------------------------------------------
    private fun computeCuePoints(
        monoPcm: FloatArray,
        sampleRate: Int,
        durationMs: Long
    ): Triple<Long, Long, Long> {
        if (monoPcm.isEmpty() || sampleRate <= 0) {
            return Triple(0L, durationMs.coerceAtLeast(0L), 0L)
        }

        val windowSamples = (sampleRate / 4).coerceAtLeast(1)
        val windowCount = max(1, monoPcm.size / windowSamples)
        val windowRms = FloatArray(windowCount)

        for (w in 0 until windowCount) {
            val start = w * windowSamples
            val end = min(monoPcm.size, start + windowSamples)
            var sumSquares = 0.0
            var count = 0
            for (i in start until end) {
                val sample = monoPcm[i]
                if (!sample.isFinite()) continue
                val v = sample.toDouble()
                sumSquares += v * v
                count++
            }
            windowRms[w] = if (count > 0) sqrt(sumSquares / count).toFloat() else 0f
        }

        var maxRms = 0f
        for (r in windowRms) if (r > maxRms) maxRms = r
        if (!maxRms.isFinite() || maxRms <= 1e-7f) {
            return Triple(0L, durationMs.coerceAtLeast(0L), 0L)
        }

        val sorted = windowRms.copyOf().also { it.sort() }
        val median = sorted[sorted.size / 2].let { if (it > 0f) it else maxRms }
        val introThreshold = median * 0.35f
        val outroThreshold = median * 0.30f

        var firstLoud = -1
        for (i in 0 until windowCount) {
            if (windowRms[i] >= introThreshold) {
                firstLoud = i
                break
            }
        }

        var lastLoud = -1
        for (i in windowCount - 1 downTo 0) {
            if (windowRms[i] >= outroThreshold) {
                lastLoud = i
                break
            }
        }

        val windowMs = windowSamples.toDouble() * 1000.0 / sampleRate.toDouble()
        val rawIntroMs = if (firstLoud >= 0) (firstLoud * windowMs).toLong() else 0L
        val introCap = min(30_000L, durationMs / 3L).coerceAtLeast(0L)
        val introEndMs = rawIntroMs.coerceIn(0L, introCap)

        val rawOutroMs = if (lastLoud >= 0) ((lastLoud + 1) * windowMs).toLong() else durationMs
        val outroFloor = (durationMs * 2L / 3L).coerceAtLeast(0L)
        val outroStartMs = rawOutroMs.coerceIn(outroFloor, durationMs.coerceAtLeast(outroFloor))

        val peakDropMs = computePeakDropMs(monoPcm, sampleRate, durationMs)

        return Triple(introEndMs, outroStartMs, peakDropMs)
    }

    private fun computePeakDropMs(
        monoPcm: FloatArray,
        sampleRate: Int,
        durationMs: Long
    ): Long {
        val n = monoPcm.size
        if (n == 0 || sampleRate <= 0) return 0L
        val windowSamples = min(n, sampleRate * 8)
        if (windowSamples <= 0) return 0L

        val prefix = DoubleArray(n + 1)
        for (i in 0 until n) {
            val sample = monoPcm[i]
            val v = if (sample.isFinite()) sample.toDouble() else 0.0
            prefix[i + 1] = prefix[i] + v * v
        }
        if (prefix[n] <= SILENCE_THRESHOLD) return 0L

        val step = max(1, sampleRate / 4)
        var bestStart = 0
        var bestSum = -1.0
        var start = 0
        val lastStart = n - windowSamples
        while (start <= lastStart) {
            val sum = prefix[start + windowSamples] - prefix[start]
            if (sum > bestSum) {
                bestSum = sum
                bestStart = start
            }
            if (start == lastStart) break
            start = min(lastStart, start + step)
        }

        val ms = bestStart.toLong() * 1000L / sampleRate.toLong()
        return ms.coerceIn(0L, durationMs.coerceAtLeast(0L))
    }

    // ---------------------------------------------------------------------------------------------
    // Waveform peaks: exactly peakBins normalized max-abs values in 0f..1f
    // ---------------------------------------------------------------------------------------------
    private fun computeWaveformPeaks(monoPcm: FloatArray, bins: Int): List<Float> {
        if (bins <= 0) return emptyList()
        val result = FloatArray(bins)
        val n = monoPcm.size
        if (n == 0) return result.toList()

        var globalMax = 0f
        for (bin in 0 until bins) {
            val start = (bin.toLong() * n / bins).toInt().coerceIn(0, n)
            val end = ((bin + 1L) * n / bins).toInt().coerceIn(start, n)
            var localMax = 0f
            for (i in start until end) {
                val sample = monoPcm[i]
                if (!sample.isFinite()) continue
                val v = abs(sample)
                if (v > localMax) localMax = v
            }
            result[bin] = localMax
            if (localMax > globalMax) globalMax = localMax
        }

        if (globalMax.isFinite() && globalMax > 1e-9f) {
            for (bin in 0 until bins) {
                result[bin] = (result[bin] / globalMax).coerceIn(0f, 1f)
            }
        } else {
            result.fill(0f)
        }
        return result.toList()
    }

    private companion object {
        const val BPM_FRAME_SIZE = 1024
        const val BPM_HOP = 512
        const val MIN_BPM_SEARCH = 70.0
        const val MAX_BPM_SEARCH = 175.0
        const val MIN_OUTPUT_BPM = 75.0
        const val MAX_OUTPUT_BPM = 165.0
        const val MIN_PREFERRED_BPM = 70.0
        const val MAX_PREFERRED_BPM = 145.0
        const val HIGH_TEMPO_PRIOR_MIN = 0.78
        const val LOW_TEMPO_PRIOR_MIN = 0.85
        const val TRIPLET_ALIAS_PENALTY = 0.70
        const val TRIPLET_ALIAS_MIN_RATIO = 0.65

        const val KEY_FFT_SIZE = 4096
        const val KEY_MAX_FRAMES = 24
        const val KEY_HOP_MS = 220.0
        const val MIN_KEY_SAMPLES = 1024
        const val MIN_KEY_FREQ = 65.0
        const val MAX_KEY_FREQ = 2000.0

        const val DEFAULT_LUFS = -14f
        const val MIN_LUFS = -40f
        const val MAX_LUFS = -3f
        const val SILENCE_THRESHOLD = 1e-12

        // Krumhansl-Schmuckler key profiles (C = index 0 .. B = index 11).
        val MAJOR_PROFILE = doubleArrayOf(
            6.35, 2.23, 3.48, 2.33, 4.38, 4.09,
            2.52, 5.19, 2.39, 3.66, 2.29, 2.88
        )
        val MINOR_PROFILE = doubleArrayOf(
            6.33, 2.68, 3.52, 5.38, 2.60, 3.53,
            2.54, 4.75, 3.98, 2.69, 3.34, 3.17
        )

        // Pitch class -> Camelot wheel number for major (B) and minor (A) keys.
        val MAJOR_CAMELOT_BY_PITCH_CLASS = intArrayOf(
            8, 3, 10, 5, 12, 7, 2, 9, 4, 11, 6, 1
        )
        val MINOR_CAMELOT_BY_PITCH_CLASS = intArrayOf(
            5, 12, 7, 2, 9, 4, 11, 6, 1, 8, 3, 10
        )
    }
}

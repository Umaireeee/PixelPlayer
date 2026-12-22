package com.lostf1sh.pixelplayeross.dj.dsp

import com.lostf1sh.pixelplayeross.dj.domain.CamelotKey
import com.lostf1sh.pixelplayeross.dj.domain.CamelotMode
import com.lostf1sh.pixelplayeross.dj.domain.DJ_ANALYSIS_VERSION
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
import kotlin.math.roundToLong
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
    val waveformPeaks: List<Float>,
    /** Normalized 0f..1f spectral brightness: warm/low-heavy tracks sit low, bright synth/pop high. */
    val brightness: Float = 0f,
    /** Normalized 0f..1f transient/onset punch: smooth ambient/vocal low, beat-driven tracks high. */
    val punch: Float = 0f,
    val analysisVersion: Int = DJ_ANALYSIS_VERSION,
    val audioStartMs: Long = 0L,
    val audioEndMs: Long = 0L,
    val introBeatPhaseMs: Long = -1L,
    val outroBeatPhaseMs: Long = -1L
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
        peakBins: Int = 200,
        introPcm: FloatArray? = null,
        introSliceStartMs: Long = 0L,
        outroPcm: FloatArray? = null,
        outroSliceStartMs: Long = 0L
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
                waveformPeaks = List(bins) { 0f },
                audioStartMs = 0L,
                audioEndMs = effectiveDurationMs,
                introBeatPhaseMs = -1L,
                outroBeatPhaseMs = -1L
            )
        }

        val lufs = computeLufs(monoPcm)
        val spectral = computeSpectralFeatures(monoPcm, safeSampleRate)
        val tempo = detectTempo(monoPcm, safeSampleRate)
        val punch = computePunch(monoPcm, safeSampleRate, tempo.beatStrength)
        val energy = computeEnergy(
            monoPcm = monoPcm,
            sampleRate = safeSampleRate,
            punch = punch,
            spectralActivity = spectral.activity,
            upperMidExcitation = spectral.upperMidExcitation
        )
        val camelotKey = detectCamelotKey(monoPcm, safeSampleRate)
        val cues = computeCuePoints(
            monoPcm = monoPcm,
            sampleRate = safeSampleRate,
            durationMs = effectiveDurationMs,
            introPcm = introPcm,
            introSliceStartMs = introSliceStartMs,
            outroPcm = outroPcm,
            outroSliceStartMs = outroSliceStartMs
        )
        val peaks = computeWaveformPeaks(monoPcm, bins)

        val bodyDurationMs = monoPcm.size.toLong() * 1000L / safeSampleRate.toLong()
        val bodyIsFullTrack = introPcm == null && outroPcm == null &&
            bodyDurationMs >= effectiveDurationMs - 2_000L
        val introSource = introPcm?.takeIf { it.isNotEmpty() }
            ?: if (bodyIsFullTrack) monoPcm else null
        val introOffset = if (introPcm != null) introSliceStartMs else 0L
        val outroSource = outroPcm?.takeIf { it.isNotEmpty() }
            ?: if (bodyIsFullTrack) monoPcm else null
        val outroOffset = if (outroPcm != null) outroSliceStartMs else 0L

        val introBeatPhaseMs = computeBeatPhaseMs(
            slice = introSource,
            sliceStartMs = introOffset,
            sampleRate = safeSampleRate,
            bpm = tempo.bpm,
            beatStrength = tempo.beatStrength,
            useTailWindow = false
        )
        val outroBeatPhaseMs = computeBeatPhaseMs(
            slice = outroSource,
            sliceStartMs = outroOffset,
            sampleRate = safeSampleRate,
            bpm = tempo.bpm,
            beatStrength = tempo.beatStrength,
            useTailWindow = true
        )

        return RawAudioAnalysis(
            bpm = if (tempo.bpm.isFinite()) tempo.bpm else 0f,
            camelotKey = camelotKey,
            energy = energy,
            lufs = lufs,
            introEndMs = cues.introEndMs,
            outroStartMs = cues.outroStartMs,
            peakDropMs = cues.peakDropMs,
            waveformPeaks = peaks,
            brightness = spectral.brightness,
            punch = punch,
            analysisVersion = DJ_ANALYSIS_VERSION,
            audioStartMs = cues.audioStartMs,
            audioEndMs = cues.audioEndMs,
            introBeatPhaseMs = introBeatPhaseMs,
            outroBeatPhaseMs = outroBeatPhaseMs
        )
    }

    private fun resolveDurationMs(monoPcm: FloatArray, sampleRate: Int, durationMs: Long): Long {
        if (durationMs > 0L) return durationMs
        if (monoPcm.isEmpty() || sampleRate <= 0) return 0L
        return (monoPcm.size.toLong() * 1000L / sampleRate).coerceAtLeast(1L)
    }

    // ---------------------------------------------------------------------------------------------
    // BPM detection + periodic beat strength: spectral flux onset envelope -> autocorrelation
    // ---------------------------------------------------------------------------------------------
    private data class TempoAnalysis(val bpm: Float, val beatStrength: Float)

    private fun detectTempo(monoPcm: FloatArray, sampleRate: Int): TempoAnalysis {
        val frameSize = if (sampleRate <= 16_000) 512 else BPM_FRAME_SIZE
        val hop = frameSize / 2
        if (monoPcm.size < frameSize * 2 || sampleRate <= 0) {
            return TempoAnalysis(0f, 0f)
        }

        val frameCount = (monoPcm.size - frameSize) / hop + 1
        if (frameCount < 8) return TempoAnalysis(0f, 0f)

        val halfBins = frameSize / 2 + 1
        val prevMag = DoubleArray(halfBins)
        val frameReal = DoubleArray(frameSize)
        val frameImag = DoubleArray(frameSize)
        val hann = FftMath.hannWindow(frameSize)
        val onset = DoubleArray(frameCount)

        for (f in 0 until frameCount) {
            val start = f * hop
            for (i in 0 until frameSize) {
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
        if (maxOnset <= 1e-9) return TempoAnalysis(0f, 0f)
        val mean = sum / frameCount

        var variance = 0.0
        for (v in onset) {
            val d = v - mean
            variance += d * d
        }
        if (variance <= 1e-12) return TempoAnalysis(0f, 0f)

        val frameRate = sampleRate.toDouble() / hop.toDouble()
        val minLag = floor(60.0 * frameRate / MAX_BPM_SEARCH).toInt().coerceAtLeast(1)
        val maxLag = ceil(60.0 * frameRate / MIN_BPM_SEARCH).toInt()
            .coerceAtMost(frameCount - 2)
        if (maxLag <= minLag + 1) return TempoAnalysis(0f, 0f)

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

        val zeroLagVariance = variance / frameCount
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
        if (bestLag < 0 || !bestValue.isFinite() || bestValue <= 0.0) {
            return TempoAnalysis(0f, 0f)
        }

        val rawBeatStrength = if (zeroLagVariance > 1e-12) {
            (bestValue / zeroLagVariance).coerceIn(0.0, 1.0)
        } else {
            0.0
        }
        val beatStrength = (
            (rawBeatStrength - BEAT_STRENGTH_FLOOR) / BEAT_STRENGTH_SPAN
            ).coerceIn(0.0, 1.0)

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
        if (!refinedLag.isFinite() || refinedLag <= 0.0) {
            return TempoAnalysis(0f, beatStrength.toFloat())
        }

        var bpm = 60.0 * frameRate / refinedLag
        if (!bpm.isFinite() || bpm <= 0.0) {
            return TempoAnalysis(0f, beatStrength.toFloat())
        }

        // Octave-fold into the DJ-friendly 75..165 BPM window.
        var guard = 0
        while (bpm < MIN_OUTPUT_BPM && guard++ < 8) bpm *= 2.0
        guard = 0
        while (bpm > MAX_OUTPUT_BPM && guard++ < 8) bpm /= 2.0

        return TempoAnalysis(bpm.toFloat(), beatStrength.toFloat())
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

    private fun computeActiveLoudness(monoPcm: FloatArray, sampleRate: Int): Float {
        val n = monoPcm.size
        if (n == 0 || sampleRate <= 0) return 0f
        val windowSamples = min(n, (sampleRate / 4).coerceAtLeast(1))
        val windowCount = max(1, n / windowSamples)
        val windowRms = DoubleArray(windowCount)

        for (w in 0 until windowCount) {
            val start = w * windowSamples
            val end = min(n, start + windowSamples)
            var sumSquares = 0.0
            var count = 0
            for (i in start until end) {
                val sample = monoPcm[i]
                if (!sample.isFinite()) continue
                val v = sample.toDouble()
                sumSquares += v * v
                count++
            }
            windowRms[w] = if (count > 0) sqrt(sumSquares / count) else 0.0
        }

        windowRms.sort()
        val percentileIndex = (ceil(windowCount * 0.75).toInt() - 1)
            .coerceIn(0, windowCount - 1)
        val activeRms = windowRms[percentileIndex]
        if (!activeRms.isFinite() || activeRms <= 0.0) return 0f
        val db = 20.0 * log10(activeRms)
        if (!db.isFinite()) return 0f
        return (
            (db - ACTIVE_LOUDNESS_MIN_DB) /
                (ACTIVE_LOUDNESS_MAX_DB - ACTIVE_LOUDNESS_MIN_DB)
            ).coerceIn(0.0, 1.0).toFloat()
    }

    private fun computeEnergy(
        monoPcm: FloatArray,
        sampleRate: Int,
        punch: Float,
        spectralActivity: Float,
        upperMidExcitation: Float
    ): Float {
        if (monoPcm.isEmpty()) return 0f
        var sumSquares = 0.0
        for (sample in monoPcm) {
            if (!sample.isFinite()) continue
            val v = sample.toDouble()
            sumSquares += v * v
        }
        if (sumSquares <= SILENCE_THRESHOLD) return 0f

        val activeLoudness = computeActiveLoudness(monoPcm, sampleRate)
        val drive = if (punch.isFinite()) punch.coerceIn(0f, 1f) else 0f
        val activity = if (spectralActivity.isFinite()) spectralActivity.coerceIn(0f, 1f) else 0f
        val excitation = if (upperMidExcitation.isFinite()) {
            upperMidExcitation.coerceIn(0f, 1f)
        } else {
            0f
        }
        val energy = 0.25f * activeLoudness +
            0.35f * activity +
            0.20f * excitation +
            0.20f * drive
        return if (energy.isFinite()) energy.coerceIn(0f, 1f) else 0f
    }

    // ---------------------------------------------------------------------------------------------
    // Mood / texture features: spectral brightness, activity, upper-mid excitation and punch
    // ---------------------------------------------------------------------------------------------
    private data class SpectralFeatures(
        val brightness: Float,
        val activity: Float,
        val upperMidExcitation: Float
    )

    private fun computeSpectralFeatures(
        monoPcm: FloatArray,
        sampleRate: Int
    ): SpectralFeatures {
        val n = monoPcm.size
        if (n < SPECTRAL_FFT_SIZE || sampleRate <= 0) {
            return SpectralFeatures(0f, 0f, 0f)
        }

        val fftSize = SPECTRAL_FFT_SIZE
        val halfBins = fftSize / 2
        val rawHop = if (n <= fftSize) {
            fftSize
        } else {
            (n - fftSize) / (MAX_SPECTRAL_FRAMES - 1).coerceAtLeast(1)
        }
        val hop = max(fftSize / 2, rawHop)
        val frameCount = min(
            MAX_SPECTRAL_FRAMES,
            if (n < fftSize) 0 else (n - fftSize) / hop + 1
        )
        if (frameCount <= 0) return SpectralFeatures(0f, 0f, 0f)

        val real = DoubleArray(fftSize)
        val imag = DoubleArray(fftSize)
        val hann = FftMath.hannWindow(fftSize)
        val hzPerBin = sampleRate.toDouble() / fftSize.toDouble()
        val maxBrightnessHz = min(
            BRIGHTNESS_MAX_ANALYSIS_HZ,
            sampleRate.toDouble() * BRIGHTNESS_MAX_SAMPLE_RATE_FRACTION
        )

        val prevMagnitude = DoubleArray(halfBins + 1)
        var magnitudeSum = 0.0
        var upperMidMagnitudeSum = 0.0
        var weightedFrequencySum = 0.0
        var lowBandPower = 0.0
        var highBandPower = 0.0
        var spectralMagnitudeSum = 0.0
        var positiveFluxSum = 0.0

        for (frame in 0 until frameCount) {
            val base = frame * hop
            for (i in 0 until fftSize) {
                val sample = monoPcm[base + i]
                real[i] = if (sample.isFinite()) sample.toDouble() else 0.0
                imag[i] = 0.0
            }
            FftMath.applyWindow(real, hann)
            FftMath.fft(real, imag)

            for (k in 1..halfBins) {
                val rawMag = hypot(real[k], imag[k])
                val mag = if (rawMag.isFinite() && rawMag > 0.0) rawMag else 0.0
                val freq = k * hzPerBin
                spectralMagnitudeSum += mag
                if (freq <= maxBrightnessHz && mag > 0.0) {
                    val power = mag * mag
                    magnitudeSum += mag
                    weightedFrequencySum += freq * mag
                    if (freq >= UPPER_MID_LOW_HZ && freq <= UPPER_MID_HIGH_HZ) {
                        upperMidMagnitudeSum += mag
                    }
                    if (freq < BRIGHTNESS_LOW_BAND_HZ) {
                        lowBandPower += power
                    } else if (freq >= BRIGHTNESS_HIGH_BAND_HZ) {
                        highBandPower += power
                    }
                }
                if (frame > 0) {
                    val diff = mag - prevMagnitude[k]
                    if (diff > 0.0) positiveFluxSum += diff
                }
                prevMagnitude[k] = mag
            }
        }

        if (spectralMagnitudeSum <= SILENCE_THRESHOLD) {
            return SpectralFeatures(0f, 0f, 0f)
        }

        val fluxRatio = if (spectralMagnitudeSum > SILENCE_THRESHOLD) {
            positiveFluxSum / spectralMagnitudeSum
        } else {
            0.0
        }
        val activity = (fluxRatio / SPECTRAL_FLUX_SPAN).coerceIn(0.0, 1.0)
        val upperMidRatio = if (magnitudeSum > SILENCE_THRESHOLD) {
            upperMidMagnitudeSum / magnitudeSum
        } else {
            0.0
        }
        val upperMidExcitation = (
            (upperMidRatio - UPPER_MID_RATIO_FLOOR) / UPPER_MID_RATIO_SPAN
            ).coerceIn(0.0, 1.0)

        var brightness = 0.0
        if (magnitudeSum > SILENCE_THRESHOLD && weightedFrequencySum > 0.0) {
            val centroidHz = weightedFrequencySum / magnitudeSum
            if (centroidHz.isFinite() && centroidHz > 0.0) {
                val centroidNorm = (
                    (ln(centroidHz) - ln(BRIGHTNESS_MIN_HZ)) /
                        (ln(BRIGHTNESS_MAX_HZ) - ln(BRIGHTNESS_MIN_HZ))
                    ).coerceIn(0.0, 1.0)
                val bandTotal = lowBandPower + highBandPower
                val highRatio = if (bandTotal > SILENCE_THRESHOLD) {
                    (highBandPower / bandTotal).coerceIn(0.0, 1.0)
                } else {
                    0.0
                }
                brightness = 0.70 * centroidNorm +
                    0.30 * (highRatio / BRIGHTNESS_HIGH_RATIO_SPAN).coerceIn(0.0, 1.0)
            }
        }

        return SpectralFeatures(
            brightness = if (brightness.isFinite()) brightness.toFloat().coerceIn(0f, 1f) else 0f,
            activity = if (activity.isFinite()) activity.toFloat().coerceIn(0f, 1f) else 0f,
            upperMidExcitation = if (upperMidExcitation.isFinite()) {
                upperMidExcitation.toFloat().coerceIn(0f, 1f)
            } else {
                0f
            }
        )
    }

    private fun computePunch(
        monoPcm: FloatArray,
        sampleRate: Int,
        beatStrength: Float
    ): Float {
        val n = monoPcm.size
        if (n < PUNCH_MIN_SAMPLES || sampleRate <= 0) return 0f

        val frameSize = max(64, sampleRate / 50) // 20 ms windows
        val hop = max(32, frameSize / 2) // 10 ms hop
        if (n < frameSize) return 0f
        val frameCount = (n - frameSize) / hop + 1
        if (frameCount < 2) return 0f

        val frameRms = FloatArray(frameCount)
        var sumRms = 0.0
        for (f in 0 until frameCount) {
            val start = f * hop
            var sumSquares = 0.0
            for (i in 0 until frameSize) {
                val sample = monoPcm[start + i]
                if (!sample.isFinite()) continue
                val v = sample.toDouble()
                sumSquares += v * v
            }
            val rms = sqrt(sumSquares / frameSize)
            frameRms[f] = rms.toFloat()
            if (rms > 0.0) sumRms += rms
        }

        val meanRms = sumRms / frameCount
        if (!meanRms.isFinite() || meanRms <= 1e-6) return 0f

        val positiveJumps = DoubleArray(frameCount - 1)
        var positiveCount = 0
        var sumPositiveJumps = 0.0
        for (f in 1 until frameCount) {
            val delta = frameRms[f].toDouble() - frameRms[f - 1].toDouble()
            if (delta > 0.0) {
                val normalizedJump = delta / meanRms
                positiveJumps[positiveCount++] = normalizedJump
                sumPositiveJumps += normalizedJump
            }
        }

        val meanPositiveJump = if (frameCount > 1) {
            sumPositiveJumps / (frameCount - 1)
        } else {
            0.0
        }
        var p90Jump = 0.0
        if (positiveCount > 0) {
            val sortedJumps = positiveJumps.copyOf(positiveCount)
            sortedJumps.sort()
            val p90Index = (ceil(positiveCount * 0.90).toInt() - 1)
                .coerceIn(0, positiveCount - 1)
            p90Jump = sortedJumps[p90Index]
        }

        val p90Norm = (
            (p90Jump - PUNCH_SUSTAINED_ONSET_FLOOR) / PUNCH_SUSTAINED_ONSET_SPAN
            ).coerceIn(0.0, 1.0)
        val meanJumpNorm = (
            (meanPositiveJump - PUNCH_MEAN_JUMP_FLOOR) / PUNCH_MEAN_JUMP_SPAN
            ).coerceIn(0.0, 1.0)
        val onsetPunch = 0.55 * p90Norm + 0.45 * meanJumpNorm
        val periodic = if (beatStrength.isFinite()) {
            beatStrength.toDouble().coerceIn(0.0, 1.0)
        } else {
            0.0
        }
        val punch = 0.55 * onsetPunch + 0.45 * periodic
        return if (punch.isFinite()) punch.toFloat().coerceIn(0f, 1f) else 0f
    }

    // ---------------------------------------------------------------------------------------------
    // Cue points: real 3-zone edge detection, audio trim, and kick-band beat phase
    // ---------------------------------------------------------------------------------------------
    private data class EdgeCueResult(
        val audioStartMs: Long,
        val introEndMs: Long,
        val outroStartMs: Long,
        val audioEndMs: Long,
        val peakDropMs: Long
    )

    private fun computeWindowRms(samples: FloatArray, windowSamples: Int): FloatArray {
        val safeWindow = windowSamples.coerceAtLeast(1)
        val windowCount = max(1, samples.size / safeWindow)
        val rms = FloatArray(windowCount)
        for (w in 0 until windowCount) {
            val start = w * safeWindow
            val end = min(samples.size, start + safeWindow)
            var sumSquares = 0.0
            var count = 0
            for (i in start until end) {
                val sample = samples[i]
                if (!sample.isFinite()) continue
                val v = sample.toDouble()
                sumSquares += v * v
                count++
            }
            rms[w] = if (count > 0) sqrt(sumSquares / count).toFloat() else 0f
        }
        return rms
    }

    private fun computeCuePoints(
        monoPcm: FloatArray,
        sampleRate: Int,
        durationMs: Long,
        introPcm: FloatArray?,
        introSliceStartMs: Long,
        outroPcm: FloatArray?,
        outroSliceStartMs: Long
    ): EdgeCueResult {
        val effectiveDurationMs = durationMs.coerceAtLeast(0L)
        if (monoPcm.isEmpty() || sampleRate <= 0) {
            return EdgeCueResult(
                audioStartMs = 0L,
                introEndMs = 0L,
                outroStartMs = effectiveDurationMs,
                audioEndMs = effectiveDurationMs,
                peakDropMs = 0L
            )
        }

        val bodyRms = computeWindowRms(monoPcm, (sampleRate / 4).coerceAtLeast(1))
        var maxRms = 0f
        for (r in bodyRms) if (r > maxRms) maxRms = r
        if (!maxRms.isFinite() || maxRms <= 1e-7f) {
            return EdgeCueResult(
                audioStartMs = 0L,
                introEndMs = 0L,
                outroStartMs = effectiveDurationMs,
                audioEndMs = effectiveDurationMs,
                peakDropMs = 0L
            )
        }

        val sorted = bodyRms.copyOf().also { it.sort() }
        val percentile = sorted[
            (sorted.size * 0.60).toInt().coerceIn(0, sorted.lastIndex)
        ]
        val bodyRefRms = if (percentile.isFinite() && percentile > 1e-7f) {
            percentile
        } else {
            maxRms
        }

        val bodyDurationMs = monoPcm.size.toLong() * 1000L / sampleRate.toLong()
        val bodyIsFullTrack = introPcm == null && outroPcm == null &&
            bodyDurationMs >= effectiveDurationMs - 2_000L

        // ---- Intro slice: audio start silence trim + intro drop / wind-up end ----
        val introSource = introPcm?.takeIf { it.isNotEmpty() }
            ?: if (bodyIsFullTrack) monoPcm else null
        val introOffset = if (introPcm != null) introSliceStartMs else 0L
        var audioStartMs = 0L
        var introEndMs = 0L
        if (introSource != null && bodyRefRms > 1e-6f) {
            val winSamples = max(1, sampleRate / 10)
            val stepMs = winSamples * 1000.0 / sampleRate.toDouble()
            val rms = computeWindowRms(introSource, winSamples)
            val activeThreshold = max(bodyRefRms * 0.06f, 0.008f)
            var firstActiveIdx = -1
            for (i in rms.indices) {
                if (rms[i] >= activeThreshold) {
                    firstActiveIdx = i
                    break
                }
            }
            if (firstActiveIdx >= 0) {
                val maxAudioStart = min(8_000L, effectiveDurationMs / 6L).coerceAtLeast(0L)
                audioStartMs = (introOffset + (firstActiveIdx * stepMs).toLong())
                    .coerceIn(0L, maxAudioStart)

                val earlyEnd = min(rms.size, firstActiveIdx + 20)
                var earlySum = 0.0
                for (i in firstActiveIdx until earlyEnd) earlySum += rms[i]
                val earlyAvg = if (earlyEnd > firstActiveIdx) {
                    (earlySum / (earlyEnd - firstActiveIdx)).toFloat()
                } else {
                    0f
                }
                if (earlyAvg >= bodyRefRms * 0.62f) {
                    introEndMs = audioStartMs
                } else {
                    val scanCapMs = min(18_000L, effectiveDurationMs / 3L).coerceAtLeast(0L)
                    val introEndCap = min(20_000L, effectiveDurationMs / 3L)
                        .coerceAtLeast(audioStartMs)
                    var found = false
                    for (i in firstActiveIdx until rms.size) {
                        val tMs = i * stepMs
                        if (tMs > scanCapMs) break

                        var sum3 = 0.0
                        var count3 = 0
                        for (j in max(0, i - 2)..i) {
                            sum3 += rms[j]
                            count3++
                        }
                        val roll3 = (sum3 / count3).toFloat()

                        val prevStart = max(firstActiveIdx, i - 15)
                        var prevSum = 0.0
                        var prevCount = 0
                        for (j in prevStart until i) {
                            prevSum += rms[j]
                            prevCount++
                        }
                        val prevAvg = if (prevCount > 0) {
                            (prevSum / prevCount).toFloat()
                        } else {
                            0f
                        }

                        val strongDrop = roll3 >= bodyRefRms * 0.58f
                        val gradualLift = i >= firstActiveIdx + 15 &&
                            roll3 >= bodyRefRms * 0.42f &&
                            prevAvg > 1e-5f &&
                            roll3 >= prevAvg * 1.65f
                        if (strongDrop || gradualLift) {
                            introEndMs = (introOffset + (i * stepMs).toLong())
                                .coerceIn(audioStartMs, introEndCap)
                            found = true
                            break
                        }
                    }
                    if (!found) introEndMs = audioStartMs
                }
            } else {
                audioStartMs = 0L
                introEndMs = 0L
            }
        } else {
            audioStartMs = 0L
            introEndMs = 0L
        }

        // ---- Outro slice: outro wind-down start + real audio end trim ----
        val outroSource = outroPcm?.takeIf { it.isNotEmpty() }
            ?: if (bodyIsFullTrack) monoPcm else null
        val outroOffset = if (outroPcm != null) outroSliceStartMs else 0L
        var audioEndMs = effectiveDurationMs
        var outroStartMs = effectiveDurationMs
        if (outroSource != null && bodyRefRms > 1e-6f) {
            val winSamples = max(1, sampleRate / 10)
            val stepMs = winSamples * 1000.0 / sampleRate.toDouble()
            val rms = computeWindowRms(outroSource, winSamples)

            var lastActiveIdx = -1
            val activeThreshold = max(bodyRefRms * 0.12f, 0.010f)
            for (i in rms.size - 1 downTo 0) {
                if (rms[i] >= activeThreshold) {
                    lastActiveIdx = i
                    break
                }
            }
            val rawAudioEndMs = if (lastActiveIdx >= 0) {
                outroOffset + ((lastActiveIdx + 1) * stepMs).toLong() + 300L
            } else {
                effectiveDurationMs
            }
            val minAudioEnd = max(
                (effectiveDurationMs * 0.70).toLong(),
                effectiveDurationMs - 24_000L
            ).coerceAtLeast(0L)
            val maxAudioEnd = effectiveDurationMs.coerceAtLeast(minAudioEnd)
            audioEndMs = rawAudioEndMs.coerceIn(minAudioEnd, maxAudioEnd)

            var lastFullIdx = -1
            val scanStart = lastActiveIdx.coerceAtLeast(0)
            for (i in scanStart downTo 0) {
                var sum5 = 0.0
                var count5 = 0
                for (j in max(0, i - 4)..i) {
                    sum5 += rms[j]
                    count5++
                }
                val roll5 = (sum5 / count5).toFloat()
                if (roll5 >= bodyRefRms * 0.60f) {
                    lastFullIdx = i
                    break
                }
            }
            val rawOutroStartMs = if (lastFullIdx >= 0) {
                outroOffset + ((lastFullIdx + 1) * stepMs).toLong()
            } else {
                audioEndMs
            }
            val minOutroStart = max(
                (effectiveDurationMs * 0.72).toLong(),
                audioEndMs - 18_000L
            ).coerceAtLeast(0L)
            val maxOutroStart = audioEndMs.coerceAtLeast(minOutroStart)
            outroStartMs = rawOutroStartMs.coerceIn(minOutroStart, maxOutroStart)
        } else {
            audioEndMs = effectiveDurationMs
            outroStartMs = effectiveDurationMs
        }

        val peakDropMs = computePeakDropMs(monoPcm, sampleRate, effectiveDurationMs)
        return EdgeCueResult(
            audioStartMs = audioStartMs,
            introEndMs = introEndMs,
            outroStartMs = outroStartMs,
            audioEndMs = audioEndMs,
            peakDropMs = peakDropMs
        )
    }

    private fun computeBeatPhaseMs(
        slice: FloatArray?,
        sliceStartMs: Long,
        sampleRate: Int,
        bpm: Float,
        beatStrength: Float,
        useTailWindow: Boolean = false
    ): Long {
        if (slice == null || slice.size < sampleRate || sampleRate <= 0 ||
            !bpm.isFinite() || bpm !in 65f..170f || beatStrength < 0.18f
        ) {
            return -1L
        }
        val beatPeriodMs = 60_000.0 / bpm.toDouble()
        if (!beatPeriodMs.isFinite() || beatPeriodMs <= 0.0) return -1L

        val maxWindowSamples = min(slice.size, sampleRate * 10)
        val windowStartSample = if (useTailWindow && slice.size > maxWindowSamples) {
            slice.size - maxWindowSamples
        } else {
            0
        }
        val effectiveSliceStartMs = sliceStartMs.toDouble() +
            (windowStartSample.toDouble() * 1000.0 / sampleRate.toDouble())

        val rc = 1.0 / (2.0 * PI * 180.0)
        val dt = 1.0 / sampleRate.toDouble()
        val a = (dt / (rc + dt)).toFloat()

        val frameSize = max(1, sampleRate / 100)
        val frameCount = maxWindowSamples / frameSize
        if (frameCount <= 1) return -1L
        val frameRms = FloatArray(frameCount)

        var y = 0f
        var cursor = windowStartSample
        for (f in 0 until frameCount) {
            var sumSquares = 0.0
            for (i in 0 until frameSize) {
                val raw = slice[cursor++]
                val x = if (raw.isFinite()) raw else 0f
                y += a * (x - y)
                sumSquares += y.toDouble() * y.toDouble()
            }
            frameRms[f] = sqrt(sumSquares / frameSize).toFloat()
        }

        val binCount = (beatPeriodMs / 10.0).roundToInt().coerceIn(16, 120)
        val hist = DoubleArray(binCount)
        val frameDurationMs = frameSize * 1000.0 / sampleRate.toDouble()
        for (f in 1 until frameCount) {
            val flux = max(0.0, (frameRms[f] - frameRms[f - 1]).toDouble())
            if (flux <= 0.0) continue
            val absTimeMs = effectiveSliceStartMs + f * frameDurationMs
            val wrappedMs = ((absTimeMs % beatPeriodMs) + beatPeriodMs) % beatPeriodMs
            val bin = ((wrappedMs / beatPeriodMs) * binCount).toInt().coerceIn(0, binCount - 1)
            hist[bin] += flux
        }

        var bestBin = -1
        var bestVal = 0.0
        for (b in 0 until binCount) {
            val prev = hist[(b - 1 + binCount) % binCount]
            val curr = hist[b]
            val next = hist[(b + 1) % binCount]
            val smoothed = 0.25 * prev + 0.50 * curr + 0.25 * next
            if (smoothed > bestVal) {
                bestVal = smoothed
                bestBin = b
            }
        }
        if (bestBin < 0 || bestVal <= 1e-9) return -1L

        val absPhaseMs = (bestBin.toDouble() + 0.5) * beatPeriodMs / binCount.toDouble()
        return absPhaseMs.roundToLong().coerceIn(0L, beatPeriodMs.roundToLong().coerceAtLeast(1L))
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

        const val SPECTRAL_FFT_SIZE = 2048
        const val MAX_SPECTRAL_FRAMES = 256
        const val BRIGHTNESS_LOW_BAND_HZ = 450.0
        const val BRIGHTNESS_HIGH_BAND_HZ = 1400.0
        const val BRIGHTNESS_MIN_HZ = 250.0
        const val BRIGHTNESS_MAX_HZ = 3200.0
        const val BRIGHTNESS_HIGH_RATIO_SPAN = 0.45
        const val BRIGHTNESS_MAX_ANALYSIS_HZ = 4500.0
        const val BRIGHTNESS_MAX_SAMPLE_RATE_FRACTION = 0.42

        const val ACTIVE_LOUDNESS_MIN_DB = -26.0
        const val ACTIVE_LOUDNESS_MAX_DB = -6.0
        const val SPECTRAL_FLUX_SPAN = 0.30
        const val UPPER_MID_LOW_HZ = 800.0
        const val UPPER_MID_HIGH_HZ = 3800.0
        const val UPPER_MID_RATIO_FLOOR = 0.10
        const val UPPER_MID_RATIO_SPAN = 0.45
        const val BEAT_STRENGTH_FLOOR = 0.05
        const val BEAT_STRENGTH_SPAN = 0.45

        const val PUNCH_MIN_SAMPLES = 512
        const val PUNCH_SUSTAINED_ONSET_FLOOR = 0.12
        const val PUNCH_SUSTAINED_ONSET_SPAN = 0.85
        const val PUNCH_MEAN_JUMP_FLOOR = 0.03
        const val PUNCH_MEAN_JUMP_SPAN = 0.35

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

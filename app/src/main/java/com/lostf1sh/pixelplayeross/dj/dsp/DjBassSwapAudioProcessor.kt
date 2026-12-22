package com.lostf1sh.pixelplayeross.dj.dsp

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Real-time DJ bass-swap 2nd-order Butterworth high-pass (180 Hz, 12 dB/oct) +
 * click-free LUFS attenuation AudioProcessor.
 *
 * Both [highPassMix] and [targetGainScale] slew smoothly per audio frame over 20 ms.
 * When both are idle and settled, audio passes through bit-identically with zero DSP math.
 */
@androidx.annotation.OptIn(UnstableApi::class)
class DjBassSwapAudioProcessor : AudioProcessor {

    @Volatile
    var highPassMix: Float = 0f

    @Volatile
    var targetGainScale: Float = 1f

    @Volatile
    private var snapHighPassMix: Boolean = false

    private var inputFormat: AudioFormat = AudioFormat.NOT_SET
    private var outputFormat: AudioFormat = AudioFormat.NOT_SET
    private var reusableBuffer: ByteBuffer = AudioProcessor.EMPTY_BUFFER
    private var outputBuffer: ByteBuffer = AudioProcessor.EMPTY_BUFFER
    private var inputEnded = false

    // 2nd-order Butterworth high-pass biquad coefficients (Direct Form II Transposed)
    private var b0: Double = 1.0
    private var b1: Double = 0.0
    private var b2: Double = 0.0
    private var a1: Double = 0.0
    private var a2: Double = 0.0
    private var z1 = DoubleArray(0)
    private var z2 = DoubleArray(0)
    private var filterStateDirty: Boolean = false

    private var currentHighPassMix: Float = 0f
    private var currentGainScale: Float = 1f
    private var slewPerFrame: Float = 0.001f

    /**
     * Primes [highPassMix] immediately without ramping (use while player is silent/paused
     * right before starting an incoming crossfade deck so zero stray bass leaks on frame 0).
     */
    fun setHighPassMixImmediate(mix: Float) {
        highPassMix = sanitizedMix(mix)
        snapHighPassMix = true
    }

    override fun configure(inputAudioFormat: AudioFormat): AudioFormat {
        val supported = (inputAudioFormat.encoding == C.ENCODING_PCM_16BIT ||
            inputAudioFormat.encoding == C.ENCODING_PCM_FLOAT) &&
            inputAudioFormat.channelCount > 0 &&
            inputAudioFormat.sampleRate > 0

        if (!supported) {
            inputFormat = AudioFormat.NOT_SET
            outputFormat = AudioFormat.NOT_SET
            return AudioFormat.NOT_SET
        }

        inputFormat = inputAudioFormat
        outputFormat = inputAudioFormat

        val sr = inputAudioFormat.sampleRate.toDouble()
        val cutoff = CUTOFF_HZ.coerceIn(20.0, sr * 0.45)
        val w0 = 2.0 * PI * cutoff / sr
        val cosW0 = cos(w0)
        val sinW0 = sin(w0)
        val alpha = sinW0 / (2.0 * BUTTERWORTH_Q)
        val a0 = 1.0 + alpha
        b0 = ((1.0 + cosW0) * 0.5) / a0
        b1 = (-(1.0 + cosW0)) / a0
        b2 = ((1.0 + cosW0) * 0.5) / a0
        a1 = (-2.0 * cosW0) / a0
        a2 = (1.0 - alpha) / a0

        slewPerFrame = (1.0 / (sr * RAMP_SECONDS))
            .toFloat()
            .coerceIn(0.0001f, 0.05f)
        z1 = DoubleArray(inputAudioFormat.channelCount)
        z2 = DoubleArray(inputAudioFormat.channelCount)
        filterStateDirty = false
        currentHighPassMix = sanitizedMix(highPassMix)
        snapHighPassMix = false
        currentGainScale = sanitizedGain(targetGainScale)
        return outputFormat
    }

    override fun isActive(): Boolean = outputFormat != AudioFormat.NOT_SET

    override fun queueInput(inputBuffer: ByteBuffer) {
        val remaining = inputBuffer.remaining()
        if (remaining <= 0) return

        val targetMix = sanitizedMix(highPassMix)
        if (snapHighPassMix) {
            currentHighPassMix = targetMix
            snapHighPassMix = false
        }
        val targetGain = sanitizedGain(targetGainScale)
        val channels = inputFormat.channelCount

        val hpBypassed = targetMix <= PASSTHROUGH_EPSILON &&
            currentHighPassMix <= PASSTHROUGH_EPSILON
        if (hpBypassed) {
            currentHighPassMix = 0f
            if (filterStateDirty) {
                z1.fill(0.0)
                z2.fill(0.0)
                filterStateDirty = false
            }
        }

        val gainBypassed = abs(targetGain - 1f) <= GAIN_EPSILON &&
            abs(currentGainScale - 1f) <= GAIN_EPSILON

        if (reusableBuffer.capacity() < remaining) {
            reusableBuffer = ByteBuffer.allocateDirect(remaining).order(ByteOrder.nativeOrder())
        } else {
            reusableBuffer.clear()
        }

        if ((hpBypassed && gainBypassed) || channels <= 0) {
            if (gainBypassed) {
                currentGainScale = 1f
            }
            reusableBuffer.put(inputBuffer)
            reusableBuffer.flip()
            outputBuffer = reusableBuffer
            return
        }

        if (!hpBypassed) {
            filterStateDirty = true
        }

        val cb0 = b0
        val cb1 = b1
        val cb2 = b2
        val ca1 = a1
        val ca2 = a2
        val slew = slewPerFrame

        when (inputFormat.encoding) {
            C.ENCODING_PCM_16BIT -> {
                val frameBytes = channels * 2
                val frames = remaining / frameBytes
                for (f in 0 until frames) {
                    val gain = stepGain(targetGain, slew).toDouble()
                    val mix = if (hpBypassed) 0.0 else stepMix(targetMix, slew).toDouble()
                    val dry = 1.0 - mix
                    for (ch in 0 until channels) {
                        val x = inputBuffer.short.toDouble()
                        val processed = if (hpBypassed) {
                            x * gain
                        } else {
                            val hp = cb0 * x + z1[ch]
                            z1[ch] = cb1 * x - ca1 * hp + z2[ch]
                            z2[ch] = cb2 * x - ca2 * hp
                            (dry * x + mix * hp) * gain
                        }
                        val clamped = processed.coerceIn(
                            Short.MIN_VALUE.toDouble(),
                            Short.MAX_VALUE.toDouble()
                        )
                        reusableBuffer.putShort(clamped.roundToInt().toShort())
                    }
                }
                if (inputBuffer.hasRemaining()) {
                    reusableBuffer.put(inputBuffer)
                }
            }
            C.ENCODING_PCM_FLOAT -> {
                val frameBytes = channels * 4
                val frames = remaining / frameBytes
                for (f in 0 until frames) {
                    val gain = stepGain(targetGain, slew).toDouble()
                    val mix = if (hpBypassed) 0.0 else stepMix(targetMix, slew).toDouble()
                    val dry = 1.0 - mix
                    for (ch in 0 until channels) {
                        val x = inputBuffer.float.toDouble()
                        val processed = if (hpBypassed) {
                            x * gain
                        } else {
                            val hp = cb0 * x + z1[ch]
                            z1[ch] = cb1 * x - ca1 * hp + z2[ch]
                            z2[ch] = cb2 * x - ca2 * hp
                            (dry * x + mix * hp) * gain
                        }
                        reusableBuffer.putFloat(processed.coerceIn(-1.0, 1.0).toFloat())
                    }
                }
                if (inputBuffer.hasRemaining()) {
                    reusableBuffer.put(inputBuffer)
                }
            }
            else -> {
                reusableBuffer.put(inputBuffer)
            }
        }

        reusableBuffer.flip()
        outputBuffer = reusableBuffer
    }

    private fun stepGain(targetGain: Float, slew: Float): Float {
        val diff = targetGain - currentGainScale
        currentGainScale = if (abs(diff) <= slew) {
            targetGain
        } else if (diff > 0f) {
            currentGainScale + slew
        } else {
            currentGainScale - slew
        }
        return currentGainScale
    }

    private fun stepMix(targetMix: Float, slew: Float): Float {
        val diff = targetMix - currentHighPassMix
        currentHighPassMix = if (abs(diff) <= slew) {
            targetMix
        } else if (diff > 0f) {
            currentHighPassMix + slew
        } else {
            currentHighPassMix - slew
        }
        return currentHighPassMix
    }

    private fun sanitizedGain(raw: Float): Float =
        if (raw.isFinite()) raw.coerceIn(MIN_GAIN_SCALE, 1f) else 1f

    private fun sanitizedMix(raw: Float): Float =
        if (raw.isFinite()) raw.coerceIn(0f, 1f) else 0f

    override fun queueEndOfStream() {
        inputEnded = true
    }

    override fun getOutput(): ByteBuffer {
        val out = outputBuffer
        outputBuffer = AudioProcessor.EMPTY_BUFFER
        return out
    }

    override fun isEnded(): Boolean = inputEnded && outputBuffer === AudioProcessor.EMPTY_BUFFER

    override fun flush() {
        outputBuffer = AudioProcessor.EMPTY_BUFFER
        inputEnded = false
        z1.fill(0.0)
        z2.fill(0.0)
        filterStateDirty = false
        currentHighPassMix = sanitizedMix(highPassMix)
        snapHighPassMix = false
        currentGainScale = sanitizedGain(targetGainScale)
    }

    override fun reset() {
        highPassMix = 0f
        currentHighPassMix = 0f
        snapHighPassMix = false
        targetGainScale = 1f
        currentGainScale = 1f
        flush()
        reusableBuffer = AudioProcessor.EMPTY_BUFFER
        inputFormat = AudioFormat.NOT_SET
        outputFormat = AudioFormat.NOT_SET
    }

    companion object {
        const val CUTOFF_HZ = 180.0
        const val BUTTERWORTH_Q = 0.7071067811865476
        const val PASSTHROUGH_EPSILON = 0.002f
        const val GAIN_EPSILON = 0.002f
        const val MIN_GAIN_SCALE = 0.50f
        const val RAMP_SECONDS = 0.020
    }
}

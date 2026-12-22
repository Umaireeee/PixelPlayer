package com.lostf1sh.pixelplayeross.dj.dsp

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Real-time DJ bass-swap high-pass + click-free LUFS attenuation AudioProcessor.
 *
 * When [highPassMix] is 0f and [targetGainScale] is 1f (and settled), audio passes
 * through bit-identically with zero DSP math.
 */
@androidx.annotation.OptIn(UnstableApi::class)
class DjBassSwapAudioProcessor : AudioProcessor {

    @Volatile
    var highPassMix: Float = 0f

    @Volatile
    var targetGainScale: Float = 1f

    private var inputFormat: AudioFormat = AudioFormat.NOT_SET
    private var outputFormat: AudioFormat = AudioFormat.NOT_SET
    private var reusableBuffer: ByteBuffer = AudioProcessor.EMPTY_BUFFER
    private var outputBuffer: ByteBuffer = AudioProcessor.EMPTY_BUFFER
    private var inputEnded = false

    private var alpha: Float = 0.96f
    private var prevIn = FloatArray(0)
    private var prevOut = FloatArray(0)
    private var filterStateDirty: Boolean = false

    private var currentGainScale: Float = 1f
    private var gainSlewPerFrame: Float = 0.001f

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
        val rc = 1.0 / (2.0 * PI * CUTOFF_HZ)
        val dt = 1.0 / inputAudioFormat.sampleRate.toDouble()
        alpha = (rc / (rc + dt)).toFloat().coerceIn(0.5f, 0.999f)
        gainSlewPerFrame = (1.0 / (inputAudioFormat.sampleRate * GAIN_RAMP_SECONDS))
            .toFloat()
            .coerceIn(0.0001f, 0.05f)
        prevIn = FloatArray(inputAudioFormat.channelCount)
        prevOut = FloatArray(inputAudioFormat.channelCount)
        filterStateDirty = false
        currentGainScale = sanitizedGain(targetGainScale)
        return outputFormat
    }

    override fun isActive(): Boolean = outputFormat != AudioFormat.NOT_SET

    override fun queueInput(inputBuffer: ByteBuffer) {
        val remaining = inputBuffer.remaining()
        if (remaining <= 0) return

        val mix = highPassMix.coerceIn(0f, 1f)
        val targetGain = sanitizedGain(targetGainScale)
        val channels = inputFormat.channelCount

        val hpBypassed = mix <= PASSTHROUGH_EPSILON
        if (hpBypassed && filterStateDirty) {
            prevIn.fill(0f)
            prevOut.fill(0f)
            filterStateDirty = false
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

        val a = alpha
        val dry = 1f - mix
        val slew = gainSlewPerFrame

        when (inputFormat.encoding) {
            C.ENCODING_PCM_16BIT -> {
                val frameBytes = channels * 2
                val frames = remaining / frameBytes
                for (f in 0 until frames) {
                    val gain = stepGain(targetGain, slew)
                    for (ch in 0 until channels) {
                        val x = inputBuffer.short.toFloat()
                        val processed = if (hpBypassed) {
                            x * gain
                        } else {
                            val hp = a * (prevOut[ch] + x - prevIn[ch])
                            prevIn[ch] = x
                            prevOut[ch] = hp
                            (dry * x + mix * hp) * gain
                        }
                        val clamped = processed.coerceIn(
                            Short.MIN_VALUE.toFloat(),
                            Short.MAX_VALUE.toFloat()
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
                    val gain = stepGain(targetGain, slew)
                    for (ch in 0 until channels) {
                        val x = inputBuffer.float
                        val processed = if (hpBypassed) {
                            x * gain
                        } else {
                            val hp = a * (prevOut[ch] + x - prevIn[ch])
                            prevIn[ch] = x
                            prevOut[ch] = hp
                            (dry * x + mix * hp) * gain
                        }
                        reusableBuffer.putFloat(processed.coerceIn(-1f, 1f))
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

    private fun sanitizedGain(raw: Float): Float =
        if (raw.isFinite()) raw.coerceIn(MIN_GAIN_SCALE, 1f) else 1f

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
        prevIn.fill(0f)
        prevOut.fill(0f)
        filterStateDirty = false
        currentGainScale = sanitizedGain(targetGainScale)
    }

    override fun reset() {
        highPassMix = 0f
        targetGainScale = 1f
        currentGainScale = 1f
        flush()
        reusableBuffer = AudioProcessor.EMPTY_BUFFER
        inputFormat = AudioFormat.NOT_SET
        outputFormat = AudioFormat.NOT_SET
    }

    companion object {
        const val CUTOFF_HZ = 220.0
        const val PASSTHROUGH_EPSILON = 0.002f
        const val GAIN_EPSILON = 0.002f
        const val MIN_GAIN_SCALE = 0.50f
        const val GAIN_RAMP_SECONDS = 0.020
    }
}

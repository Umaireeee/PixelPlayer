package com.lostf1sh.pixelplayeross.dj.dsp

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI

/**
 * Real-time DJ bass-swap high-pass AudioProcessor.
 *
 * When [highPassMix] is 0f, audio passes through untouched with zero allocations.
 * During a crossfade, ramping [highPassMix] up on the outgoing deck and down on the incoming
 * deck clears overlapping sub-bass/kick mud (~220 Hz 1st-order high-pass wet/dry blend).
 */
@androidx.annotation.OptIn(UnstableApi::class)
class DjBassSwapAudioProcessor : AudioProcessor {

    @Volatile
    var highPassMix: Float = 0f

    private var inputFormat: AudioFormat = AudioFormat.NOT_SET
    private var outputFormat: AudioFormat = AudioFormat.NOT_SET
    private var reusableBuffer: ByteBuffer = AudioProcessor.EMPTY_BUFFER
    private var outputBuffer: ByteBuffer = AudioProcessor.EMPTY_BUFFER
    private var inputEnded = false

    private var alpha: Float = 0.96f
    private var prevIn = FloatArray(0)
    private var prevOut = FloatArray(0)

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
        prevIn = FloatArray(inputAudioFormat.channelCount)
        prevOut = FloatArray(inputAudioFormat.channelCount)
        return outputFormat
    }

    override fun isActive(): Boolean = outputFormat != AudioFormat.NOT_SET

    override fun queueInput(inputBuffer: ByteBuffer) {
        val remaining = inputBuffer.remaining()
        if (remaining <= 0) return

        val mix = highPassMix.coerceIn(0f, 1f)
        val channels = inputFormat.channelCount
        if (mix <= PASSTHROUGH_EPSILON || channels <= 0) {
            if (reusableBuffer.capacity() < remaining) {
                reusableBuffer = ByteBuffer.allocateDirect(remaining).order(ByteOrder.nativeOrder())
            } else {
                reusableBuffer.clear()
            }
            reusableBuffer.put(inputBuffer)
            reusableBuffer.flip()
            outputBuffer = reusableBuffer
            return
        }

        if (reusableBuffer.capacity() < remaining) {
            reusableBuffer = ByteBuffer.allocateDirect(remaining).order(ByteOrder.nativeOrder())
        } else {
            reusableBuffer.clear()
        }

        val a = alpha
        val dry = 1f - mix
        when (inputFormat.encoding) {
            C.ENCODING_PCM_16BIT -> {
                val samples = remaining / 2
                var ch = 0
                for (i in 0 until samples) {
                    val x = inputBuffer.short.toFloat()
                    val hp = a * (prevOut[ch] + x - prevIn[ch])
                    prevIn[ch] = x
                    prevOut[ch] = hp
                    val y = (dry * x + mix * hp).coerceIn(Short.MIN_VALUE.toFloat(), Short.MAX_VALUE.toFloat())
                    reusableBuffer.putShort(y.toInt().toShort())
                    ch++
                    if (ch == channels) ch = 0
                }
            }
            C.ENCODING_PCM_FLOAT -> {
                val samples = remaining / 4
                var ch = 0
                for (i in 0 until samples) {
                    val x = inputBuffer.float
                    val hp = a * (prevOut[ch] + x - prevIn[ch])
                    prevIn[ch] = x
                    prevOut[ch] = hp
                    val y = (dry * x + mix * hp).coerceIn(-1f, 1f)
                    reusableBuffer.putFloat(y)
                    ch++
                    if (ch == channels) ch = 0
                }
            }
            else -> {
                reusableBuffer.put(inputBuffer)
            }
        }

        reusableBuffer.flip()
        outputBuffer = reusableBuffer
    }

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
    }

    override fun reset() {
        flush()
        highPassMix = 0f
        reusableBuffer = AudioProcessor.EMPTY_BUFFER
        inputFormat = AudioFormat.NOT_SET
        outputFormat = AudioFormat.NOT_SET
    }

    private companion object {
        const val CUTOFF_HZ = 220.0
        const val PASSTHROUGH_EPSILON = 0.002f
    }
}

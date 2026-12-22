package com.lostf1sh.pixelplayeross.dj

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.util.UnstableApi
import com.lostf1sh.pixelplayeross.dj.dsp.DjBassSwapAudioProcessor
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin
import kotlin.math.sqrt
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@androidx.annotation.OptIn(UnstableApi::class)
class DjBassSwapAudioProcessorTest {

    private fun pcm16Buffer(samples: ShortArray): ByteBuffer {
        val buf = ByteBuffer.allocateDirect(samples.size * 2).order(ByteOrder.nativeOrder())
        for (s in samples) buf.putShort(s)
        buf.flip()
        return buf
    }

    private fun readPcm16(buf: ByteBuffer): ShortArray {
        val count = buf.remaining() / 2
        val out = ShortArray(count)
        for (i in 0 until count) out[i] = buf.short
        return out
    }

    @Test
    fun `passthrough is bit-identical when highPassMix is 0 and targetGainScale is 1`() {
        val processor = DjBassSwapAudioProcessor()
        processor.configure(AudioFormat(44_100, 2, C.ENCODING_PCM_16BIT))

        val input = ShortArray(128) { i -> ((i * 513) - 16_000).toShort() }
        processor.queueInput(pcm16Buffer(input))
        val output = readPcm16(processor.getOutput())

        assertEquals(input.size, output.size)
        for (i in input.indices) {
            assertEquals(input[i], output[i], "Sample mismatch at index $i")
        }
    }

    @Test
    fun `stale biquad filter state resets cleanly after slewing back to passthrough`() {
        val processor = DjBassSwapAudioProcessor()
        processor.configure(AudioFormat(44_100, 2, C.ENCODING_PCM_16BIT))

        // Excite biquad state with non-zero DC/signal while highPassMix is active
        processor.highPassMix = 0.95f
        processor.queueInput(pcm16Buffer(ShortArray(1024 * 2) { 16_000 }))
        processor.getOutput()

        // Slew back to passthrough (>20ms at 44.1kHz) then confirm passthrough clears state
        processor.highPassMix = 0f
        processor.queueInput(pcm16Buffer(ShortArray(1024 * 2) { 0 }))
        processor.getOutput()
        processor.queueInput(pcm16Buffer(ShortArray(16 * 2) { 0 }))
        processor.getOutput()

        // Re-engage highPassMix on silence: zero stale state means every sample must be 0
        processor.highPassMix = 0.95f
        processor.queueInput(pcm16Buffer(ShortArray(32 * 2) { 0 }))
        val output = readPcm16(processor.getOutput())

        assertTrue(output.all { it == 0.toShort() }, "Expected clean zero output after reset")
    }

    @Test
    fun `targetGainScale ramps smoothly without step jump and converges to target attenuation`() {
        val processor = DjBassSwapAudioProcessor()
        processor.configure(AudioFormat(44_100, 2, C.ENCODING_PCM_16BIT))

        processor.highPassMix = 0f
        processor.targetGainScale = 0.5f

        val frames = 2000
        processor.queueInput(pcm16Buffer(ShortArray(frames * 2) { 20_000 }))
        val output = readPcm16(processor.getOutput())

        assertTrue(output[0] > 19_000, "Expected smooth ramp start, got ${output[0]}")
        val last = output[output.lastIndex]
        assertTrue(last in 9_995..10_005, "Expected converged attenuation ~10000, got $last")
    }

    @Test
    fun `butterworth 180Hz high-pass attenuates 60Hz sub-bass while preserving 2kHz highs`() {
        val sr = 44_100
        val processor = DjBassSwapAudioProcessor()
        processor.configure(AudioFormat(sr, 1, C.ENCODING_PCM_FLOAT))

        fun sineRmsAfterFilter(freqHz: Double): Double {
            processor.flush()
            processor.setHighPassMixImmediate(1f)
            val total = 4096
            val buf = ByteBuffer.allocateDirect(total * 4).order(ByteOrder.nativeOrder())
            for (i in 0 until total) {
                val sample = (0.8 * sin(2.0 * PI * freqHz * i / sr)).toFloat()
                buf.putFloat(sample)
            }
            buf.flip()
            processor.queueInput(buf)
            val out = processor.getOutput()
            var sumSq = 0.0
            var count = 0
            for (i in 0 until total) {
                val y = out.float.toDouble()
                if (i >= total / 2) {
                    sumSq += y * y
                    count++
                }
            }
            return sqrt(sumSq / count)
        }

        val subBassRms = sineRmsAfterFilter(60.0)
        val highsRms = sineRmsAfterFilter(2_000.0)

        assertTrue(subBassRms < 0.12, "Expected strong 60Hz attenuation, got RMS=$subBassRms")
        assertTrue(highsRms > 0.50, "Expected 2kHz clarity preserved, got RMS=$highsRms")
    }
}

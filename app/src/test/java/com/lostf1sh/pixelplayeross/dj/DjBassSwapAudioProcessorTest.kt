package com.lostf1sh.pixelplayeross.dj

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.util.UnstableApi
import com.lostf1sh.pixelplayeross.dj.dsp.DjBassSwapAudioProcessor
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

@androidx.annotation.OptIn(UnstableApi::class)
class DjBassSwapAudioProcessorTest {

    private val format = AudioProcessor.AudioFormat(
        44_100,
        2,
        C.ENCODING_PCM_16BIT
    )

    private fun shortBuffer(samples: ShortArray): ByteBuffer {
        val buffer = ByteBuffer.allocateDirect(samples.size * 2).order(ByteOrder.nativeOrder())
        samples.forEach { buffer.putShort(it) }
        buffer.flip()
        return buffer
    }

    private fun readShorts(buffer: ByteBuffer): ShortArray {
        val copy = buffer.duplicate().order(ByteOrder.nativeOrder())
        return ShortArray(copy.remaining() / 2) { copy.short }
    }

    private fun stereoFrames(frames: Int, left: Int, right: Int = left): ShortArray =
        ShortArray(frames * 2) { index ->
            if (index % 2 == 0) left.toShort() else right.toShort()
        }

    @Test
    fun `passthrough is bit-identical when highPassMix is 0 and targetGainScale is 1`() {
        val processor = DjBassSwapAudioProcessor()
        processor.configure(format)
        processor.highPassMix = 0f
        processor.targetGainScale = 1f

        val input = ShortArray(128) { index -> (index * 37 - 1000).toShort() }
        processor.queueInput(shortBuffer(input))
        val output = readShorts(processor.getOutput())

        assertArrayEquals(input, output)
    }

    @Test
    fun `stale high-pass filter state resets cleanly on passthrough entry`() {
        val processor = DjBassSwapAudioProcessor()
        processor.configure(format)

        processor.highPassMix = 0.85f
        processor.queueInput(shortBuffer(stereoFrames(256, 16_000)))
        processor.getOutput()

        processor.highPassMix = 0f
        processor.queueInput(shortBuffer(stereoFrames(16, 0)))
        processor.getOutput()

        processor.highPassMix = 0.85f
        processor.queueInput(shortBuffer(stereoFrames(32, 0)))
        val output = readShorts(processor.getOutput())

        assertArrayEquals(ShortArray(64), output)
    }

    @Test
    fun `targetGainScale ramps smoothly without step jump and converges to target attenuation`() {
        val processor = DjBassSwapAudioProcessor()
        processor.configure(format)
        processor.highPassMix = 0f
        processor.targetGainScale = 1f
        processor.targetGainScale = 0.5f

        processor.queueInput(shortBuffer(stereoFrames(2000, 20_000)))
        val output = readShorts(processor.getOutput())

        assertTrue(output.first().toInt() > 19_000, "First frame jumped to ${output.first()}")
        assertTrue(
            output.last().toInt() in 9_995..10_005,
            "Last frame did not converge: ${output.last()}"
        )
    }
}

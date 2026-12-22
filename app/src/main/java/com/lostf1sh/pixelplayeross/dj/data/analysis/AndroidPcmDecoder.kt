package com.lostf1sh.pixelplayeross.dj.data.analysis

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.inject.Inject
import javax.inject.Singleton
import timber.log.Timber

/**
 * PCM captured from a single local track, already downmixed to mono and decimated to ~11025 Hz.
 * For long tracks this holds a capped 18-second analysis window starting around 35% into the
 * track; [sampleRate] is always the exact post-decimation rate and [durationMs] still reports
 * the full track duration when it is known.
 */
data class DecodedMonoPcm(
    val samples: FloatArray,
    val sampleRate: Int,
    val durationMs: Long
)

/**
 * Android MediaExtractor + MediaCodec based decoder used by offline track analysis.
 * Returns null gracefully for unsupported, corrupt, or unreadable local media.
 */
@Singleton
class AndroidPcmDecoder @Inject constructor(
    @ApplicationContext private val context: Context
) {

    fun decode(uriOrPath: String): DecodedMonoPcm? {
        if (uriOrPath.isBlank()) return null
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        val startedNanos = System.nanoTime()
        try {
            if (!openExtractor(extractor, uriOrPath)) return null

            val trackIndex = findAudioTrack(extractor)
            if (trackIndex < 0) {
                Timber.tag(TAG).w("No audio track found in %s", uriOrPath)
                return null
            }
            extractor.selectTrack(trackIndex)

            val inputFormat = extractor.getTrackFormat(trackIndex)
            val mime = inputFormat.getString(MediaFormat.KEY_MIME)
            if (mime.isNullOrBlank()) {
                Timber.tag(TAG).w("Audio track has no MIME type in %s", uriOrPath)
                return null
            }

            val knownDurationUs = inputFormat.longOrDefault(MediaFormat.KEY_DURATION, 0L)
            val knownDurationMs = if (knownDurationUs > 0L) knownDurationUs / 1000L else 0L
            // One seek at most: long tracks decode a single mid-track analysis slice, while
            // short tracks decode from the start so their intro is captured accurately.
            if (knownDurationUs > SHORT_TRACK_MAX_DURATION_US) {
                val seekUs = (knownDurationUs * SEEK_FRACTION_NUMERATOR) /
                    SEEK_FRACTION_DENOMINATOR
                runCatching {
                    extractor.seekTo(seekUs.coerceAtLeast(0L), MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
                }
            }

            var originalSampleRate = inputFormat.intOrDefault(
                MediaFormat.KEY_SAMPLE_RATE,
                DEFAULT_SAMPLE_RATE
            ).coerceAtLeast(1)
            var channelCount = inputFormat.intOrDefault(
                MediaFormat.KEY_CHANNEL_COUNT,
                1
            ).coerceAtLeast(1)

            // Integer step (not ceil) so 48 kHz decimates by exactly 4 to 12000 Hz, and the
            // analyzer always receives the true post-decimation sample rate.
            var decimationStep = decimationStepFor(originalSampleRate)
            var effectiveSampleRate = (originalSampleRate / decimationStep).coerceAtLeast(1)
            var maxOutputSamples = maxSamplesFor(effectiveSampleRate)

            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(inputFormat, null, null, 0)
            codec.start()

            val accumulator = FloatAccumulator(maxOutputSamples)
            val downsampler = PcmDownsampler(decimationStep, accumulator, maxOutputSamples)
            val bufferInfo = MediaCodec.BufferInfo()

            var inputDone = false
            var outputDone = false
            var pcmEncoding = AudioFormat.ENCODING_PCM_16BIT
            var idleLoops = 0

            while (!outputDone && accumulator.size < maxOutputSamples) {
                if (System.nanoTime() - startedNanos > WALL_CLOCK_CAP_NS) {
                    Timber.tag(TAG).w("Decode wall-clock cap reached for %s", uriOrPath)
                    break
                }

                var progressed = false

                if (!inputDone) {
                    val inputIndex = codec.dequeueInputBuffer(DEQUEUE_TIMEOUT_US)
                    if (inputIndex >= 0) {
                        val inputBuffer = codec.getInputBuffer(inputIndex)
                        if (inputBuffer == null) {
                            codec.queueInputBuffer(
                                inputIndex,
                                0,
                                0,
                                0L,
                                MediaCodec.BUFFER_FLAG_END_OF_STREAM
                            )
                            inputDone = true
                        } else {
                            inputBuffer.clear()
                            val sampleSize = extractor.readSampleData(inputBuffer, 0)
                            if (sampleSize < 0) {
                                codec.queueInputBuffer(
                                    inputIndex,
                                    0,
                                    0,
                                    0L,
                                    MediaCodec.BUFFER_FLAG_END_OF_STREAM
                                )
                                inputDone = true
                            } else {
                                val presentationTimeUs = extractor.sampleTime.coerceAtLeast(0L)
                                codec.queueInputBuffer(
                                    inputIndex,
                                    0,
                                    sampleSize,
                                    presentationTimeUs,
                                    0
                                )
                                extractor.advance()
                            }
                        }
                        progressed = true
                    }
                }

                val outputIndex = codec.dequeueOutputBuffer(bufferInfo, DEQUEUE_TIMEOUT_US)
                when {
                    outputIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val outputFormat = codec.outputFormat
                        val outRate = outputFormat.intOrDefault(
                            MediaFormat.KEY_SAMPLE_RATE,
                            originalSampleRate
                        ).coerceAtLeast(1)
                        channelCount = outputFormat.intOrDefault(
                            MediaFormat.KEY_CHANNEL_COUNT,
                            channelCount
                        ).coerceAtLeast(1)
                        pcmEncoding = if (outputFormat.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                            outputFormat.getInteger(MediaFormat.KEY_PCM_ENCODING)
                        } else {
                            AudioFormat.ENCODING_PCM_16BIT
                        }
                        if (outRate != originalSampleRate) {
                            originalSampleRate = outRate
                            decimationStep = decimationStepFor(outRate)
                            effectiveSampleRate = (outRate / decimationStep).coerceAtLeast(1)
                            maxOutputSamples = maxSamplesFor(effectiveSampleRate)
                            accumulator.ensureCapacity(maxOutputSamples)
                            downsampler.configure(decimationStep, maxOutputSamples)
                        }
                        progressed = true
                    }

                    outputIndex >= 0 -> {
                        val outputBuffer = codec.getOutputBuffer(outputIndex)
                        if (outputBuffer != null && bufferInfo.size > 0) {
                            val offset = bufferInfo.offset.coerceAtLeast(0)
                            val size = bufferInfo.size.coerceAtLeast(0)
                            val limit = (offset + size).coerceAtMost(outputBuffer.capacity())
                            if (limit > offset) {
                                outputBuffer.position(offset)
                                outputBuffer.limit(limit)
                                appendPcm(
                                    buffer = outputBuffer,
                                    encoding = pcmEncoding,
                                    channels = channelCount,
                                    downsampler = downsampler
                                )
                            }
                        }
                        codec.releaseOutputBuffer(outputIndex, false)
                        if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            outputDone = true
                        }
                        progressed = true
                    }

                    outputIndex == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                        // Keep draining; handled by the idle loop guard below.
                    }
                }

                if (accumulator.size >= maxOutputSamples) break

                if (progressed) {
                    idleLoops = 0
                } else {
                    idleLoops++
                    if (inputDone && idleLoops >= MAX_IDLE_LOOPS) {
                        outputDone = true
                    } else if (!inputDone && idleLoops >= MAX_IDLE_LOOPS) {
                        // Extractor/codec stopped making progress; bail out safely.
                        break
                    }
                }
            }

            if (accumulator.size == 0) {
                Timber.tag(TAG).w("Decoder produced no PCM samples for %s", uriOrPath)
                return null
            }
            val samples = accumulator.toArray()
            val decodedWindowMs = (samples.size.toLong() * 1000L / effectiveSampleRate)
                .coerceAtMost(ANALYSIS_WINDOW_MS)
            val reportedDurationMs = if (knownDurationMs > 0L) {
                knownDurationMs
            } else {
                decodedWindowMs
            }
            return DecodedMonoPcm(
                samples = samples,
                sampleRate = effectiveSampleRate,
                durationMs = reportedDurationMs
            )
        } catch (t: Throwable) {
            Timber.tag(TAG).e(t, "PCM decode failed for %s", uriOrPath)
            return null
        } finally {
            codec?.let { activeCodec ->
                runCatching { activeCodec.stop() }
                runCatching { activeCodec.release() }
            }
            runCatching { extractor.release() }
        }
    }

    private fun openExtractor(extractor: MediaExtractor, uriOrPath: String): Boolean {
        return try {
            when {
                uriOrPath.startsWith("content://") ||
                    uriOrPath.startsWith("android.resource://") -> {
                    extractor.setDataSource(context, Uri.parse(uriOrPath), null)
                }

                uriOrPath.startsWith("file://") -> {
                    val path = Uri.parse(uriOrPath).path
                    if (path.isNullOrBlank()) {
                        Timber.tag(TAG).w("Blank file URI: %s", uriOrPath)
                        return false
                    }
                    extractor.setDataSource(path)
                }

                uriOrPath.contains("://") -> {
                    extractor.setDataSource(context, Uri.parse(uriOrPath), null)
                }

                else -> {
                    val file = File(uriOrPath)
                    if (file.exists()) {
                        extractor.setDataSource(uriOrPath)
                    } else {
                        val uri = Uri.parse(uriOrPath)
                        if (uri.scheme != null) {
                            extractor.setDataSource(context, uri, null)
                        } else {
                            Timber.tag(TAG).w("Audio file not found or unreadable: %s", uriOrPath)
                            return false
                        }
                    }
                }
            }
            true
        } catch (t: Throwable) {
            Timber.tag(TAG).e(t, "Failed to open audio source: %s", uriOrPath)
            false
        }
    }

    private fun findAudioTrack(extractor: MediaExtractor): Int {
        for (i in 0 until extractor.trackCount) {
            val format = extractor.getTrackFormat(i)
            val mime = format.getString(MediaFormat.KEY_MIME) ?: continue
            if (mime.startsWith("audio/")) return i
        }
        return -1
    }

    private fun appendPcm(
        buffer: ByteBuffer,
        encoding: Int,
        channels: Int,
        downsampler: PcmDownsampler
    ) {
        val safeChannels = channels.coerceAtLeast(1)
        when (encoding) {
            AudioFormat.ENCODING_PCM_FLOAT -> {
                buffer.order(ByteOrder.LITTLE_ENDIAN)
                val frameBytes = 4 * safeChannels
                val frames = buffer.remaining() / frameBytes
                for (frame in 0 until frames) {
                    var sum = 0f
                    for (c in 0 until safeChannels) {
                        sum += buffer.float
                    }
                    downsampler.pushMono(sum / safeChannels)
                    if (downsampler.isFull) return
                }
            }

            AudioFormat.ENCODING_PCM_8BIT -> {
                val frames = buffer.remaining() / safeChannels
                for (frame in 0 until frames) {
                    var sum = 0f
                    for (c in 0 until safeChannels) {
                        val unsigned = buffer.get().toInt() and 0xFF
                        sum += (unsigned - 128) / 128f
                    }
                    downsampler.pushMono(sum / safeChannels)
                    if (downsampler.isFull) return
                }
            }

            else -> {
                buffer.order(ByteOrder.LITTLE_ENDIAN)
                val frameBytes = 2 * safeChannels
                val frames = buffer.remaining() / frameBytes
                for (frame in 0 until frames) {
                    var sum = 0f
                    for (c in 0 until safeChannels) {
                        sum += buffer.short.toFloat() / 32768f
                    }
                    downsampler.pushMono(sum / safeChannels)
                    if (downsampler.isFull) return
                }
            }
        }
    }

    private fun decimationStepFor(sampleRate: Int): Int =
        maxOf(1, sampleRate.coerceAtLeast(1) / TARGET_ANALYSIS_SAMPLE_RATE)

    private fun maxSamplesFor(effectiveSampleRate: Int): Int {
        val rate = effectiveSampleRate.coerceAtLeast(1)
        return ((ANALYSIS_WINDOW_MS * rate) / 1000L).coerceAtLeast(1L).toInt()
    }

    private fun MediaFormat.intOrDefault(key: String, default: Int): Int {
        if (!containsKey(key)) return default
        return runCatching { getInteger(key) }.getOrDefault(default)
    }

    private fun MediaFormat.longOrDefault(key: String, default: Long): Long {
        if (!containsKey(key)) return default
        return runCatching { getLong(key) }.getOrDefault(default)
    }

    /**
     * Box-averages every [decimationStep] consecutive mono samples into one output sample.
     * Averaging (instead of picking/dropping samples) keeps high-frequency content from aliasing
     * into the chroma/key and onset bands.
     */
    private class PcmDownsampler(
        initialStep: Int,
        private val accumulator: FloatAccumulator,
        initialMaxSamples: Int
    ) {
        private var step = initialStep.coerceAtLeast(1)
        private var maxSamples = initialMaxSamples.coerceAtLeast(1)
        private var counter = 0
        private var frameSum = 0f

        val isFull: Boolean
            get() = accumulator.size >= maxSamples

        fun configure(newStep: Int, newMaxSamples: Int) {
            val safeStep = newStep.coerceAtLeast(1)
            if (safeStep != step) {
                step = safeStep
                counter = 0
                frameSum = 0f
            }
            maxSamples = newMaxSamples.coerceAtLeast(1)
        }

        fun pushMono(sample: Float) {
            if (isFull) return
            val safeSample = if (sample.isFinite()) sample else 0f
            frameSum += safeSample
            counter++
            if (counter >= step) {
                accumulator.add(frameSum / step)
                frameSum = 0f
                counter = 0
            }
        }
    }

    /**
     * Fixed-capacity primitive float accumulator. Allocated once up front so decoding performs
     * no boxing and no per-sample list growth.
     */
    private class FloatAccumulator(capacity: Int) {
        private var data = FloatArray(capacity.coerceAtLeast(16))
        var size = 0
            private set

        fun ensureCapacity(capacity: Int) {
            val needed = capacity.coerceAtLeast(16)
            if (data.size < needed) {
                data = data.copyOf(needed)
            }
        }

        fun add(value: Float) {
            if (size < data.size) {
                data[size++] = value
            }
        }

        fun toArray(): FloatArray = data.copyOf(size)
    }

    private companion object {
        const val TAG = "AndroidPcmDecoder"
        const val TARGET_ANALYSIS_SAMPLE_RATE = 11_025
        const val DEFAULT_SAMPLE_RATE = 44_100
        const val ANALYSIS_WINDOW_MS = 18L * 1000L
        const val SHORT_TRACK_MAX_DURATION_US = 25_000_000L
        const val SEEK_FRACTION_NUMERATOR = 35L
        const val SEEK_FRACTION_DENOMINATOR = 100L
        const val WALL_CLOCK_CAP_NS = 6_000_000_000L
        const val DEQUEUE_TIMEOUT_US = 10_000L
        const val MAX_IDLE_LOOPS = 500
    }
}

package com.lostf1sh.pixelplayeross.dj.dsp

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Pure-Kotlin FFT helpers used by the offline DSP analyzers.
 * No native/NDK dependencies.
 */
object FftMath {

    /**
     * Iterative in-place radix-2 Cooley-Tukey FFT.
     * [real] and [imag] must have the same power-of-two length.
     */
    fun fft(real: FloatArray, imag: FloatArray) {
        val n = real.size
        require(n == imag.size) {
            "real and imag must have the same length: ${real.size} vs ${imag.size}"
        }
        if (n <= 1) return
        require(n and (n - 1) == 0) {
            "FFT length must be a power of two, was $n"
        }

        // Bit-reversal permutation.
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) {
                j = j xor bit
                bit = bit shr 1
            }
            j = j xor bit
            if (i < j) {
                val tr = real[i]
                real[i] = real[j]
                real[j] = tr
                val ti = imag[i]
                imag[i] = imag[j]
                imag[j] = ti
            }
        }

        var len = 2
        while (len <= n) {
            val angle = -2.0 * PI / len
            val wLenReal = cos(angle).toFloat()
            val wLenImag = sin(angle).toFloat()
            val half = len shr 1

            var start = 0
            while (start < n) {
                var wReal = 1f
                var wImag = 0f
                for (k in 0 until half) {
                    val i0 = start + k
                    val i1 = i0 + half

                    val uReal = real[i0]
                    val uImag = imag[i0]
                    val vReal = real[i1] * wReal - imag[i1] * wImag
                    val vImag = real[i1] * wImag + imag[i1] * wReal

                    real[i0] = uReal + vReal
                    imag[i0] = uImag + vImag
                    real[i1] = uReal - vReal
                    imag[i1] = uImag - vImag

                    val nextWReal = wReal * wLenReal - wImag * wLenImag
                    val nextWImag = wReal * wLenImag + wImag * wLenReal
                    wReal = nextWReal
                    wImag = nextWImag
                }
                start += len
            }
            len = len shl 1
        }
    }

    /**
     * Applies a symmetric Hann window in-place to [frame].
     */
    fun applyHannWindow(frame: FloatArray) {
        val n = frame.size
        if (n <= 1) return
        val denom = (n - 1).toDouble()
        for (i in 0 until n) {
            val w = 0.5 * (1.0 - cos(2.0 * PI * i / denom))
            frame[i] = (frame[i] * w).toFloat()
        }
    }

    /**
     * Precomputes a symmetric Hann window so it can be reused across many FFT frames.
     */
    fun hannWindow(size: Int): DoubleArray {
        val window = DoubleArray(size.coerceAtLeast(0))
        if (size <= 1) return window
        val denom = (size - 1).toDouble()
        for (i in 0 until size) {
            window[i] = 0.5 * (1.0 - cos(2.0 * PI * i / denom))
        }
        return window
    }

    /**
     * Applies a precomputed window in-place to [frame] without allocating.
     */
    fun applyWindow(frame: DoubleArray, window: DoubleArray) {
        val n = minOf(frame.size, window.size)
        for (i in 0 until n) {
            frame[i] *= window[i]
        }
    }

    /**
     * Double-precision iterative in-place radix-2 Cooley-Tukey FFT.
     * [real] and [imag] must have the same power-of-two length.
     * Reuses caller-owned scratch arrays so repeated frames allocate nothing.
     */
    fun fft(real: DoubleArray, imag: DoubleArray) {
        val n = real.size
        require(n == imag.size) {
            "real and imag must have the same length: ${real.size} vs ${imag.size}"
        }
        if (n <= 1) return
        require(n and (n - 1) == 0) {
            "FFT length must be a power of two, was $n"
        }

        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) {
                j = j xor bit
                bit = bit shr 1
            }
            j = j xor bit
            if (i < j) {
                val tr = real[i]
                real[i] = real[j]
                real[j] = tr
                val ti = imag[i]
                imag[i] = imag[j]
                imag[j] = ti
            }
        }

        var len = 2
        while (len <= n) {
            val angle = -2.0 * PI / len
            val wLenReal = cos(angle)
            val wLenImag = sin(angle)
            val half = len shr 1

            var start = 0
            while (start < n) {
                var wReal = 1.0
                var wImag = 0.0
                for (k in 0 until half) {
                    val i0 = start + k
                    val i1 = i0 + half

                    val uReal = real[i0]
                    val uImag = imag[i0]
                    val vReal = real[i1] * wReal - imag[i1] * wImag
                    val vImag = real[i1] * wImag + imag[i1] * wReal

                    real[i0] = uReal + vReal
                    imag[i0] = uImag + vImag
                    real[i1] = uReal - vReal
                    imag[i1] = uImag - vImag

                    val nextWReal = wReal * wLenReal - wImag * wLenImag
                    val nextWImag = wReal * wLenImag + wImag * wLenReal
                    wReal = nextWReal
                    wImag = nextWImag
                }
                start += len
            }
            len = len shl 1
        }
    }
}

package com.lostf1sh.pixelplayeross.dj.domain

import kotlin.math.abs
import kotlin.math.min

object CamelotWheel {

    fun harmonicDistance(from: CamelotKey?, to: CamelotKey?): Int {
        if (from == null || to == null) return 3
        if (from == to) return 0

        val diff = abs(from.number - to.number)
        val ringSteps = min(diff, 12 - diff)

        return if (from.mode == to.mode) {
            ringSteps.coerceAtMost(6)
        } else if (ringSteps == 0) {
            1
        } else {
            (ringSteps + 1).coerceAtMost(6)
        }
    }

    fun normalizedKeyCost(from: CamelotKey?, to: CamelotKey?): Float =
        (harmonicDistance(from, to) / 6f).coerceIn(0f, 1f)

    fun isHarmonicallyCompatible(from: CamelotKey?, to: CamelotKey?): Boolean =
        from != null && to != null && harmonicDistance(from, to) <= 1

    fun effectiveBpmDelta(
        fromBpm: Float,
        toBpm: Float,
        allowHalfDoubleTime: Boolean = true
    ): Float {
        if (!isValidBpm(fromBpm) || !isValidBpm(toBpm)) return Float.MAX_VALUE

        var best = abs(fromBpm - toBpm)
        if (allowHalfDoubleTime) {
            best = min(best, abs(fromBpm - 2f * toBpm))
            best = min(best, abs(fromBpm - 0.5f * toBpm))
        }
        return best
    }

    fun normalizedBpmCost(
        fromBpm: Float,
        toBpm: Float,
        maxBpmDelta: Float = 12f,
        allowHalfDoubleTime: Boolean = true
    ): Float {
        if (!isValidBpm(fromBpm) || !isValidBpm(toBpm)) return 0.5f
        val delta = effectiveBpmDelta(fromBpm, toBpm, allowHalfDoubleTime)
        if (delta == Float.MAX_VALUE) return 0.5f
        return (delta / maxBpmDelta.coerceAtLeast(1f)).coerceIn(0f, 1f)
    }

    private fun isValidBpm(bpm: Float): Boolean =
        !bpm.isNaN() && !bpm.isInfinite() && bpm > 0f
}

package com.lostf1sh.pixelplayeross.dj.domain

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CamelotWheelTest {

    @Test
    fun `parse accepts valid labels case-insensitively and trims`() {
        assertEquals(CamelotKey(8, CamelotMode.A), CamelotKey.parse("8A"))
        assertEquals(CamelotKey(8, CamelotMode.B), CamelotKey.parse(" 8b "))
        assertEquals(CamelotKey(12, CamelotMode.A), CamelotKey.parse("12a"))
        assertEquals(CamelotKey(1, CamelotMode.B), CamelotKey.parse("01B"))
        assertEquals("8A", CamelotKey.parse("8a")?.label)
    }

    @Test
    fun `parse rejects invalid blank and out-of-range input`() {
        assertNull(CamelotKey.parse(null))
        assertNull(CamelotKey.parse(""))
        assertNull(CamelotKey.parse("   "))
        assertNull(CamelotKey.parse("0A"))
        assertNull(CamelotKey.parse("13B"))
        assertNull(CamelotKey.parse("8C"))
        assertNull(CamelotKey.parse("A8"))
        assertNull(CamelotKey.parse("8"))
        assertNull(CamelotKey.parse("8AA"))
        assertNull(CamelotKey.parse("-1A"))
    }

    @Test
    fun `wrap-around 12A to 1A is one step`() {
        val a = CamelotKey(12, CamelotMode.A)
        val b = CamelotKey(1, CamelotMode.A)
        assertEquals(1, CamelotWheel.harmonicDistance(a, b))
        assertEquals(1, CamelotWheel.harmonicDistance(b, a))
        assertTrue(CamelotWheel.isHarmonicallyCompatible(a, b))
    }

    @Test
    fun `relative major minor 8A to 8B is one step`() {
        val a = CamelotKey(8, CamelotMode.A)
        val b = CamelotKey(8, CamelotMode.B)
        assertEquals(1, CamelotWheel.harmonicDistance(a, b))
        assertEquals(1, CamelotWheel.harmonicDistance(b, a))
        assertTrue(CamelotWheel.isHarmonicallyCompatible(a, b))
    }

    @Test
    fun `diagonal 6B to 7A is two steps`() {
        val a = CamelotKey(6, CamelotMode.B)
        val b = CamelotKey(7, CamelotMode.A)
        assertEquals(2, CamelotWheel.harmonicDistance(a, b))
        assertEquals(2, CamelotWheel.harmonicDistance(b, a))
        assertFalse(CamelotWheel.isHarmonicallyCompatible(a, b))
        assertEquals(2f / 6f, CamelotWheel.normalizedKeyCost(a, b))
    }

    @Test
    fun `opposite 1A to 7A is six steps`() {
        val a = CamelotKey(1, CamelotMode.A)
        val b = CamelotKey(7, CamelotMode.A)
        assertEquals(6, CamelotWheel.harmonicDistance(a, b))
        assertEquals(1f, CamelotWheel.normalizedKeyCost(a, b))
    }

    @Test
    fun `null keys have distance three`() {
        val a = CamelotKey(1, CamelotMode.A)
        assertEquals(3, CamelotWheel.harmonicDistance(null, null))
        assertEquals(3, CamelotWheel.harmonicDistance(a, null))
        assertEquals(3, CamelotWheel.harmonicDistance(null, a))
        assertEquals(0.5f, CamelotWheel.normalizedKeyCost(a, null))
        assertFalse(CamelotWheel.isHarmonicallyCompatible(a, null))
        assertFalse(CamelotWheel.isHarmonicallyCompatible(null, a))
        assertFalse(CamelotWheel.isHarmonicallyCompatible(null, null))
    }

    @Test
    fun `same key has zero distance and full compatibility`() {
        val a = CamelotKey(5, CamelotMode.B)
        assertEquals(0, CamelotWheel.harmonicDistance(a, a))
        assertEquals(0f, CamelotWheel.normalizedKeyCost(a, a))
        assertTrue(CamelotWheel.isHarmonicallyCompatible(a, a))
    }

    @Test
    fun `half and double time bpm are matched`() {
        assertEquals(0f, CamelotWheel.effectiveBpmDelta(70f, 140f), 0.0001f)
        assertEquals(0f, CamelotWheel.effectiveBpmDelta(140f, 70f), 0.0001f)
        assertEquals(0f, CamelotWheel.effectiveBpmDelta(70f, 140f, allowHalfDoubleTime = true), 0.0001f)
        assertEquals(0f, CamelotWheel.normalizedBpmCost(70f, 140f), 0.0001f)
    }

    @Test
    fun `half and double time disabled uses raw delta`() {
        assertEquals(70f, CamelotWheel.effectiveBpmDelta(70f, 140f, allowHalfDoubleTime = false), 0.0001f)
        assertEquals(1f, CamelotWheel.normalizedBpmCost(70f, 140f, allowHalfDoubleTime = false), 0.0001f)
    }

    @Test
    fun `bpm cost scales and clamps`() {
        assertEquals(0.5f, CamelotWheel.normalizedBpmCost(120f, 126f, maxBpmDelta = 12f), 0.0001f)
        assertEquals(1f, CamelotWheel.normalizedBpmCost(120f, 200f, maxBpmDelta = 12f), 0.0001f)
        assertEquals(1f, CamelotWheel.normalizedBpmCost(120f, 126f, maxBpmDelta = 0f), 0.0001f)
    }

    @Test
    fun `invalid bpm edge cases are handled safely`() {
        val invalidValues = listOf(0f, -10f, Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)

        for (invalid in invalidValues) {
            assertEquals(Float.MAX_VALUE, CamelotWheel.effectiveBpmDelta(invalid, 120f))
            assertEquals(Float.MAX_VALUE, CamelotWheel.effectiveBpmDelta(120f, invalid))
            assertEquals(Float.MAX_VALUE, CamelotWheel.effectiveBpmDelta(invalid, invalid))
            assertEquals(0.5f, CamelotWheel.normalizedBpmCost(invalid, 120f))
            assertEquals(0.5f, CamelotWheel.normalizedBpmCost(120f, invalid))
            assertEquals(0.5f, CamelotWheel.normalizedBpmCost(invalid, invalid))
        }
    }
}

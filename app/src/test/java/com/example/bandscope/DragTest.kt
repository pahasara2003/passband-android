package com.example.bandscope

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class DragTest {
    private val fs = 1_024_000
    private val start = SdrState(centerHz = 98_828_000, vfoHz = 98_700_000, sampleRate = fs, viewHz = 98_828_000.0)

    private fun swipe(span: Double, delta: Double, moves: Int): SdrState {
        var s = start
        val needle = s.vfoHz - s.view(span)
        repeat(moves) {
            s = s.dragBy(delta, span, retune = true)
            assertEquals("needle stays put", needle, s.vfoHz - s.view(span), 1.0)
            assertTrue("tuner follows", abs(s.view(span) - s.centerHz) <= (fs - span) / 2 + fs * 0.1 + 1)
        }
        val end = s.dragEnd(span)
        assertTrue("view ends inside the capture", abs(end.viewHz - end.centerHz) <= (fs - span) / 2 + 1)
        assertEquals("no jump on release", s.view(span), end.view(span), 1.0)
        return end
    }

    @Test
    fun swipeIsStepless() {
        assertEquals(98_737_000, swipe(fs.toDouble(), 370.0, 100).vfoHz) // not on the 100 kHz raster
    }

    @Test
    fun longSwipesRetuneBothWaysAndZoomed() {
        assertEquals(103_700_000, swipe(fs.toDouble(), 10_000.0, 500).vfoHz)
        assertEquals(93_700_000, swipe(fs / 8.0, -10_000.0, 500).vfoHz)
    }

    @Test
    fun stopsAtTheBandEdge() {
        assertEquals(MIN_HZ, start.dragBy(-1e9, fs.toDouble(), true).vfoHz)
    }
}

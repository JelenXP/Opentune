package com.opentune.ui.player.neon

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NeonPaceTest {
    /** Whether a phone whose frames come [gaps] ms apart, over and over, is taken to have fallen behind. */
    private fun behind(hz: Float, frames: Int, vararg gaps: Double): Boolean {
        val l = NeonPace.Lateness(hz)
        var at = 1_000_000_000.0
        for (i in 0 until frames) {
            at += gaps[i % gaps.size] * 1_000_000
            if (l.frame(at.toLong())) return true
        }
        return false
    }

    @Test fun aPhoneThatKeepsUpIsLeftAlone() {
        assertFalse(behind(60f, 2_000, 16.7))
        assertFalse(behind(120f, 2_000, 8.3))
        // Every other frame of a quick screen is still 60 a second.
        assertFalse(behind(120f, 2_000, 16.7))
    }

    @Test fun anOddDroppedFrameIsForgiven() = assertFalse(behind(60f, 2_000, 16.7, 16.7, 16.7, 16.7, 33.3))

    @Test fun aPhoneThatKeepsFallingBehindIsToldApart() {
        assertTrue(behind(60f, 300, 33.3))
        assertTrue(behind(60f, 300, 16.7, 33.3))
    }

    @Test fun aMomentsStutterIsNotEnough() {
        val l = NeonPace.Lateness(60f)
        var at = 1_000_000_000L
        repeat(150) { at += 50_000_000; assertFalse(l.frame(at)) }
        repeat(500) { at += 16_700_000; assertFalse(l.frame(at)) }
    }
}

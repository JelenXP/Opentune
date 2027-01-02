package com.opentune.ui.player.neon

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.pow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The beat learnt from a song's hits while it's heard. */
class NeonBeatTest {
    /** Plays [beat] a song of [hits] (when, how hard, how deep) from [from] to [to], as the lyrics hear it: every 120 ms, a little ahead. */
    private fun play(beat: NeonBeat, hits: List<Triple<Double, Float, Float>>, from: Long, to: Long) {
        fun at(ms: Double, part: (Triple<Double, Float, Float>) -> Float) =
            hits.filter { it.first <= ms && ms - it.first < 400 }.maxOfOrNull { part(it) * exp(-(ms - it.first) / 60).toFloat() } ?: 0f
        for (now in from..to step 120) beat.hear(now) { sinceUs, take ->
            for (i in (sinceUs / 10_000 + 1)..((min(now + 300, to) / 10) - 1)) {
                val ms = i * 10.0
                take(i * 10_000, 0.001f + 0.1f * at(ms) { it.second }.pow(2), 0.0001f + 0.1f * at(ms) { it.third }.pow(2))
            }
        }
    }

    private fun drums(period: Double, first: Double, count: Int) =
        List(count) { Triple(first + it * period, if (it % 4 == 0) 0.95f else 0.7f, if (it % 4 == 0) 1f else 0.25f) }

    @Test fun aSteadyBeatIsFoundWithItsBars() {
        val beat = NeonBeat()
        play(beat, drums(500.0, 130.0, 70), 0, 30_000)
        val p = beat.at(25_630)!!
        assertEquals(500f, p.periodMs, 3f)
        assertTrue("${p.agoMs}", min(p.agoMs, p.periodMs - p.agoMs) < 35)
        // The 51st hit is at 25 130; the one of its bar is the 48th's, at 24 130.
        assertEquals(0, beat.at(24_230)!!.inBar)
        assertEquals(1, beat.at(24_730)!!.inBar)
    }

    @Test fun beatsAreCountedOnWithoutAGap() {
        val beat = NeonBeat()
        play(beat, drums(468.75, 90.0, 100), 0, 40_000)
        var last = beat.at(12_000)!!.n
        for (ms in 12_000L..38_000L step 10) {
            val n = beat.at(ms)!!.n
            assertTrue("$last $n at $ms", n - last in 0..1)
            last = n
        }
        assertEquals(26_000 / 468.75, (last - beat.at(12_000)!!.n).toDouble(), 1.5)
    }

    @Test fun whatWasDrawnStays() {
        val beat = NeonBeat()
        val hits = drums(500.0, 130.0, 100)
        play(beat, hits, 0, 20_000)
        val was = beat.at(15_200)!!
        play(beat, hits, 20_040, 40_000)
        val now = beat.at(15_200)!!
        assertEquals(was.n, now.n)
        assertEquals(was.agoMs, now.agoMs, 0.01f)
    }

    @Test fun aRhythmAcrossTheBeatDoesNotCarryItOff() {
        // Every three quarters of a beat something strikes as well, from the twelfth second on and louder than the drums.
        val across = List(90) { Triple(12_130.0 + it * 375, 0.95f, 0.5f) }
        val beat = NeonBeat()
        play(beat, (drums(500.0, 130.0, 80) + across).sortedBy { it.first }, 0, 38_000)
        for (ms in 9_000L..37_000L step 1_000) assertEquals("at $ms", 500f, beat.at(ms)!!.periodMs, 4f)
    }

    @Test fun noBeatIsMadeUp() {
        val beat = NeonBeat()
        assertNull(beat.at(5_000))
        val r = kotlin.random.Random(4)
        var t = 0.0
        play(beat, List(60) { t += 200 + r.nextDouble() * 900; Triple(t, 0.3f + r.nextFloat() * 0.6f, r.nextFloat()) }, 0, 30_000)
        val p = beat.at(29_000)
        // If chance does make one seem to repeat, it's at least a possible one.
        assertTrue(p == null || p.periodMs in 300f..900f)
    }

    @Test fun startingInTheMiddleWorks() {
        val beat = NeonBeat()
        play(beat, drums(500.0, 130.0, 300), 90_000, 110_000)
        assertNull(beat.at(60_000))
        assertNotNull(beat.at(105_000))
        assertTrue(abs(beat.at(105_000)!!.periodMs - 500) < 3)
    }
}

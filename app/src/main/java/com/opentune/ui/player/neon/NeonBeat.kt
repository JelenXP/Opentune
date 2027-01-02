package com.opentune.ui.player.neon

import com.opentune.playback.mix.Beat
import com.opentune.playback.mix.Features
import com.opentune.playback.mix.beatGrid
import com.opentune.playback.mix.withDownbeat
import java.util.TreeMap
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/**
 * Where a song's beats fall, learnt from its sound as it's heard: every couple of seconds the last
 * stretch is gone over for a steady beat, as the mixes between songs do it. What's found holds from
 * then on, so a beat that's been drawn never moves. Null where nothing repeats steadily enough.
 */
internal class NeonBeat {
    /** A moment within the beat: how long ago it fell, how long it lasts, its number in the song and in its bar (0 for the one). */
    class Pulse(val agoMs: Float, val periodMs: Float, val n: Long, val inBar: Int)

    private class Grid(val beat: Beat?, val base: Long) {
        private fun tick(ms: Double) = (ms - beat!!.anchorMs) / beat.periodMs
        fun number(ms: Double) = base + tick(ms).roundToLong()
        fun pulse(ms: Long): Pulse? {
            val b = beat ?: return null
            val at = tick(ms.toDouble())
            val k = floor(at)
            val one = b.downbeatMs?.let { tick(it).roundToLong() }
            val n = base + k.toLong()
            return Pulse(((at - k) * b.periodMs).toFloat(), b.periodMs.toFloat(), n, (if (one != null) (k.toLong() - one).mod(b.groupBeats.toLong()) else n.mod(4L)).toInt())
        }
    }

    /** The song's power and that of its lows, by the hop; not a number where it wasn't heard. */
    private var power = FloatArray(0)
    private var low = FloatArray(0)
    private val worked = HashSet<Long>()
    /** A speed heard once that isn't the one it's been counted at; it takes another hearing to change. */
    private var other: Beat? = null
    private var lost = false
    /** By when each holds from. Replaced whole, so a frame reads it without waiting for the work. */
    @Volatile private var grids = TreeMap<Long, Grid>()

    fun at(ms: Long): Pulse? = grids.floorEntry(ms)?.value?.pulse(ms)

    /** Takes in what [hops] has of the sound around [ms], the moment now heard. Not for the main thread. */
    @Synchronized
    fun hear(ms: Long, hops: (Long, (Long, Float, Float) -> Unit) -> Unit) {
        var newest = -1
        hops((ms - BACK_MS).coerceAtLeast(0) * 1_000) { us, p, l ->
            newest = (us / 1_000.0 / HOP_MS).roundToInt()
            if (newest >= power.size) grow(newest)
            power[newest] = p
            low[newest] = l
        }
        if (newest >= 0 && worked.add(ms / EVERY_MS)) work(ms, newest)
    }

    private fun grow(to: Int) {
        val was = power.size
        power = power.copyOf(max(8_192, to * 2)).also { it.fill(Float.NaN, was, it.size) }
        low = low.copyOf(power.size)
    }

    private fun work(ms: Long, newest: Int) {
        // Back as far as it was heard without a break, but for a hop missed here and there.
        var from = newest
        var missed = 0
        val least = max(0, newest - (WINDOW_MS / HOP_MS).toInt())
        for (i in newest downTo least) if (power[i].isNaN()) { if (++missed > 3) break } else { missed = 0; from = i }
        val n = newest - from + 1
        if (n * HOP_MS < ENOUGH_MS) { worked -= ms / EVERY_MS; return }
        fun part(a: FloatArray) = FloatArray(n) { i -> if (power[from + i].isNaN()) a[max(from, from + i - 1)].let { if (it.isNaN()) 0f else it } else a[from + i] }
        val f = Features.of((from * HOP_MS).roundToLong(), HOP_MS, part(power), part(low))
        val last = grids.floorEntry(ms)?.value?.takeIf { it.beat != null }
        val heard = best(f, last?.beat)
        // It goes on through a stretch that says nothing; only after another is it over.
        if (heard == null && last != null && !lost) { lost = true; return }
        lost = false
        val found = when {
            heard == null || last == null || alike(heard, last.beat!!) -> heard.also { other = null }
            other?.let { alike(heard, it) } == true -> heard.also { other = null }
            else -> { other = heard; return }
        }?.let { withDownbeat(f, it, f.startMs, f.endMs) }
        if (found == null && last == null) return
        val grid = when {
            found == null -> Grid(null, 0)
            last == null -> Grid(found, 0)
            // Counted on from the beats before.
            else -> ((ms - found.anchorMs) / found.periodMs).roundToLong().let { k -> Grid(found, last.number(found.anchorMs + k * found.periodMs) - k) }
        }
        grids = TreeMap(grids).also { it[if (last == null) f.startMs else ms] = grid }
    }

    private fun alike(a: Beat, b: Beat) = abs(a.periodMs / b.periodMs - 1) < 0.02

    /**
     * The beat of [f]. A rhythm repeats at more speeds than its beat's (every three quarters of it,
     * or every other one), and which is clearest changes from bar to bar: so those related to
     * the clearest are weighed too, and the speed the song has been counted at stays unless another is much clearer.
     */
    private fun best(f: Features, last: Beat?): Beat? {
        last?.let { l -> beatGrid(f, around = l.periodMs)?.takeIf { it.confidence >= HOLDS } }?.let { return it }
        val first = beatGrid(f) ?: return null
        return (RELATED.mapNotNull { r ->
            val period = first.periodMs * r
            if (period !in SHORTEST_MS..LONGEST_MS) null else beatGrid(f, around = period)
        } + first).filter { it.sure }.maxByOrNull { it.confidence * lean(it.periodMs) }
    }

    /** Most songs are felt at about two beats a second. */
    private fun lean(period: Double) = exp(-0.5 * (ln(period / 520.0) / 0.55).pow(2))

    private companion object {
        const val HOP_MS = 10.0
        const val BACK_MS = 1_200L
        const val EVERY_MS = 2_000L
        const val WINDOW_MS = 20_000L
        const val ENOUGH_MS = 7_000L
        /** How clear the beat it's been counted at must still be to go on. */
        const val HOLDS = 1.5f
        val RELATED = listOf(0.5, 2.0 / 3, 0.75, 4.0 / 3, 1.5, 2.0)
        const val SHORTEST_MS = 330.0
        const val LONGEST_MS = 860.0
    }
}

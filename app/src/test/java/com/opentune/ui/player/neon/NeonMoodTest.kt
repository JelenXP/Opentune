package com.opentune.ui.player.neon

import com.opentune.data.lyrics.LyricLine
import com.opentune.data.lyrics.LyricWord
import com.opentune.data.lyrics.Lyrics
import com.opentune.data.lyrics.SongPart
import com.opentune.ui.player.neon.NeonEnergy.Feel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NeonMoodTest {
    /** A song of stretches, each so many seconds at so many dB. */
    private fun song(vararg stretches: Pair<Int, Float>, from: Int = 0) = NeonEnergy().also { e ->
        var i = from * 4
        for ((seconds, db) in stretches) repeat(seconds * 4) { e.put(i, db + if (i % 2 == 0) 0.8f else -0.8f); i++ }
    }

    @Test fun aSteadySongIsNeverAnythingElse() {
        val e = song(120 to -14f)
        for (s in 0L until 120) assertEquals(Feel.USUAL, e.feelAt(s * 1_000))
    }

    @Test fun aDropIsQuietAndTheReturnHitsHardThenSettles() {
        val e = song(30 to -14f, 10 to -24f, 20 to -14f)
        assertEquals(Feel.USUAL, e.feelAt(29_000))
        assertEquals(Feel.QUIET, e.feelAt(32_500))
        assertEquals(Feel.QUIET, e.feelAt(39_000))
        assertEquals(Feel.LOUD, e.feelAt(41_000))
        assertEquals(Feel.USUAL, e.feelAt(47_000))
    }

    @Test fun goingHardIsHeardWithinTwoSeconds() {
        val e = song(30 to -16f, 20 to -11f, 20 to -16f)
        assertEquals(Feel.USUAL, e.feelAt(29_000))
        assertEquals(Feel.LOUD, e.feelAt(31_500))
        assertEquals(Feel.LOUD, e.feelAt(49_000))
        assertEquals(Feel.USUAL, e.feelAt(53_000))
    }

    @Test fun aQuietSongHasItsLoudMomentsToo() {
        assertEquals(Feel.LOUD, song(30 to -34f, 10 to -28f).feelAt(33_000))
    }

    @Test fun aBeatsRestIsNotAQuietMoment() {
        val e = NeonEnergy()
        for (i in 0 until 240) e.put(i, if (i in 160..161) -60f else -14f)
        for (i in 0 until 240) assertEquals(Feel.USUAL, e.feelAt(i * NeonEnergy.BIN_MS))
    }

    @Test fun itNeverChangesItsMindWithinFiveSeconds() {
        val e = song(20 to -14f, 2 to -5f, 2 to -25f, 2 to -5f, 2 to -25f, 2 to -5f, 20 to -14f)
        var was = e.feelAt(0)
        var changed = -5_000L
        for (ms in 0L until 50_000 step 250) {
            val now = e.feelAt(ms)
            if (now != was) { assertEquals(true, ms - changed >= 5_000); changed = ms; was = now }
        }
    }

    @Test fun aQuietOpeningIsKnownForOneOnceTheSongHasBeenHeard() {
        val e = song(20 to -26f, 60 to -12f)
        assertEquals(Feel.USUAL, e.feelAt(15_000))
        e.settle()
        assertEquals(Feel.QUIET, e.feelAt(15_000))
        assertEquals(Feel.USUAL, e.feelAt(60_000))
    }

    @Test fun aLeapOutOfAHushIsKnownAtOnce() {
        val e = song(20 to -14f, 8 to -26f, 20 to -12f)
        assertEquals(Feel.QUIET, e.feelAt(27_000))
        // The sound is known half a second ahead, so by the time it's heard it's felt.
        assertEquals(Feel.LOUD, e.feelAt(28_000))
        assertEquals(500L, e.sinceLeap(28_500))
        assertEquals(true, e.sinceLeap(27_900).let { it == null || it > 5_000 })
    }

    @Test fun aHeldBreathInALoudSongIsNoLeap() {
        // Three seconds of near silence before the chorus, in a song that's full on either side.
        assertNull(song(40 to -12f, 3 to -35f, 20 to -11f).sinceLeap(60_000))
    }

    @Test fun onlyAHushBreaksOpenInFull() {
        val loud = NeonMoods(plan)
        assertEquals(false, loud.breaking(20_100)!!.burst.big)
        val hushed = NeonMoods(plan, { if (it < 19_500) Feel.QUIET else Feel.LOUD }, { if (it < 19_500) null else it - 19_500 })
        assertEquals(true, hushed.breaking(19_600)!!.burst.big)
        // The same moment is the same each time it's drawn.
        assertEquals(hushed.breaking(19_600)!!.burst, hushed.breaking(20_300)!!.burst)
    }

    @Test fun swellingUpSlowlyIsNoLeap() {
        val e = NeonEnergy()
        for (i in 0 until 240) e.put(i, if (i < 80) -14f else if (i < 120) -24f else minOf(-12f, -24f + (i - 120) * 0.2f))
        assertNull(e.sinceLeap(59_000))
    }

    @Test fun aLeapIntoTheChorusBreaksOnce() {
        val m = NeonMoods(plan, { if (it < 19_500) Feel.QUIET else Feel.LOUD }, { if (it < 19_500) null else it - 19_500 })
        assertEquals(1f, m.breaking(19_600)!!.force)
        // The chorus' own start, half a second on, doesn't set it off again.
        assertEquals(700L, m.breaking(20_200)!!.agoMs)
        assertNull(m.breaking(21_400))
    }

    @Test fun theRestsOfTheSongAreKnown() {
        val p = NeonPlan.of(Lyrics.Synced(listOf(LyricLine(8_000, 10_000, "One", emptyList(), false), LyricLine(10_500, 12_000, "Two", emptyList(), false), LyricLine(30_000, 32_000, "Three", emptyList(), false)), "test"))
        val m = NeonMoods(p)
        assertEquals(0, m.gap(2_000)!!.index)
        assertNull(m.gap(9_000))
        assertNull(m.gap(10_300))
        assertEquals(1, m.gap(20_000)!!.index)
        assertEquals(p.shots.last().fromMs, m.gap(20_000)!!.toMs)
        // It doesn't come the moment the words are gone.
        assertNull(m.gap(p.shots[1].sentence.toMs + 500))
        // How long the song goes on isn't known: nothing.
        assertNull(m.gap(40_000))
    }

    @Test fun theEndOfASongHasItsInterludeOnlyWhereThereIsTimeForOne() {
        val p = NeonPlan.of(Lyrics.Synced(listOf(LyricLine(1_000, 3_000, "One", emptyList(), false), LyricLine(7_000, 9_000, "Two", emptyList(), false)), "test"))
        // Four seconds between lines are no rest yet.
        for (ms in 0L..9_000L step 100) assertNull("$ms", NeonMoods(p, over = { 60_000 }).gap(ms))
        val gone = p.shots.last().sentence.toMs
        val short = NeonMoods(p, over = { gone + 5_500 })
        for (ms in gone..gone + 6_000 step 100) assertNull("$ms", short.gap(ms))
        val long = NeonMoods(p, over = { gone + 15_000 })
        assertNull(long.gap(gone + 1_000))
        assertTrue(long.gap(gone + 2_000)!!.last)
        assertEquals(gone + 15_000, long.gap(gone + 2_000)!!.toMs)
        assertNull(long.gap(gone + 15_000))
    }

    @Test fun aWordCalledOutStandsOutButNotEveryOne() {
        val p = NeonPlan.of(Lyrics.Synced(listOf(LyricLine(1_000, 2_000, "Hey there", listOf(LyricWord("Hey", 1_000, 1_400), LyricWord("there", 1_400, 2_000)), true)), "test"))
        val m = NeonMoods(p, lift = { 9f })
        val (hey, there) = p.shots.flatMap { s -> s.rows.flatMap { it.words } }
        assertEquals(0f, m.shout(hey, 900))
        assertEquals(1f, m.shout(hey, 1_050))
        assertEquals(0f, m.shout(there, 1_450))
        assertEquals(1f, m.shout(hey, 1_900))
    }

    @Test fun whatWasNotHeardIsNotKnown() {
        assertNull(song(10 to -14f).feelAt(60_000))
        assertNotNull(song(10 to -14f, from = 100).feelAt(105_000))
    }

    @Test fun soundIsTakenInOnceItsStretchIsWhole() {
        val e = NeonEnergy()
        val measured = 1_100L
        e.hear(0) { from, to -> if (from < measured) 0.04f else null }
        assertNull(e.feelAt(3_000))
        assertEquals(Feel.USUAL, e.feelAt(500))
    }

    private val lines = List(12) { LyricLine(it * 5_000L + 1_000, it * 5_000L + 4_000, "Line number $it", emptyList(), false) }
    private val plan = NeonPlan.of(Lyrics.Synced(lines, "test", listOf(SongPart("Verse", 0, 20_000), SongPart("Chorus", 20_000, 40_000), SongPart("Verse", 40_000, 60_000))))

    @Test fun theMusicAndTheChorusSetTheMood() {
        assertEquals(NeonMood.USUAL, NeonMood.of(false, null))
        assertEquals(NeonMood.CHORUS, NeonMood.of(true, Feel.LOUD))
        assertEquals(NeonMood.DRIVE, NeonMood.of(false, Feel.LOUD))
        // A chorus sung with the music gone is its quiet moment.
        assertEquals(NeonMood.QUIET, NeonMood.of(true, Feel.QUIET))
    }

    @Test fun withoutTheSoundTheChorusStillChangesIt() {
        val m = NeonMoods(plan)
        assertEquals(NeonMood.USUAL, m.at(12_000))
        assertEquals(NeonMood.CHORUS, m.at(22_000))
        assertEquals(NeonMood.USUAL, m.at(43_000))
    }

    @Test fun aSignKeepsItsMoodWhileItIsUp() {
        var feel: Feel? = null
        val m = NeonMoods(plan, { feel })
        assertEquals(NeonMood.USUAL, m.at(1_500))
        feel = Feel.QUIET
        // Not known before, so not kept.
        assertEquals(NeonMood.QUIET, m.at(1_500))
        feel = Feel.LOUD
        assertEquals(NeonMood.QUIET, m.at(2_000))
        assertEquals(NeonMood.DRIVE, m.at(5_000))
    }

    @Test fun theLookChangesThroughTheSong() {
        val verses = NeonPlan.of(Lyrics.Synced(List(20) { LyricLine(it * 4_000L + 1_000, it * 4_000L + 4_000, "Verse line $it", emptyList(), false) }, "test"))
        val m = NeonMoods(verses)
        val looks = verses.shots.map { m.look(it) }
        assertEquals(5, looks.distinct().size)
        // Never within a sentence, and never for less than a few lines.
        for (cut in verses.shots.groupBy { it.line }.values) assertEquals(1, cut.map { m.look(it) }.distinct().size)
        val changes = verses.shots.zipWithNext().filter { (a, b) -> m.look(a) != m.look(b) }.map { it.second.startMs }
        for ((a, b) in changes.zipWithNext()) assertEquals(true, b - a >= 10_000)
    }

    @Test fun eachChorusLooksAnotherWay() {
        val parts = listOf(SongPart("Chorus", 5_000, 15_000), SongPart("Verse", 15_000, 30_000), SongPart("Chorus", 30_000, 45_000))
        val p = NeonPlan.of(Lyrics.Synced(lines, "test", parts))
        val m = NeonMoods(p)
        val first = p.shots.first { it.startMs in 5_000..14_000 }
        val second = p.shots.first { it.startMs in 30_000..44_000 }
        assertEquals(NeonMood.CHORUS, m.of(first))
        assertEquals(1, second.turn - first.turn)
    }

    @Test fun theChorusBreaksInOnce() {
        val m = NeonMoods(plan)
        assertNull(m.breaking(17_000))
        assertEquals(100L, m.breaking(20_100)!!.agoMs)
        assertNull(m.breaking(22_000))
        assertNull(m.breaking(36_500))
    }
}

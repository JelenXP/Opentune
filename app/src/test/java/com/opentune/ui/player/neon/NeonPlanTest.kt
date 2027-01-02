package com.opentune.ui.player.neon

import com.opentune.data.lyrics.LyricLine
import com.opentune.data.lyrics.LyricWord
import com.opentune.data.lyrics.Lyrics
import com.opentune.data.lyrics.SongPart
import com.opentune.data.lyrics.VOICE_SECOND
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The neon lyrics' script: how lines are cut into shots, and when each comes and goes. */
class NeonPlanTest {
    private fun line(start: Long, vararg words: Pair<String, Long>, text: String = words.joinToString(" ") { it.first }, voice: Int = 0): LyricLine {
        var at = start
        val timed = words.map { (w, ms) -> LyricWord(w, at, at + ms).also { at += ms } }
        return LyricLine(start, at, text, timed, wordSynced = true, voice = voice)
    }

    private fun plan(vararg lines: LyricLine, parts: List<SongPart> = emptyList()) = NeonPlan.of(Lyrics.Synced(lines.toList(), "test", parts))

    private fun NeonPlan.texts() = shots.map { s -> s.rows.map { r -> r.words.joinToString(" ") { it.text } } }

    @Test fun aLineIsCutIntoAFewBigWordsAtATime() {
        val p = plan(line(1_000, "Město" to 500, "zhaslo," to 900, "zbyla" to 400, "jen" to 400, "tma" to 600))
        assertEquals(listOf(listOf("MĚSTO", "ZHASLO"), listOf("ZBYLA", "JEN TMA")), p.texts())
        assertEquals(listOf(1_000L, 2_400L), p.shots.map { it.startMs })
    }

    @Test fun aLongNoteIsHeld() {
        val p = plan(line(0, "The" to 200, "lamps" to 250, "slowly" to 350, "glow" to 1_900, "here" to 300))
        assertEquals(listOf("GLOW"), p.shots.flatMap { s -> s.rows.flatMap { it.words } }.filter { it.held }.map { it.text })
    }

    @Test fun aWordSungAgainIsCounted() {
        val p = plan(line(0, "No," to 300, "no," to 300, "no!" to 300, "stop" to 300), line(9_000, "Stop" to 400))
        assertEquals(listOf(0, 1, 2, 0, 0), p.shots.flatMap { s -> s.rows.flatMap { it.words } }.map { it.again })
    }

    @Test fun wordsWithoutTheirOwnTimesAreNotEmphasized() {
        val p = NeonPlan.of(Lyrics.Synced(listOf(LyricLine(0, 5_000, "No no no no", emptyList(), false)), "test"))
        assertTrue(p.shots.flatMap { s -> s.rows.flatMap { it.words } }.none { it.held || it.again > 0 })
    }

    @Test fun aRestInTheSingingStartsANewShot() {
        val first = LyricWord("Hold", 0, 900)
        val second = LyricWord("on", 1_600, 2_400)
        val p = plan(LyricLine(0, 2_400, "Hold on", listOf(first, second), true))
        assertEquals(listOf(listOf("HOLD"), listOf("ON")), p.texts())
    }

    @Test fun syllablesMakeOneWord() {
        val p = plan(line(0, "I'm" to 209, "walking" to 297, "under" to 192, "street" to 143, "lamps" to 952, text = "I'm walking under streetlamps"))
        val words = p.shots.flatMap { s -> s.rows.flatMap { it.words } }
        assertEquals(listOf("I'M", "WALKING", "UNDER", "STREETLAMPS"), words.map { it.text })
        assertEquals(698L, words.last().startMs)
        assertEquals(1_793L, words.last().endMs)
    }

    @Test fun quickSingingCrowdsAShotRatherThanFlashingPast() {
        val p = plan(line(0, *Array(24) { "word" to 120L }))
        p.shots.zipWithNext { a, b -> assertTrue("${b.startMs - a.startMs}", b.startMs - a.startMs >= NeonPlan.MIN_SHOT_MS) }
        assertEquals(24, p.shots.sumOf { s -> s.rows.sumOf { it.words.size } })
    }

    @Test fun quickWordsDoNotStrobe() {
        val p = plan(line(0, *Array(24) { "word" to 120L }))
        val stutters = p.shots.flatMap { s -> s.rows.flatMap { it.words } }.filter { it.flickers }.map { it.startMs }
        assertTrue(stutters.isNotEmpty())
        stutters.zipWithNext { a, b -> assertTrue(b - a >= 350) }
    }

    @Test fun withoutWordTimesAShotLightsAsOne() {
        val spread = listOf(LyricWord("Hold", 0, 500), LyricWord("on", 500, 800), LyricWord("to", 800, 1_100), LyricWord("me", 1_100, 1_400))
        val p = plan(LyricLine(0, 1_400, "Hold on to me", spread, wordSynced = false))
        assertEquals(1, p.shots.size)
        assertEquals(setOf(0L), p.shots[0].rows.flatMap { it.words }.map { it.startMs }.toSet())
    }

    @Test fun aRowDoesNotEndOnASmallWord() {
        val p = plan(line(0, "nevede" to 400, "k" to 100, "nám" to 500))
        assertEquals(listOf(listOf("NEVEDE", "K NÁM")), p.texts())
    }

    @Test fun shotsComeInOrderAndOverlapOnlyForACrossfade() {
        // A duet's lines overlap, one line has no end, one has no words.
        val p = plan(
            line(1_000, "Hello" to 1_500, "there" to 1_500),
            line(3_000, "General" to 900, "answer" to 900, voice = VOICE_SECOND),
            LyricLine(5_000, 0, "♪", emptyList(), false),
            LyricLine(6_000, 0, "No end to this", emptyList(), false),
            LyricLine(8_000, 0, "", emptyList(), false),
        )
        for (s in p.shots) {
            assertTrue(s.fromMs <= s.startMs)
            assertTrue(s.startMs <= s.toMs)
            assertTrue(s.startMs < s.endMs)
        }
        p.shots.zipWithNext { a, b ->
            assertTrue(a.fromMs <= b.fromMs)
            assertTrue("${a.toMs} ${b.fromMs}", a.toMs - b.fromMs <= 120)
            assertTrue(a.toMs <= b.startMs)
        }
        assertTrue(p.shots.first { it.startMs >= 3_000 }.other)
    }

    /** What's under the words of each shot. */
    private fun NeonPlan.under() = shots.mapNotNull { s -> s.rows.firstOrNull { it.kind == NeonRow.Kind.BACKING }?.words?.joinToString(" ") { it.text } }

    @Test fun bracketsWithNoTimeToBeSungGoUnderTheirLine() {
        val p = plan(line(0, "Carry" to 500, "me" to 300, "home" to 900, "(all" to 30, "the" to 30, "way)" to 40), line(4_000, "Tonight" to 900))
        assertEquals(listOf("ALL THE WAY"), p.under())
        assertEquals(listOf("CARRY", "ME", "HOME", "TONIGHT"), p.shots.flatMap { s -> s.rows.filter { it.kind != NeonRow.Kind.BACKING }.flatMap { it.words } }.map { it.text })
        // Two of them, in the order they're written.
        assertEquals(listOf("AH OH"), plan(line(0, "Carry" to 500, "home" to 900, "(ah)" to 20, "(oh)," to 20)).under())
    }

    @Test fun bracketsTheNextLineCutsShortGoUnderToo() {
        val sung = line(0, "Carry" to 500, "home" to 900, "(carry" to 400, "home)" to 600)
        assertEquals(listOf("CARRY HOME"), plan(sung, line(1_450, "Tonight" to 900)).under())
    }

    @Test fun bracketsWithTheirOwnTimeAreSungAfterTheLine() {
        val sung = line(0, "Carry" to 500, "home" to 900, "(carry" to 400, "home)" to 600)
        val p = plan(sung, line(4_000, "Tonight" to 900))
        assertEquals(emptyList<String>(), p.under())
        assertEquals(1_400L, p.shots.flatMap { s -> s.rows.flatMap { it.words } }.last { it.text == "CARRY" }.startMs)
        // A line that's all brackets has nothing to go under.
        assertEquals(emptyList<String>(), plan(line(0, "(ooh)" to 60)).under())
    }

    @Test fun aLineGoneInABlinkGoesUnderTheOneBeforeIt() {
        fun words(p: NeonPlan) = p.shots.flatMap { s -> s.rows.filter { it.kind != NeonRow.Kind.BACKING }.flatMap { it.words } }.map { it.text }
        for (said in listOf("(all the way)", "All the way")) {
            val p = plan(line(0, "Carry" to 500, "home" to 900), line(1_400, said to 60), line(4_000, "Tonight" to 900))
            assertEquals(listOf("ALL THE WAY"), p.under())
            assertEquals(listOf("CARRY", "HOME", "TONIGHT"), words(p))
        }
        // With nothing before it, or sung as the next one starts, it's under that.
        assertEquals(listOf("TONIGHT"), words(plan(line(0, "(ooh)" to 50), line(60, "Tonight" to 900))))
        val p = plan(line(0, "Carry" to 900), line(2_000, "(ooh" to 400, "ooh)" to 400), line(2_050, "Tonight" to 900))
        assertEquals(listOf("CARRY", "TONIGHT"), words(p))
        assertEquals("OOH OOH", p.shots.last().rows.last().words.single().text)
    }

    @Test fun aLineOfBracketsWithItsOwnTimeIsALine() {
        val p = plan(line(0, "Carry" to 500, "home" to 900), line(1_400, "(all" to 300, "the" to 200, "way)" to 500), line(4_000, "Tonight" to 900))
        assertEquals(emptyList<String>(), p.under())
        assertEquals(1, p.shots.count { it.startMs == 1_400L })
        // Far from any other, a blink is all there is of it.
        assertEquals(3, plan(line(0, "Carry" to 900), line(9_000, "(ooh)" to 60), line(20_000, "Tonight" to 900)).shots.size)
    }

    @Test fun linesSungTogetherShareAShot() {
        val p = plan(line(1_000, "Stay" to 900), line(1_020, "Stay" to 300, "with" to 300, "me" to 300))
        assertEquals(listOf(listOf("STAY", "STAY WITH ME")), p.texts())
        assertEquals(NeonRow.Kind.BACKING, p.shots[0].rows.last().kind)
    }

    @Test fun theChorusIsMarkedFromTheSource() {
        val p = plan(line(1_000, "Verse" to 900), line(10_000, "Chorus" to 900), line(20_000, "After" to 900), parts = listOf(SongPart("Chorus", 10_000, 15_000)))
        assertEquals(listOf(false, true, false), p.shots.map { it.chorus })
    }

    @Test fun textWithoutSpacesIsCutWhereItIsTimed() {
        val p = plan(LyricLine(0, 2_000, "夜に光る", listOf(LyricWord("夜に", 0, 1_000), LyricWord("光る", 1_000, 2_000)), true))
        val words = p.shots.flatMap { s -> s.rows.flatMap { it.words } }
        assertEquals(listOf("夜に", "光る"), words.map { it.text })
        assertFalse(words[1].spaced)
    }

    @Test fun creditsRunTogetherWithSlashesAreNames() {
        val p = plan(LyricLine(0, 4_000, "AnnaKarlsson/BoBerg/CarlDahl", emptyList(), false), line(5_000, "24/7" to 900))
        assertEquals(listOf("ANNAKARLSSON", "BOBERG", "CARLDAHL", "24/7"), p.shots.flatMap { s -> s.rows.flatMap { it.words } }.map { it.text })
    }

    @Test fun theShotAtAMomentIsFound() {
        val p = plan(line(1_000, "One" to 900), line(5_000, "Two" to 900))
        assertEquals(-1, p.indexAt(0))
        assertEquals(0, p.indexAt(1_500))
        assertEquals(0, p.indexAt(4_000))
        assertEquals(1, p.indexAt(5_000))
    }
}

package com.opentune.ui.player.neon

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import androidx.core.content.res.ResourcesCompat
import androidx.test.core.app.ApplicationProvider
import com.opentune.R
import com.opentune.data.lyrics.LyricLine
import com.opentune.data.lyrics.LyricWord
import com.opentune.data.lyrics.Lyrics
import com.opentune.data.lyrics.SongPart
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The neon lyrics' frames. They're written to build/neon for a look by eye. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = android.app.Application::class)
class NeonPainterTest {
    private val out = File("build/neon").apply { mkdirs() }
    private val face = ResourcesCompat.getFont(ApplicationProvider.getApplicationContext(), R.font.outfit_variable)!!

    private fun line(text: String, start: Long, end: Long, synced: Boolean = true, voice: Int = 0, under: String? = null): LyricLine {
        val parts = text.split(" ")
        val each = (end - start) / parts.size
        return LyricLine(start, end, text, parts.mapIndexed { i, w -> LyricWord(w, start + i * each, start + (i + 1) * each) }, synced, voice, under)
    }

    private fun frame(line: LyricLine, ms: Long, name: String, wide: Boolean = false, calm: Boolean = false, glass: Boolean = true, chorus: Boolean = false, bass: Float = 0f, feel: NeonEnergy.Feel? = null, thrifty: Boolean = false, turn: Int = if (chorus || feel == NeonEnergy.Feel.QUIET || feel == NeonEnergy.Feel.LOUD) 0 else 1): Bitmap {
        val plan = NeonPlan.of(Lyrics.Synced(listOf(line), "test", if (chorus) listOf(SongPart("Chorus", 0, 60_000)) else emptyList()))
        for (s in plan.shots) { s.turn = turn; s.sentence.turn = turn }
        val p = if (wide) NeonPainter(1170, 540, face, calm, glass, thrifty) else NeonPainter(540, 1170, face, calm, glass, thrifty)
        p.prepareGlass()
        val moods = NeonMoods(plan, { feel })
        plan.shots.getOrNull(plan.indexAt(ms))?.let { p.prepare(it, moods.look(it)) }
        val b = Bitmap.createBitmap(p.width, p.height, Bitmap.Config.ARGB_8888)
        p.draw(Canvas(b), plan, ms, bass, moods)
        File(out, "$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
        return b
    }

    private fun light(b: Bitmap): Double {
        var sum = 0.0
        for (y in 0 until b.height step 6) for (x in 0 until b.width step 6) sum += Color.red(b.getPixel(x, y))
        return sum
    }

    @Test fun aWordLightsWhenItIsSung() {
        val l = line("Město zhaslo", 1_000, 3_000)
        val before = light(frame(l, 950, "unlit"))
        val first = light(frame(l, 1_900, "first-word"))
        val both = light(frame(l, 2_900, "both-words"))
        assertTrue("$before $first", first > before * 1.5)
        assertTrue("$first $both", both > first * 1.1)
    }

    @Test fun theBassBrightensIt() {
        val l = line("Hold on", 1_000, 3_000)
        assertTrue(light(frame(l, 2_900, "bass", bass = 1f)) > light(frame(l, 2_900, "no-bass")) * 1.03)
    }

    @Test fun calmIgnoresTheBass() {
        val l = line("Hold on", 1_000, 3_000)
        assertTrue(frame(l, 2_900, "calm", calm = true).sameAs(frame(l, 2_900, "calm-bass", calm = true, bass = 1f)))
    }

    @Test fun manyScriptsAndShapes() {
        frame(line("ať vím, kam jdu", 1_000, 2_400, under = "kam jdu"), 2_300, "chorus-wide", wide = true, chorus = true)
        frame(line("Dokud déšť nepřejde", 1_000, 2_400), 2_300, "chorus", chorus = true)
        frame(line("There isn't any more to say tonight", 1_000, 3_000, synced = false), 1_900, "unsynced")
        frame(line("Supercalifragilisticexpialidocious", 1_000, 3_000), 1_900, "long-word")
        frame(line("रात में रोशनी है", 1_000, 2_400), 2_300, "hindi")
        frame(line("أنا بحبك يا حبيبي", 1_000, 2_400), 2_300, "arabic")
        frame(line("夜に 光る", 1_000, 2_400), 2_300, "japanese")
        frame(line("Ночь улица фонарь", 1_000, 2_400, voice = 1), 2_300, "cyrillic-duet")
        frame(line("No glass here", 1_000, 2_400), 2_300, "no-glass", glass = false)
    }

    @Test fun eachMoodHasItsOwnLook() {
        val l = line("Dokud déšť nepřejde", 1_000, 2_400, under = "nepřejde")
        val looks = listOf(
            frame(l, 2_300, "mood-usual", bass = 0.5f),
            frame(l, 2_300, "mood-quiet", bass = 0.5f, feel = NeonEnergy.Feel.QUIET),
            frame(l, 2_300, "mood-chorus", bass = 0.5f, chorus = true),
            frame(l, 2_300, "mood-drive", bass = 0.5f, feel = NeonEnergy.Feel.LOUD),
        )
        for (i in looks.indices) for (j in 0 until i) assertTrue("$i $j", !looks[i].sameAs(looks[j]))
        frame(l, 1_350, "mood-chorus-break", bass = 1f, chorus = true)
        frame(l, 2_300, "mood-drive-wide", wide = true, bass = 1f, feel = NeonEnergy.Feel.LOUD)
        frame(l, 2_300, "mood-quiet-wide", wide = true, feel = NeonEnergy.Feel.QUIET)
        frame(l, 2_300, "mood-chorus-wide", wide = true, chorus = true, bass = 0.5f)
        frame(line("Save me", 1_000, 2_400), 2_300, "mood-chorus-short", chorus = true)
        frame(line("أنا بحبك يا حبيبي", 1_000, 2_400), 2_300, "mood-quiet-arabic", feel = NeonEnergy.Feel.QUIET)
        frame(line("Ночь улица фонарь", 1_000, 2_400, voice = 1), 2_300, "mood-quiet-duet", feel = NeonEnergy.Feel.QUIET)
    }

    private val sentence = line("Every time you call my name the lights go out again", 1_000, 5_000)

    @Test fun aPassingWordLightsInItsPlaceAndIsGone() {
        val a = frame(sentence, 1_250, "passing-1", turn = 0)
        val b = frame(sentence, 2_900, "passing-2", turn = 0)
        frame(sentence, 4_700, "passing-3", turn = 0)
        frame(sentence, 2_900, "passing-wide", turn = 0, wide = true)
        frame(line("أنا بحبك يا حبيبي", 1_000, 2_400), 1_600, "passing-arabic", turn = 0)
        frame(line("夜に 光る", 1_000, 2_400), 1_500, "passing-japanese", turn = 0)
        // The light moves on through the sentence: what shone at first is dark later, and the other way round.
        fun brightest(b: Bitmap): Pair<Int, Int> {
            var best = 0; var at = 0 to 0
            for (y in 0 until b.height step 4) for (x in 0 until b.width step 4) Color.green(b.getPixel(x, y)).let { if (it > best) { best = it; at = x to y } }
            return at
        }
        val (ax, ay) = brightest(a)
        val (bx, by) = brightest(b)
        assertTrue("$ay $by", by > ay)
        assertTrue(Color.green(b.getPixel(ax, ay)) < 60)
        assertTrue(Color.green(a.getPixel(bx, by)) < 60)
    }

    @Test fun aSentenceIsTypedOutAndStays() {
        val first = light(frame(sentence, 1_500, "typed-1", turn = 2))
        val later = light(frame(sentence, 3_600, "typed-2", turn = 2))
        assertTrue("$first $later", later > first * 1.2)
        frame(sentence, 4_900, "typed-wide", turn = 2, wide = true)
        frame(line("أنا بحبك يا حبيبي", 1_000, 2_400), 2_300, "typed-arabic", turn = 2)
    }

    @Test fun postersAndWallsFillTheScreen() {
        val l = line("Dokud déšť nepřejde", 1_000, 2_400, under = "nepřejde")
        for (wide in listOf(false, true)) {
            val n = if (wide) "-wide" else ""
            frame(l, 2_300, "poster$n", feel = NeonEnergy.Feel.LOUD, turn = 0, wide = wide)
            frame(l, 1_600, "wall$n", chorus = true, turn = 1, wide = wide, bass = 0.5f)
        }
        frame(line("Save me", 1_000, 2_400), 1_500, "poster-short", feel = NeonEnergy.Feel.LOUD, turn = 0)
        frame(line("रात में रोशनी है", 1_000, 2_400), 2_300, "poster-hindi", feel = NeonEnergy.Feel.LOUD, turn = 0)
        frame(line("Save me", 1_000, 2_400), 2_300, "wall-short", chorus = true, turn = 1)
    }

    @Test fun aHushBreaksOpen() {
        val plan = NeonPlan.of(Lyrics.Synced(listOf(line("Hush now", 1_000, 2_900), line("Here we go again", 3_200, 5_000)), "test"))
        for (s in plan.shots) { s.turn = 0; s.sentence.turn = 0 }
        fun at(ms: Long, calm: Boolean = false): Bitmap {
            val moods = NeonMoods(plan, { if (it < 3_100) NeonEnergy.Feel.QUIET else NeonEnergy.Feel.LOUD }, { if (it < 3_100) null else it - 3_100 })
            val p = NeonPainter(540, 1170, face, calm)
            p.prepareGlass()
            for (s in plan.shots) p.prepare(s, moods.look(s))
            val b = Bitmap.createBitmap(540, 1170, Bitmap.Config.ARGB_8888)
            p.draw(Canvas(b), plan, ms, 0.6f, moods)
            File(out, "boom-$ms${if (calm) "-calm" else ""}.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
            return b
        }
        val before = light(at(3_050))
        for (ms in listOf(3_160L, 3_300L, 3_600L, 4_100L)) at(ms)
        // Nothing flies or shakes where motion is reduced: it's the same picture as with no break at all.
        val still = NeonMoods(plan, { if (it < 3_100) NeonEnergy.Feel.QUIET else NeonEnergy.Feel.LOUD })
        val p = NeonPainter(540, 1170, face, calm = true)
        for (s in plan.shots) p.prepare(s, still.look(s))
        val b = Bitmap.createBitmap(540, 1170, Bitmap.Config.ARGB_8888)
        p.draw(Canvas(b), plan, 3_300, 0.6f, still)
        assertTrue(at(3_300, calm = true).sameAs(b))
    }

    @Test fun everyBurstIsItsOwn() {
        val lines = List(12) { i -> line("Here we go ${('a' + i)}${('k' + i)}${('e' + i)}", i * 30_000L + 1_000, i * 30_000L + 4_000) }
        val verses = NeonPlan.of(Lyrics.Synced(lines, "test"))
        for (s in verses.shots) { s.turn = 1; s.sentence.turn = 1 }
        val choruses = NeonPlan.of(Lyrics.Synced(lines, "test", List(12) { i -> SongPart("Chorus", i * 30_000L + 900, i * 30_000L + 15_000) }))
        for (s in choruses.shots) { s.turn = 0; s.sentence.turn = 0 }
        for (big in listOf(true, false)) {
            val plan = if (big) verses else choruses
            fun start(i: Int) = i * 30_000L + 1_500
            val moods = if (big) NeonMoods(plan, leap = { ms -> (0..11).map { ms - start(it) }.filter { it >= 0 }.minOrNull() })
            else NeonMoods(plan)
            val kinds = NeonBurst.entries.filter { it.big == big }
            val seen = kinds.indices.map { i ->
                // Each sentence's look is settled as it's first asked for.
                plan.shots.forEach { moods.look(it) }
                val from = (start(i) - 1_500L..start(i) + 1_000).firstOrNull { moods.breaking(it)?.agoMs == 1L } ?: start(i)
                val kind = moods.breaking(from + 100)!!.burst
                val all = listOf(60L, 180L, 320L, 520L, 900L, 1_300L).map { t ->
                    val p = NeonPainter(540, 1170, face)
                    plan.shots.getOrNull(plan.indexAt(from + t))?.let { p.prepare(it, moods.look(it)) }
                    Bitmap.createBitmap(540, 1170, Bitmap.Config.ARGB_8888).also { p.draw(Canvas(it), plan, from + t, 0.4f, moods) }
                }
                val strip = Bitmap.createBitmap(all.size * 274, 585, Bitmap.Config.ARGB_8888)
                Canvas(strip).let { c -> all.forEachIndexed { k, b -> c.drawBitmap(b, null, android.graphics.Rect(k * 274, 0, k * 274 + 270, 585), null) } }
                File(out, "run-burst-${kind.name.lowercase()}.png").outputStream().use { strip.compress(Bitmap.CompressFormat.PNG, 100, it) }
                kind
            }
            assertEquals(kinds.toSet(), seen.toSet())
        }
    }

    private fun beat(ms: Long) = NeonBeat.Pulse((ms % 500).toFloat(), 500f, ms / 500, ((ms / 500) % 4).toInt())

    private fun shot(lines: List<LyricLine>, ms: Long, name: String, turn: Int = 1, feel: NeonEnergy.Feel? = null, wide: Boolean = false, calm: Boolean = false, lift: Float = 0f, sound: Float = 0.6f, beats: Boolean = true): Bitmap {
        val plan = NeonPlan.of(Lyrics.Synced(lines, "test"))
        for (s in plan.shots) { s.turn = turn; s.sentence.turn = turn }
        val moods = NeonMoods(plan, { feel }, beat = { if (beats) beat(it) else null }, lift = { lift })
        val p = if (wide) NeonPainter(1170, 540, face, calm) else NeonPainter(540, 1170, face, calm)
        p.prepareGlass()
        plan.shots.getOrNull(plan.indexAt(ms))?.let { p.prepare(it, moods.look(it)) }
        val b = Bitmap.createBitmap(p.width, p.height, Bitmap.Config.ARGB_8888)
        p.draw(Canvas(b), plan, ms, sound, moods, sound * 0.9f, sound * 0.8f)
        File(out, "$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
        return b
    }

    @Test fun theMusicFillsTheRests() {
        val lines = listOf(line("One", 9_000, 10_000), line("Two", 20_000, 21_000), line("Three", 31_000, 32_000))
        val kinds = listOf(5_120L, 15_120L, 26_120L).mapIndexed { i, ms -> shot(lines, ms, "rest-$i").also { assertTrue("$i", light(it) > 60_000) } }
        assertTrue(!kinds[0].sameAs(kinds[1]) && !kinds[1].sameAs(kinds[2]))
        for ((i, ms) in listOf(5_120L, 15_120L, 26_120L).withIndex()) shot(lines, ms, "rest-wide-$i", wide = true)
        shot(lines, 5_120, "rest-poster", turn = 3)
        shot(lines, 8_350, "rest-gather")
        // With no beat known, and with nothing measured at all, it still isn't a dark screen.
        assertTrue(light(shot(lines, 5_120, "rest-no-beat", beats = false, sound = 0f)) > 20_000)
        assertTrue(shot(lines, 5_120, "rest-calm", calm = true).sameAs(shot(lines, 5_600, "rest-calm-later", calm = true)))
    }

    /** Frames of [lines] one after another, all in the look of [turn]. */
    private fun run(name: String, lines: List<LyricLine>, chorus: Boolean, turn: Int, times: List<Long>): List<Bitmap> {
        val plan = NeonPlan.of(Lyrics.Synced(lines, "test", if (chorus) listOf(SongPart("Chorus", 0, 60_000)) else emptyList()))
        for (s in plan.shots) { s.turn = turn; s.sentence.turn = turn }
        val moods = NeonMoods(plan)
        val p = NeonPainter(540, 1170, face)
        val all = times.map { ms ->
            plan.indexAt(ms).let { at -> for (i in listOf(at, at + 1)) plan.shots.getOrNull(i)?.let { p.prepare(it, moods.look(it)) } }
            Bitmap.createBitmap(540, 1170, Bitmap.Config.ARGB_8888).also { b ->
                p.draw(Canvas(b), plan, ms, 0.3f, moods)
            }
        }
        // Side by side, for a look by eye.
        val strip = Bitmap.createBitmap(all.size * 274, 585, Bitmap.Config.ARGB_8888)
        Canvas(strip).let { c -> all.forEachIndexed { i, b -> c.drawBitmap(b, null, android.graphics.Rect(i * 274, 0, i * 274 + 270, 585), null) } }
        File(out, "run-$name.png").outputStream().use { strip.compress(Bitmap.CompressFormat.PNG, 100, it) }
        return all
    }

    @Test fun aBeamGoesAlongTheSentence() {
        val lines = listOf(line("The street is long and the night is warm", 1_000, 4_200))
        val f = run("beam", lines, chorus = true, turn = 0, listOf(900, 1_440, 1_730, 2_250, 3_060, 4_150))
        for ((a, b) in f.zipWithNext()) assertTrue(!a.sameAs(b))
        // The end, with all of it lit, is the brightest.
        assertTrue(f.dropLast(1).all { light(it) < light(f.last()) })
        frame(lines[0], 2_250, "beam-wide", chorus = true, turn = 0, wide = true, bass = 0.5f)
    }

    @Test fun theWallStandsWhileItsWordsChange() {
        val lines = listOf(line("The street is long and the night is very warm", 1_000, 4_000), line("Until it ends", 4_100, 5_600))
        val plan = NeonPlan.of(Lyrics.Synced(lines, "test", listOf(SongPart("Chorus", 0, 60_000))))
        val change = plan.shots[1].fromMs
        val next = plan.shots.first { it.line == 1 }.fromMs
        val f = run("wall", lines, chorus = true, turn = 1, listOf(change - 20, change + 40, change + 80, change + 140, next + 60, next + 140))
        for ((i, b) in f.withIndex()) assertTrue("$i", Color.green(b.getPixel(3, 550)) > 200)
    }

    @Test fun theBeatCutsThePicture() {
        val l = listOf(line("Dokud déšť nepřejde", 1_000, 4_000))
        val a = shot(l, 3_440, "cut-1", turn = 0, feel = NeonEnergy.Feel.LOUD)
        val b = shot(l, 3_640, "cut-2", turn = 0, feel = NeonEnergy.Feel.LOUD)
        assertTrue(!a.sameAs(b))
    }

    @Test fun aLoneLetterOnAPosterIsStillALetter() {
        val b = shot(listOf(line("I", 1_000, 2_400)), 2_300, "poster-i", beats = false, turn = 3)
        var ink = 0
        for (y in 0 until b.height step 4) for (x in 0 until b.width step 4) if (Color.green(b.getPixel(x, y)) > 200) ink++
        assertTrue("$ink", ink in 1..b.width * b.height / 16 / 8)
    }

    @Test fun aWordStandsOut() {
        val held = LyricLine(1_000, 4_400, "I love you", listOf(LyricWord("I", 1_000, 1_300), LyricWord("love", 1_300, 3_900), LyricWord("you", 3_900, 4_400)), true)
        shot(listOf(held), 3_600, "held", beats = false)
        shot(listOf(held), 3_600, "held-poster", beats = false, turn = 3)
        val again = line("no no no no", 1_000, 2_600)
        shot(listOf(again), 2_500, "again", beats = false)
        shot(listOf(again), 2_500, "again-poster", beats = false, turn = 3)
        val quiet = shot(listOf(line("Hey you", 1_000, 2_600)), 1_060, "shout-no", beats = false)
        val loud = shot(listOf(line("Hey you", 1_000, 2_600)), 1_060, "shout", beats = false, lift = 10f)
        assertTrue(light(loud) > light(quiet) * 1.1)
        // All the same where motion is reduced.
        assertTrue(shot(listOf(line("Hey you", 1_000, 2_600)), 1_260, "shout-calm", calm = true, lift = 10f).sameAs(shot(listOf(line("Hey you", 1_000, 2_600)), 1_260, "no-shout-calm", calm = true)))
    }

    @Test fun theSmokeComesDownToOneWord() {
        val lines = listOf(line("Signs in the rain", 1_000, 3_000), line("They'll light your window", 4_200, 5_600))
        val f = run("smoke", lines, chorus = false, turn = 4, listOf(1_300, 2_300, 2_530, 2_580, 2_900, 3_250, 3_450, 5_000))
        fun red(b: Bitmap) = Color.red(b.getPixel(20, 300))
        assertTrue("${red(f[1])}", red(f[1]) < 90)
        assertTrue("${red(f[4])}", red(f[4]) > 220)
        assertTrue("${red(f[7])}", red(f[7]) < 90)
        // The word itself is black on it.
        assertTrue((60 until 480).any { x -> Color.red(f[4].getPixel(x, 550)) < 40 })
        // Where motion is reduced the screen never lights up.
        assertTrue(red(shot(lines, 2_900, "smoke-calm", turn = 4, calm = true)) < 90)
        frame(lines[0], 2_300, "smoke-wide", turn = 4, wide = true)
    }

    @Test fun anotherVoiceSwingsIn() {
        val lines = listOf(line("Say it slow", 1_000, 2_200), line("The glass is cold", 2_500, 4_200, voice = com.opentune.data.lyrics.VOICE_SECOND))
        val plan = NeonPlan.of(Lyrics.Synced(lines, "test"))
        val first = plan.shots.first { it.line == 0 }
        val second = plan.shots.first { it.line == 1 }
        assertEquals(0, first.swingsIn)
        assertTrue(second.swingsIn != 0 && first.swingsOut == -second.swingsIn && second.swingsOut == 0)
        for ((name, turn) in listOf("smoke" to 4, "sign" to 1, "passing" to 0)) run("voice-$name", lines, chorus = false, turn = turn, listOf(1_900, 2_250, 2_540, 2_660, 2_800, 3_300))
    }

    @Test fun aHeldWordDoesWhatSuitsItsLook() {
        val held = LyricLine(1_000, 4_600, "so we stay", listOf(LyricWord("so", 1_000, 1_300), LyricWord("we", 1_300, 1_600), LyricWord("stay", 1_600, 4_200)), true)
        val times = listOf(1_750L, 2_300L, 2_900L, 3_500L, 4_150L, 4_450L)
        for ((name, turn) in listOf("passing" to 0, "sign" to 1, "poster" to 3, "smoke" to 4)) {
            val f = run("hold-$name", listOf(held), chorus = false, turn = turn, times)
            for ((a, b) in f.take(5).zipWithNext()) assertTrue(name, !a.sameAs(b))
            // On the poster the light is through the word by the time it's let go: the last letter is as bright as the first.
            if (name == "poster") {
                fun brightest(from: Int, to: Int) = (from until to).maxOf { x -> (720 until 920).maxOf { y -> Color.green(f[4].getPixel(x, y)) } }
                assertTrue("${brightest(400, 520)}", brightest(400, 520) > 220 && brightest(20, 130) > 220)
            }
        }
        for ((name, turn) in listOf("beam" to 0, "wall" to 1)) run("hold-$name", listOf(held), chorus = true, turn = turn, times)
        for (ms in listOf(1_800L, 4_100L)) shot(listOf(held), ms, "hold-water-$ms", turn = 0, feel = NeonEnergy.Feel.QUIET, beats = false)
        // The sign glows hotter the longer it's held.
        assertTrue(light(shot(listOf(held), 4_000, "hold-late", beats = false)) > light(shot(listOf(held), 2_200, "hold-early", beats = false)))
    }

    @Test fun theThriftyPictureStillShowsItsMoodAndWords() {
        val l = line("Dokud déšť nepřejde", 1_000, 2_400)
        for ((name, feel, chorus) in listOf(Triple("usual", null, false), Triple("quiet", NeonEnergy.Feel.QUIET, false), Triple("chorus", null, true), Triple("drive", NeonEnergy.Feel.LOUD, false))) {
            val dark = light(frame(l, 800, "thrifty-$name-unlit", feel = feel, chorus = chorus, thrifty = true))
            val sung = light(frame(l, 2_300, "thrifty-$name", feel = feel, chorus = chorus, thrifty = true))
            // A poster is bright before anything is sung on it.
            assertTrue("$name $dark $sung", sung > dark * if (name == "drive") 1.08 else 1.3)
        }
    }

    @Test fun aSongWithNothingToSingStillDraws() {
        assertTrue(light(frame(LyricLine(0, 1_000, "♪", emptyList(), false), 500, "empty")) >= 0)
    }
}

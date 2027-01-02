package com.opentune.ui.player.neon

import com.opentune.data.lyrics.LyricLine
import com.opentune.data.lyrics.Lyrics
import com.opentune.data.lyrics.SongParts
import com.opentune.data.lyrics.VOICE_SECOND
import com.opentune.data.lyrics.readsRightToLeft
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/*
 * The neon lyrics' script: a song's timed lines cut into shots, a few big words each,
 * with when each shot comes and goes and when each of its words lights. Worked out once
 * from the lyrics alone, with nothing drawn and no clock, so a seek lands on the same
 * picture every time and it can be tested as plain data. [NeonMoods] says how each is lit,
 * and [NeonPainter] draws it.
 */

/** One word as it's shown: capitals, its commas and quotes gone. */
internal class NeonWord(
    val text: String,
    val startMs: Long,
    val endMs: Long,
    /** A space goes before it in its row; not between the words of Japanese, Chinese or Thai. */
    val spaced: Boolean = true,
    /** Stutters as it lights. Only words far enough from the last that did, so quick singing never strobes. */
    val flickers: Boolean = false,
    /** A comma or a full stop follows it, where a shot likes to end. */
    val pauses: Boolean = false,
    /** Sung much longer than the song's other words. */
    val held: Boolean = false,
    /** How many times in a row it's been sung before this. */
    val again: Int = 0,
)

internal class NeonRow(val words: List<NeonWord>, val kind: Kind) {
    enum class Kind { MAIN, SECOND, BACKING }
}

internal class NeonShot(
    val index: Int,
    val rows: List<NeonRow>,
    /** When it comes up unlit, when its first word is sung, when its last ends, and when it's gone. */
    val fromMs: Long,
    val startMs: Long,
    val endMs: Long,
    val toMs: Long,
    val chorus: Boolean,
    val rtl: Boolean,
    /** The other singer of a duet has it. */
    val other: Boolean,
    /** Which line it's cut from, counted in the order they're sung. */
    val line: Int,
) {
    /** All of its line as one, for the looks that set out a whole sentence. */
    lateinit var sentence: NeonShot
        internal set
    /** Which stretch of the song of its kind it's in (the second chorus, the third run of verses): each may look another way. */
    var turn = 0
        internal set
    /** The word its sentence comes down to, left to stand alone: the last one, where it's given the time for that. */
    var flip: NeonWord? = null
        internal set
    /** Which way it swings in where the voice has just changed, 1 or -1, and whether it swings out because it's about to. */
    var swingsIn = 0
        internal set
    var swingsOut = 0
        internal set
}

internal class NeonPlan(val shots: List<NeonShot>, val choruses: List<LongRange> = emptyList()) {
    /** The newest shot up at [ms], or -1; the one before it may still be going ([NeonShot.toMs]). */
    fun indexAt(ms: Long): Int {
        var lo = 0
        var hi = shots.size - 1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (shots[mid].fromMs <= ms) lo = mid + 1 else hi = mid - 1
        }
        return hi
    }

    companion object {
        /** A shot stays at least this long where its line has more words to give it. */
        const val MIN_SHOT_MS = 650L
        /** A rest this long in the singing starts a new shot. */
        private const val REST_MS = 220L
        /** A shot's usual most, and what quick singing may crowd into one; see [wide] for the unit. */
        private const val USUAL_WIDTH = 19
        const val MOST_WIDTH = 34
        private const val USUAL_WORDS = 3
        /** Enough words for a shot to end at a comma. */
        private const val PAUSE_WIDTH = 8
        private const val MOST_WORDS = 7
        private const val LEAD_MS = 320L
        private const val TAIL_MS = 500L
        private const val CROSS_MS = 120L
        private const val FLICKER_APART_MS = 350L
        /** Lines starting this close are sung over each other. */
        private const val TOGETHER_MS = 80L
        private const val OPEN_LINE_MS = 3_000L

        fun of(lyrics: Lyrics.Synced): NeonPlan {
            val lines = ended(lyrics.lines)
            val choruses = choruses(lyrics)
            val cuts = mutableListOf<Cut>()
            for (line in lines) cuts += cut(line)
            cuts.sortBy { it.start }
            val lineOf = java.util.IdentityHashMap<LyricLine, Int>()
            var lastFlicker = Long.MIN_VALUE / 2
            var gone = Long.MIN_VALUE / 2
            val lengths = cuts.filter { it.line.wordSynced }.flatMap { c -> c.rows.filter { it.kind != NeonRow.Kind.BACKING }.flatMap { r -> r.words.map { it.endMs - it.startMs } } }.sorted()
            val long = max(HELD_MS, (lengths.getOrElse(lengths.size / 2) { 0L } * HELD_TIMES).toLong())
            var before: NeonWord? = null
            return NeonPlan(
                cuts.mapIndexed { i, c ->
                    val next = cuts.getOrNull(i + 1)?.start
                    val to = if (next == null) c.end + TAIL_MS * 2
                    else min(c.end + TAIL_MS, max(min(c.end, next), next - CROSS_MS / 2)).coerceAtLeast(c.start)
                    val from = max(c.start - LEAD_MS, gone - CROSS_MS).coerceAtMost(c.start)
                    gone = to
                    val rows = c.rows.map { row ->
                        NeonRow(
                            row.words.map { w ->
                                val flickers = row.kind != NeonRow.Kind.BACKING && w.startMs - lastFlicker >= FLICKER_APART_MS
                                if (flickers) lastFlicker = w.startMs
                                // Only where each word's own time is known.
                                val own = c.line.wordSynced && c.line.words.isNotEmpty() && row.kind != NeonRow.Kind.BACKING
                                val again = before?.takeIf { own && bare(it.text) == bare(w.text) && w.startMs > it.startMs && w.startMs - it.endMs < AGAIN_MS }?.let { it.again + 1 } ?: 0
                                NeonWord(w.text, w.startMs, w.endMs, w.spaced, flickers, held = own && w.endMs - w.startMs >= long, again = again).also { if (own) before = it }
                            },
                            row.kind,
                        )
                    }
                    val chorus = choruses.any { c.start in it }
                    NeonShot(
                        i, rows, from, c.start, c.end, to, chorus, readsRightToLeft(c.line), c.line.voice == VOICE_SECOND, lineOf.getOrPut(c.line) { lineOf.size })
                }.also(::whole),
                choruses,
            )
        }

        private fun bare(text: String) = text.filter(Char::isLetterOrDigit)
        private const val HELD_MS = 800L
        private const val HELD_TIMES = 2.5f
        private const val AGAIN_MS = 1_500L

        /** Gives each shot its whole sentence, and each sentence its turn. */
        private fun whole(shots: List<NeonShot>) {
            val seed = shots.firstOrNull()?.rows?.first()?.words?.first()?.text.hashCode().mod(5)
            val turns = intArrayOf(seed, seed)
            var chorus: Boolean? = null
            var since = 0L
            var end = 0L
            val sentences = shots.groupBy { it.line }.entries.toList()
            var flipped = Long.MIN_VALUE / 2
            var swings = 0
            for ((n, entry) in sentences.withIndex()) {
                val (line, cut) = entry
                val first = cut.first()
                val words = cut.flatMap { s -> s.rows.filter { it.kind != NeonRow.Kind.BACKING }.flatMap { it.words } }
                val under = cut.flatMap { s -> s.rows.filter { it.kind == NeonRow.Kind.BACKING } }
                // A new stretch: into or out of a chorus, after a rest, or when the last has been up long enough.
                val changes = chorus != first.chorus || first.startMs - end > TURN_REST_MS || (!first.chorus && first.startMs - since > TURN_MS)
                if (changes) {
                    if (chorus != null) turns[if (first.chorus) 1 else 0]++
                    chorus = first.chorus
                    since = first.startMs
                }
                end = cut.maxOf { it.endMs }
                val sentence = NeonShot(
                    first.index, listOf(NeonRow(words, NeonRow.Kind.MAIN)) + under, first.fromMs, first.startMs, end, cut.maxOf { it.toMs },
                    first.chorus, first.rtl, first.other, line,
                )
                for (s in cut + sentence) { s.sentence = sentence; s.turn = turns[if (first.chorus) 1 else 0] }
                val next = sentences.getOrNull(n + 1)?.value?.first()
                // Another voice takes over: this one swings away, and that one in.
                if (next != null && next.other != first.other && next.startMs - end < VOICES_APART_MS) {
                    val way = if (swings++ % 2 == 0) 1 else -1
                    for (s in listOf(cut.last(), sentence)) s.swingsOut = -way
                    next.swingsIn = way
                }
                sentence.swingsIn = first.swingsIn
                val last = words.last()
                val long = last.endMs - last.startMs
                val rest = (next?.startMs ?: Long.MAX_VALUE) - last.endMs
                if (words.size > 1 && last.startMs > words[words.size - 2].startMs && last.text.count(Char::isLetterOrDigit) >= 3 &&
                    (long >= FLIP_LONG_MS || rest >= FLIP_REST_MS) && long + rest >= FLIP_LEAST_MS && last.startMs - flipped >= FLIPS_APART_MS
                ) {
                    flipped = last.startMs
                    cut.last { s -> s.rows.any { last in it.words } }.flip = last
                }
            }
        }

        /** How long one look stays through a verse, and the rest in the singing that ends it sooner. */
        private const val TURN_MS = 10_000L
        private const val TURN_REST_MS = 6_000L
        private const val VOICES_APART_MS = 5_000L
        private const val FLIP_LONG_MS = 600L
        private const val FLIP_REST_MS = 900L
        private const val FLIP_LEAST_MS = 1_000L
        private const val FLIPS_APART_MS = 20_000L

        private class Cut(val rows: List<NeonRow>, val start: Long, val end: Long, val line: LyricLine)

        /** The sung lines in order, each with an end; of two sung over each other, the second goes under the first. */
        private fun ended(lines: List<LyricLine>): List<LyricLine> {
            val sung = lines.filter { l -> l.text.any(Char::isLetterOrDigit) }.sortedBy { it.startMs }
            val out = mutableListOf<LyricLine>()
            // What's to go under the next line.
            var ahead: String? = null
            for ((i, line) in sung.withIndex()) {
                val last = out.lastOrNull()
                val next = sung.getOrNull(i + 1)
                val own = if (line.endMs > line.startMs) line.endMs - line.startMs else Long.MAX_VALUE
                val bracketed = BRACKETED.find(line.text)?.let { m -> line.text.substring(0, m.range.first).none(Char::isLetterOrDigit) } == true
                // No time to be sung in, as in [tucked], but on a line of its own.
                val blink = own < if (bracketed) singable(line.text) else SUNG_LEAST_MS
                val cut = bracketed && next != null && next.startMs - line.startMs < singable(line.text)
                if (blink || cut) {
                    val near = last != null && line.startMs - max(last.endMs, last.startMs) < NEAR_MS
                    val coming = next != null && next.startMs - line.startMs < NEAR_MS
                    // Cut short by the next line, it's sung along with that one.
                    if (coming && (!blink || !near)) { ahead = under(ahead, line.text); continue }
                    if (near) { out[out.size - 1] = last!!.copy(background = under(last.background, line.text)); continue }
                }
                val l = if (ahead == null) line else line.copy(background = under(ahead, line.background))
                ahead = null
                if (last != null && l.startMs - last.startMs < TOGETHER_MS) {
                    if (last.background == null) out[out.size - 1] = last.copy(background = l.text)
                } else out += l
            }
            val timed = out.mapIndexed { i, l ->
                if (l.endMs > l.startMs) return@mapIndexed l
                val open = l.startMs + OPEN_LINE_MS
                l.copy(endMs = out.getOrNull(i + 1)?.startMs?.let { min(it, open) } ?: open)
            }
            return timed.mapIndexed { i, l -> tucked(l, timed.getOrNull(i + 1)?.startMs ?: Long.MAX_VALUE) }
        }

        /**
         * [line] with what it ends on in brackets put under it, where that's given no time it could be
         * sung in before the [next] line: it was sung along with the rest, by a source with no other
         * place for it. Given its time it comes after the rest, and stays where it is.
         */
        private fun tucked(line: LyricLine, next: Long): LyricLine {
            if (!line.wordSynced) return line
            var l = line
            while (true) {
                val m = BRACKETED.find(l.text) ?: return l
                val timing = spans(l) ?: return l
                val (inside, before) = timing.partition { it.first.first >= m.range.first }
                if (inside.isEmpty() || before.isEmpty() || before.last().first.last >= m.range.first) return l
                if (l.text.substring(0, m.range.first).none(Char::isLetterOrDigit)) return l
                val said = m.groupValues[1].trim()
                if (min(inside.maxOf { it.second.last }, next) - inside.minOf { it.second.first } >= singable(said)) return l
                l = l.copy(
                    text = l.text.substring(0, m.range.first).trimEnd(),
                    words = l.words.filter { it.text.isNotBlank() }.take(before.size),
                    background = if (said.none(Char::isLetterOrDigit)) l.background else under(said, l.background),
                )
            }
        }

        /** [first] and [second] one after the other, and once where it's the same. */
        private fun under(first: String?, second: String?): String? = when {
            first == null || second?.contains(bareEnds(first), ignoreCase = true) == true -> second
            second == null || first.contains(bareEnds(second), ignoreCase = true) -> first
            else -> "$first $second"
        }

        private fun bareEnds(text: String) = text.trim { !it.isLetterOrDigit() }

        /** The least [text] can be sung in. */
        private fun singable(text: String): Long = max(SUNG_LEAST_MS, text.count(Char::isLetterOrDigit) * SUNG_LETTER_MS)

        /** The last brackets of a line, with nothing but marks after them. */
        private val BRACKETED = Regex("""[(（\[]([^()（）\[\]]*)[)）\]][^\p{L}\p{N}()（）\[\]]*$""")
        /** Less than this, or than this for each letter, and nobody sings it that fast. */
        private const val SUNG_LEAST_MS = 250L
        private const val SUNG_LETTER_MS = 40L
        /** A line this close is the one a blink of a line goes under. */
        private const val NEAR_MS = 1_500L

        private fun choruses(lyrics: Lyrics.Synced): List<LongRange> = SongParts.choruses(lyrics).map { start ->
            val end = lyrics.parts.firstOrNull { it.startMs == start }?.endMs?.takeIf { it > start } ?: (start + SongParts.CHORUS_MS)
            start until end
        }

        private fun cut(line: LyricLine): List<Cut> {
            val words = wordsOf(line)
            if (words.isEmpty()) return emptyList()
            val timed = line.wordSynced && line.words.isNotEmpty()
            val groups = group(words, timed)
            return groups.mapIndexed { i, g ->
                val start = g.first().startMs
                val end = g.maxOf { it.endMs }
                // Only the line's own start is known: each shot lights as one.
                val shown = if (timed) g else g.map { NeonWord(it.text, start, end, it.spaced) }
                val rows = rows(shown).mapIndexed { r, ws -> NeonRow(ws, if (r % 2 == 0) NeonRow.Kind.MAIN else NeonRow.Kind.SECOND) }
                val under = line.background?.let(::clean)?.takeIf { it.isNotEmpty() && i == groups.lastIndex }
                    ?.let { NeonRow(listOf(NeonWord(it, g.last().startMs, end)), NeonRow.Kind.BACKING) }
                Cut(rows + listOfNotNull(under), start, end, line)
            }
        }

        private fun group(words: List<NeonWord>, timed: Boolean): List<List<NeonWord>> {
            val groups = mutableListOf<MutableList<NeonWord>>()
            var g = mutableListOf<NeonWord>()
            for (w in words) {
                val prev = g.lastOrNull()
                if (prev != null) {
                    val width = width(g) + wide(w.text)
                    val long = w.startMs - g.first().startMs >= MIN_SHOT_MS
                    val split = when {
                        width > MOST_WIDTH || g.size >= MOST_WORDS -> true
                        !timed || !long || leans(prev) -> false
                        w.startMs - prev.endMs > REST_MS -> true
                        prev.pauses && width(g) > PAUSE_WIDTH -> true
                        else -> width > USUAL_WIDTH || g.count { !leans(it) } >= USUAL_WORDS
                    }
                    if (split) {
                        groups += g
                        g = mutableListOf()
                    }
                }
                g += w
            }
            groups += g
            // A last word or two gone in a blink stays with what came before it.
            val tail = groups.last()
            val before = groups.getOrNull(groups.size - 2)
            if (before != null && tail.last().endMs - tail.first().startMs < MIN_SHOT_MS / 2 &&
                width(before) + width(tail) <= MOST_WIDTH && before.size + tail.size <= MOST_WORDS
            ) {
                before += tail
                groups.removeAt(groups.size - 1)
            }
            return groups
        }

        /** [words] over one to three rows, as even as they go, with no row left ending on a small word. */
        private fun rows(words: List<NeonWord>): List<List<NeonWord>> {
            val width = width(words)
            val count = when {
                words.count { !leans(it) } < 2 && width < 12 -> 1
                width <= 26 -> 2
                else -> 3
            }.coerceAtMost(words.size)
            if (count == 1) return listOf(words)
            var best = listOf(words)
            var least = Int.MAX_VALUE
            fun tried(rows: List<List<NeonWord>>) {
                val widths = rows.map(::width)
                val cost = widths.sumOf { abs(it * rows.size - width) } + rows.dropLast(1).count { leans(it.last()) } * 1_000
                if (cost < least) { least = cost; best = rows }
            }
            for (a in 1 until words.size) {
                if (count == 2) tried(listOf(words.subList(0, a), words.subList(a, words.size)))
                else for (b in a + 1 until words.size) tried(listOf(words.subList(0, a), words.subList(a, b), words.subList(b, words.size)))
            }
            return best
        }

        /**
         * The line's words as its text writes them. Sources time syllables as well as words
         * ("with", "drawals"), so the text's own spaces say what a word is and the timing is
         * laid over it. Scripts written without spaces are taken as they're timed.
         */
        internal fun wordsOf(line: LyricLine): List<NeonWord> {
            val text = line.text
            val timing = spans(line)
            val pieces = mutableListOf<IntRange>()
            var at = 0
            for (m in WORD.findAll(text)) {
                if (!m.value.any(::unspaced)) {
                    // Names run together with slashes, as some sources credit a song's writers, are names still.
                    if (m.value.length <= LONG_WORD) pieces += m.range
                    else for (part in UNSLASHED.findAll(m.value)) pieces += m.range.first + part.range.first..m.range.first + part.range.last
                    continue
                }
                at = m.range.first
                if (line.wordSynced) for ((range, _) in timing.orEmpty()) {
                    if (range.first > at && range.first <= m.range.last) { pieces += at until range.first; at = range.first }
                } else while (m.range.last - at >= UNSPACED_PIECE) {
                    var to = at + UNSPACED_PIECE
                    if (Character.isLowSurrogate(text[to])) to++
                    while (to <= m.range.last && Character.getType(text[to]) == Character.NON_SPACING_MARK.toInt()) to++
                    pieces += at until to
                    at = to
                }
                if (at <= m.range.last) pieces += at..m.range.last
            }
            val out = mutableListOf<NeonWord>()
            for (p in pieces) {
                val shown = clean(text.substring(p))
                if (shown.isEmpty()) continue
                val over = timing?.filter { it.first.first <= p.last && it.first.last >= p.first }.orEmpty()
                val last = out.lastOrNull()
                val start = (over.minOfOrNull { it.second.first } ?: last?.endMs ?: line.startMs).coerceAtLeast(last?.startMs ?: 0)
                val end = (over.maxOfOrNull { it.second.last } ?: start).coerceAtLeast(start + 1)
                out += NeonWord(
                    shown, start, end, spaced = p.first == 0 || text[p.first - 1].let { it.isWhitespace() || it == '/' },
                    pauses = text[p.last] in PAUSES,
                )
            }
            // Nothing timed inside the line: it runs from the line's start to its end.
            return if (timing == null) out.map { NeonWord(it.text, line.startMs, line.endMs, it.spaced) } else out
        }

        /** Where each timed piece sits in the line's text, with its time; null when they don't match the text. */
        private fun spans(line: LyricLine): List<Pair<IntRange, LongRange>>? {
            var from = 0
            val out = mutableListOf<Pair<IntRange, LongRange>>()
            for (w in line.words) {
                val t = w.text.trim()
                if (t.isEmpty()) continue
                val at = line.text.indexOf(t, from)
                if (at < 0) return null
                out += (at until at + t.length) to (w.startMs..max(w.endMs, w.startMs + 1))
                from = at + t.length
            }
            return out.ifEmpty { null }
        }

        private val WORD = Regex("""\S+""")
        private val UNSLASHED = Regex("[^/]+")
        private const val LONG_WORD = 16
        private const val UNSPACED_PIECE = 5
        private const val PAUSES = ",.;:!?…،、。，！？"

        /** [word] in capitals without the punctuation around it; what asks or calls out keeps its mark. */
        private fun clean(word: String): String =
            word.trim { !it.isLetterOrDigit() && it !in "?!'’" && Character.getType(it) != Character.NON_SPACING_MARK.toInt() && Character.getType(it) != Character.COMBINING_SPACING_MARK.toInt() }
                .takeIf { w -> w.any(Char::isLetterOrDigit) }.orEmpty().uppercase(Locale.ROOT)

        /** A word too small to end a row or a shot: it leans on the next (a, to, the Czech v and k). */
        private fun leans(w: NeonWord) = w.text.length <= 2 && w.text.all { it.isUpperCase() }

        private fun width(words: List<NeonWord>) = words.sumOf { wide(it.text) + if (it.spaced) 1 else 0 }

        /** How much room [text] takes, in Latin letters: a Chinese or Japanese one is twice as wide. */
        private fun wide(text: String) = text.sumOf { (if (square(it)) 2 else 1).toInt() }

        private fun square(c: Char) = when (Character.UnicodeScript.of(c.code)) {
            Character.UnicodeScript.HAN, Character.UnicodeScript.HIRAGANA, Character.UnicodeScript.KATAKANA, Character.UnicodeScript.HANGUL -> true
            else -> false
        }

        private fun unspaced(c: Char) = when (Character.UnicodeScript.of(c.code)) {
            Character.UnicodeScript.HAN, Character.UnicodeScript.HIRAGANA, Character.UnicodeScript.KATAKANA,
            Character.UnicodeScript.THAI, Character.UnicodeScript.LAO, Character.UnicodeScript.KHMER, Character.UnicodeScript.MYANMAR -> true
            else -> false
        }
    }
}

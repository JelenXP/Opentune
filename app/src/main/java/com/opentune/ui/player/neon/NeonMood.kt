package com.opentune.ui.player.neon

import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.max

/**
 * A way of showing the words: not a colour but a whole idea of its own, with its own ground, its
 * own setting of the words and its own way for them to come and go.
 */
internal enum class NeonScene(
    /** Sets out the whole sentence at once rather than a few words at a time. */
    val sentence: Boolean = false,
    /** Flat print, not light in the dark. */
    val flat: Boolean = false,
) {
    /** A sign in an arch, seen through wet glass. */
    GLASS,
    /** The sentence lies dark across the screen; each word lights in its own place as it's sung, goes out and is gone. */
    PASSING(sentence = true),
    /** An old terminal: the sentence is typed out letter by letter behind a cursor. */
    TYPED(sentence = true),
    /** Thin tubes over still water, with their light lying on it, under a few stars. */
    WATER,
    /** The passing light grown big: a beam goes along the sentence from word to word, each flares as it's reached and glows on, and the last lights them all. */
    BEAM(sentence = true),
    /** The words over and over in rows that slide past each other, and once in print on a band across them. */
    WALL(flat = true),
    /** A poster: one strong colour, and letters stretched to fill it. */
    POSTER(flat = true),
    /** Tall narrow letters coming up out of dark smoke as they're sung; the word a sentence comes down to stands alone, black, with the whole screen alight. */
    SMOKE,
}

internal data class NeonLook(
    val scene: NeonScene,
    val main: Int,
    val second: Int,
    /** The main rows' colour when the other singer has them. */
    val duet: Int,
    val glow: Float,
    val size: Float = 1f,
    /** How much light hangs in the air around the words. */
    val air: Float = 1f,
    /** How hard the bass moves it. */
    val kick: Float = 1f,
) {
    companion object {
        val SIGN = NeonLook(NeonScene.GLASS, main = 0xFFFF3322.toInt(), second = 0xFFFFFFFF.toInt(), duet = 0xFF3F9DFF.toInt(), glow = 1f, size = 0.94f)
        val PASSING = NeonLook(NeonScene.PASSING, main = 0xFFFFE9C9.toInt(), second = 0xFFFFE9C9.toInt(), duet = 0xFFA9D4FF.toInt(), glow = 0.75f, air = 0.25f, kick = 0.5f)
        val TYPED = NeonLook(NeonScene.TYPED, main = 0xFF6CFF9E.toInt(), second = 0xFF6CFF9E.toInt(), duet = 0xFFFFC04D.toInt(), glow = 0.4f, air = 0.7f, kick = 0f)
        val WATER = NeonLook(NeonScene.WATER, main = 0xFF9FB4FF.toInt(), second = 0xFFE4ECFF.toInt(), duet = 0xFF7FE6E0.toInt(), glow = 0.9f, size = 0.94f, air = 0.5f, kick = 0.3f)
        val MOONLIT = PASSING.copy(main = 0xFFBFD0FF.toInt(), duet = 0xFF9FF0E6.toInt())
        val BEAM = NeonLook(NeonScene.BEAM, main = 0xFF7D5BFF.toInt(), second = 0xFFFFFFFF.toInt(), duet = 0xFF22C7D6.toInt(), glow = 1f, air = 0.5f, kick = 1f)
        val SMOKE = NeonLook(NeonScene.SMOKE, main = 0xFFFF1A12.toInt(), second = 0xFFFF1A12.toInt(), duet = 0xFFFF1A12.toInt(), glow = 0.4f, air = 0.25f, kick = 0.6f)
        val WALL = NeonLook(NeonScene.WALL, main = 0xFFC9FF3D.toInt(), second = 0xFFC9FF3D.toInt(), duet = 0xFFFF9BE8.toInt(), glow = 0f, air = 0f, kick = 1f)
        val POSTER = NeonLook(NeonScene.POSTER, main = 0xFFFFF3DF.toInt(), second = 0xFFFFF3DF.toInt(), duet = 0xFFFFE14D.toInt(), glow = 0f, air = 0f, kick = 1.6f)
    }
}

/** What the song is doing, and the looks that suit it: it goes round them, so no one look stays for a whole song. */
internal enum class NeonMood(private vararg val looks: NeonLook) {
    USUAL(NeonLook.PASSING, NeonLook.SIGN, NeonLook.TYPED, NeonLook.POSTER, NeonLook.SMOKE),
    /** The music has dropped away. */
    QUIET(NeonLook.WATER, NeonLook.MOONLIT),
    CHORUS(NeonLook.BEAM, NeonLook.WALL, NeonLook.SMOKE),
    /** It's going hard, and it isn't the chorus. */
    DRIVE(NeonLook.POSTER, NeonLook.SMOKE, NeonLook.PASSING);

    fun look(turn: Int): NeonLook = looks[turn.mod(looks.size)]

    val strong: Boolean get() = this == CHORUS || this == DRIVE

    companion object {
        fun of(chorus: Boolean, feel: NeonEnergy.Feel?) = when {
            feel == NeonEnergy.Feel.QUIET -> QUIET
            chorus -> CHORUS
            feel == NeonEnergy.Feel.LOUD -> DRIVE
            else -> USUAL
        }
    }
}

/**
 * Which mood and look each moment of [plan] has. A sentence keeps the ones it came up with, so it
 * never turns into another while it's being read; between them it follows the music. [feel] says
 * how the music is at a moment on the lyrics' clock, null where it isn't known, and [leap] how long
 * before a moment the sound last leapt up.
 */
internal class NeonMoods(
    val plan: NeonPlan,
    private val feel: (Long) -> NeonEnergy.Feel? = { null },
    private val leap: (Long) -> Long? = { null },
    /** Where in the beat the song is at a moment; null where it has none that's known. */
    val beat: (Long) -> NeonBeat.Pulse? = { null },
    /** How much louder the sound is from a moment on than just before it, in dB. */
    private val lift: (Long) -> Float? = { null },
    /** When the song is over; null while that isn't known. */
    private val over: () -> Long? = { null },
) {
    private val kept = arrayOfNulls<NeonMood>((plan.shots.maxOfOrNull { it.line } ?: -1) + 1)

    fun of(shot: NeonShot): NeonMood {
        kept[shot.line]?.let { return it }
        val now = feel(shot.sentence.startMs)
        return NeonMood.of(shot.chorus, now).also { if (now != null) kept[shot.line] = it }
    }

    fun look(shot: NeonShot): NeonLook = of(shot).look(shot.turn)

    /** When [shot] is off the screen: with its whole sentence, where its look shows that. */
    fun goneAt(shot: NeonShot): Long = if (look(shot).scene.sentence) shot.sentence.toMs else shot.toMs

    /** The look [shot] would come up with if it came now: what to make ready for. */
    fun likely(shot: NeonShot, ms: Long): NeonLook =
        (kept[shot.line] ?: NeonMood.of(shot.chorus, feel(shot.sentence.startMs) ?: feel(ms))).look(shot.turn)

    /** The shot that sets the light at [ms]: it takes over as it's sung, not as it comes up unlit. */
    fun lighting(ms: Long): NeonShot? {
        val at = plan.indexAt(ms)
        val shot = plan.shots.getOrNull(at) ?: return null
        return if (ms >= shot.startMs - TAKEOVER_MS) shot else plan.shots.getOrNull(at - 1)
    }

    fun at(ms: Long): NeonMood = at(lighting(ms), ms)

    private fun at(shot: NeonShot?, ms: Long) =
        if (shot != null && ms < goneAt(shot)) of(shot) else NeonMood.of(plan.choruses.any { ms in it }, feel(ms))

    fun lookAt(ms: Long): NeonLook {
        val shot = lighting(ms)
        return at(shot, ms).look((shot ?: plan.shots.firstOrNull())?.turn ?: 0)
    }

    private val shouts = java.util.IdentityHashMap<NeonWord, Float>()
    private var lastShout = Long.MIN_VALUE / 2

    /** How hard [word], being sung at [ms], is called out: 0 for no more than the rest. Settled as it starts, and never for every word. */
    fun shout(word: NeonWord, ms: Long): Float {
        shouts[word]?.let { return it }
        if (ms < word.startMs) return 0f
        val up = lift(word.startMs)
        if (up == null && ms < word.startMs + 150) return 0f
        val called = word.text.endsWith('!')
        val force = when {
            abs(word.startMs - lastShout) < SHOUT_APART_MS -> 0f
            up != null && up >= SHOUT_DB -> ((up - SHOUT_DB) / 5f + 0.5f).coerceAtMost(1f)
            called -> 0.5f
            else -> 0f
        }
        if (force > 0f) lastShout = word.startMs
        shouts[word] = force
        return force
    }

    /** A stretch with no singing: which one it is in the song, and when it starts and ends. */
    class Gap(val index: Int, val fromMs: Long, val toMs: Long, /** Nothing is sung after it. */ val last: Boolean = false)

    private val gaps = buildList {
        var end = 0L
        for (s in plan.shots) {
            if (s.fromMs - end >= GAP_MS) add(Gap(size, if (end > 0) end + GAP_WAIT_MS else end, s.fromMs))
            end = maxOf(end, s.sentence.toMs)
        }
        if (plan.shots.isNotEmpty()) add(Gap(size, end + GAP_WAIT_MS, Long.MAX_VALUE, last = true))
    }

    fun gap(ms: Long): Gap? {
        val g = gaps.firstOrNull { ms >= it.fromMs && ms < it.toMs } ?: return null
        if (!g.last) return g
        // After the last words only where the song goes on for long enough.
        val end = over() ?: return null
        return if (ms < end && end - g.fromMs >= GAP_MS - GAP_WAIT_MS) Gap(g.index, g.fromMs, end, last = true) else null
    }

    /** The song breaking open: how long ago, in ms, and how hard; [burst] is what the picture does: a big one only where it came out of a hush. */
    class Break(val agoMs: Long, val force: Float, val burst: NeonBurst)

    /** What each of the song's breaks looks like, by when it was. They take turns, so no two in a row are alike. */
    private val bursts = java.util.TreeMap<Long, NeonBurst>()
    private fun burstAt(ms: Long, big: Boolean): NeonBurst {
        bursts.subMap(ms - 1_500, ms + 1_500).values.firstOrNull { it.big == big }?.let { return it }
        val kinds = NeonBurst.entries.filter { it.big == big }
        // Which one a song begins with is its own.
        val own = plan.shots.firstOrNull()?.rows?.first()?.words?.first()?.text.hashCode().mod(kinds.size)
        return kinds[(own + bursts.values.count { it.big == big }) % kinds.size].also { bursts[ms] = it }
    }

    /** The last break before [ms], while it still shows: the sound leaping up out of a hush, or else the chorus coming in. */
    fun breaking(ms: Long): Break? {
        leap(ms)?.takeIf { it <= BREAK_MS }?.let { return Break(it, 1f, burstAt(ms - it, big = true)) }
        if (at(ms) != NeonMood.CHORUS) return null
        var before = ms
        while (at(before).strong) {
            before -= STEP_MS
            if (ms - before > BREAK_MS || before < 0) return null
        }
        var after = before + STEP_MS
        while (after - before > 1) {
            val mid = (before + after) / 2
            if (at(mid).strong) after = mid else before = mid
        }
        // The chorus that a leap brought in has had its moment.
        if (leap(after)?.let { it < ONE_BREAK_MS } == true) return null
        // Going from one hard stretch to the next is no event.
        if (at(before) == NeonMood.DRIVE) return null
        // Any other chorus comes in with something small.
        return Break(ms - after, 0.25f, burstAt(after, big = false))
    }

    companion object {
        private const val TAKEOVER_MS = 60L
        private const val STEP_MS = 100L
        /** A rest shorter than this is only a breath. */
        private const val GAP_MS = 6_000L
        /** How long after the words are gone it comes. */
        private const val GAP_WAIT_MS = 1_200L
        private const val SHOUT_DB = 6.5f
        private const val SHOUT_APART_MS = 5_000L
        const val BREAK_MS = 1_700L
        private const val ONE_BREAK_MS = 4_000L
    }
}

/**
 * How loud a song is through its length, learnt as it's heard, and from that where it drops away
 * and where it goes hard. Both are against the song itself: a quiet song has its loud moments too.
 * The sound is measured a little ahead of what's heard, so a change is known about as it comes.
 */
internal class NeonEnergy {
    enum class Feel { QUIET, USUAL, LOUD }

    /** Its beat, learnt and kept along with it. */
    val beats = NeonBeat()

    private var levels = FloatArray(1_024) { Float.NaN }
    private var feels = arrayOfNulls<Feel>(1_024)
    /** The bins where the sound leapt from a hush to full. */
    private val leaps = java.util.TreeSet<Int>()
    private var now = Feel.USUAL
    private var since = 0
    private var last = NOWHERE

    /** Takes in what [power] has of the sound around [ms]: the mean square between two times, null where nothing was measured. */
    @Synchronized
    fun hear(ms: Long, power: (Long, Long) -> Float?) {
        val first = (ms / BIN_MS).toInt().coerceAtLeast(0)
        for (i in (first - BEHIND).coerceAtLeast(0)..first + AHEAD) {
            if (i < levels.size && !levels[i].isNaN()) continue
            // Whole only once the sound has run on into the next.
            if (power((i + 1) * BIN_MS, (i + 2) * BIN_MS) == null) continue
            val p = power(i * BIN_MS, (i + 1) * BIN_MS) ?: continue
            put(i, 10f * log10(p + 1e-9f))
        }
    }

    /** One more [BIN_MS] of the song, at [db]. */
    @Synchronized
    internal fun put(i: Int, db: Float) {
        if (i >= levels.size) {
            val was = levels.size
            levels = levels.copyOf(maxOf(i + 1, was * 2)).also { it.fill(Float.NaN, was, it.size) }
            feels = feels.copyOf(levels.size)
        }
        levels[i] = db
        // After a jump, what came before says nothing about this.
        if (i - last !in 1..MISSED_BINS) { now = Feel.USUAL; since = i - LEAST_BINS }
        last = i
        feels[i] = step(i, usual())
    }

    /** Goes over what's known of the song again, now with all of it to measure against; for hearing it once more. */
    @Synchronized
    fun settle() {
        val usual = usual() ?: return
        last = NOWHERE
        leaps.clear()
        for (i in levels.indices) {
            if (levels[i].isNaN()) continue
            if (i - last !in 1..MISSED_BINS) { now = Feel.USUAL; since = i - LEAST_BINS }
            last = i
            feels[i] = step(i, usual)
        }
    }

    /** The song's usual loudness: the middle of what's been heard, silence left out. Null until there's enough. */
    private fun usual(): Float? {
        val known = levels.filter { !it.isNaN() && it > SILENT_DB }
        return if (known.size < ENOUGH_BINS) null else known.sorted()[known.size / 2]
    }

    private fun mean(from: Int, to: Int): Float? {
        var sum = 0.0
        var n = 0
        for (i in from.coerceAtLeast(0)..to) if (!levels[i].isNaN()) { sum += Math.pow(10.0, levels[i] / 10.0); n++ }
        return if (n == 0) null else (10 * log10(sum / n)).toFloat()
    }

    private fun step(i: Int, usual: Float?): Feel {
        usual ?: return now
        // Out of a hush all at once: that's the moment itself, and isn't waited out.
        val full = mean(i - 1, i)
        val hush = mean(i - LEAP_BINS, i - 3)
        // A held breath in a loud song isn't a hush: it has to have been quiet for a good while.
        val lately = mean(i - LEAP_LONG_BINS, i - 3)
        if (now != Feel.LOUD && full != null && hush != null && full - hush >= LEAP_DB && lately != null && full - lately >= LEAP_LONG_DB && full > usual - LEAP_UNDER_DB && leaps.floor(i).let { it == null || it == i || i - it > LEAP_APART_BINS }) {
            leaps += (i - 2..i).maxBy { j -> if (j > 0 && !levels[j].isNaN() && !levels[j - 1].isNaN()) levels[j] - levels[j - 1] else -1f }
            now = Feel.LOUD
            since = i
            return now
        }
        val short = mean(i - SHORT_BINS + 1, i) ?: return now
        val next = when (now) {
            Feel.QUIET -> if (short > usual - QUIET_OUT_DB) Feel.USUAL else Feel.QUIET
            Feel.LOUD -> if (short < usual + LOUD_OUT_DB) Feel.USUAL else Feel.LOUD
            Feel.USUAL -> if (short > usual + LOUD_IN_DB) Feel.LOUD else if (short < usual - QUIET_IN_DB) Feel.QUIET else Feel.USUAL
        }
        if (next != now && i - since >= LEAST_BINS) { now = next; since = i }
        return now
    }

    /** How the song is at [ms] of its own clock: the newest that's known from just after it to a little before. */
    @Synchronized
    fun feelAt(ms: Long): Feel? {
        val to = (ms + LOOK_AHEAD_MS).coerceAtLeast(0) / BIN_MS
        val from = (ms - LOOK_BACK_MS).coerceAtLeast(0) / BIN_MS
        for (i in to downTo from) feels.getOrNull(i.toInt())?.let { return it }
        return null
    }

    /** How long before [ms] the sound last leapt up; null when it hasn't. */
    @Synchronized
    fun sinceLeap(ms: Long): Long? = if (ms < 0) null else leaps.floor((ms / BIN_MS).toInt())?.let { ms - it * BIN_MS }

    companion object {
        /** A leap: this much louder than the last few seconds, and not far under the song's usual. */
        private const val LEAP_DB = 8f
        private const val LEAP_UNDER_DB = 2f
        private const val LEAP_BINS = 14
        private const val LEAP_LONG_BINS = 34
        private const val LEAP_LONG_DB = 6.5f
        private const val LEAP_APART_BINS = 100
        const val BIN_MS = 250L
        private const val NOWHERE = -100
        private const val BEHIND = 2
        private const val AHEAD = 12
        private const val SHORT_BINS = 8
        /** A mood lasts at least this long: 5 s. */
        private const val LEAST_BINS = 20
        private const val ENOUGH_BINS = 40
        /** So much may go unmeasured (a busy phone) without it being taken for a jump. */
        private const val MISSED_BINS = 4
        private const val SILENT_DB = -50f
        private const val QUIET_IN_DB = 5f
        private const val QUIET_OUT_DB = 3f
        private const val LOUD_IN_DB = 3.5f
        private const val LOUD_OUT_DB = 1f
        private const val LOOK_AHEAD_MS = 500L
        private const val LOOK_BACK_MS = 1_000L

        private const val KEPT_SONGS = 8
        private val songs = object : LinkedHashMap<String, NeonEnergy>(8, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, NeonEnergy>?) = size > KEPT_SONGS
        }

        /** What's known of [videoId] so far, kept for when it's played again. */
        fun of(videoId: String): NeonEnergy = synchronized(songs) { songs.getOrPut(videoId) { NeonEnergy() } }.also { it.settle() }
    }
}

/** What the picture does as the song breaks out of a hush, or comes into its chorus. */
internal enum class NeonBurst(val big: Boolean = true, /** Drawn behind the words, not over them. */ val behind: Boolean = false) {
    /** A way through stars, faster and faster, that stops. */
    WARP(behind = true),
    /** The words come down from right before the eye. */
    SLAM,

    // Small ones, barely there, for a chorus that came without a hush before it.

    /** A soft light passes once over the picture. */
    SWEEP(big = false),
    /** A little gold dust comes loose and drifts down. */
    DUST(big = false),
}

package com.opentune.ui.player.neon

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.PorterDuffXfermode
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import java.text.BreakIterator
import java.text.Normalizer
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * Draws [NeonPlan]'s shots as neon signs: the words stand unlit and each comes on as it's sung.
 * How is their [NeonScene]'s own affair, from a sign behind wet glass to a printed poster, one
 * giving way to the next. A frame
 * depends on nothing but the time and how hard the bass is hitting, so a paused song, a seek
 * and a saved video all draw the same picture.
 *
 * What's costly is made ahead by [prepare], off the main thread, as one-channel pictures that are
 * tinted and brightened as they're drawn: each word's glow, blurred once, its letters and their
 * edges, and the glass. Letters this big are shapes to the system, and with everything swaying it
 * would work each of them out anew for every frame. A frame that comes before they're ready
 * is drawn without them (the letters as text) rather than waiting.
 */
internal class NeonPainter(
    val width: Int,
    val height: Int,
    private val mainFace: Typeface,
    /** Nothing flickers, sways or runs down the glass: words fade on and off. */
    private val calm: Boolean = false,
    /** The drops on the glass; off where drawing a full screen twice is too much to ask. */
    private val glass: Boolean = true,
    /** Less of everything that repeats, and no light gathered in the drops: see [NeonPace]. */
    private val thrifty: Boolean = false,
) {
    private val w = width.toFloat()
    private val h = height.toFloat()
    private val side = width > height
    private val middle = h * 0.47f
    private val small = min(w, h)

    private class Glyph(val text: String, val x: Float, val y: Float, val angle: Float)

    private class Sign(
        val word: NeonWord,
        val row: NeonRow.Kind,
        val face: Face,
        val size: Float,
        val glyphs: List<Glyph>,
        /** Where its glow reaches. */
        val box: RectF,
        /** How much wider than they are its letters are drawn. */
        val stretch: Float = 1f,
    ) {
        /** Where its letters begin and end. */
        val left = box.left + size * GLOW_REACH
        val right = box.right - size * GLOW_REACH
        /** It's the word that stands alone with the screen alight. */
        var flips = false
        @Volatile var glow: Bitmap? = null
        /** Its letters as a picture. */
        @Volatile var letters: Bitmap? = null
        val edgeBox = RectF(box).apply { inset(size * (GLOW_REACH - EDGE_REACH), size * (GLOW_REACH - EDGE_REACH)) }
    }

    private class Laid(
        val signs: List<Sign>,
        /** The letters' own bounds. */
        val bounds: RectF,
    ) {
        /** The newest shot it was made ready for. */
        @Volatile var used = 0
    }

    /** Each sentence's words on end, outlined, for [NeonScene.WALL]; by its line. */
    private val strips = ConcurrentHashMap<Int, Bitmap>()

    /** How the frame stands: its mood's shake and swell on top of each shot's own. */
    private class Air(val beat: Float, val burst: Float, val pulse: NeonBeat.Pulse? = null)

    /** By shot and scene: the same words are set differently in each. */
    private val laid = ConcurrentHashMap<Pair<Int, NeonScene>, Laid>()

    /** What a row is set in: the app's own face, the phone's where that has no letters for it, the narrow one, the app's as thin tubes, or a typewriter's. */
    private enum class Face { MAIN, SYSTEM, NARROW, THIN, TYPED }

    // Drawn with on the main thread only; [prepare] makes its own.
    private val texts = Face.entries.associateWith { textPaint(it) }
    private val edgePaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val glowPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val addGlow = Paint(Paint.FILTER_BITMAP_FLAG).apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.ADD) }
    private val addLayer = Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.ADD) }
    private val keepWhereDrops = Paint(Paint.FILTER_BITMAP_FLAG).apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN) }
    private val glintPaint = Paint(Paint.FILTER_BITMAP_FLAG).apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.ADD) }
    private var glintColor = 0
    private val lightArea = RectF()
    private val dropPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val ambient = Paint()
    private var ambientColor = 0
    private val vignette = Paint().apply {
        shader = RadialGradient(w / 2f, middle, max(w, h) * 0.68f, intArrayOf(0, 0, Color.argb(205, 0, 0, 0)), floatArrayOf(0f, small * 0.35f / (max(w, h) * 0.68f), 1f), Shader.TileMode.CLAMP)
    }
    private val whole = RectF(0f, 0f, w, h)
    private val arc = RectF()
    private val track = Path()

    /** The drops standing on the glass: the dark of their bodies, and the glints light makes on them. */
    private class Glass(val bodies: Bitmap, val glints: Bitmap)
    @Volatile private var drops: Glass? = null

    private class Runner(val x: Float, val start: Float, val speed: Float, val radius: Float, val sway: Float)
    private val dropUnit = sqrt(w * h) / 560f
    private val runners = Random(11).let { r ->
        List(7) { Runner(r.nextFloat(), r.nextFloat(), 0.035f + r.nextFloat() * 0.05f, (2.4f + r.nextFloat() * 2.6f) * dropUnit, r.nextFloat() * 9f) }
    }

    private fun textPaint(face: Face) = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        textAlign = Paint.Align.CENTER
        when (face) {
            Face.MAIN -> { typeface = mainFace; fontVariationSettings = "'wght' 800" }
            Face.THIN -> { typeface = mainFace; fontVariationSettings = "'wght' 260" }
            Face.TYPED -> typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            Face.SYSTEM -> typeface = Typeface.DEFAULT_BOLD
            Face.NARROW -> { typeface = NARROW; textScaleX = NARROW_SCALE }
        }
    }

    private fun faceFor(row: NeonRow, scene: NeonScene, other: Boolean = false): Face {
        val latin = row.words.all { w -> w.text.all { it.code < 0x180 || it in "’…" } }
        return when {
            scene == NeonScene.WATER -> if (latin) Face.THIN else Face.SYSTEM
            scene == NeonScene.TYPED -> Face.TYPED
            // Another voice, another hand: the second singer's words are thin and wide.
            other && latin && !scene.flat -> Face.THIN
            scene == NeonScene.SMOKE -> if (latin) Face.NARROW else Face.SYSTEM
            row.kind == NeonRow.Kind.SECOND && !scene.flat -> Face.NARROW
            else -> if (latin) Face.MAIN else Face.SYSTEM
        }
    }

    // ---- Made ahead, off the main thread ---------------------------------------------------

    /** Makes the glass, once. */
    fun prepareGlass() {
        if (!glass || drops != null) return
        val bw = max(1, width / GLASS_SHRINK)
        val bh = max(1, height / GLASS_SHRINK)
        val bodies = Bitmap.createBitmap(bw, bh, Bitmap.Config.ALPHA_8)
        // Full colour, though it's only a mask: a one-channel picture is drawn as coverage, which
        // DST_IN leaves the layer alone outside of instead of clearing it.
        val glints = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
        val dark = Canvas(bodies)
        val bright = Canvas(glints)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        val r = Random(7)
        val unit = dropUnit / GLASS_SHRINK
        repeat(360) {
            val z = r.nextFloat()
            val radius = (0.7f + z.pow(7) * 7.5f + z * 1.5f) * unit
            val x = r.nextFloat() * bw
            val y = r.nextFloat() * bh
            val tall = 1f + r.nextFloat() * 0.5f
            body(dark, p, x, y, radius, tall)
            p.color = Color.WHITE
            glint(bright, p, x, y, radius, tall, 0.5f + r.nextFloat() * 0.5f)
        }
        drops = Glass(bodies, glints)
    }

    /** Lays [shot] (or all its sentence) out as [look] has it and makes its glow; drops what's been passed by. */
    fun prepare(shot: NeonShot, look: NeonLook = NeonLook.SIGN) {
        val scene = look.scene
        val it = laidOut(unit(shot, look), scene)
        it.used = shot.index
        for (s in it.signs) {
            if (s.glow == null && look.glow > 0f) s.glow = glowOf(s)
            if (s.letters == null) s.letters = pictureOf(s)
        }
        if (scene == NeonScene.WALL) strips.getOrPut(shot.line) { stripOf(shot.sentence) }
        strips.keys.removeAll { l -> abs(l - shot.line) > 1 }
        laid.values.removeAll { l -> abs(l.used - shot.index) > KEPT_SHOTS }
    }

    private fun glowOf(s: Sign): Bitmap {
        // Small: it's a blur, and it's stretched back as it's drawn.
        val scale = min(1f, GLOW_LETTER_PX / s.size)
        val b = Bitmap.createBitmap(max(1, (s.box.width() * scale).roundToInt()), max(1, (s.box.height() * scale).roundToInt()), Bitmap.Config.ALPHA_8)
        val c = Canvas(b)
        c.scale(scale, scale)
        c.translate(-s.box.left, -s.box.top)
        val p = textPaint(s.face).apply { textSize = s.size; textScaleX *= s.stretch }
        for ((reach, strength) in HALO) {
            p.maskFilter = BlurMaskFilter(s.size * reach, BlurMaskFilter.Blur.NORMAL)
            p.alpha = (255 * strength * (if (s.face == Face.THIN) 1.9f else if (s.face == Face.NARROW) 0.55f else 1f)).toInt().coerceAtMost(255)
            write(c, s, p)
        }
        return b
    }

    /** No sharper than a 1080 screen needs: the glow hides the rest, and it's a fraction of the memory. */
    private val sharp = min(1f, 1080f / small)

    private fun pictureOf(s: Sign): Bitmap {
        val scale = sharp
        val b = Bitmap.createBitmap(max(1, (s.edgeBox.width() * scale).roundToInt()), max(1, (s.edgeBox.height() * scale).roundToInt()), Bitmap.Config.ALPHA_8)
        val c = Canvas(b)
        c.scale(scale, scale)
        c.translate(-s.edgeBox.left, -s.edgeBox.top)
        val p = textPaint(s.face).apply { textSize = s.size; textScaleX *= s.stretch }
        write(c, s, p)
        return b
    }

    private fun outline(text: String, p: Paint, x: Float, y: Float): Path {
        val raw = Path()
        p.getTextPath(text, 0, text.length, x, y, raw)
        // The font builds a letter of pieces laid over each other: joined, only its outside is left.
        val whole = Path()
        return if (whole.op(raw, Path(), Path.Op.UNION)) whole else raw
    }

    /** [shot]'s words on end as outlines, one row of the wall high. */
    private fun stripOf(shot: NeonShot): Bitmap {
        var words = shot.rows.filter { it.kind != NeonRow.Kind.BACKING }.flatMap { it.words }
        // A long sentence's first words do; no texture is wider than so much.
        while (words.size > 1 && words.sumOf { it.text.length + 2 } > 44) words = words.dropLast(1)
        val text = (if (shot.rtl) words.reversed() else words).joinToString("  ", postfix = "  ") { it.text }
        val p = textPaint(faceFor(NeonRow(words, NeonRow.Kind.MAIN), NeonScene.WALL))
        val high = max(8, (h / WALL_ROWS * sharp * 0.6f).toInt())
        p.textSize = high * 1.02f
        p.textAlign = Paint.Align.LEFT
        // As a whole for scripts whose letters join; no phrase is wider than a texture may be.
        val wide = p.measureText(text).coerceIn(8f, 4_000f)
        val b = Bitmap.createBitmap(wide.roundToInt(), high, Bitmap.Config.ALPHA_8)
        Canvas(b).drawPath(outline(text, p, 0f, high * 0.87f), Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = high * 0.03f; strokeJoin = Paint.Join.ROUND })
        return b
    }

    private class Row(val row: NeonRow, val face: Face, val parts: List<Part>, val width: Float, val bends: Boolean, var size: Float)
    /** A letter, or a whole word of a script whose letters join. [x] is its middle, for letters 100 px high. */
    private class Part(val text: String, val word: Int, val x: Float)

    /** What [look] shows of [shot]: itself, or all of its sentence. */
    private fun unit(shot: NeonShot, look: NeonLook) = if (look.scene.sentence) shot.sentence else shot

    /** A whole sentence over as many rows as let it be biggest. */
    private fun laySentence(shot: NeonShot, scene: NeonScene): Laid {
        val typed = scene == NeonScene.TYPED
        val row = shot.rows.first()
        val face = faceFor(row, scene, shot.other)
        val p = textPaint(face).apply { textSize = 100f }
        val widest = w * if (side) 0.78f else 0.84f
        val room = h * if (side) 0.7f else if (typed) 0.5f else 0.62f
        val pitch = if (row.words.all { singles(it.text) }) (if (typed) 1.25f else 1.42f) else 1.6f
        val space = p.measureText("n") * if (typed) 1f else 0.62f
        val widths = row.words.map { p.measureText(it.text) }
        fun gap(i: Int) = if (row.words[i].spaced) space else 0f
        fun broken(limit: Float): List<IntRange> {
            val rows = mutableListOf<IntRange>()
            var from = 0
            var x = 0f
            for (i in widths.indices) {
                if (i > from && x + gap(i) + widths[i] > limit) { rows += from until i; from = i; x = 0f }
                x += (if (i > from) gap(i) else 0f) + widths[i]
            }
            rows += from..widths.lastIndex
            return rows
        }
        fun wide(r: IntRange) = r.sumOf { (widths[it] + if (it > r.first) gap(it) else 0f).toDouble() }.toFloat()
        val all = wide(widths.indices)
        var rows = listOf(widths.indices as IntRange)
        var size = 0f
        for (n in 1..7) {
            val tried = broken(max(widths.max(), all / n * 1.12f))
            val fits = min(widest / tried.maxOf(::wide) * 100f, room / (tried.size * pitch))
            if (fits > size * 1.02f) { size = fits; rows = tried }
        }
        size = min(size, small * if (typed) 0.13f else if (scene == NeonScene.BEAM) 0.25f else 0.2f)
        val scale = size / 100f
        val signs = mutableListOf<Sign>()
        val bounds = RectF()
        var y = middle - rows.size * pitch * size / 2f + pitch * size / 2f
        rows.forEachIndexed { n, r ->
            val long = wide(r) * scale
            // Typed lines start at the margin; the passing ones wander, so the light has somewhere to go.
            val spare = widest - long
            var x = (w - widest) / 2f + if (typed) (if (shot.rtl) spare else 0f) else spare * WANDER[(n + shot.line) % WANDER.size]
            bounds.union(x, y - size * 0.5f, x + long, y + size * 0.5f)
            for (i in if (shot.rtl) r.reversed() else r.toList()) {
                val word = row.words[i]
                val wide = widths[i] * scale
                val reach = size * GLOW_REACH
                // With the gap before it in reading order on the side it's read from.
                if (!shot.rtl && i > r.first) x += gap(i) * scale
                signs += Sign(word, NeonRow.Kind.MAIN, face, size, listOf(Glyph(word.text, x + wide / 2f, y, 0f)), RectF(x - reach, y - reach, x + wide + reach, y + reach))
                x += wide + if (shot.rtl && i > r.first) gap(i) * scale else 0f
            }
            y += pitch * size
        }
        return Laid(signs.sortedBy { it.word.startMs }, bounds)
    }

    private fun lay(shot: NeonShot, scene: NeonScene): Laid {
        if (scene.sentence) return laySentence(shot, scene)
        if (scene == NeonScene.SMOKE) shot.flip?.let { f ->
            fun of(rows: List<NeonRow>) = lay(NeonShot(shot.index, rows, shot.fromMs, shot.startMs, shot.endMs, shot.toMs, shot.chorus, shot.rtl, shot.other, shot.line), scene)
            val alone = of(listOf(NeonRow(listOf(f), NeonRow.Kind.MAIN)))
            for (s in alone.signs) s.flips = true
            val rest = shot.rows.map { r -> NeonRow(r.words.filter { it !== f }, r.kind) }.filter { it.words.isNotEmpty() }
            return if (rest.none { it.kind != NeonRow.Kind.BACKING }) alone else Laid(of(rest).signs + alone.signs, alone.bounds)
        }
        val poster = scene == NeonScene.POSTER
        val wall = scene == NeonScene.WALL
        val water = scene == NeonScene.WATER
        val widest = w * when {
            poster -> 0.9f
            wall -> if (side) 0.6f else 0.84f
            else -> if (side) 0.8f else 0.88f
        }
        val tallest = small * when {
            water -> 0.2f
            poster -> 10f
            wall -> 0.24f
            else -> if (side) 0.34f else 0.31f
        }
        // A few words on a poster have a row each.
        val (under, over) = shot.rows.partition { it.kind == NeonRow.Kind.BACKING }
        val told = over.flatMap { it.words }
        val set = if (poster && told.size <= (if (side) 1 else 3) && told.all { it.text.length > 1 }) told.map { NeonRow(listOf(it), NeonRow.Kind.MAIN) } + under else shot.rows
        val rows = set.map { row ->
            val second = row.kind == NeonRow.Kind.SECOND
            val face = faceFor(row, scene, shot.other)
            val p = textPaint(face).apply { textSize = 100f }
            val apart = if (water) 15f else if (second) 5f else 2f
            val gap = if (water) 38f else if (second) 24f else 27f
            val single = row.words.all { singles(it.text) }
            val parts = mutableListOf<Part>()
            var x = 0f
            val order = if (shot.rtl) row.words.indices.reversed() else row.words.indices
            order.forEachIndexed { n, i ->
                val word = row.words[i]
                if (n > 0 && (word.spaced || shot.rtl)) x += gap
                for (piece in if (single) letters(word.text) else listOf(word.text)) {
                    val wide = p.measureText(piece)
                    parts += Part(piece, i, x + wide / 2f)
                    x += wide + apart
                }
            }
            val width = max(1f, x - apart)
            var size = min(widest / width * 100f, tallest * if (second && !water && !scene.flat) 1.12f else 1f)
            // The second row stands inside the first.
            if (second && !scene.flat) size = min(size, widest * 0.8f / width * 100f)
            if (row.kind == NeonRow.Kind.BACKING) size = min(size * 0.34f, small * 0.09f)
            // Drawn together till they're tall: the other voice's stay wide.
            if (scene == NeonScene.SMOKE && row.kind != NeonRow.Kind.BACKING) size = min(widest / (width * (if (face == Face.THIN) 1.1f else TALL)) * 100f, small * if (face == Face.THIN) 0.2f else if (side) 0.36f else 0.4f)
            Row(row, face, parts, width, bends = scene == NeonScene.GLASS && row.kind == NeonRow.Kind.MAIN && single && parts.size > 2, size = size)
        }
        // Scripts with marks above and below the line need more room between the rows.
        fun crowned(r: Row) = r.row.words.any { w -> Normalizer.normalize(w.text, Normalizer.Form.NFD).any { Character.getType(it) == Character.NON_SPACING_MARK.toInt() } }
        fun pitch(r: Row) = r.size * (if (r.row.words.all { singles(it.text) }) 1.09f else 1.4f) * (if (water) 1.15f else if (poster) (if (crowned(r)) 1.02f else 0.77f) else 1f)
        val room = h * if (water) 0.34f else if (wall) 0.3f else if (poster) (if (side) 0.8f else 0.72f) else if (side) 0.74f else 0.5f
        val tall = rows.sumOf { pitch(it).toDouble() }.toFloat()
        if (tall > room) rows.forEach { it.size *= room / tall }

        // A poster's rows share its height evenly, each letter pulled as tall or as wide as that takes.
        val stretches = FloatArray(rows.size) { 1f }
        if (scene == NeonScene.SMOKE) rows.forEachIndexed { n, r -> if (r.row.kind != NeonRow.Kind.BACKING) stretches[n] = if (r.face == Face.THIN) 1.1f else TALL }
        if (poster) {
            val big = rows.filter { it.row.kind != NeonRow.Kind.BACKING }
            val each = h * (if (side) 0.8f else 0.66f) / big.size / 0.84f
            fun lone(r: Row) = r.parts.size == 1 && r.parts[0].text.length == 1
            for (r in big) {
                // One letter alone stays a letter, not a slab.
                if (lone(r)) { r.size = min(each, small * 0.62f); continue }
                val even = widest / r.width * 100f
                r.size = each.coerceIn(min(each, even * if (side) 0.5f else 0.7f), even * if (r.row.words.all { singles(it.text) }) 3.2f else 1f)
            }
            // Lower if that's too much for the screen, but still as wide.
            val high = rows.sumOf { pitch(it).toDouble() }.toFloat()
            rows.forEachIndexed { n, r ->
                if (high > room) r.size *= room / high
                if (r.row.kind != NeonRow.Kind.BACKING && !lone(r)) stretches[n] = min(WIDEST_LETTER, widest / r.width * 100f / r.size)
            }
        }

        val signs = mutableListOf<Sign>()
        val bounds = RectF()
        val height = rows.sumOf { pitch(it).toDouble() }.toFloat()
        var top = if (water) horizon - small * 0.05f - height else middle - height / 2f
        rows.forEachIndexed { n, r ->
            val scale = r.size / 100f * stretches[n]
            val long = r.width * scale
            // Set that tight, what stands on the letters gets its room above them.
            val y = if (poster) top + pitch(r) - r.size * 0.42f else top + pitch(r) / 2f
            top += pitch(r)
            val bow = long * 1.55f
            val center = w / 2f
            val p = textPaint(r.face).apply { textSize = r.size; textScaleX *= stretches[n] }
            bounds.union(center - long / 2f, y - r.size * 0.4f, center + long / 2f, y + r.size * 0.4f)
            r.parts.groupBy { it.word }.forEach { (i, parts) ->
                val glyphs = parts.map { part ->
                    val dx = part.x * scale - long / 2f
                    if (!r.bends) Glyph(part.text, center + dx, y, 0f)
                    else {
                        val a = dx / bow
                        Glyph(part.text, center + sin(a) * bow, y + bow * (1f - cos(a)), a)
                    }
                }
                val reach = r.size * GLOW_REACH
                val box = RectF(
                    glyphs.minOf { it.x - p.measureText(it.text) / 2f } - reach, glyphs.minOf { it.y } - reach,
                    glyphs.maxOf { it.x + p.measureText(it.text) / 2f } + reach, glyphs.maxOf { it.y } + reach,
                )
                signs += Sign(r.row.words[i], r.row.kind, r.face, r.size, glyphs, box, stretches[n])
            }
        }
        return Laid(signs, bounds)
    }

    // ---- A frame -------------------------------------------------------------------------------

    /** The moment [ms] of [plan] onto [c], lit as [moods] has it, with the lows, mids and highs hitting at [bass], [mid] and [high] (0 to 1). */
    fun draw(c: Canvas, plan: NeonPlan, ms: Long, bass: Float, moods: NeonMoods = NeonMoods(plan), mid: Float = bass * 0.7f, high: Float = bass * 0.5f) {
        val at = plan.indexAt(ms)
        val shot = plan.shots.getOrNull(at)?.takeIf { ms < moods.goneAt(it) }
        val leaving = plan.shots.getOrNull(at - 1)?.takeIf { ms < moods.goneAt(it) }
        val now = moods.lookAt(ms)
        // One swell of light as the song breaks open or into its chorus; print has no light to swell.
        val broke = if (calm || now.scene.flat) null else moods.breaking(ms)
        val burst = broke?.let { min(1f, it.agoMs / 120f) * exp(-it.agoMs / 380f) * it.force } ?: 0f
        // A cut is under way as the beat falls, not begun by it.
        val pulse = if (calm) null else moods.beat(ms + CUT_LEAD_MS)
        val air = Air(if (calm) 0f else bass.coerceIn(0f, 1f), burst, pulse)

        // The ground and the light in the air glide from one mood's to the next's.
        var red = 0; var green = 0; var blue = 0
        var thick = 0f
        shares.fill(0f)
        for (i in 0 until GLIDE_STEPS) {
            val then = max(0L, ms - i * GLIDE_MS / GLIDE_STEPS)
            val look = moods.lookAt(then)
            val color = if (moods.lighting(then)?.other == true) look.duet else look.main
            red += Color.red(color); green += Color.green(color); blue += Color.blue(color)
            thick += look.air / GLIDE_STEPS
            shares[look.scene.ordinal] += 1f / GLIDE_STEPS
        }
        val color = Color.rgb(red / GLIDE_STEPS, green / GLIDE_STEPS, blue / GLIDE_STEPS)

        c.drawColor(NIGHT)
        val slam = broke?.takeIf { it.burst == NeonBurst.SLAM }
        if (ambientColor != color) {
            ambientColor = color
            ambient.shader = RadialGradient(w / 2f, middle, max(w, h) * 0.6f, faded(color, 0.22f), faded(color, 0.03f), Shader.TileMode.CLAMP)
        }
        ambient.alpha = (255 * min(1f, thick * (0.16f + 0.1f * air.beat * now.kick + 0.3f * burst))).toInt()
        c.drawRect(whole, ambient)
        val t = if (calm) 0f else ms / 1000f
        share(NeonScene.WATER).let { if (it > 0f) water(c, t, it) }
        share(NeonScene.POSTER).let { if (it > 0f) c.drawColor(faded(POSTERS[((moods.lighting(ms)?.turn ?: 0) + bars(pulse) / 8).mod(POSTERS.size)], it)) }
        share(NeonScene.WALL).let { if (it > 0f) c.drawColor(faded(WALL_GROUND, it)) }

        share(NeonScene.SMOKE).let { if (it > 0f) smoke(c, t, it, color, air) }

        moods.gap(ms)?.let { interlude(c, it, color, ms, air, mid, high) }

        // A sentence that's still going is one picture, whichever of its shots is up.
        val goes = leaving?.takeIf { !(it.line == shot?.line && moods.look(it).scene.sentence) }
        val walled = goes?.takeIf { moods.look(it).scene == NeonScene.WALL }
        val walling = shot?.takeIf { moods.look(it).scene == NeonScene.WALL }
        if (walled != null || walling != null) wall(c, walled, walling, moods, ms, air)
        // The whole screen alight behind the one word left.
        var alight = 0f
        for (s in arrayOf(goes, shot)) if (s != null && moods.look(s).scene == NeonScene.SMOKE) alight = max(alight, flipped(s, ms))
        if (alight > 0f) c.drawColor(faded(NeonLook.SMOKE.main, alight))
        // What only accompanies the words stays behind them.
        broke?.takeIf { it.burst.behind }?.let { burst(c, it.burst, it.agoMs.toFloat(), color) }
        // Down from right before the eye, with what's left of where they were a moment ago behind them.
        if (slam != null) {
            val k = (slam.agoMs.toFloat() / SLAM_MS).coerceIn(0f, 1f)
            val near = 1f + 1.4f * (1f - k * k) + 0.05f * (if (k >= 1f) exp(-(slam.agoMs - SLAM_MS) / 90f) else 0f)
            c.save()
            c.scale(near, near, w / 2f, middle)
        }
        for (s in arrayOf(goes, shot)) {
            s ?: continue
            if (s !== walled && s !== walling) { sign(c, s, moods.look(s), ms, air, moods); continue }
            // The words roll through the band: the old out at its top, the new in from below.
            bandAt(walled, walling, moods, ms)
            val k = if (walled != null && walling != null) rolled(walling, ms) else 1f
            c.save()
            c.clipRect(band)
            if (walled != null && walling != null && !calm) c.translate(0f, band.height() * if (s === walled) -k else 1f - k)
            sign(c, s, moods.look(s), ms, air, moods)
            c.restore()
        }
        if (slam != null) {
            c.restore()
        }
        share(NeonScene.TYPED).let { if (it > 0f) { scan.alpha = (255 * it).toInt(); c.drawRect(whole, scan) } }

        if (glass) share(NeonScene.GLASS).let { if (it > 0f) glass(c, leaving, shot, moods, color, ms, air, it) }
        broke?.takeIf { !it.burst.behind }?.let { burst(c, it.burst, it.agoMs.toFloat(), color) }
        vignette.alpha = (255 * (1f - share(NeonScene.POSTER) - 0.6f * share(NeonScene.WALL) - 0.85f * alight).coerceIn(0f, 1f)).toInt()
        c.drawRect(whole, vignette)
    }

    private val shares = FloatArray(NeonScene.entries.size)
    private fun share(scene: NeonScene) = shares[scene.ordinal].coerceIn(0f, 1f)

    private fun laidOut(shot: NeonShot, scene: NeonScene) = laid.getOrPut(shot.index to scene) { lay(shot, scene).also { it.used = shot.index } }

    private fun colorOf(s: Sign, shot: NeonShot, look: NeonLook) = when {
        s.row == NeonRow.Kind.SECOND -> look.second
        shot.other -> look.duet
        else -> look.main
    }

    /** Sizes and hangs [shot] as its mood has it; the caller restores. */
    private fun pose(c: Canvas, shot: NeonShot, look: NeonLook, ms: Long, air: Air) {
        val still = look.scene == NeonScene.WATER || look.scene == NeonScene.PASSING || look.scene == NeonScene.WALL
        var near = look.size
        if (!calm && look.scene != NeonScene.WALL && look.scene != NeonScene.WATER) {
            if (shot.swingsIn != 0) {
                val left = 1f - ((ms - shot.startMs + 120) / 950f).coerceIn(0f, 1f)
                if (left > 0f) c.rotate(shot.swingsIn * 82f * left * left * left, w / 2f, middle)
            }
            if (shot.swingsOut != 0) {
                val gone = ((ms - shot.endMs + 320f) / max(1f, shot.toMs - shot.endMs + 320f)).coerceIn(0f, 1f)
                if (gone > 0f) c.rotate(shot.swingsOut * 16f * gone * gone, w / 2f, middle)
            }
        }
        // Over water it floats: its foot stays on the same line, or its light wouldn't meet it.
        val from = if (look.scene == NeonScene.WATER) horizon else middle
        if (!calm) {
            val gone = ((ms - shot.fromMs).toFloat() / max(1L, shot.toMs - shot.fromMs)).coerceIn(0f, 1f)
            near *= 1f + (if (still) 0.02f else 0.035f) * gone + 0.022f * air.beat * look.kick + 0.06f * air.burst
        }
        // Cut on the beat: each has a framing of its own, and the one of a bar hits hardest.
        air.pulse?.let { p ->
            val force = CUTS[look.scene.ordinal]
            if (force <= 0f) return@let
            val into = 1f - exp(-p.agoMs / 42f)
            val a = FRAMINGS[(p.n - 1).mod(FRAMINGS.size)]
            val b = FRAMINGS[p.n.mod(FRAMINGS.size)]
            fun at(i: Int) = (a[i] + (b[i] - a[i]) * into) * force
            near *= 1f + at(0) + (if (p.inBar == 0) 0.05f else 0.018f) * force * exp(-p.agoMs / 150f)
            c.translate(at(1) * w, at(2) * h)
            c.rotate(at(3), w / 2f, middle)
        }
        c.scale(near, near, w / 2f, from)
    }

    private fun sign(c: Canvas, of: NeonShot, look: NeonLook, ms: Long, air: Air, moods: NeonMoods) {
        val shot = unit(of, look)
        // Words on the wall come and go with their band, at full strength.
        val up = if (look.scene == NeonScene.WALL && !calm) (if (ms < shot.toMs) 1f else 0f) else shown(shot, ms)
        if (up <= 0f) return
        val it = laidOut(shot, look.scene)
        if (look.scene == NeonScene.TYPED) { typed(c, it, shot, look, ms, up); return }
        if (look.scene == NeonScene.BEAM) { beam(c, it, shot, look, ms, up, air, moods); return }
        if (look.scene == NeonScene.WATER) reflection(c, it, shot, look, ms, up, air)
        c.save()
        pose(c, shot, look, ms, air)
        val lone = if (look.scene == NeonScene.SMOKE && !calm) shot.flip?.takeIf { f -> ms >= f.startMs } else null
        for (s in it.signs) {
            if (lone != null) { if (s.flips) alone(c, s, flipped(shot, ms), ms); continue }
            val p = texts.getValue(s.face)
            p.textSize = s.size
            p.textScaleX = (if (s.face == Face.NARROW) NARROW_SCALE else 1f) * s.stretch
            val color = if (look.scene == NeonScene.WALL) WALL_GROUND else colorOf(s, shot, look)
            val soft = if (s.row == NeonRow.Kind.BACKING) 0.7f else 1f
            val picture = s.letters
            fun letters() = if (picture == null) write(c, s, p) else { edgePaint.color = p.color; c.drawBitmap(picture, null, s.edgeBox, edgePaint) }
            p.color = when (look.scene) {
                // Waiting in the dark, and gone once it's been sung.
                NeonScene.PASSING -> if (ms < s.word.startMs) faded(UNLIT, 0.16f * up) else 0
                NeonScene.POSTER -> faded(Color.BLACK, 0.2f * up)
                // Nothing's seen of a word in the smoke before it's sung.
                NeonScene.SMOKE -> 0
                NeonScene.WALL -> faded(WALL_GROUND, 0.24f * up)
                NeonScene.WATER -> faded(UNLIT, 0.3f * up * soft)
                else -> faded(UNLIT, 0.2f * up * soft)
            }
            val hold = if (ms >= s.word.startMs) holdOf(s, look.scene) else null
            if (p.color != 0) letters()
            val lit = power(s.word, shot, look, ms)
            if (lit <= 0.01f) continue
            val told = emphasize(c, s, ms, moods)
            // Sung again and again, it stands over its own echoes.
            if (!calm && picture != null) for (n in min(s.word.again, 2) downTo 1) {
                edgePaint.color = faded(color, min(1f, lit * up) * 0.2f / n)
                c.save()
                c.translate(0f, -s.size * 0.17f * n * (1f - exp(-(ms - s.word.startMs) / 90f)))
                c.drawBitmap(picture, null, s.edgeBox, edgePaint)
                c.restore()
            }
            s.glow?.let { glow ->
                // As much light as there is of the word so far.
                val full = if (hold == Hold.FILL) 0.25f + 0.75f * ((ms - s.word.startMs).toFloat() / max(1L, s.word.endMs - s.word.startMs)).coerceIn(0f, 1f) else 1f
                var left = light(look, lit, up, air) * soft * full
                while (left > 0.01f) {
                    addGlow.color = faded(color, min(1f, left))
                    c.drawBitmap(glow, null, s.box, addGlow)
                    left -= 1f
                }
            }
            p.color = faded(if (s.row == NeonRow.Kind.SECOND || look.scene.flat) color else warmed(color), min(1f, lit * up) * soft)
            if (hold != null) held(c, hold, s, p.color, color, ms, shot.rtl) else letters()
            if (told) c.restore()
        }
        c.restore()
    }

    /** Swells [s] where it's called out or sung again; true when the caller is to restore. */
    private fun emphasize(c: Canvas, s: Sign, ms: Long, moods: NeonMoods): Boolean {
        if (calm || s.row == NeonRow.Kind.BACKING) return false
        val since = (ms - s.word.startMs).toFloat()
        val shout = moods.shout(s.word, ms)
        val pop = shout * min(1f, since / 70f) * (0.05f + 0.1f * exp(-since / 220f)) + 0.02f * min(s.word.again, 3)
        if (pop < 0.005f) return false
        val x = (s.left + s.right) / 2f
        val y = s.glyphs[0].y
        // Never out of the picture.
        val most = max(1f, min(x, w - x) * 0.94f / max(1f, (s.right - s.left) / 2f))
        c.save()
        c.scale(min(most, 1f + pop), 1f + pop, x, y)
        return true
    }

    // ---- The smoke -----------------------------------------------------------------------------------

    private fun smoke(c: Canvas, t: Float, share: Float, color: Int, air: Air) {
        // Slow bodies of dim light, long and leaning, that drift across each other.
        for (k in 0 until if (thrifty) 3 else 5) {
            val a = k * 2.4f
            val x = w * (0.5f + 0.48f * sin(t * (0.11f + 0.023f * k) + a))
            val y = h * (0.5f + 0.42f * cos(t * (0.083f + 0.019f * k) + a * 1.7f))
            c.save()
            c.rotate(40f * sin(t * 0.07f + a), x, y)
            lightAt(c, x, y, small * (0.34f + 0.09f * k), small * (0.9f + 0.1f * k), color, share * (0.2f + 0.05f * sin(t * 0.4f + a) + 0.07f * air.beat))
            c.restore()
        }
    }

    /** How alight the screen is for the word [shot] comes down to. */
    private fun flipped(shot: NeonShot, ms: Long): Float {
        val f = shot.flip ?: return 0f
        if (calm || ms < f.startMs) return 0f
        val until = min(max(f.endMs, f.startMs + 520L), max(f.startMs + 200L, shot.toMs - FLIP_OUT_MS))
        return min(1f, (ms - f.startMs) / 30f) * (1f - ((ms - until).toFloat() / FLIP_OUT_MS).coerceIn(0f, 1f).let { it * (2f - it) })
    }

    /** The word left alone, in black: it lands out of streaks as long as the screen, then slowly comes nearer. */
    private fun alone(c: Canvas, s: Sign, alight: Float, ms: Long) {
        val picture = s.letters ?: return
        if (alight <= 0f) return
        val since = (ms - s.word.startMs).toFloat()
        val x = (s.left + s.right) / 2f
        val y = s.glyphs[0].y
        fun letters(strength: Float) { edgePaint.color = faded(Color.BLACK, strength); c.drawBitmap(picture, null, s.edgeBox, edgePaint) }
        val streak = exp(-since / 75f)
        if (streak > 0.03f) for (k in 1..3) {
            c.save()
            c.scale(1f, 1f + 2.6f * k * streak, x, y)
            letters(alight * 0.42f * streak)
            c.restore()
        }
        c.save()
        val near = 1f + 0.16f * (1f - exp(-since / 900f))
        c.scale(near, near, x, y)
        letters(alight)
        c.restore()
    }

    // ---- Words that are held -------------------------------------------------------------------------

    /** What a held word does, each look its own; its letters keep their shape in all of them. */
    private enum class Hold {
        /** It grows hotter for as long as it's held, and cools once it's let go. */
        HEAT,
        /** The light goes through it from its first letter to its last at the pace it's held. */
        FILL,
    }

    private fun holdOf(s: Sign, scene: NeonScene): Hold? = when {
        !s.word.held || calm || s.letters == null || s.row == NeonRow.Kind.BACKING -> null
        scene == NeonScene.PASSING || scene.flat -> Hold.FILL
        else -> Hold.HEAT
    }

    /** How long [s] has been held, 0 to 1, going back to 0 once it's let go. */
    private fun heldFor(s: Sign, ms: Long): Float {
        val long = max(1f, (s.word.endMs - s.word.startMs).toFloat())
        val q = ((ms - s.word.startMs) / long).coerceIn(0f, 1f)
        return q * exp(-max(0L, ms - s.word.endMs) / 320f)
    }

    /** Draws [s] in [ink] as [hold] has it; [color] is its light's. */
    private fun held(c: Canvas, hold: Hold, s: Sign, ink: Int, color: Int, ms: Long, rtl: Boolean) {
        val picture = s.letters ?: return
        fun letters(tint: Int) { edgePaint.color = tint; c.drawBitmap(picture, null, s.edgeBox, edgePaint) }
        when (hold) {
            Hold.HEAT -> {
                val hot = heldFor(s, ms)
                s.glow?.let { g ->
                    // The light reaches further the hotter it is.
                    val more = s.size * 0.28f * hot
                    round.set(s.box.left - more, s.box.top - more, s.box.right + more, s.box.bottom + more)
                    addGlow.color = faded(color, hot * Color.alpha(ink) / 255f * 0.65f)
                    c.drawBitmap(g, null, round, addGlow)
                }
                letters(Color.alpha(ink).let { a -> mixed(ink, Color.WHITE, 0.8f * hot).let { Color.argb(a, Color.red(it), Color.green(it), Color.blue(it)) } })
            }
            Hold.FILL -> {
                val q = ((ms - s.word.startMs).toFloat() / max(1L, s.word.endMs - s.word.startMs)).coerceIn(0f, 1f)
                if (q >= 1f) { letters(ink); return }
                // Its front is soft, some half a letter deep.
                val deep = s.size * 0.5f
                val front = -deep + (s.right - s.left + deep) * q
                fillAt.setScale(if (rtl) -deep else deep, 1f)
                fillAt.postTranslate(if (rtl) s.right - front else s.left + front, 0f)
                fillLight.setLocalMatrix(fillAt)
                fillPaint.shader = fillLight
                // As a mask over the letters: a picture of letters that's drawn larger takes a shader at its own scale.
                c.saveLayer(s.edgeBox, null)
                letters(ink)
                c.drawRect(s.edgeBox, fillPaint)
                c.restore()
            }
        }
    }

    private val fillLight = LinearGradient(0f, 0f, 1f, 0f, Color.BLACK, faded(Color.BLACK, 0.3f), Shader.TileMode.CLAMP)
    private val fillAt = Matrix()
    private val fillPaint = Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN) }
    private val round = RectF()

    /** How many bars have gone by, changing as one starts. */
    private fun bars(p: NeonBeat.Pulse?) = if (p == null) 0 else ((p.n - p.inBar + 2) / 4).toInt()

    // ---- While nobody sings --------------------------------------------------------------------------

    /** The music alone: rings off every beat, ribbons that swing with it, or a way through frames, each rest of the song its own. */
    private fun interlude(c: Canvas, gap: NeonMoods.Gap, color: Int, ms: Long, air: Air, mid: Float, high: Float) {
        val come = ((ms - gap.fromMs) / 500f).coerceIn(0f, 1f)
        val left = (gap.toMs - ms).toFloat()
        // As the singing comes back, all of it is drawn in to where the words will be.
        val gather = if (gap.last) 0f else (1f - left / 800f).coerceIn(0f, 1f).let { it * it }
        val share = come * (left / if (gap.last) 1_500f else 180f).coerceIn(0f, 1f)
        if (share <= 0f) return
        if (calm) {
            addGlow.color = faded(color, 0.3f * share)
            val r = small * 0.3f
            bulb.set(w / 2f - r, middle - r, w / 2f + r, middle + r)
            c.drawBitmap(halo, null, bulb, addGlow)
            return
        }
        // With no beat to go by it breathes on a slow one of its own.
        val p = air.pulse ?: NeonBeat.Pulse((ms % 900).toFloat(), 900f, ms / 900, ((ms / 900) % 4).toInt())
        c.save()
        (1f - 0.8f * gather).let { c.scale(it, it, w / 2f, middle) }
        when (gap.index.mod(3)) {
            0 -> rings(c, p, color, share, air.beat, high)
            1 -> ribbons(c, ms / 1000f, color, share, air.beat, mid, high)
            else -> frames(c, p, color, share, air.beat, mid)
        }
        c.restore()
    }

    private fun rings(c: Canvas, p: NeonBeat.Pulse, color: Int, share: Float, low: Float, high: Float) {
        for (back in 0 until if (thrifty) 4 else 6) {
            val age = (p.agoMs + back * p.periodMs) / p.periodMs
            val one = (p.inBar - back).mod(4) == 0
            val r = small * (0.13f + 0.95f * (1f - exp(-age / 2.6f)))
            line.strokeWidth = small * (if (one) 0.022f else 0.008f) * exp(-age / 3f) + dropUnit
            line.color = faded(if (one) warmed(color) else color, share * (if (one) 0.95f else 0.6f) * exp(-age / 2f))
            c.drawCircle(w / 2f, middle, r, line)
        }
        val heart = small * (0.16f + 0.12f * low + 0.05f * exp(-p.agoMs / 160f))
        addGlow.color = faded(color, share * (0.45f + 0.5f * low))
        bulb.set(w / 2f - heart, middle - heart, w / 2f + heart, middle + heart)
        c.drawBitmap(halo, null, bulb, addGlow)
        // The highs as rays around it.
        val rays = 48
        line.strokeWidth = 2.2f * dropUnit
        for (i in 0 until rays) {
            val a = 2 * PI.toFloat() * i / rays + p.n * 0.13f
            val long = small * (0.015f + 0.11f * high * (0.35f + 0.65f * abs(sin(i * 2.7f + p.n))))
            line.color = faded(Color.WHITE, share * (0.15f + 0.6f * high))
            val r = small * 0.15f
            c.drawLine(w / 2f + cos(a) * r, middle + sin(a) * r, w / 2f + cos(a) * (r + long), middle + sin(a) * (r + long), line)
        }
    }

    private val points = FloatArray(4 * RIBBON_STEPS)

    private fun ribbons(c: Canvas, t: Float, color: Int, share: Float, low: Float, mid: Float, high: Float) {
        val count = if (thrifty) 4 else 7
        for (k in 0 until count) {
            val part = k / (count - 1f)
            val push = when (k % 3) { 0 -> low; 1 -> mid; else -> high }
            val tall = small * (0.05f + 0.34f * push) * (1f - 0.35f * part)
            fun y(x: Float) = middle + sin(PI.toFloat() * x).pow(2) * tall *
                (sin(x * (7f + 2.3f * k) + t * (1.6f + 0.5f * k)) * 0.7f + sin(x * (15f + 3f * k) - t * (2.4f + 0.3f * k)) * 0.3f)
            for (i in 0 until RIBBON_STEPS) {
                val a = i / RIBBON_STEPS.toFloat()
                val b = (i + 1) / RIBBON_STEPS.toFloat()
                points[4 * i] = a * w; points[4 * i + 1] = y(a); points[4 * i + 2] = b * w; points[4 * i + 3] = y(b)
            }
            // A wide faint pass for its light, and the thread itself.
            line.strokeWidth = small * 0.02f
            line.color = faded(color, share * 0.1f * (0.5f + push))
            c.drawLines(points, line)
            line.strokeWidth = (1.4f + 1.8f * push) * dropUnit
            line.color = faded(if (k % 3 == 2) Color.WHITE else warmed(color), share * (0.4f + 0.55f * push))
            c.drawLines(points, line)
        }
    }

    private fun frames(c: Canvas, p: NeonBeat.Pulse, color: Int, share: Float, low: Float, mid: Float) {
        val count = if (thrifty) 7 else 11
        // A step nearer on every beat, quick and then easing.
        val step = 1f - exp(-3.2f * p.agoMs / p.periodMs)
        for (i in 0 until count) {
            val near = (i + step) / count
            val half = small * 0.035f * exp(near * 3.9f)
            val n = p.n - i
            c.save()
            c.rotate((n.mod(24L)) * 7.5f + near * 24f, w / 2f, middle)
            line.strokeWidth = (1f + 7f * near * near) * dropUnit * (1f + 0.6f * low)
            line.color = faded(if (n.mod(4L) == 0L) Color.WHITE else color, share * sin(PI.toFloat() * min(1f, near * 1.05f)) * (0.55f + 0.45f * mid))
            c.drawRect(w / 2f - half, middle - half, w / 2f + half, middle + half, line)
            c.restore()
        }
    }

    // ---- Over water --------------------------------------------------------------------------------

    private val horizon = h * if (side) 0.62f else 0.55f
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }

    /** Three numbers from 0 to 1 that place a star, a glint on the water or a streak. */
    private class Spot(val a: Float, val b: Float, val c: Float)
    private fun spots(seed: Int, count: Int) = Random(seed).let { r -> List(count) { Spot(r.nextFloat(), r.nextFloat(), r.nextFloat()) } }
    private val stars = spots(3, if (thrifty) 35 else 70)
    private val glints = spots(5, if (thrifty) 14 else 26)
    private val sea = Paint().apply { shader = LinearGradient(0f, horizon, 0f, h, intArrayOf(Color.argb(70, 70, 96, 190), Color.argb(26, 34, 48, 120), 0), floatArrayOf(0f, 0.35f, 1f), Shader.TileMode.CLAMP) }

    private fun water(c: Canvas, t: Float, share: Float) {
        for (s in stars) {
            val y = s.b * s.b * horizon * 0.94f
            dot.color = faded(STAR, share * (0.2f + 0.45f * s.c) * (0.75f + 0.25f * sin(t * (0.5f + s.c) + s.a * 40f)))
            c.drawCircle(s.a * w, y, (0.7f + 1.3f * s.c * s.c) * dropUnit, dot)
        }
        sea.alpha = (255 * share).toInt()
        c.drawRect(0f, horizon, w, h, sea)
        line.strokeWidth = 1.2f * dropUnit
        for (g in glints) {
            val down = g.b * g.b
            val x = ((g.a + t * 0.012f * (0.4f + g.c)) % 1f) * w
            val long = w * (0.03f + 0.09f * g.c) * (0.5f + down)
            line.color = faded(STAR, share * 0.16f * (1f - down * 0.6f) * (0.55f + 0.45f * sin(t * 0.9f + g.c * 30f)))
            val y = horizon + 3f * dropUnit + down * (h - horizon) * 0.8f
            c.drawLine(x - long / 2f, y, x + long / 2f, y, line)
        }
    }

    /** The sign upside down in the water, cut into strips the ripples push aside. */
    private fun reflection(c: Canvas, it: Laid, shot: NeonShot, look: NeonLook, ms: Long, up: Float, air: Air) {
        val t = if (calm) 0f else ms / 1000f
        val strips = if (thrifty) STRIPS / 2 else STRIPS
        val strip = h * 0.34f / strips
        for (k in 0 until strips) {
            val y = horizon + k * strip
            val clear = 0.5f * (1f - k / strips.toFloat())
            c.save()
            c.clipRect(0f, y, w, y + strip)
            c.translate(sin(t * 1.5f + k * 13.6f / strips) * dropUnit * (1f + k * 6.4f / strips), 0f)
            c.scale(1f, -1f, 0f, horizon)
            pose(c, shot, look, ms, air)
            for (s in it.signs) {
                val lit = power(s.word, shot, look, ms)
                if (lit <= 0.01f) continue
                val color = colorOf(s, shot, look)
                s.glow?.let { g -> addGlow.color = faded(color, min(1f, light(look, lit, up, air)) * clear); c.drawBitmap(g, null, s.box, addGlow) }
                s.letters?.let { e -> edgePaint.color = faded(color, min(1f, lit * up) * clear); c.drawBitmap(e, null, s.edgeBox, edgePaint) }
            }
            c.restore()
        }
    }

    private val far = sqrt(w * w + h * h)
    /** A point of light and its halo, small: it's stretched to size and tinted. */
    private val halo: Bitmap = Bitmap.createBitmap(48, 48, Bitmap.Config.ALPHA_8).also { b ->
        Canvas(b).drawCircle(24f, 24f, 24f, Paint().apply { shader = RadialGradient(24f, 24f, 24f, intArrayOf(Color.BLACK, Color.BLACK, Color.argb(140, 0, 0, 0), Color.argb(40, 0, 0, 0), 0), floatArrayOf(0f, 0.18f, 0.27f, 0.5f, 1f), Shader.TileMode.CLAMP) })
    }

    private val bulb = RectF()

    // ---- Breaking open -----------------------------------------------------------------------------

    private val seeds = spots(23, if (thrifty) 60 else 120)
    private val shape = Path()
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)

    /** [NeonBurst]s that lie over the picture; [NeonBurst.SLAM] is in how the picture stands. */
    private fun burst(c: Canvas, kind: NeonBurst, t: Float, color: Int) {
        when (kind) {
            NeonBurst.WARP -> warp(c, t, color)
            NeonBurst.SLAM -> Unit
            NeonBurst.SWEEP -> sweep(c, t, color)
            NeonBurst.DUST -> dust(c, t)
        }
    }

    /** 0 to 1 over [long] from [from], fast at first and easing in to its end. */
    private fun eased(t: Float, from: Float, long: Float) = ((t - from) / long).coerceIn(0f, 1f).let { 1f - (1f - it) * (1f - it) * (1f - it) }

    private fun warp(c: Canvas, t: Float, color: Int) {
        val fade = min(1f, t / 60f) * exp(-max(0f, t - 620f) / 150f)
        if (fade < 0.01f) return
        // Fast, and braking as it ends.
        val gone = 1.9f * eased(t, 0f, 1_050f)
        val speed = (1f - (t / 1_050f).coerceIn(0f, 1f)).let { it * it }
        for (s in seeds) {
            val deep = 1f - (s.b + gone).mod(1f)
            val r = far * 0.045f / (deep + 0.07f)
            val long = r * (0.06f + 0.95f * speed)
            val a = 2f * PI.toFloat() * s.a
            line.strokeWidth = (1f + 3.5f * (1f - deep)) * dropUnit
            line.color = faded(if (s.c > 0.5f) Color.WHITE else warmed(color), fade * min(1f, (1f - deep) * 1.6f))
            c.drawLine(w / 2f + cos(a) * r, middle + sin(a) * r, w / 2f + cos(a) * (r + long), middle + sin(a) * (r + long), line)
        }
    }

    private fun sweep(c: Canvas, t: Float, color: Int) {
        val k = t / 900f
        if (k >= 1f) return
        val x = -w * 0.3f + w * 1.6f * k
        c.save()
        c.rotate(14f, w / 2f, middle)
        lightAt(c, x, middle, w * 0.2f, h * 0.75f, mixed(color, Color.WHITE, 0.5f), 0.2f * sin(PI.toFloat() * k))
        c.restore()
    }

    private fun dust(c: Canvas, t: Float) {
        val k = t / NeonMoods.BREAK_MS
        if (k >= 1f) return
        for (i in 0 until if (thrifty) 14 else 22) {
            val s = seeds[i]
            val x = w * (0.08f + 0.84f * s.a) + small * 0.03f * sin(t * 0.002f + s.b * 9f)
            val y = middle + small * (s.b - 0.5f) * 1.1f - small * 0.1f * eased(t, 0f, 300f) + small * 0.24f * k * k * (0.6f + s.c)
            val r = small * (0.006f + 0.011f * s.c)
            addGlow.color = faded(Color.rgb(255, 214, 140), min(1f, t / 120f) * (1f - k) * (0.28f + 0.28f * abs(sin(t * 0.005f + s.c * 12f))))
            bulb.set(x - r, y - r, x + r, y + r)
            c.drawBitmap(halo, null, bulb, addGlow)
        }
    }

    // ---- The beam ------------------------------------------------------------------------------------

    /** Light with no edge and no core, small: it's stretched to size and tinted. */
    private val soft: Bitmap = Bitmap.createBitmap(96, 96, Bitmap.Config.ALPHA_8).also { b ->
        val stops = FloatArray(9) { it / 8f }
        val shades = IntArray(9) { Color.argb((255 * (exp(-4.5f * stops[it] * stops[it]) - exp(-4.5f)) / (1 - exp(-4.5f))).toInt().coerceIn(0, 255), 0, 0, 0) }
        Canvas(b).drawCircle(48f, 48f, 48f, Paint(Paint.DITHER_FLAG).apply { shader = RadialGradient(48f, 48f, 48f, shades, stops, Shader.TileMode.CLAMP) })
    }

    private fun lightAt(c: Canvas, x: Float, y: Float, wide: Float, tall: Float, color: Int, strength: Float) {
        addGlow.color = faded(color, strength)
        bulb.set(x - wide, y - tall, x + wide, y + tall)
        c.drawBitmap(soft, null, bulb, addGlow)
    }

    private fun beam(c: Canvas, it: Laid, shot: NeonShot, look: NeonLook, ms: Long, up: Float, air: Air, moods: NeonMoods) {
        val signs = it.signs
        if (signs.isEmpty()) return
        val color = if (shot.other) look.duet else look.main
        fun midX(i: Int) = (signs[i].left + signs[i].right) / 2f
        fun midY(i: Int) = signs[i].glyphs[0].y
        // The light rests on the word being sung and is on the next as that begins.
        val at = signs.indexOfLast { s -> s.word.startMs <= ms }
        val to = min(at + 1, signs.lastIndex)
        val fromX = if (at < 0) midX(0) - (if (shot.rtl) -w else w) * 0.5f else midX(at)
        val fromY = if (at < 0) midY(0) else midY(at)
        val arrives = signs[to].word.startMs
        val leaves = if (at < 0) shot.fromMs else max(signs[at].word.startMs + 60, min(signs[at].word.endMs, arrives - 170))
        val k = if (to == at) 0f else ((ms - leaves).toFloat() / max(1L, arrives - leaves)).coerceIn(0f, 1f).let { v -> v * v * (3f - 2f * v) }
        val x = fromX + (midX(to) - fromX) * k
        val y = fromY + (midY(to) - fromY) * k
        // As the last word is sung the whole sentence comes up with it.
        val last = signs.last().word
        val all = if (signs.size < 2) 0f else ((ms - last.startMs - 90) / 260f).coerceIn(0f, 1f)
        val beat = 1f + 0.3f * air.beat + 0.4f * air.burst

        c.save()
        pose(c, shot, look, ms, air)
        val reach = small * (0.62f + 0.5f * all)
        lightAt(c, x + (w / 2f - x) * all * 0.7f, y + (middle - y) * all * 0.7f, reach * 1.15f, reach, color, up * (0.34f + 0.2f * all) * beat)
        for (s in signs) {
            val word = s.word
            val since = (ms - word.startMs).toFloat()
            val cx = (s.left + s.right) / 2f
            val cy = s.glyphs[0].y
            val picture = s.letters
            fun letters(tint: Int) {
                if (picture != null) { edgePaint.color = tint; c.drawBitmap(picture, null, s.edgeBox, edgePaint) }
                else texts.getValue(s.face).let { p -> p.textSize = s.size; p.textScaleX = s.stretch; p.color = tint; write(c, s, p) }
            }
            if (since < 0f) {
                // Still dark, but for what the light shows of it as it comes by.
                val near = exp(-((cx - x).pow(2) + ((cy - y) * 1.3f).pow(2)) / (small * 0.34f).pow(2))
                letters(faded(color, up * (0.1f + 0.34f * near)))
                continue
            }
            // White hot while it's sung, then glowing on in the light's own colour.
            val sung = if (ms <= word.endMs) 1f else exp(-(ms - word.endMs) / 240f)
            val hot = max(sung, all)
            val come = min(1f, since / 45f)
            val told = emphasize(c, s, ms, moods)
            s.glow?.let { g ->
                addGlow.color = faded(color, min(1f, up * come * (0.2f + 0.8f * hot) * look.glow * beat))
                c.drawBitmap(g, null, s.box, addGlow)
            }
            faded(mixed(color, Color.WHITE, 0.25f + 0.75f * hot), up * come * (0.5f + 0.5f * hot)).let { ink -> holdOf(s, look.scene).let { h -> if (h != null) held(c, h, s, ink, color, ms, shot.rtl) else letters(ink) } }
            if (told) c.restore()
            // A streak of it across the picture as the word is struck.
            val struck = if (calm) 0f else come * exp(-since / 190f)
            if (struck > 0.02f) lightAt(c, cx, cy, w * (0.35f + 0.5f * struck), s.size * 0.16f, mixed(color, Color.WHITE, 0.45f), up * struck * 0.85f)
        }
        c.restore()
    }

    // ---- The wall ------------------------------------------------------------------------------------

    private val band = RectF()

    /**
     * The words in rows over the whole screen, every other one the other way, and the band the
     * words are printed on. Both stand while the words change: only a new sentence gives the rows
     * new words, and the band moves to the next words' size instead of closing and opening.
     */
    private fun wall(c: Canvas, leaving: NeonShot?, shot: NeonShot?, moods: NeonMoods, ms: Long, air: Air) {
        val t = if (calm) 0f else ms / 1000f
        val on = (shot ?: leaving)!!
        val turned = if (leaving != null && shot != null) rolled(shot, ms) else 1f
        fun rows(of: NeonShot, up: Float) {
            val strip = strips[of.line] ?: return
            if (up <= 0f) return
            val look = moods.look(of)
            val color = if (of.other) look.duet else look.main
            val high = h / WALL_ROWS
            val wide = strip.width * high / strip.height
            for (n in 0 until WALL_ROWS) {
                edgePaint.color = faded(color, up * (if (n % 2 == 0) 0.34f else 0.2f) * (1f + 0.7f * air.beat))
                val along = (t * small * (0.05f + 0.012f * (n % 3)) * (if (n % 2 == 0) 1f else -1f) + n * wide * 0.37f).mod(wide)
                var x = -along
                while (x < w) {
                    band.set(x, n * high, x + wide, (n + 1) * high)
                    c.drawBitmap(strip, null, band, edgePaint)
                    x += wide
                }
            }
        }
        if (leaving != null && shot != null && leaving.line != shot.line) {
            // Row by row from the top, so no two are ever over each other.
            val edge = h * turned
            c.save(); c.clipRect(0f, edge, w, h); rows(leaving, 1f); c.restore()
            c.save(); c.clipRect(0f, 0f, w, edge); rows(shot, 1f); c.restore()
        } else rows(on, if (leaving != null && shot != null) 1f else shown(on, ms))
        bandAt(leaving, shot, moods, ms)
        val look = moods.look(on)
        dot.color = if (on.other) look.duet else look.main
        c.drawRect(band, dot)
    }

    /** How far the words of [shot] have rolled into the place of those before. */
    private fun rolled(shot: NeonShot, ms: Long) = ((ms - shot.fromMs) / ROLL_MS).coerceIn(0f, 1f).let { it * it * (3f - 2f * it) }

    /** Sets [band] to where the wall's band is: between the two's when one gives way to the other, opening or closing when there's one. */
    private fun bandAt(leaving: NeonShot?, shot: NeonShot?, moods: NeonMoods, ms: Long) {
        fun of(s: NeonShot) = laidOut(s, moods.look(s).scene).bounds
        val pad = small * 0.06f
        if (leaving != null && shot != null) {
            val a = of(leaving); val b = of(shot); val k = rolled(shot, ms)
            band.set(0f, a.top + (b.top - a.top) * k - pad, w, a.bottom + (b.bottom - a.bottom) * k + pad)
        } else {
            val on = (shot ?: leaving)!!
            val b = of(on)
            val half = (b.height() / 2f + pad) * shown(on, ms)
            band.set(0f, b.centerY() - half, w, b.centerY() + half)
        }
    }

    // ---- The terminal ----------------------------------------------------------------------------------

    private val scan = Paint().apply {
        val step = max(3, (dropUnit * 2.6f).roundToInt())
        val lines = Bitmap.createBitmap(1, step, Bitmap.Config.ARGB_8888)
        for (y in 0 until step) lines.setPixel(0, y, if (y < step / 2) Color.argb(120, 0, 0, 0) else 0)
        shader = BitmapShader(lines, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
    }

    /** The sentence as far as it's been sung, letter by letter, with the cursor where it's got to. */
    private fun typed(c: Canvas, it: Laid, shot: NeonShot, look: NeonLook, ms: Long, up: Float) {
        val color = if (shot.other) look.duet else look.main
        var atX = 0f
        var atY = 0f
        var size = 0f
        for (s in it.signs) {
            val word = s.word
            if (size == 0f) { atX = if (shot.rtl) s.right else s.left; atY = s.glyphs[0].y; size = s.size }
            if (ms < word.startMs) break
            val count = word.text.length
            // A letter at a time, as quick as the word is sung but never slower than typing.
            val each = ((word.endMs - word.startMs) / count.toFloat()).coerceIn(12f, 70f)
            val done = min(1f, ((ms - word.startMs) / each + 1f).toInt() / count.toFloat())
            val wide = (s.right - s.left) * done
            c.save()
            if (done < 1f) { if (shot.rtl) c.clipRect(s.right - wide, 0f, w, h) else c.clipRect(0f, 0f, s.left + wide, h) }
            s.glow?.let { g -> addGlow.color = faded(color, look.glow * up); c.drawBitmap(g, null, s.box, addGlow) }
            val picture = s.letters
            if (picture != null) { edgePaint.color = faded(color, 0.95f * up); c.drawBitmap(picture, null, s.edgeBox, edgePaint) }
            else texts.getValue(s.face).let { p -> p.textSize = s.size; p.textScaleX = 1f; p.color = faded(color, up); write(c, s, p) }
            c.restore()
            atX = if (shot.rtl) s.right - wide else s.left + wide
            atY = s.glyphs[0].y
        }
        if (size == 0f) return
        // A slow blink, about once a second.
        val on = if (calm) 1f else (0.5f + 0.9f * sin(ms / 1000f * 2f * PI.toFloat())).coerceIn(0f, 1f)
        dot.color = faded(color, 0.9f * up * on)
        val wide = size * 0.5f
        val x = if (shot.rtl) atX - wide - size * 0.08f else atX + size * 0.08f
        c.drawRect(x, atY - size * 0.42f, x + wide, atY + size * 0.42f, dot)
    }

    private fun write(c: Canvas, s: Sign, p: Paint) {
        // The middle of a capital on the row's line.
        val down = s.size * 0.36f
        for (g in s.glyphs) {
            if (g.angle == 0f) { c.drawText(g.text, g.x, g.y + down, p); continue }
            c.save()
            c.translate(g.x, g.y)
            c.rotate(g.angle * (180f / PI.toFloat()))
            c.drawText(g.text, 0f, down, p)
            c.restore()
        }
    }

    private fun light(look: NeonLook, lit: Float, up: Float, air: Air) = lit * up * 1.1f * look.glow * (1f + 0.55f * air.beat + 0.5f * air.burst)

    private fun shown(shot: NeonShot, ms: Long): Float =
        ((ms - shot.fromMs) / 140f).coerceIn(0f, 1f) * ((shot.toMs - ms) / 160f).coerceIn(0f, 1f)

    /** How lit [word] is at [ms]: nothing before it's sung, a dip and a flare as it comes on, a slow fade after. */
    private fun power(word: NeonWord, shot: NeonShot, look: NeonLook, ms: Long): Float {
        val since = (ms - word.startMs).toFloat()
        if (since < 0f) return 0f
        if (look.scene == NeonScene.PASSING) {
            // Up quickly, held for as long as it's sung (and long enough to be read), then out.
            val until = max(word.endMs, word.startMs + 260L)
            return min(1f, since / 50f) * (1f + 0.25f * exp(-since / 140f)) * if (ms > until) exp(-(ms - until) / 170f) else 1f
        }
        if (look.scene.flat) return min(1f, since / 45f)
        if (look.scene == NeonScene.SMOKE) return min(1f, since / 130f) * (1f + 0.3f * exp(-since / 200f)) * if (ms > shot.endMs) exp(-(ms - shot.endMs) / 180f) else 1f
        val soft = look.scene == NeonScene.WATER
        var v = if (calm || soft) (since / if (soft) 160f else 110f).coerceAtMost(1f) else {
            val step = (since / 34f).toInt()
            (if (word.flickers && step < STUTTER.size) STUTTER[step] else 1f) * (1f + 0.45f * exp(-since / 120f))
        }
        if (ms > word.endMs) v *= 0.72f + 0.28f * exp(-(ms - word.endMs) / 250f)
        if (ms > shot.endMs) v *= exp(-(ms - shot.endMs) / 200f)
        return v
    }

    // ---- The glass -------------------------------------------------------------------------------

    private fun glass(c: Canvas, leaving: NeonShot?, shot: NeonShot?, moods: NeonMoods, color: Int, ms: Long, air: Air, share: Float) {
        val made = drops ?: return
        dropPaint.style = Paint.Style.FILL
        dropPaint.color = Color.argb((230 * share).toInt(), 0, 0, 0)
        c.drawBitmap(made.bodies, null, whole, dropPaint)
        // What the drops catch of the light in the air.
        if (glintColor != color) {
            glintColor = color
            glintPaint.colorFilter = PorterDuffColorFilter(color, PorterDuff.Mode.SRC_IN)
        }
        glintPaint.alpha = (255 * 0.14f * share).toInt()
        c.drawBitmap(made.glints, null, whole, glintPaint)
        // The words' own light: drawn apart, kept only where a drop has a glint to catch it, and added on
        // top. Only around the words, as it costs the same area drawn twice more.
        lightArea.setEmpty()
        for (s in arrayOf(leaving, shot)) if (s != null) for (sign in laidOut(unit(s, moods.look(s)), moods.look(s).scene).signs) lightArea.union(sign.box)
        lightArea.inset(-small * 0.08f, -small * 0.08f)
        val layer = if (thrifty || !lightArea.intersect(whole)) -1 else {
            addLayer.alpha = (255 * share).toInt()
            c.saveLayer(lightArea, addLayer)
        }
        var brightest = 0f
        for (s in arrayOf(leaving, shot)) {
            s ?: continue
            val look = moods.look(s)
            if (look.scene != NeonScene.GLASS) continue
            val up = shown(s, ms)
            c.save()
            pose(c, s, look, ms, air)
            for (sign in laidOut(s, look.scene).signs) {
                val lit = power(sign.word, s, look, ms)
                if (lit <= 0.01f || up <= 0f) continue
                brightest = max(brightest, lit * up)
                if (layer == -1) continue
                val glow = sign.glow ?: continue
                glowPaint.color = faded(colorOf(sign, s, look), min(1f, light(look, lit, up, air) * 1.5f))
                c.drawBitmap(glow, null, sign.box, glowPaint)
            }
            c.restore()
        }
        if (layer != -1) {
            c.drawBitmap(made.glints, null, whole, keepWhereDrops)
            c.restoreToCount(layer)
        }
        for (r in runners) runner(c, r, color, ms, brightest, share)
    }

    /** A drop on its way down, now quicker, now slower, with its wet track behind it. */
    private fun runner(c: Canvas, r: Runner, color: Int, ms: Long, lit: Float, share: Float) {
        val t = if (calm) 0f else ms / 1000f
        val along = (r.start + r.speed * (t + 0.72f * sin(t * 0.9f + r.sway))) % 1.15f
        val y = (if (along < 0) along + 1.15f else along) * h * 1.05f - h * 0.02f
        fun x(y: Float) = r.x * w + sin(y / dropUnit * 0.03f + r.sway) * 3f * dropUnit
        val close = exp(-((y - middle) / (small * 0.4f)).pow(2))
        val glow = share * (0.12f + 0.88f * close * min(1f, lit))
        dropPaint.style = Paint.Style.STROKE
        dropPaint.strokeCap = Paint.Cap.ROUND
        dropPaint.strokeWidth = r.radius * 0.5f
        dropPaint.color = faded(color, 0.3f * glow)
        track.rewind()
        track.moveTo(x(y), y)
        for (i in 1..8) (y - i * h * 0.014f).let { track.lineTo(x(it), it) }
        c.drawPath(track, dropPaint)
        if (share > 0.5f) body(c, dropPaint, x(y), y, r.radius, 1.45f)
        dropPaint.color = warmed(color)
        glint(c, dropPaint, x(y), y, r.radius, 1.45f, glow)
    }

    private fun body(c: Canvas, p: Paint, x: Float, y: Float, radius: Float, tall: Float) {
        p.style = Paint.Style.FILL
        arc.set(x - radius, y - radius * tall, x + radius, y + radius * tall)
        p.color = Color.argb(70, 0, 0, 0)
        c.drawOval(arc, p)
        arc.inset(radius * 0.14f, radius * 0.14f * tall)
        p.color = Color.argb(130, 0, 0, 0)
        c.drawOval(arc, p)
    }

    /** The light a drop catches, in [p]'s colour: along its foot, and a point near its top. */
    private fun glint(c: Canvas, p: Paint, x: Float, y: Float, radius: Float, tall: Float, strength: Float) {
        p.style = Paint.Style.STROKE
        p.strokeCap = Paint.Cap.ROUND
        p.strokeWidth = max(0.5f, radius * 0.24f)
        p.alpha = (255 * 0.85f * strength).toInt()
        arc.set(x - radius * 0.72f, y - radius * 0.72f * tall, x + radius * 0.72f, y + radius * 0.72f * tall)
        c.drawArc(arc, 30f, 115f, false, p)
        p.style = Paint.Style.FILL
        p.alpha = (255 * strength).toInt()
        c.drawCircle(x - radius * 0.28f, y - radius * 0.36f * tall, max(0.4f, radius * 0.17f), p)
    }

    companion object {
        private val NIGHT = Color.rgb(4, 2, 2)
        private val UNLIT = Color.rgb(141, 128, 128)
        private val STAR = Color.rgb(200, 214, 255)
        private const val STRIPS = 16
        /** No letter is pulled wider than this. */
        private const val WIDEST_LETTER = 2.1f
        private const val RIBBON_STEPS = 56
        /** A cut begins this long before its beat, to be there on it. */
        private const val CUT_LEAD_MS = 45L
        /** How much each scene is cut to the beat, in the scenes' order: the still ones aren't. */
        private val CUTS = FloatArray(NeonScene.entries.size) {
            when (NeonScene.entries[it]) {
                NeonScene.POSTER -> 0.45f
                NeonScene.GLASS, NeonScene.WALL, NeonScene.BEAM -> 0.15f
                NeonScene.PASSING, NeonScene.SMOKE, NeonScene.WATER, NeonScene.TYPED -> 0f
            }
        }
        /** The framings the beats go round: nearer by, across, down, and turned by so many degrees. */
        private val FRAMINGS = arrayOf(
            floatArrayOf(0f, 0f, 0f, 0f), floatArrayOf(0.045f, 0.012f, -0.012f, 1.1f),
            floatArrayOf(-0.03f, -0.01f, 0.016f, -0.8f), floatArrayOf(0.06f, 0f, 0.008f, -1.5f),
            floatArrayOf(-0.015f, 0.014f, 0.01f, 0.9f), floatArrayOf(0.05f, -0.014f, -0.01f, -0.5f),
            floatArrayOf(-0.04f, 0f, -0.014f, 1.4f),
        )
        private const val WALL_ROWS = 11
        private const val SLAM_MS = 170L
        /** How narrow the letters in the smoke are. */
        private const val TALL = 0.6f
        private const val FLIP_OUT_MS = 300L
        /** How long the words on the wall take to give way to the next. */
        private const val ROLL_MS = 120f
        private val WALL_GROUND = Color.rgb(10, 16, 8)
        /** The posters' colours, alike in brightness so one giving way to the next is no flash. */
        private val POSTERS = intArrayOf(Color.rgb(196, 38, 26), Color.rgb(42, 62, 204), Color.rgb(10, 112, 104), Color.rgb(128, 34, 176))
        /** How far along the spare room each row of a passing sentence starts. */
        private val WANDER = floatArrayOf(0f, 0.8f, 0.3f, 1f, 0.5f)
        private const val GLASS_SHRINK = 2
        private const val GLOW_LETTER_PX = 90f
        private const val KEPT_SHOTS = 1
        /** How long the light in the air takes from one mood to the next. */
        private const val GLIDE_MS = 700L
        private const val GLIDE_STEPS = 10
        /** How thick a tube of an outlined letter is, in letter heights. */
        private const val TUBE = 0.032f
        /** How far a word's glow and its edges may reach past its letters' middles, in letter heights. */
        private const val GLOW_REACH = 1.6f
        private const val EDGE_REACH = 0.95f
        /** The glow's layers: how far each reaches, in letter heights, and how strong it is. */
        private val HALO = listOf(0.8f to 0.55f, 0.4f to 0.5f, 0.16f to 0.5f, 0.05f to 0.5f)
        /** A tube catching: one step every 34 ms. At full light from the first, or it seems to come late; and one dip only, for eyes that flicker troubles. */
        private val STUTTER = floatArrayOf(1f, 1f, 0.45f, 0.8f)
        /** The narrow capitals of the second row. */
        private val NARROW: Typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD)
        private const val NARROW_SCALE = 0.84f

        private fun faded(color: Int, alpha: Float) = Color.argb((255 * alpha.coerceIn(0f, 1f)).toInt(), Color.red(color), Color.green(color), Color.blue(color))

        private fun mixed(a: Int, b: Int, k: Float) = Color.rgb(
            (Color.red(a) + (Color.red(b) - Color.red(a)) * k).toInt(), (Color.green(a) + (Color.green(b) - Color.green(a)) * k).toInt(), (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * k).toInt(),
        )

        /** [color] as the lit tube itself shows it, a little hotter than its glow. */
        private fun warmed(color: Int): Int {
            fun up(v: Int) = v + ((255 - v) * 0.14f).toInt()
            return Color.rgb(up(Color.red(color)), up(Color.green(color)), up(Color.blue(color)))
        }

        /** Whether [text]'s letters can be set one by one; those of Arabic, Hindi or Thai join or stack. */
        private fun singles(text: String): Boolean {
            var i = 0
            while (i < text.length) {
                val cp = text.codePointAt(i)
                when (Character.UnicodeScript.of(cp)) {
                    Character.UnicodeScript.LATIN, Character.UnicodeScript.CYRILLIC, Character.UnicodeScript.GREEK,
                    Character.UnicodeScript.HAN, Character.UnicodeScript.HIRAGANA, Character.UnicodeScript.KATAKANA, Character.UnicodeScript.HANGUL,
                    Character.UnicodeScript.COMMON, Character.UnicodeScript.INHERITED -> Unit
                    else -> return false
                }
                i += Character.charCount(cp)
            }
            return true
        }

        private fun letters(text: String): List<String> {
            val it = BreakIterator.getCharacterInstance(Locale.ROOT).apply { setText(text) }
            val out = mutableListOf<String>()
            var from = it.first()
            var to = it.next()
            while (to != BreakIterator.DONE) {
                out += text.substring(from, to)
                from = to
                to = it.next()
            }
            return out
        }
    }
}

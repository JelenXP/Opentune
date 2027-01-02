package com.opentune.ui.player.neon

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.res.ResourcesCompat
import androidx.core.view.WindowInsetsCompat
import com.opentune.R
import com.opentune.data.lyrics.Lyrics
import com.opentune.data.settings.PerformanceProfile
import com.opentune.playback.AudioLevels
import com.opentune.ui.LyricsState
import com.opentune.ui.components.GlassPerformance
import com.opentune.ui.components.Haptics
import com.opentune.ui.components.rememberHaptics
import com.opentune.ui.home.rememberPowerSaveMode
import com.opentune.ui.player.ControlIcon
import com.opentune.ui.player.ControlTap
import com.opentune.ui.player.LINE_LEAD_MS
import com.opentune.ui.player.PlayPauseGlyph
import com.opentune.ui.player.PlayerActions
import com.opentune.ui.player.PlayerUiState
import com.opentune.ui.player.ScreenHolds
import com.opentune.ui.player.SeekBar
import com.opentune.ui.player.SystemBarHider
import com.opentune.ui.player.rememberLyricsClock
import com.opentune.ui.theme.AppIcons
import com.opentune.ui.theme.Text
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.withContext

/** Whether these lyrics can be shown in neon: they have to be timed, and have something sung. */
internal fun neonSuits(lyrics: Lyrics?): Boolean =
    lyrics is Lyrics.Synced && lyrics.lines.any { l -> l.text.any(Char::isLetterOrDigit) }

private const val CONTROLS_MS = 3_000L
private const val HEAR_EVERY_MS = 120L

/**
 * The song's lyrics as neon signs over the whole screen, lit word by word as they're sung,
 * with the glow breathing with the bass and the whole look changing with the song: its quiet
 * moments, its chorus and where it goes hard (see [NeonPlan], [NeonMoods] and [NeonPainter]). A tap shows the
 * controls; back, the close button or a swipe down leaves. It stays up from song to song, and
 * leaves by itself at one without timed lyrics.
 */
@Composable
internal fun NeonLyrics(
    state: PlayerUiState,
    position: () -> Long,
    buffered: () -> Long,
    /** What the song's lyrics are shifted by; see [com.opentune.data.lyrics.lyricsOffset]. */
    offsetMs: Long,
    playing: () -> Boolean,
    seeks: () -> Long,
    actions: PlayerActions,
    onExit: () -> Unit,
) {
    val exit by rememberUpdatedState(onExit)
    BackHandler { exit() }
    SystemBarHider(true, WindowInsetsCompat.Type.systemBars())
    val view = LocalView.current
    SideEffect { ScreenHolds.set(view, "neon lyrics", state.ui.keepScreenOnLyrics && (state.isPlaying || state.isBuffering)) }
    DisposableEffect(Unit) { onDispose { ScreenHolds.set(view, "neon lyrics", false) } }
    DisposableEffect(Unit) {
        AudioLevels.hold()
        AudioLevels.followingBeat = true
        onDispose { AudioLevels.followingBeat = false; AudioLevels.release() }
    }

    val lyrics = (state.lyrics as? LyricsState.Found)?.lyrics
    val shownLyrics = state.lyrics !is LyricsState.Loading
    val suits = remember(lyrics) { neonSuits(lyrics) }
    LaunchedEffect(shownLyrics, suits) { if (shownLyrics && !suits) exit() }

    // Ahead of the singing by as much as a line of the ordinary lyrics is, so a word is there as it starts.
    val offset by rememberUpdatedState(offsetMs + LINE_LEAD_MS)
    val clock = rememberLyricsClock({ position() + offset }, playing, seeks, state.song.videoId)
    val empty = remember { NeonPlan(emptyList()) }
    val plan by produceState(empty, lyrics) {
        value = empty
        if (lyrics is Lyrics.Synced) value = withContext(Dispatchers.Default) { NeonPlan.of(lyrics) }
    }

    // How loud the song is, learnt while it's watched: what tells its quiet moments from its hard ones.
    val energy = remember(state.song.videoId) { NeonEnergy.of(state.song.videoId) }
    LaunchedEffect(energy, state.isPlaying) {
        while (state.isPlaying) {
            val at = clock() - offset
            withContext(Dispatchers.Default) {
                energy.hear(at, AudioLevels::power)
                energy.beats.hear(at, AudioLevels::hops)
            }
            delay(HEAR_EVERY_MS)
        }
    }
    val lasts by rememberUpdatedState(state.durationMs)
    val moods = remember(plan, energy) {
        NeonMoods(plan, { energy.feelAt(it - offset) }, { energy.sinceLeap(it - offset) }, { energy.beats.at(it - offset) }, { liftAt(it - offset) }, { lasts.takeIf { it > 0 }?.plus(offset) })
    }

    val context = LocalContext.current
    val face = remember { ResourcesCompat.getFont(context, R.font.outfit_variable) ?: android.graphics.Typeface.DEFAULT_BOLD }
    var size by remember { mutableStateOf(IntSize.Zero) }
    val calm = state.ui.reduceAnimation
    val glass = !state.ui.liteMode
    val saving = rememberPowerSaveMode()
    // A simpler picture, half as often, on a phone that can't or shouldn't do more.
    val thrifty = saving || state.ui.liteMode || GlassPerformance.lite || NeonPace.fellBehind ||
        state.ui.performanceProfile == PerformanceProfile.BATTERY_SAVER
    NeonPace.Watch(on = !thrifty && state.isPlaying)
    // A painter keeps its shots by number, so each song's plan has one of its own.
    val painter = remember(size, calm, glass, thrifty, plan) {
        if (size.width > 0 && size.height > 0) NeonPainter(size.width, size.height, face, calm, glass, thrifty) else null
    }
    // Rises as something made off the main thread is ready, so a paused picture takes it in.
    val made = remember { mutableIntStateOf(0) }
    LaunchedEffect(painter) {
        painter ?: return@LaunchedEffect
        withContext(Dispatchers.Default) { painter.prepareGlass() }
        made.intValue++
    }
    LaunchedEffect(painter, moods) {
        painter ?: return@LaunchedEffect
        // The one up now, then the next, so each comes up with its glow made; again when the music turns
        // and the next will be set another way than it was made ready for.
        snapshotFlow {
            val now = clock()
            // The moods' own plan: the newest one may be a song ahead of them for a frame.
            val at = moods.plan.indexAt(now)
            listOf(at, at + 1).mapNotNull { i -> moods.plan.shots.getOrNull(i)?.let { it to moods.likely(it, now) } }
        }.collectLatest { next ->
            for ((shot, look) in next) {
                withContext(Dispatchers.Default) { painter.prepare(shot, look) }
                made.intValue++
            }
        }
    }

    val animate = !state.ui.reduceAnimation && !state.ui.liteMode
    var controls by remember { mutableStateOf(true) }
    var touchedAt by remember { mutableLongStateOf(0L) }
    var scrubbing by remember { mutableStateOf(false) }
    LaunchedEffect(controls, touchedAt, state.isPlaying, scrubbing) {
        if (!controls || !state.isPlaying || scrubbing) return@LaunchedEffect
        delay(CONTROLS_MS)
        controls = false
    }

    Box(
        Modifier.fillMaxSize().background(Color.Black).testTag("neon-lyrics")
            .onSizeChanged { size = it }
            .pointerInput(Unit) { detectTapGestures { controls = !controls; touchedAt = System.nanoTime() } }
            .pointerInput(Unit) {
                // Every drag ends here: the player underneath would take it as its own swipe.
                var moved = Offset.Zero
                detectDragGestures(
                    onDragStart = { moved = Offset.Zero },
                    onDragEnd = { if (moved.y > 120.dp.toPx() && moved.y > kotlin.math.abs(moved.x) * 1.5f) exit() },
                ) { change, by ->
                    change.consume()
                    moved += by
                }
            },
    ) {
        // The clock moves with every frame of the screen; a new picture is only asked for when one is due.
        val due by remember(thrifty) { derivedStateOf { clock() / if (thrifty) NeonPace.THRIFTY_MS else NeonPace.FULL_MS } }
        Canvas(Modifier.fillMaxSize()) {
            made.intValue
            due
            val now = Snapshot.withoutReadObservation { clock() }
            // The levels are kept on the song's own clock, the words on the lyrics' shifted one.
            val heard = if (state.isPlaying) AudioLevels.atSmooth(now - offset) else null
            drawIntoCanvas { painter?.draw(it.nativeCanvas, moods.plan, now, heard?.low ?: 0f, moods, heard?.mid ?: 0f, heard?.high ?: 0f) }
        }
        AnimatedVisibility(
            visible = controls,
            enter = fadeIn(if (animate) tween(200) else snap()),
            exit = fadeOut(if (animate) tween(300) else snap()),
        ) {
            NeonControls(state, position, buffered, actions, onTouch = { touchedAt = System.nanoTime() }, onScrubbing = { scrubbing = it }, onExit = { exit() })
        }
    }
}

/** How much louder the song is just after [ms] than over the second and a half before, in dB; null where that wasn't measured. */
private fun liftAt(ms: Long): Float? {
    val now = AudioLevels.power(ms + 20, ms + 220) ?: return null
    val before = AudioLevels.power(ms - 1_600, ms - 100) ?: return null
    return 10f * kotlin.math.log10((now + 1e-7f) / (before + 1e-7f))
}

@Composable
private fun NeonControls(
    state: PlayerUiState,
    position: () -> Long,
    buffered: () -> Long,
    actions: PlayerActions,
    onTouch: () -> Unit,
    onScrubbing: (Boolean) -> Unit,
    onExit: () -> Unit,
) {
    val haptics = rememberHaptics()
    Column(
        Modifier.fillMaxSize()
            .drawBehind {
                drawRect(Brush.verticalGradient(0f to Color.Black.copy(alpha = 0.7f), 0.25f to Color.Transparent, 0.7f to Color.Transparent, 1f to Color.Black.copy(alpha = 0.8f)))
            }
            .safeDrawingPadding()
            .padding(horizontal = 24.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(state.song.title, color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (state.song.artist.isNotBlank()) {
                    Text(state.song.artist, color = Color.White.copy(alpha = 0.75f), fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            ControlIcon(ImageVector.vectorResource(AppIcons.Close), "Close", onExit)
        }
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            Row(horizontalArrangement = Arrangement.spacedBy(28.dp), verticalAlignment = Alignment.CenterVertically) {
                ControlIcon(ImageVector.vectorResource(AppIcons.SkipPrevious), "Previous", { onTouch(); haptics.pattern(Haptics.Pattern.PREVIOUS); actions.previous() })
                ControlTap(if (state.isPlaying) "Pause" else "Play", {
                    onTouch()
                    haptics.pattern(if (state.isPlaying) Haptics.Pattern.PAUSE else Haptics.Pattern.PLAY)
                    actions.togglePlay()
                }, size = 68) {
                    PlayPauseGlyph(state.isPlaying, Color.White, !state.ui.reduceAnimation, Modifier.size(44.dp))
                }
                ControlIcon(ImageVector.vectorResource(AppIcons.SkipNext), "Next", { onTouch(); haptics.pattern(Haptics.Pattern.NEXT); actions.next() })
            }
            SeekBar(position, buffered, state.durationMs, onSeek = { onTouch(); actions.seekTo(it) }, playing = state.isPlaying, onScrubbing = onScrubbing)
        }
    }
}

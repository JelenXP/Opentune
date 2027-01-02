package com.opentune.ui.player.neon

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.platform.LocalView
import com.opentune.ui.components.GlassPerformance

/**
 * How much the neon lyrics ask of the phone. They redraw the whole screen for as long as a song
 * plays, so they never draw more than 60 pictures a second, whatever the screen can show; and a
 * phone that can't keep up, or is saving its battery, gets half of that and a simpler picture.
 */
internal object NeonPace {
    /** A picture lasts at least this long. A little under a frame of 60 and of 30, so neither skips one it could have had. */
    const val FULL_MS = 15L
    const val THRIFTY_MS = 31L

    /** This phone fell behind on the full picture; until the app is started again. */
    var fellBehind by mutableStateOf(false)
        private set

    /** Frames looked at together, the share of them late that makes a slow run, and slow runs in a row before it's believed. */
    private const val SAMPLE = 90
    private const val SLOW_SHARE = 0.25f
    private const val RUNS = 3

    /** Watches whether frames come when they're due, while [on]. */
    @Composable
    fun Watch(on: Boolean) {
        val view = LocalView.current
        LaunchedEffect(on) {
            if (!on) return@LaunchedEffect
            val late = Lateness(view.display?.refreshRate ?: 60f)
            while (!fellBehind) withFrameNanos { if (late.frame(it)) fellBehind = true }
        }
    }

    internal class Lateness(hz: Float) {
        // Every picture is due within a frame of 60, so a quicker screen isn't held to more.
        private val due = 1_000_000_000L / hz.coerceIn(30f, 60f) * 1.5f
        private val window = GlassPerformance.FrameWindow(SAMPLE, SLOW_SHARE)
        private var last = 0L
        private var slow = 0

        /** A frame at [ns]; true once the phone has clearly fallen behind. */
        fun frame(ns: Long): Boolean {
            val gap = ns - last
            val first = last == 0L
            last = ns
            // A long gap is the app having been away, not a slow frame.
            if (first || gap > 1_000_000_000L) return false
            val verdict = window.add(gap > due) ?: return false
            slow = if (verdict) slow + 1 else 0
            return slow >= RUNS
        }
    }
}

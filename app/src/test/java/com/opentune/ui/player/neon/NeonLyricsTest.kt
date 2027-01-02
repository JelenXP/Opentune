package com.opentune.ui.player.neon

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.media3.common.Player
import androidx.test.core.app.ApplicationProvider
import com.opentune.data.library.LibraryStore
import com.opentune.data.lyrics.LyricLine
import com.opentune.data.lyrics.Lyrics
import com.opentune.data.model.Song
import com.opentune.data.settings.AppSettings
import com.opentune.data.settings.InterfaceSettings
import com.opentune.data.settings.SoundSettings
import com.opentune.data.settings.ThemeSettings
import com.opentune.ui.LyricsState
import com.opentune.ui.player.PlayerActions
import com.opentune.ui.player.PlayerLayout
import com.opentune.ui.player.PlayerUiState
import com.opentune.ui.theme.OpenTuneTheme
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The neon lyrics in the player: how they're opened and how they're left. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi", application = android.app.Application::class)
class NeonLyricsTest {
    @get:Rule val compose = createAndroidComposeRule<androidx.activity.ComponentActivity>()

    @Before fun setUp() {
        val context = ApplicationProvider.getApplicationContext<android.app.Application>()
        AppSettings.init(context)
        LibraryStore.init(context)
    }

    private val timed = LyricsState.Found(Lyrics.Synced(List(5) { LyricLine(it * 20_000L, it * 20_000L + 19_000, "Line number $it", emptyList(), false) }, "test"))
    private val plain = LyricsState.Found(Lyrics.Plain("Just words", "test"))
    private var lyrics by mutableStateOf<LyricsState>(timed)
    private var collapsed = 0

    private val song = Song("x", "Paper Lanterns", "The Examples", null, "3:00")

    /** Paused, so the controls stay up and nothing asks for frames. */
    private fun state(lyrics: LyricsState) = PlayerUiState(
        song = song, isPlaying = false, isSounding = false, isBuffering = false, hasNext = true, shuffle = false, repeatMode = Player.REPEAT_MODE_OFF,
        durationMs = 180_000, lyrics = lyrics, queue = listOf(song), currentIndex = 0, upNext = emptyList(),
        sound = SoundSettings(), theme = ThemeSettings(), ui = InterfaceSettings(reduceAnimation = true),
    )

    private fun show() {
        compose.setContent {
            OpenTuneTheme(ThemeSettings()) { PlayerLayout(state(lyrics), position = { 29_000 }, buffered = { 60_000 }, actions = PlayerActions({}, {}, {}, {}, {}, {}, {}, {}, { collapsed++ }), initialLyrics = true) }
        }
        compose.waitForIdle()
    }

    private fun open() {
        compose.onNodeWithContentDescription("Neon lyrics").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("neon-lyrics").assertIsDisplayed()
    }

    private fun gone() {
        compose.waitForIdle()
        compose.onAllNodesWithTag("neon-lyrics").assertCountEquals(0)
    }

    @Test fun theCloseButtonGoesBackToTheLyrics() {
        show(); open()
        compose.onNodeWithContentDescription("Close").performClick()
        gone()
    }

    @Test fun backGoesBackToTheLyrics() {
        show(); open()
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        gone()
        compose.onNodeWithContentDescription("Neon lyrics").assertIsDisplayed()
    }

    @Test fun aSwipeDownLeavesItAndNotThePlayer() {
        show(); open()
        compose.onNodeWithTag("neon-lyrics").performTouchInput { swipeDown(startY = height * 0.3f, endY = height * 0.7f) }
        gone()
        assertEquals(0, collapsed)
    }

    @Test fun itStaysWhileTheNextSongsLyricsLoadAndLeavesWhenThereAreNone() {
        show(); open()
        lyrics = LyricsState.Loading
        compose.waitForIdle()
        compose.onNodeWithTag("neon-lyrics").assertIsDisplayed()
        lyrics = LyricsState.NotFound
        gone()
    }

    @Test fun lyricsWithoutTimesHaveNoButton() {
        lyrics = plain
        show()
        compose.onAllNodesWithContentDescription("Neon lyrics").assertCountEquals(0)
    }
}

package com.opentune.data.lyrics

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.WorkManager
import com.opentune.data.download.DownloadEntry
import com.opentune.data.download.DownloadState
import com.opentune.data.download.Downloads
import com.opentune.data.library.SongRef
import com.opentune.data.model.Song
import com.opentune.data.settings.AppSettings
import com.opentune.data.settings.LyricsSource
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A downloaded song keeps its own copy of its lyrics, and still listens to the source picked for it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class DownloadedLyricsTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val length = 180_000L

    /** What each source says: lyrics, nothing (absent), or a failure when it's in [down]. */
    private val said = ConcurrentHashMap<LyricsSource, Lyrics>()
    private val down = ConcurrentHashMap.newKeySet<LyricsSource>()

    @Before fun setup() {
        runCatching { WorkManager.initialize(context, Configuration.Builder().build()) }
        Downloads.init(context)
        LyricsRepository.answers = { source, _ -> if (source in down) Result.failure(IOException("down")) else Result.success(said[source]) }
    }

    @After fun tearDown() { LyricsRepository.answers = null }

    private val words = listOf("river", "window", "candle", "mountain", "paper", "silver", "morning", "shadow", "garden", "thunder", "ribbon", "lantern", "harbour", "feather", "marble", "compass", "velvet")

    private fun lines(source: String) = Lyrics.Synced(words.mapIndexed { i, w -> line(i, w, false) }, source)

    private fun worded(source: String) = Lyrics.Synced(words.mapIndexed { i, w -> line(i, w, true) }, source)

    private fun line(i: Int, w: String, synced: Boolean): LyricLine {
        val at = (i + 1) * 10_000L
        val each = listOf("The" to 0L, w to 250L, "turns" to 900L, "again" to 1_300L, "" to 2_000L).zipWithNext { (t, from), (_, to) -> LyricWord(t, at + from, at + to) }
        return LyricLine(at, at + 2_000, "The $w turns again", each, wordSynced = synced)
    }

    private fun download(id: String) {
        Downloads.put(id) { DownloadEntry(SongRef.of(Song(id, "Paper Lanterns", "The Examples", null)), state = DownloadState.DONE) }
        runBlocking { LyricsRepository.saveOffline(id, "Paper Lanterns", "The Examples", length) }
        assertTrue(Downloads.lyricsFileFor(id)!!.exists())
    }

    /** The sources of the lyrics shown for [id], in turn. */
    private fun shown(id: String): List<String?> = runBlocking {
        withTimeout(20_000) { LyricsRepository.lyricsUpdates(id, "Paper Lanterns", "The Examples", length).toList() }.map { it?.source }
    }

    @Test fun aSourcePickedForADownloadedSongTakesTheSavedOnesPlaceAndStays() {
        val id = "saved-picked"
        said[LyricsSource.LRCLIB] = lines("LRCLIB")
        download(id)
        said[LyricsSource.KUGOU] = worded("KuGou")
        AppSettings.setLyricsSource(id, LyricsSource.KUGOU)
        assertEquals("KuGou", shown(id).last())
        // The download's own copy now: shown at once, with no source to be had.
        down += LyricsSource.entries
        assertEquals(listOf<String?>("KuGou"), shown(id))
    }

    @Test fun automaticAgainChoosesAmongEverySource() {
        val id = "saved-automatic"
        said[LyricsSource.LRCLIB] = lines("LRCLIB")
        said[LyricsSource.KUGOU] = worded("KuGou")
        AppSettings.setLyricsSource(id, LyricsSource.LRCLIB)
        download(id)
        assertEquals("LRCLIB", shown(id).last())
        AppSettings.setLyricsSource(id, null)
        assertEquals("KuGou", shown(id).last())
        assertEquals(listOf<String?>("KuGou"), shown(id))
    }

    @Test fun thePickedSourceBeingDownLeavesTheSavedLyricsAndIsAskedNextTime() {
        val id = "saved-down"
        said[LyricsSource.LRCLIB] = lines("LRCLIB")
        download(id)
        said[LyricsSource.KUGOU] = worded("KuGou")
        down += LyricsSource.KUGOU
        AppSettings.setLyricsSource(id, LyricsSource.KUGOU)
        assertEquals("LRCLIB", shown(id).last())
        down.clear()
        assertEquals("KuGou", shown(id).last())
    }

    @Test fun lyricsSavedWhileASourceWasDownGetBetterAsTheSongPlays() {
        val id = "saved-better"
        said[LyricsSource.LRCLIB] = lines("LRCLIB")
        down += LyricsSource.KUGOU
        download(id)
        // Looked up again not long ago: still due, as the copy was made without everyone's answer.
        LyricsDisk.markChecked(id)
        down.clear()
        said[LyricsSource.KUGOU] = worded("KuGou")
        assertEquals(listOf<String?>("LRCLIB", "KuGou"), shown(id))
        down += LyricsSource.entries
        assertEquals(listOf<String?>("KuGou"), shown(id))
    }
}

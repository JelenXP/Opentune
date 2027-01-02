package com.opentune.data.lyrics

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Which recording a search by name came to, as BiniLyrics answers one for a 5:28 video of this song. */
class LrcRedTest {
    private val answers = LrcRed.recordings(
        Json.parseToJsonElement(
            """[
            {"isrc":"US23A8556202","track_name":"Lose Yourself (Mixed)","artist_name":"Eminem","duration":97},
            {"isrc":"US23A9016684","track_name":"Lose Yourself (Remix) [Mixed]","artist_name":"Eminem","duration":93},
            {"isrc":"USIR10211559","track_name":"Lose Yourself","artist_name":"Eminem","duration":320},
            {"isrc":"USIR10211570","track_name":"Lose Yourself","artist_name":"Eminem","duration":321},
            {"isrc":"QTAEE2525874","track_name":"Lose Yourself","artist_name":"Happy Dasher","duration":328}
            ]""",
        ).jsonArray,
    )

    private fun pick(title: String, durationMs: Long) = LrcRed.best(answers, title, "Eminem", durationMs, withinS = 8.0)?.isrc

    @Test fun theSongIsTakenOverAPieceOfADjMixOrACoverAheadOfIt() {
        assertEquals("USIR10211570", pick("Lose Yourself", 328_000))
        assertEquals("USIR10211559", pick("Lose Yourself", 319_000))
        assertEquals("US23A8556202", pick("Lose Yourself (Mixed)", 97_000))
    }

    @Test fun nothingIsTakenOverTheWrongRecording() {
        assertNull(pick("Lose Yourself", 200_000))
        assertNull(pick("Lose Yourself (Live)", 320_000))
    }

    @Test fun withoutALengthTheFirstThatIsTheSongIsTaken() {
        assertEquals("USIR10211559", pick("Lose Yourself", 0))
    }
}

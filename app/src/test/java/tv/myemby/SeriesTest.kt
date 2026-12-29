package tv.myemby

import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class SeriesTest {
    private fun entry(id: String, season: Int) = Entry(JSONObject().put("Id", id)
        .put("SeasonId", "s$season").put("IndexNumber", season))

    @Test fun nextAcrossPagesGapsAndSeasons() = runBlocking {
        val seasons = (1..3).map { entry("s$it", it) }
        val first = (1..30).map { entry("$it", 1) }
        val last = entry("32", 1)
        val final = entry("33", 3)
        fun list(current: Entry) = EpisodeList(current, { seasons }) { season, offset ->
            when (season) {
                "s1" -> if (offset == 0) first else listOf(last)
                "s3" -> listOf(final)
                else -> emptyList()
            }
        }
        assertEquals(last, list(first.last()).next())
        assertEquals(final, list(last).next())
        assertNull(list(final).next())
        val repeated = EpisodeList(first.last(), { seasons.take(1) }) { _, _ -> first }
        assertNull(repeated.next())
    }

    @Test fun languagePreferenceSurvivesTrackReordering() {
        fun track(code: String, title: String) = JSONObject().put("Language", code).put("DisplayTitle", title)
        val saved = track("chi", "简体中文").trackKey()
        val shuffled = listOf(track("zh", "繁体中文"), track("en", "English"), track("zh-Hans", "简中"))
        assertEquals(2, shuffled.matchTrack(saved))
        assertEquals(1, shuffled.matchTrack(track("eng", "English AAC").trackKey()))
        assertNull(shuffled.matchTrack(track("jpn", "Japanese").trackKey()))
        assertNull(shuffled.matchTrack("off"))
    }

    @Test fun stopBeforeNewStartEvenOnFailure() = runBlocking {
        val calls = mutableListOf<String>()
        var failed = 0
        val sync = ProgressSync { event, body ->
            if (event == "/Stopped") delay(25)
            calls.add(body.getString("ItemId") + event)
            if (event == "/Progress") error("offline")
        }
        fun send(id: String, event: String) = sync.enqueue(event, JSONObject().put("ItemId", id)) { failed++ }
        send("one", "")
        send("one", "/Progress")
        send("one", "/Stopped")
        send("two", "")
        sync.flush()
        assertEquals(1, failed)
        assertEquals(listOf("one", "one/Progress", "one/Stopped", "two"), calls)
    }
}

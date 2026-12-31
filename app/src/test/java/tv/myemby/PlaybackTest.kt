package tv.myemby

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class PlaybackTest {
    private fun entry(ticks: Long? = null, played: Boolean = false, id: String = "episode") =
        Entry(JSONObject().put("Id", id).put("UserData", JSONObject()
            .put("Played", played).put("PlaybackPositionTicks", ticks)))

    private fun source(id: String, width: Int = 1920, codec: String = "h264",
                       fileRate: Long = 0L, videoRate: Long? = null): Source {
        val video = JSONObject().put("Type", "Video").put("Width", width)
            .put("Height", width * 9 / 16).put("Codec", codec).put("BitRate", videoRate)
        val data = JSONObject().put("Id", id).put("BitRate", fileRate)
            .put("MediaStreams", org.json.JSONArray().put(video))
        return Source(data, entry(), "play-$id")
    }

    @Test fun freshProgressOverridesListingIncludingExplicitReset() {
        val listing = entry(130_000_000)
        assertEquals(17_000L, entry(170_000_000).resumeFrom(listing))
        assertEquals(0L, entry(0).resumeFrom(listing))
        assertEquals(0L, entry(played = true).resumeFrom(listing))
        assertEquals(13_000L, entry().resumeFrom(listing))
        assertEquals(0L, entry(id = "another").resumeFrom(listing))
    }

    @Test fun switchPreservesPositionAndPauseStateButStartsNewRetryBudget() {
        val original = Playback(source("uhd", 3840, "hevc"), 80_000, attempt = 2)
        val alternative = source("hd").copy(audio = 1, subtitle = -1)
        val paused = original.switchVersion(alternative, 123_456, false)!!
        assertEquals(Playback(alternative, 123_456, playWhenReady = false), paused)
        assertTrue(original.switchVersion(alternative, 0, true)!!.playWhenReady)
        assertNull(original.switchVersion(original.source.copy(playId = "new"), 500, true))
    }

    @Test fun nextEpisodePrefersSelectedResolutionAndCodecWhenAvailable() {
        val original = source("first", codec = "H264")
        val uhd = source("uhd", 3840, "hevc")
        val fhd = source("fhd")
        assertEquals(fhd, listOf(uhd, fhd).closestVersion(original))
        assertEquals(uhd, listOf(uhd, source("other", codec = "hevc")).closestVersion(original))
    }

    @Test fun missingVideoBitrateUsesFileRateForOrderLabelAndBuffer() {
        val high = source("high", fileRate = 25_000_000)
        val medium = source("medium", fileRate = 12_000_000, videoRate = 0)
        val low = source("low", fileRate = 30_000_000, videoRate = 5_000_000)
        val uhd = source("uhd", 3840, "hevc", 4_000_000)
        assertEquals(listOf(uhd, high, medium, low), clearestFirst(listOf(low, high, uhd, medium)))
        assertEquals(12_000 to 24_000, bufferPlan(high.bitrate))
        assertEquals(15_000 to 30_000, bufferPlan(medium.bitrate))
        assertEquals(20_000 to 40_000, bufferPlan(low.bitrate))
        assertTrue(high.label.contains("25.0 Mbps"))
        assertFalse(source("unknown").label.contains("Mbps"))
    }

    @Test fun unsupportedSidecarsDoNotShiftASelectedSubtitle() {
        val raw = JSONObject("""{"Id":"movie","MediaStreams":[
            {"Type":"Subtitle","Index":5,"Codec":"sup","IsExternal":true},
            {"Type":"Subtitle","Index":6,"Codec":"SRT","IsExternal":true,"Language":"chi"},
            {"Type":"Subtitle","Index":2,"Codec":"subrip","Language":"eng"},
            {"Type":"Subtitle","Codec":"ass","IsExternal":true},
            {"Type":"Subtitle","Index":7,"Codec":"webvtt","IsExternal":true,"IsForced":true}
        ]}""")
        val tracks = Source(raw, entry(), "play").subtitles
        assertEquals(listOf(2, 6, 7), tracks.map { it.getInt("Index") })
        assertEquals(1, tracks.matchTrack(JSONObject().put("Language", "zh").trackKey()))
        assertEquals(listOf("srt", "vtt"), tracks.mapNotNull { it.externalSubtitleFormat()?.first })
    }

    @Test fun favoriteEpisodesAreVisibleWithoutFloodingLibraryWithEpisodes() {
        assertTrue("Episode" in itemTypes("全部", true).split(','))
        assertEquals("Series,Episode", itemTypes("剧集", true))
        assertEquals("Movie", itemTypes("电影", true))
        assertFalse("Episode" in itemTypes("全部", false).split(','))
        assertEquals("Series", itemTypes("剧集", false))
    }
}

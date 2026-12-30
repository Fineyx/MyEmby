package tv.myemby

import org.junit.Assert.*
import org.junit.Test
import org.json.JSONObject
import okhttp3.HttpUrl.Companion.toHttpUrl
import androidx.media3.common.MimeTypes

class RulesTest {
    @Test fun compactTrackNames() {
        val audio = JSONObject("""{"Language":"eng","Channels":6,"DisplayTitle":"eng AAC 5.1 (Default)"}""")
        val subtitle = JSONObject("""{"Type":"Subtitle","Language":"chi","DisplayTitle":"chi 简中 (SUBRIP)"}""")
        assertEquals("英语 5.1", audio.shortTrack())
        assertEquals("简体中文", subtitle.shortTrack())
    }

    @Test fun progressAndDirectStream() {
        val item = Entry(JSONObject("""{"Id":"movie","UserData":{"PlaybackPositionTicks":36000000000}}"""))
        val source = Source(JSONObject("""{"Id":"source","Container":"mkv"}"""), item, "play")
        val body = source.progress(item.resume, true)
        assertEquals(3600000L, item.resume)
        assertEquals(36000000000L, body.getLong("PositionTicks"))
        assertEquals(0L, source.progress(-1, false).getLong("PositionTicks"))
        assertTrue(body.getBoolean("IsPaused"))
        assertEquals("DirectPlay", body.getString("PlayMethod"))
        assertEquals("play", body.getString("PlaySessionId"))
        assertEquals("source", body.getString("MediaSourceId"))
        val api = Emby(Session("https://example.org/emby", "user", "private-token"), "test")
        assertEquals("https://example.org/emby/Videos/movie/stream.mkv?Static=true&MediaSourceId=source&PlaySessionId=play",
            api.stream(source))
    }

    @Test fun helperRouting() {
        val item = Entry(JSONObject("""{"Id":"movie"}"""))
        val source = Source(JSONObject("""{"Id":"source","Container":"mkv"}"""), item, "play")
        val api = Emby(Session("https://example.org/emby", "user", "private-token"), "test")
        val direct = "https://example.org/emby/Videos/movie/stream.mkv?Static=true&MediaSourceId=source&PlaySessionId=play"
        api.helper = "http://192.168.1.20:8099/"
        assertEquals("http://192.168.1.20:8099/stream?url=" + "https%3A%2F%2Fexample.org%2Femby%2FVideos%2Fmovie%2Fstream.mkv%3FStatic%3Dtrue%26MediaSourceId%3Dsource%26PlaySessionId%3Dplay",
            api.stream(source))
        assertEquals("http://192.168.1.20:8099/proxy?url=" + "https%3A%2F%2Fexample.org%2Femby%2FVideos%2Fmovie%2Fsource%2FSubtitles%2F2%2FStream.srt",
            api.subtitle(source, 2, "srt"))
        api.helperEnabled = false
        assertEquals(direct, api.stream(source))
        assertEquals("https://example.org/emby/Videos/movie/source/Subtitles/2/Stream.srt", api.subtitle(source, 2, "srt"))
        api.helperEnabled = true
        assertEquals("http://192.168.1.20:8099/stream?url=" + "https%3A%2F%2Fexample.org%2Femby%2FVideos%2Fmovie%2Fstream.mkv%3FStatic%3Dtrue%26MediaSourceId%3Dsource%26PlaySessionId%3Dplay",
            api.stream(source))
        api.helper = ""
        assertEquals(direct, api.stream(source))
        assertEquals("http://192.168.1.20:8099", helperRoot(" http://192.168.1.20:8099/ "))
        for (invalid in listOf("", "ftp://192.168.1.20", "http://user:pass@192.168.1.20:8099", "http://192.168.1.20:8099/?token=a", "bad"))
            assertThrows(Problem::class.java) { helperRoot(invalid) }
    }

    @Test fun httpsAndSubpaths() {
        assertEquals("https://example.org/media/emby", serverRoot("https://example.org:443/media/emby/"))
        assertEquals("https://example.org/emby", serverRoot("https://example.org"))
        for (invalid in listOf("http://example.org", "https://user:pass@example.org", "https://example.org/?token=a", "bad"))
            assertThrows(Problem::class.java) { serverRoot(invalid) }
    }

    @Test fun preferCompleteSimplified() {
        val tracks = listOf(Language("zh-Hant"), Language("chi", "简体", true), Language("zh-CN"))
        assertEquals(2, chineseTrack(Language("eng"), tracks))
        assertEquals(0, chineseTrack(Language("ja"), tracks.take(2)))
    }

    @Test fun audioAndUnknownFallback() {
        val tracks = listOf(Language("en"), Language("chi"))
        assertNull(chineseTrack(Language("cmn"), tracks))
        assertNull(chineseTrack(Language("und", "国语"), tracks))
        assertEquals(1, chineseTrack(Language("und"), tracks))
        assertNull(chineseTrack(Language("eng"), tracks.take(1)))
    }

    @Test fun transferUnits() {
        assertEquals("↓ 3.80 MB/s", speedLabel(7600000, 2000))
        assertEquals("↓ 512 KB/s", speedLabel(512000, 1000))
        assertEquals("↓ 0 KB/s", speedLabel(0, 0))
    }

    @Test fun autoSwitchToCompatibleSource() {
        val item = Entry(JSONObject("""{"Id":"movie"}"""))
        fun source(id: String, codec: String, width: Int, height: Int, bitrate: Long) = Source(JSONObject(
            """{"Id":"$id","Container":"mkv","BitRate":$bitrate,"MediaStreams":[{"Type":"Video","Codec":"$codec","Width":$width,"Height":$height,"BitRate":$bitrate}]}"""), item, "play")
        val uhd = source("a", "hevc", 3840, 2160, 60_000_000)
        val fhd = source("b", "h264", 1920, 1080, 8_000_000)
        val fhdHevc = source("c", "hevc", 1920, 1080, 10_000_000)
        val hd = source("d", "h264", 1280, 720, 4_000_000)
        assertTrue(shouldAutoSwitch(uhd, fhd))
        assertTrue(shouldAutoSwitch(fhdHevc, fhd))
        assertTrue(shouldAutoSwitch(fhd, hd))
        assertFalse(shouldAutoSwitch(fhd, fhdHevc))
        assertFalse(shouldAutoSwitch(fhd, source("b", "h264", 1920, 1080, 8_000_000)))
    }

    @Test fun deviceAwareSourceOrder() {
        val item = Entry(JSONObject("""{"Id":"movie"}"""))
        fun source(id: String, codec: String, width: Int, height: Int, audio: String) = Source(JSONObject(
            """{"Id":"$id","Container":"mkv","MediaStreams":[{"Type":"Video","Codec":"$codec","Width":$width,"Height":$height},{"Type":"Audio","Codec":"$audio","Channels":2}]}"""), item, "play")
        val uhdHevc = source("a", "hevc", 3840, 2160, "truehd")
        val uhdHevcAac = source("b", "hevc", 3840, 2160, "aac")
        val fhdH264 = source("c", "h264", 1920, 1080, "aac")
        val videoOk = { s: Source -> s.video?.optString("Codec") != "av1" }
        val audioOk = { s: Source -> s.audioTracks.none { it.optString("Codec") == "truehd" } }
        val hardware = { s: Source -> s.id != "d" }
        val ordered = orderSources(listOf(uhdHevc, uhdHevcAac, fhdH264), videoOk, audioOk, hardware)
        assertEquals(listOf("b", "c", "a"), ordered.map { it.id })
        val no4k = orderSources(listOf(uhdHevcAac, fhdH264), videoOk, audioOk) { it.id != "b" }
        assertEquals(listOf("c", "b"), no4k.map { it.id })
        val pref = applySourcePreference(no4k, sourceKey(fhdH264), { it.id != "b" })
        assertEquals(listOf("c", "b"), pref.map { it.id })
        val ignored = applySourcePreference(no4k, sourceKey(fhdH264), { it.id == "b" })
        assertEquals(listOf("c", "b"), ignored.map { it.id })
    }

    @Test fun bufferPlanScalesWithBitrate() {
        assertEquals(15_000 to 30_000, bufferPlan(25_000_000L))
        assertEquals(22_500 to 45_000, bufferPlan(10_000_000L))
        assertEquals(30_000 to 60_000, bufferPlan(4_000_000L))
        assertEquals(30_000 to 60_000, bufferPlan(0L))
    }

    @Test fun sourcesSortedClearestFirst() {
        fun source(id: String, width: Int, height: Int, bitrate: Long) = Source(JSONObject(
            """{"Id":"$id","Container":"mkv","MediaStreams":[{"Type":"Video","Width":$width,"Height":$height,"Codec":"h264","BitRate":$bitrate}]}"""),
            Entry(JSONObject("""{"Id":"movie"}""")), "play")
        val sd = source("sd", 720, 480, 2_000_000L)
        val fhd = source("fhd", 1920, 1080, 8_000_000L)
        val uhd = source("uhd", 3840, 1634, 40_000_000L)
        val fhdHigh = source("fhd-high", 1920, 1080, 12_000_000L)
        assertEquals(listOf("uhd", "fhd-high", "fhd", "sd"),
            clearestFirst(listOf(sd, fhd, uhd, fhdHigh)).map { it.id })
    }

    @Test fun searchHistoryKeepsRecentUnique() {
        assertEquals(listOf("冬季"), addRecent(emptyList(), " 冬季 "))
        assertEquals(listOf("digger", "冬季"), addRecent(listOf("冬季", "DIGGER"), "digger"))
        assertEquals(listOf("c", "a", "b"), addRecent(listOf("a", "b", "c"), "c"))
        assertEquals(listOf("x"), addRecent(listOf("x"), "   "))
        val full = (1..12).map { "t$it" }
        assertEquals(listOf("t12") + (1..9).map { "t$it" }, addRecent(full, "t12"))
    }

    @Test fun recommendsCompatibleSource() {
        fun source(id: String, width: Int, height: Int, codec: String) = Source(JSONObject(
            """{"Id":"$id","Container":"mkv","MediaStreams":[{"Type":"Video","Width":$width,"Height":$height,"Codec":"$codec"}]}"""),
            Entry(JSONObject("""{"Id":"movie"}""")), "play")
        val uhd = source("a", 3840, 2160, "hevc")
        val fhdHevc = source("b", 1920, 1080, "hevc")
        val fhdAvc = source("c", 1920, 1080, "h264")
        val hdAvc = source("d", 1280, 720, "h264")
        val all = listOf(uhd, fhdHevc, fhdAvc, hdAvc)
        assertEquals("c", recommendSource(all, uhd)?.id)
        assertEquals("d", recommendSource(all, fhdAvc)?.id)
        assertEquals("c", recommendSource(all, fhdHevc)?.id)
        assertNull(recommendSource(listOf(uhd), uhd))
    }

    @Test fun importedSubtitleFormatDetectsType() {
        assertEquals("srt" to MimeTypes.APPLICATION_SUBRIP,
            importedSubtitleFormat("movie.zh.srt", "1\n00:00:01,000 --> 00:00:02,000\n你好"))
        assertEquals("ass" to MimeTypes.TEXT_SSA,
            importedSubtitleFormat("sub.txt", "\uFEFF[Script Info]\nTitle: test"))
        assertEquals("vtt" to MimeTypes.TEXT_VTT,
            importedSubtitleFormat("sub", "\nWEBVTT\n\n00:01.000 --> 00:02.000\nhi"))
        assertEquals("srt" to MimeTypes.APPLICATION_SUBRIP, importedSubtitleFormat("unknown.dat", "hello"))
    }

    @Test fun subtitleRestoreHonorsPermanentOffAndManualChoices() {
        val tracks = listOf(
            JSONObject("""{"Language":"chi","DisplayTitle":"简中","Codec":"subrip","Channels":0}"""),
            JSONObject("""{"Language":"eng","DisplayTitle":"English","Codec":"subrip","Channels":0}"""))
        assertNull(restoredSubtitle(null, true, tracks))
        assertEquals(-1, restoredSubtitle(null, false, tracks))
        assertEquals(0, restoredSubtitle(tracks[0].trackKey(), false, tracks))
        assertEquals(-1, restoredSubtitle("off", true, tracks))
    }

    @Test fun apiRedirectsStayOnSameOrigin() {
        val origin = "https://example.org/emby".toHttpUrl()
        val current = "https://example.org/emby/Users/u/Items".toHttpUrl()
        assertEquals("https://example.org/emby/Users/u/Items/1".toHttpUrl(),
            sameOriginRedirect(origin, current, "/emby/Users/u/Items/1"))
        assertNull(sameOriginRedirect(origin, current, "https://evil.example/emby/steal"))
        assertNull(sameOriginRedirect(origin, current, "https://example.org/other"))
        assertNull(sameOriginRedirect(origin, current, null))
    }
}

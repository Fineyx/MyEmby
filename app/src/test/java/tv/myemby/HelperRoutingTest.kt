package tv.myemby

import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class HelperRoutingTest {
    private val session = Session("https://example.org/media/emby", "user", "token")
    private val api = Emby(session, "device")
    private val helper = "http://192.168.1.20:8099/tv"
    private val source = Source(JSONObject("""{"Id":"source","Container":"mkv"}"""),
        Entry(JSONObject("""{"Id":"movie"}""")), "play")

    @Test fun helperBelongsToAccountAndServerAcrossLogins() {
        assertNotEquals("helper", session.helperKey)
        assertNotEquals(session.helperKey, session.copy(user = "other").helperKey)
        assertNotEquals(session.helperKey, session.copy(server = "https://example.org/emby").helperKey)
        assertEquals(session.helperKey, session.copy(token = "renewed").helperKey)
    }

    @Test fun onlyConfiguredRelayEndpointsAndCurrentServerReceiveCredentials() {
        api.helper = "$helper/"
        val stream = api.stream(source).toHttpUrl()
        assertTrue(api.shouldAuthenticate(stream))
        assertTrue(api.shouldAuthenticate(api.subtitle(source, 2, "srt").toHttpUrl()))
        for (path in listOf("/stream", "/tv/health", "/tv/status", "/tv2/stream", "/tv/stream/extra")) {
            assertFalse(path, api.shouldAuthenticate(stream.newBuilder().encodedPath(path).build()))
        }
        assertFalse(api.shouldAuthenticate(stream.newBuilder().port(8100).build()))
        assertFalse(api.shouldAuthenticate(stream.newBuilder().scheme("https").build()))
        assertFalse(api.shouldAuthenticate(stream.newBuilder().host("other.example.org").build()))
        assertFalse(api.shouldAuthenticate(stream.newBuilder().query(null).build()))
        assertFalse(api.shouldAuthenticate(stream.newBuilder()
            .setQueryParameter("url", "https://example.org/media/emby2/Videos/movie").build()))
        assertFalse(api.shouldAuthenticate(stream.newBuilder()
            .addQueryParameter("url", "https://other.example.org/emby/Videos/movie").build()))
        api.helper = ""
        assertFalse(api.shouldAuthenticate(stream))
    }

    @Test fun nestedRelayKeepsNormalServerAndImageAuthentication() {
        api.helper = "${session.server}/relay"
        assertFalse(api.shouldAuthenticate("${api.helper}/health".toHttpUrl()))
        assertFalse(api.shouldAuthenticate("${api.helper}/status".toHttpUrl()))
        assertTrue(api.shouldAuthenticate(api.stream(source).toHttpUrl()))
        assertTrue(api.shouldAuthenticate(api.image("movie", "Primary", 320).toHttpUrl()))
        assertTrue(api.shouldAuthenticate("${session.server}/Users/user/Items".toHttpUrl()))
        assertFalse(api.shouldAuthenticate("https://example.org/media/emby2/Users".toHttpUrl()))
        assertFalse(api.shouldAuthenticate("http://example.org/media/emby/Users".toHttpUrl()))
        assertFalse(api.shouldAuthenticate("https://cdn.example.org/media/emby/Users".toHttpUrl()))
    }

    @Test fun healthRequiresExplicitServerMatch() {
        val data = JSONObject("""{"ok":true,"configured":true,"version":"0.1.0"}""")
        assertThrows(Problem::class.java) { helperStatus(data) }
        assertThrows(Problem::class.java) { helperStatus(data.put("server_match", "true")) }
        assertThrows(Problem::class.java) { helperStatus(data.put("server_match", false)) }
        assertTrue(helperStatus(data.put("server_match", true)).startsWith("Helper 连接成功"))
        assertThrows(Problem::class.java) { helperStatus(data.put("configured", false)) }
    }
}

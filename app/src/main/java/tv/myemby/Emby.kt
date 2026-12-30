package tv.myemby

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

class Problem(val reason: String) : IOException(reason)
fun Throwable.hint() = (this as? Problem)?.reason ?: "连接失败，请检查网络和服务器地址"

fun serverRoot(input: String): String {
    val url = runCatching { input.trim().toHttpUrl() }.getOrNull()
    if (url == null || !url.isHttps || url.username.isNotEmpty() || url.password.isNotEmpty() ||
        url.query != null || url.fragment != null) throw Problem("请输入 HTTPS 服务器地址")
    return url.toString().trimEnd('/').removeSuffix("/emby") + "/emby"
}

fun helperRoot(input: String): String {
    val url = runCatching { input.trim().toHttpUrl() }.getOrNull()
    if (url == null || url.username.isNotEmpty() || url.password.isNotEmpty() ||
        url.query != null || url.fragment != null) throw Problem("请输入 Helper 地址，例如 http://192.168.1.20:8099")
    return url.toString().trimEnd('/')
}

private fun HttpUrl.below(base: HttpUrl) = scheme == base.scheme && host == base.host &&
    port == base.port && encodedPath.startsWith(base.encodedPath.trimEnd('/') + "/")

internal fun sameOriginRedirect(origin: HttpUrl, current: HttpUrl, location: String?): HttpUrl? {
    val target = location?.let { runCatching { current.resolve(it) }.getOrNull() } ?: return null
    return target.takeIf { it.below(origin) }
}

internal fun helperStatus(data: JSONObject): String {
    if (!data.optBoolean("ok")) throw Problem("Helper 状态异常")
    if (!data.optBoolean("configured")) throw Problem("Helper 未配置 Emby 服务器，请编辑电脑上的 config.json")
    return when (data.opt("server_match")) {
        true -> "Helper 连接成功 · v${data.optString("version")}"
        false -> throw Problem("Helper 配置的 Emby 服务器与当前账号不一致")
        else -> throw Problem("Helper 未能核对 Emby 服务器，请检查 Helper 版本或代理配置")
    }
}

fun JSONArray?.objects() = List(this?.length() ?: 0) { this!!.getJSONObject(it) }
data class Entry(val raw: JSONObject) {
    val id = raw.getString("Id")
    val type = raw.optString("Type")
    val title = raw.optString("Name")
    val series = raw.optString("SeriesId")
    private val userData = raw.optJSONObject("UserData")
    private val position = userData?.optLong("PlaybackPositionTicks", -1L)?.takeIf { it >= 0 }
    val resume = position?.div(10_000L) ?: 0L
    // A detail response can omit progress. An explicit zero resets an older list position.
    fun resumeFrom(listing: Entry): Long =
        if (position == null && userData?.optBoolean("Played") != true && id == listing.id) listing.resume else resume
    val duration = raw.optLong("RunTimeTicks") / 10000
    val label = if (type == "Episode") raw.optString("SeriesName") + " · 第" +
        raw.optInt("ParentIndexNumber") + "季 第" + raw.optInt("IndexNumber") + "集" else title
    val playable = type == "Movie" || type == "Episode" || type == "Video"
}

data class Source(val raw: JSONObject, val item: Entry, val playId: String,
                  val audio: Int? = null, val subtitle: Int? = null) {
    val id = raw.getString("Id")
    val streams = raw.optJSONArray("MediaStreams").objects()
    val audioTracks = streams.filter { it.optString("Type") == "Audio" }
    // Media3 places sidecar tracks after embedded tracks. Keep the picker and saved indices aligned.
    val subtitles = streams.filter {
        it.optString("Type") == "Subtitle" && (!it.optBoolean("IsExternal") || it.externalSubtitleFormat() != null)
    }.sortedBy { it.optBoolean("IsExternal") }
    val video = streams.firstOrNull { it.optString("Type") == "Video" }
    val bitrate = video?.optLong("BitRate")?.takeIf { it > 0 } ?: raw.optLong("BitRate").coerceAtLeast(0)
    val height = video?.optInt("Height") ?: 0
    val quality = when {
        (video?.optInt("Width") ?: 0) >= 3840 -> "4K"
        height > 0 -> "${height}P"
        else -> raw.optString("Container").uppercase()
    }
    val label = listOf(quality, video?.optString("Codec")?.uppercase(),
        bitrate.takeIf { it > 0 }?.let { String.format(java.util.Locale.US, "%.1f Mbps", it / 1_000_000.0) },
        raw.optString("Name"))
        .filterNot { it.isNullOrBlank() }.distinct().joinToString(" · ")
}

internal fun itemTypes(category: String, favorites: Boolean) = when (category) {
    "电影" -> "Movie"
    "剧集" -> if (favorites) "Series,Episode" else "Series"
    else -> if (favorites) "Movie,Series,Video,Episode" else "Movie,Series,Video"
}

class Emby(val session: Session, device: String, val watch: WatchPreferences? = null,
           val decoders: DeviceDecoders? = null) {
    @Volatile private var relay: HttpUrl? = null
    var helper: String
        get() = relay?.toString()?.trimEnd('/').orEmpty()
        set(value) { relay = value.trimEnd('/').takeIf { it.isNotEmpty() }?.toHttpUrlOrNull() }
    @Volatile var helperEnabled: Boolean = true
    val progress = ProgressSync { event, body ->
        request("/Sessions/Playing$event", body)
    }
    private val root = session.server
    private val origin = root.toHttpUrl()
    private val user = session.user
    internal fun shouldAuthenticate(url: HttpUrl): Boolean {
        if (!origin.isHttps) return false
        val base = relay
        if (base != null && url.below(base)) {
            val endpoint = url.encodedPath.removePrefix(base.encodedPath.trimEnd('/') + "/")
            if (endpoint == "stream" || endpoint == "proxy") {
                val target = url.queryParameterValues("url").singleOrNull()?.toHttpUrlOrNull()
                return target?.below(origin) == true
            }
            // A reverse proxy may host the Helper below the Emby root.
            if (endpoint == "health" || base.below(origin)) return false
        }
        return url.below(origin)
    }

    private val transport = OkHttpClient.Builder().followSslRedirects(false)
        .readTimeout(20, TimeUnit.SECONDS).build()
    val http = transport.newBuilder()
        .addNetworkInterceptor { chain ->
            val request = chain.request()
            val builder = request.newBuilder().removeHeader("X-Emby-Token").removeHeader("X-Emby-Authorization")
            if (shouldAuthenticate(request.url)) {
                builder.header("X-Emby-Authorization",
                    "MediaBrowser Client=\"MyEmby\", Device=\"Android TV\", DeviceId=\"$device\", Version=\"${BuildConfig.VERSION_NAME}\"")
                if (session.token.isNotEmpty()) builder.header("X-Emby-Token", session.token)
            }
            chain.proceed(builder.build())
        }.build()
    private val api = http.newBuilder().followRedirects(false).build()

    private suspend fun request(path: String, body: JSONObject? = null, delete: Boolean = false) = withContext(Dispatchers.IO) {
        var url = (root + path).toHttpUrl()
        var payload = body
        var method = when { delete -> "DELETE"; body != null -> "POST"; else -> "GET" }
        var hops = 0
        var result: JSONObject? = null
        while (result == null) {
            val builder = Request.Builder().url(url)
            when (method) {
                "DELETE" -> builder.delete()
                "POST" -> builder.post((payload ?: JSONObject()).toString().toRequestBody("application/json".toMediaType()))
            }
            api.newCall(builder.build()).execute().use { response ->
                if (response.code in setOf(301, 302, 303, 307, 308)) {
                    val target = sameOriginRedirect(origin, url, response.header("Location"))
                    if (target == null || hops >= 3) throw Problem("服务器返回 HTTP ${response.code}")
                    url = target
                    hops++
                    if (response.code == 303) { method = "GET"; payload = null }
                } else {
                    if (!response.isSuccessful) throw Problem(when (response.code) {
                        401 -> if (user.isEmpty()) "登录失败，请检查账号和密码" else "登录已失效，请退出并重新登录"
                        403 -> "没有访问权限，请检查服规或账号状态"
                        429 -> "请求过于频繁，请稍后再试"
                        else -> "服务器返回 HTTP ${response.code}"
                    })
                    val text = response.body?.string().orEmpty()
                    result = if (text.isBlank()) JSONObject() else JSONObject(text)
                }
            }
        }
        result ?: JSONObject()
    }

    suspend fun login(name: String, password: String): Session {
        val data = request("/Users/AuthenticateByName", JSONObject().put("Username", name).put("Pw", password))
        return Session(root, data.getJSONObject("User").getString("Id"), data.getString("AccessToken"))
            .also { if (it.token.isBlank() || it.user.isBlank()) throw Problem("服务器未返回有效会话") }
    }

    suspend fun logout() {
        progress.flush()
        request("/Sessions/Logout", JSONObject())
    }
    private suspend fun list(path: String) = request(path).getJSONArray("Items").objects().map(::Entry)
    suspend fun views() = list("/Users/$user/Views")
    suspend fun resume(): List<Entry> {
        progress.flush()
        return list("/Users/$user/Items/Resume?Limit=12&MediaTypes=Video")
    }
    suspend fun detail(id: String): Entry {
        progress.flush()
        return Entry(request("/Users/$user/Items/$id"))
    }
    suspend fun items(start: Int, category: String = "全部", parent: String = "",
                      term: String = "", favorites: Boolean = false, byName: Boolean = false): List<Entry> {
        val types = itemTypes(category, favorites)
        val sort = if (byName) "SortBy=SortName&SortOrder=Ascending" else "SortBy=DateCreated&SortOrder=Descending"
        val query = buildString {
            append("/Users/$user/Items?Recursive=true&StartIndex=$start&Limit=30&IncludeItemTypes=$types&$sort")
            if (parent.isNotEmpty()) append("&ParentId=$parent")
            if (term.isNotBlank()) append("&SearchTerm=${android.net.Uri.encode(term)}")
            if (favorites) append("&Filters=IsFavorite")
            if (category == "动漫") append("&Genres=${android.net.Uri.encode("动画")}")
            if (category == "纪录片") append("&Genres=${android.net.Uri.encode(category)}")
        }
        return list(query)
    }

    suspend fun favorite(item: Entry, enabled: Boolean) {
        val path = "/Users/$user/FavoriteItems/${item.id}"
        if (enabled) request(path, JSONObject()) else request(path, delete = true)
    }

    suspend fun seasons(series: String) = list("/Shows/$series/Seasons?UserId=$user")
    suspend fun episodes(series: String, season: String, offset: Int) =
        list("/Shows/$series/Episodes?UserId=$user&SeasonId=$season&Fields=Overview&StartIndex=$offset&Limit=30")

    fun image(id: String, kind: String, width: Int) = "$root/Items/$id/Images/$kind?MaxWidth=$width"
    fun videoSupported(s: Source) = decoders?.videoSupported(s) ?: true
    fun audioSupported(s: Source) = decoders?.let { d ->
        s.audioTracks.isEmpty() || s.audioTracks.any(d::audioSupported)
    } ?: true
    private fun playable(s: Source) = videoSupported(s) && audioSupported(s)

    suspend fun sources(item: Entry): List<Source> {
        val data = request("/Items/${item.id}/PlaybackInfo?UserId=$user",
            JSONObject().put("EnableTranscoding", false).put("EnableDirectPlay", true))
        val mapped = data.getJSONArray("MediaSources").objects().filter {
            it.optBoolean("SupportsDirectPlay") && it.optString("Container").matches(Regex("[a-zA-Z0-9]+"))
        }.map {
            val source = Source(it, item, data.optString("PlaySessionId"))
            watch?.restore(source) ?: source
        }
        val ordered = orderSources(mapped, ::videoSupported, ::audioSupported) { decoders?.hardwareVideo(it) ?: false }
        return applySourcePreference(ordered, watch?.source(item), ::playable)
            .ifEmpty { throw Problem("没有可直放的版本，请换一部影片") }
    }

    private fun viaHelper(direct: String, endpoint: String): String {
        val base = if (helperEnabled) helper else ""
        if (base.isEmpty()) return direct
        return (base.trimEnd('/') + "/" + endpoint).toHttpUrl().newBuilder()
            .addQueryParameter("url", direct).build().toString()
    }

    fun stream(s: Source): String = viaHelper(
        "$root/Videos/${s.item.id}/stream.${s.raw.getString("Container")}"
            .toHttpUrl().newBuilder().addQueryParameter("Static", "true").addQueryParameter("MediaSourceId", s.id)
            .addQueryParameter("PlaySessionId", s.playId).build().toString(), "stream")

    fun subtitle(s: Source, index: Int, ext: String) =
        viaHelper("$root/Videos/${s.item.id}/${s.id}/Subtitles/$index/Stream.$ext", "proxy")

    suspend fun testHelper(input: String): String = withContext(Dispatchers.IO) {
        val base = helperRoot(input)
        // Even a probe under the Emby root must not use the authentication interceptor.
        val client = transport.newBuilder().followRedirects(false).callTimeout(5, TimeUnit.SECONDS).build()
        val url = (base + "/health").toHttpUrl().newBuilder()
            .addQueryParameter("server", session.server).build()
        try {
            client.newCall(Request.Builder().url(url).build()).execute().use {
                if (!it.isSuccessful) throw Problem("Helper 返回 HTTP ${it.code}")
                val data = runCatching { JSONObject(it.body?.string().orEmpty()) }.getOrNull()
                    ?: throw Problem("Helper 返回内容无法识别")
                helperStatus(data)
            }
        } catch (e: Problem) { throw e }
        catch (e: Exception) { throw Problem("无法连接 Helper，请确认电脑已启动服务且在同一局域网") }
    }

}

fun Source.progress(ms: Long, paused: Boolean): JSONObject = JSONObject()
    .put("ItemId", item.id).put("MediaSourceId", id).put("PlaySessionId", playId)
    .put("PlayMethod", "DirectPlay").put("PositionTicks", ms.coerceAtLeast(0) * 10000)
    .put("IsPaused", paused).put("CanSeek", true)

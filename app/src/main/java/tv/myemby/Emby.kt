package tv.myemby

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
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

fun JSONArray?.objects() = List(this?.length() ?: 0) { this!!.getJSONObject(it) }
data class Entry(val raw: JSONObject) {
    val id = raw.getString("Id")
    val type = raw.optString("Type")
    val title = raw.optString("Name")
    val series = raw.optString("SeriesId")
    val resume = raw.optJSONObject("UserData")?.optLong("PlaybackPositionTicks")?.div(10000) ?: 0L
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
    val subtitles = streams.filter { it.optString("Type") == "Subtitle" }
    val video = streams.firstOrNull { it.optString("Type") == "Video" }
    val height = video?.optInt("Height") ?: 0
    val quality = when {
        (video?.optInt("Width") ?: 0) >= 3840 -> "4K"
        height > 0 -> "${height}P"
        else -> raw.optString("Container").uppercase()
    }
    val label = listOf(quality, video?.optString("Codec")?.uppercase(), raw.optString("Name"))
        .filterNot { it.isNullOrBlank() }.distinct().joinToString(" · ")
}

class Emby(val session: Session, device: String, val watch: WatchPreferences? = null,
           val decoders: DeviceDecoders? = null) {
    @Volatile var helper: String = ""
    @Volatile var helperEnabled: Boolean = true
    val progress = ProgressSync { event, body ->
        request("/Sessions/Playing$event", body)
    }
    private val root = session.server
    private val origin = root.toHttpUrl()
    private val user = session.user
    // Add credentials only on requests to the server or the configured LAN helper.
    val http = OkHttpClient.Builder().followSslRedirects(false)
        .readTimeout(20, TimeUnit.SECONDS).addNetworkInterceptor { chain ->
            val request = chain.request()
            val url = request.url
            val toOrigin = url.isHttps && url.host == origin.host && url.port == origin.port &&
                url.encodedPath.startsWith(origin.encodedPath + "/")
            val relay = helper.toHttpUrlOrNull()
            val toHelper = relay != null && url.scheme == relay.scheme &&
                url.host == relay.host && url.port == relay.port
            if (toOrigin || toHelper) {
                val builder = request.newBuilder().header("X-Emby-Authorization",
                    "MediaBrowser Client=\"MyEmby\", Device=\"Android TV\", DeviceId=\"$device\", Version=\"${BuildConfig.VERSION_NAME}\"")
                if (session.token.isNotEmpty()) builder.header("X-Emby-Token", session.token)
                chain.proceed(builder.build())
            } else chain.proceed(request)
        }.build()
    private val api = http.newBuilder().followRedirects(false).build()

    private suspend fun request(path: String, body: JSONObject? = null, delete: Boolean = false) = withContext(Dispatchers.IO) {
        val builder = Request.Builder().url(root + path)
        if (delete) builder.delete()
        if (body != null) builder.post(body.toString().toRequestBody("application/json".toMediaType()))
        api.newCall(builder.build()).execute().use {
            if (!it.isSuccessful) throw Problem(when (it.code) {
                401 -> if (user.isEmpty()) "登录失败，请检查账号和密码" else "登录已失效，请退出并重新登录"
                403 -> "没有访问权限，请检查服规或账号状态"
                429 -> "请求过于频繁，请稍后再试"
                else -> "服务器返回 HTTP ${it.code}"
            })
            val text = it.body?.string().orEmpty()
            if (text.isBlank()) JSONObject() else JSONObject(text)
        }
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
        val types = when (category) {
            "电影" -> "Movie"
            "剧集" -> "Series"
            else -> "Movie,Series,Video"
        }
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
        val client = http.newBuilder().callTimeout(5, TimeUnit.SECONDS).build()
        val url = (base + "/health").toHttpUrl().newBuilder()
            .addQueryParameter("server", session.server).build()
        try {
            client.newCall(Request.Builder().url(url).build()).execute().use {
                if (!it.isSuccessful) throw Problem("Helper 返回 HTTP ${it.code}")
                val data = runCatching { JSONObject(it.body?.string().orEmpty()) }.getOrNull()
                    ?: throw Problem("Helper 返回内容无法识别")
                if (!data.optBoolean("ok")) throw Problem("Helper 状态异常")
                if (!data.optBoolean("configured")) throw Problem("Helper 未配置 Emby 服务器，请编辑电脑上的 config.json")
                if (data.has("server_match") && !data.optBoolean("server_match"))
                    throw Problem("Helper 配置的 Emby 服务器与当前账号不一致")
                "Helper 连接成功 · v${data.optString("version")}"
            }
        } catch (e: Problem) { throw e }
        catch (e: Exception) { throw Problem("无法连接 Helper，请确认电脑已启动服务且在同一局域网") }
    }

}

fun Source.progress(ms: Long, paused: Boolean): JSONObject = JSONObject()
    .put("ItemId", item.id).put("MediaSourceId", id).put("PlaySessionId", playId)
    .put("PlayMethod", "DirectPlay").put("PositionTicks", ms.coerceAtLeast(0) * 10000)
    .put("IsPaused", paused).put("CanSeek", true)

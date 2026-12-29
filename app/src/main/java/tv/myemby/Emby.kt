package tv.myemby

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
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

class Emby(val session: Session, device: String) {
    private val root = session.server
    private val origin = root.toHttpUrl()
    private val user = session.user
    // Add credentials only on requests to the server, never to a redirected CDN.
    val http = OkHttpClient.Builder().followSslRedirects(false)
        .readTimeout(20, TimeUnit.SECONDS).addNetworkInterceptor { chain ->
            val request = chain.request()
            val url = request.url
            if (url.isHttps && url.host == origin.host && url.port == origin.port &&
                url.encodedPath.startsWith(origin.encodedPath + "/")) {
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

    suspend fun logout() { request("/Sessions/Logout", JSONObject()) }
    private suspend fun list(path: String) = request(path).getJSONArray("Items").objects().map(::Entry)
    suspend fun views() = list("/Users/$user/Views")
    suspend fun resume() = list("/Users/$user/Items/Resume?Limit=12&MediaTypes=Video")
    suspend fun detail(id: String) = Entry(request("/Users/$user/Items/$id"))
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
    suspend fun sources(item: Entry): List<Source> {
        val data = request("/Items/${item.id}/PlaybackInfo?UserId=$user",
            JSONObject().put("EnableTranscoding", false).put("EnableDirectPlay", true))
        return data.getJSONArray("MediaSources").objects().filter {
            it.optBoolean("SupportsDirectPlay") && it.optString("Container").matches(Regex("[a-zA-Z0-9]+"))
        }.map { Source(it, item, data.optString("PlaySessionId")) }
            .sortedBy { if (it.height in 720..1080 && it.quality != "4K") 0 else 1 }
            .ifEmpty { throw Problem("没有可直放的版本，请换一部影片") }
    }

    fun stream(s: Source) = "$root/Videos/${s.item.id}/stream.${s.raw.getString("Container")}"
        .toHttpUrl().newBuilder().addQueryParameter("Static", "true").addQueryParameter("MediaSourceId", s.id)
        .addQueryParameter("PlaySessionId", s.playId).build().toString()

    fun subtitle(s: Source, index: Int, ext: String) =
        "$root/Videos/${s.item.id}/${s.id}/Subtitles/$index/Stream.$ext"

    suspend fun report(s: Source, event: String, ms: Long, paused: Boolean) {
        request("/Sessions/Playing$event", s.progress(ms, paused))
    }
}

fun Source.progress(ms: Long, paused: Boolean): JSONObject = JSONObject()
    .put("ItemId", item.id).put("MediaSourceId", id).put("PlaySessionId", playId)
    .put("PlayMethod", "DirectPlay").put("PositionTicks", ms.coerceAtLeast(0) * 10000)
    .put("IsPaused", paused).put("CanSeek", true)

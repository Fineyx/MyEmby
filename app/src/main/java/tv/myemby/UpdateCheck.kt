package tv.myemby

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

internal object UpdateCheck {
    private const val API = "https://api.github.com/repos/Fineyx/MyEmby/releases?per_page=10"
    private val http = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .build()

    suspend fun latest(current: String): String? = withContext(Dispatchers.IO) {
        val request = Request.Builder().url(API).header("Accept", "application/vnd.github+json").build()
        val body = http.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return@withContext null
            response.body?.string().orEmpty()
        }
        val versions = runCatching {
            val array = org.json.JSONArray(body)
            (0 until array.length()).mapNotNull { i ->
                array.optJSONObject(i)?.optString("tag_name")?.removePrefix("v")?.trim()
            }
        }.getOrDefault(emptyList())
        versions.filter { it.isNotEmpty() && it.first().isDigit() && compare(it, current) > 0 }
            .maxWithOrNull(::compare)
    }

    internal fun compare(a: String, b: String): Int {
        val left = a.split('.').mapNotNull { it.toIntOrNull() }
        val right = b.split('.').mapNotNull { it.toIntOrNull() }
        val n = maxOf(left.size, right.size)
        for (i in 0 until n) {
            val x = left.getOrElse(i) { 0 }
            val y = right.getOrElse(i) { 0 }
            if (x != y) return x.compareTo(y)
        }
        return 0
    }
}

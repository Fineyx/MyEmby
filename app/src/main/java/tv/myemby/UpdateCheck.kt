package tv.myemby

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.TimeUnit

internal object UpdateCheck {
    private const val API = "https://api.github.com/repos/Fineyx/MyEmby/releases/latest"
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
        val tag = runCatching { JSONObject(body).optString("tag_name") }.getOrNull().orEmpty()
        val version = tag.removePrefix("v").trim()
        if (version.isEmpty() || !version.first().isDigit()) null
        else if (compare(version, current) > 0) version else null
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

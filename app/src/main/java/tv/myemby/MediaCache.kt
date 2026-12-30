@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package tv.myemby

import android.content.Context
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import java.io.File

internal object MediaCache {
    const val LIMIT_BYTES = 512L * 1024 * 1024
    @Volatile private var cache: SimpleCache? = null

    fun directory(context: Context) = File(context.applicationContext.cacheDir, "media")

    @Synchronized
    fun get(context: Context): SimpleCache = cache ?: SimpleCache(directory(context),
        LeastRecentlyUsedCacheEvictor(LIMIT_BYTES)).also { cache = it }

    @Synchronized
    fun clear(context: Context) {
        cache?.release()
        cache = null
        directory(context).deleteRecursively()
    }

    fun size(context: Context): Long = directory(context).walkTopDown()
        .filter { it.isFile }.sumOf { it.length() }
}

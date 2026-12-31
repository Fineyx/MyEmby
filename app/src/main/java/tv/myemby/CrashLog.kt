package tv.myemby

import android.content.Context
import android.os.Build
import java.io.File

internal object CrashLog {
    private const val MAX_BYTES = 32L * 1024

    fun file(context: Context) = File(context.applicationContext.filesDir, "last_crash.txt")

    fun install(context: Context) {
        val app = context.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching {
                val text = buildString {
                    append("MyEmby TV ").append(BuildConfig.VERSION_NAME).append('\n')
                    append("Android ").append(Build.VERSION.RELEASE)
                    append(" (API ").append(Build.VERSION.SDK_INT).append(") ")
                    append(Build.MANUFACTURER).append(' ').append(Build.MODEL).append('\n')
                    append("Thread: ").append(thread.name).append('\n')
                    append(error.stackTraceToString())
                }
                file(app).writeText(text.take(MAX_BYTES.toInt()))
            }
            previous?.uncaughtException(thread, error)
        }
    }

    fun read(context: Context): String = runCatching { file(context).readText() }.getOrDefault("")
    fun clear(context: Context) { runCatching { file(context).delete() } }
}

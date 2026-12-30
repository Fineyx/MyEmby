package tv.myemby

import kotlinx.coroutines.*
import org.json.JSONObject

// One writer per login. A previous episode's stop must arrive before the next start.
class ProgressSync(private val send: suspend (String, JSONObject) -> Unit) {
    private class Pending(var body: JSONObject, var failed: () -> Unit)

    @Volatile private var tail: Job? = null
    private var pendingUpdate: Pending? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var warned = false

    private fun JSONObject.samePlayback(other: JSONObject): Boolean =
        optString("UserId") == other.optString("UserId") &&
            listOf("ItemId", "MediaSourceId", "PlaySessionId").all { key ->
                !isNull(key) && optString(key).isNotBlank() && optString(key) == other.optString(key)
            }

    @Synchronized
    fun enqueue(event: String, body: JSONObject, failed: () -> Unit) {
        val update = event == "/Progress" && body.optString("EventName") == "TimeUpdate"
        val last = pendingUpdate
        if (update && last != null && last.body.samePlayback(body)) {
            last.body = body
            last.failed = failed
            return
        }

        val previous = tail
        val pending = Pending(body, failed)
        pendingUpdate = if (update) pending else null
        tail = scope.launch {
            previous?.join()
            // Only the unsent tail can be replaced. A seek during send needs a new job.
            synchronized(this@ProgressSync) {
                if (pendingUpdate === pending) pendingUpdate = null
            }
            try {
                send(event, pending.body)
                warned = false
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (!warned) pending.failed()
                warned = true
            }
        }
    }

    suspend fun flush() {
        withTimeoutOrNull(4000) { tail?.join() }
    }
}

package tv.myemby

import kotlinx.coroutines.*
import org.json.JSONObject

// One writer per login. A previous episode's stop must arrive before the next start.
class ProgressSync(private val send: suspend (String, JSONObject) -> Unit) {
    @Volatile private var tail: Job? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var warned = false

    @Synchronized
    fun enqueue(event: String, body: JSONObject, failed: () -> Unit) {
        val previous = tail
        if (body.optString("EventName") == "TimeUpdate" && previous?.isActive == true) return
        tail = scope.launch {
            previous?.join()
            try {
                send(event, body)
                warned = false
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (!warned) failed()
                warned = true
            }
        }
    }

    suspend fun flush() {
        withTimeoutOrNull(4000) { tail?.join() }
    }
}

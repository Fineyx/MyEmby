package tv.myemby

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class ProgressSyncTest {
    private fun update(position: Int) = JSONObject()
        .put("ItemId", "movie").put("MediaSourceId", "source").put("PlaySessionId", "play")
        .put("EventName", "TimeUpdate").put("PositionTicks", position)

    // Hold the first request until every subsequent event is queued.
    private fun blockedWriter(
        send: (String, JSONObject) -> Unit,
        enqueue: (ProgressSync) -> Unit
    ) = runBlocking {
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val sync = ProgressSync { event, body ->
            started.complete(Unit)
            release.await()
            send(event, body)
        }
        sync.enqueue("/Progress", update(0)) {}
        try {
            withTimeout(5000) { started.await() }
            enqueue(sync)
            val flush = async(start = CoroutineStart.UNDISPATCHED) { sync.flush() }
            assertFalse(flush.isCompleted)
            release.complete(Unit)
            flush.await()
        } finally {
            release.complete(Unit)
        }
    }

    @Test fun keepsInFlightReportAndLastUnsentSeek() {
        val positions = mutableListOf<Int>()
        blockedWriter({ _, body -> positions.add(body.getInt("PositionTicks")) }) { sync ->
            for (position in listOf(10, 20, 30)) sync.enqueue("/Progress", update(position)) {}
        }
        assertEquals(listOf(0, 30), positions)
    }

    @Test fun preservesPlaybackBoundariesAndEventOrder() {
        val calls = mutableListOf<String>()
        blockedWriter({ event, body -> calls.add(event + body.getInt("PositionTicks")) }) { sync ->
            sync.enqueue("/Progress", update(1)) {}
            sync.enqueue("/Progress", update(2).put("EventName", "Pause")) {}
            sync.enqueue("/Progress", update(3)) {}
            sync.enqueue("/Progress", update(4).put("MediaSourceId", "other")) {}
            sync.enqueue("/Progress", update(5)) {}
            sync.enqueue("/Progress", update(6).put("PlaySessionId", "new")) {}
            sync.enqueue("/Progress", update(7)) {}
            sync.enqueue("/Progress", update(8).put("ItemId", "episode")) {}
            sync.enqueue("/Progress", update(9)) {}
            sync.enqueue("/Progress", update(10).put("UserId", "other")) {}
            sync.enqueue("/Progress", update(11)) {}
            sync.enqueue("/Stopped", update(12)) {}
            sync.enqueue("", update(13)) {}
            sync.enqueue("/Progress", update(14)) {}
        }
        assertEquals((0..11).map { "/Progress$it" } + listOf("/Stopped12", "13", "/Progress14"), calls)
    }

    @Test fun usesLatestFailureCallbackAndWarnsOnceUntilSuccess() {
        val warnings = mutableListOf<Int>()
        blockedWriter({ _, body ->
            if (body.getInt("PositionTicks") in listOf(2, 3, 5)) error("offline")
        }) { sync ->
            sync.enqueue("/Progress", update(1)) { warnings.add(1) }
            sync.enqueue("/Progress", update(2)) { warnings.add(2) }
            sync.enqueue("/Progress", update(3).put("EventName", "Pause")) { warnings.add(3) }
            sync.enqueue("/Progress", update(4).put("EventName", "Unpause")) { warnings.add(4) }
            sync.enqueue("/Progress", update(5)) { warnings.add(5) }
        }
        assertEquals(listOf(2, 5), warnings)
    }
}

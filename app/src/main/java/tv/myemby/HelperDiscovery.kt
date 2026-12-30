package tv.myemby

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketTimeoutException

internal object HelperDiscovery {
    private const val MAGIC = "MYEMBY_HELPER_DISCOVER_V1"
    private const val PORT = 8098

    suspend fun find(timeoutMs: Int = 1200): String? = withContext(Dispatchers.IO) {
        val socket = runCatching { DatagramSocket().apply { broadcast = true; soTimeout = timeoutMs } }
            .getOrNull() ?: return@withContext null
        try {
            val payload = MAGIC.toByteArray(Charsets.UTF_8)
            val packet = DatagramPacket(payload, payload.size, InetAddress.getByName("255.255.255.255"), PORT)
            socket.send(packet)
            val deadline = System.currentTimeMillis() + timeoutMs
            val buffer = ByteArray(4096)
            while (System.currentTimeMillis() < deadline) {
                try {
                    val reply = DatagramPacket(buffer, buffer.size)
                    socket.receive(reply)
                    val json = runCatching {
                        JSONObject(String(reply.data, reply.offset, reply.length, Charsets.UTF_8))
                    }.getOrNull() ?: continue
                    if (!json.optBoolean("ok")) continue
                    if (json.optString("version").isEmpty()) continue
                    val port = json.optInt("port")
                    if (port !in 1..65535) continue
                    val host = reply.address.hostAddress ?: continue
                    return@withContext "http://$host:$port"
                } catch (_: SocketTimeoutException) {
                    return@withContext null
                } catch (_: Exception) {
                    return@withContext null
                }
            }
            null
        } finally {
            socket.close()
        }
    }
}

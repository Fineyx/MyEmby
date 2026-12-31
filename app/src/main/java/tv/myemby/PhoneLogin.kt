package tv.myemby

import java.io.Closeable
import java.io.InputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.util.UUID
import java.util.concurrent.Executors

data class PhoneLogin(val server: String, val user: String, val password: String)

fun lanIpv4(): String? = runCatching {
    NetworkInterface.getNetworkInterfaces().toList()
        .filter { it.isUp && !it.isLoopback }
        .flatMap { it.inetAddresses.toList() }
        .filterIsInstance<Inet4Address>()
        .firstOrNull { it.isSiteLocalAddress }
        ?.hostAddress
}.getOrNull()

internal fun escapeHtml(value: String): String = value
    .replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
    .replace("\"", "&quot;").replace("'", "&#39;")

internal fun parsePhoneForm(body: String): PhoneLogin? {
    val fields = body.split('&').mapNotNull { part ->
        val index = part.indexOf('=')
        if (index < 0) null else {
            val key = runCatching { URLDecoder.decode(part.substring(0, index), "UTF-8") }.getOrNull()
            val value = runCatching { URLDecoder.decode(part.substring(index + 1), "UTF-8") }.getOrNull()
            if (key != null && value != null) key to value else null
        }
    }.toMap()
    val server = fields["server"]?.trim().orEmpty()
    val user = fields["user"]?.trim().orEmpty()
    val password = fields["password"].orEmpty()
    if (server.isEmpty() || user.isEmpty()) return null
    return PhoneLogin(server, user, password)
}

internal fun phoneFormHtml(token: String, server: String, user: String): String = """
<!doctype html>
<html lang="zh-CN">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>MyEmby TV 登录</title>
<style>
*{box-sizing:border-box}
body{margin:0;padding:24px 16px;background:#07111f;color:#f4f7fa;font:16px/1.5 -apple-system,BlinkMacSystemFont,"Segoe UI",sans-serif}
main{max-width:420px;margin:0 auto}
h1{margin:0 0 4px;color:#82f5ca;font-size:24px}
p{margin:0 0 18px;color:#9fb0c3;font-size:14px}
label{display:block;margin:0 0 14px;font-size:14px;color:#c9d6e4}
input{display:block;width:100%;margin-top:6px;padding:12px;border:1px solid #2a3c50;border-radius:10px;background:#0f1d2d;color:#fff;font-size:16px}
button{width:100%;margin-top:6px;padding:13px;border:0;border-radius:10px;background:#82f5ca;color:#07111f;font-size:17px;font-weight:700}
.tip{margin-top:16px;font-size:12px;color:#7f90a3}
</style>
</head>
<body>
<main>
<h1>MyEmby TV</h1>
<p>在手机上填写，电视会自动登录</p>
<form method="post" action="/${escapeHtml(token)}/submit">
<label>服务器地址
<input name="server" type="url" inputmode="url" value="${escapeHtml(server)}" placeholder="https://media.example.com" required autocapitalize="off" autocomplete="url">
</label>
<label>用户名
<input name="user" value="${escapeHtml(user)}" required autocapitalize="off" autocomplete="username">
</label>
<label>密码
<input name="password" type="password" required autocomplete="current-password">
</label>
<button type="submit">登录</button>
</form>
<p class="tip">仅在家庭局域网内有效，关闭电视上的二维码后页面失效。</p>
</main>
</body>
</html>
""".trimIndent()

internal fun phoneDoneHtml(ok: Boolean, message: String): String = """
<!doctype html>
<html lang="zh-CN">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>MyEmby TV</title>
<style>
body{margin:0;padding:48px 20px;background:#07111f;color:#f4f7fa;font:16px/1.6 -apple-system,BlinkMacSystemFont,"Segoe UI",sans-serif;text-align:center}
h1{color:${if (ok) "#82f5ca" else "#ffb4aa"};font-size:22px}
p{color:#9fb0c3}
</style>
</head>
<body>
<h1>${if (ok) "已发送到电视" else "提交失败"}</h1>
<p>${escapeHtml(message)}</p>
</body>
</html>
""".trimIndent()

class PhoneLoginServer(
    private val token: String,
    private val defaultServer: String,
    private val defaultUser: String,
    private val submit: (PhoneLogin) -> Unit,
) : Closeable {
    private val socket = ServerSocket(0, 8, InetAddress.getByName("0.0.0.0"))
    val port: Int get() = socket.localPort
    private val pool = Executors.newCachedThreadPool()
    @Volatile private var closed = false
    private val worker = Thread {
        while (!closed) {
            val client = runCatching { socket.accept() }.getOrNull() ?: break
            pool.execute {
                runCatching { handle(client) }
                runCatching { client.close() }
            }
        }
    }.apply { isDaemon = true; start() }

    override fun close() {
        closed = true
        runCatching { socket.close() }
        pool.shutdownNow()
    }

    private fun handle(client: Socket) {
        client.soTimeout = 5_000
        val input = client.getInputStream().buffered()
        val head = readHead(input) ?: return
        val lines = head.split("\r\n")
        val request = lines.first().split(' ')
        if (request.size < 2) return respond(client, 400, "text/plain; charset=utf-8", "Bad request")
        val method = request[0]
        val path = request[1].substringBefore('?')
        val headers = lines.drop(1).mapNotNull { line ->
            val index = line.indexOf(':')
            if (index <= 0) null
            else line.substring(0, index).trim().lowercase() to line.substring(index + 1).trim()
        }.toMap()
        if (path == "/favicon.ico") return respond(client, 204, "text/plain", "")
        if (path != "/$token" && path != "/$token/submit") {
            return respond(client, 404, "text/plain; charset=utf-8", "Not found")
        }
        if (method == "GET" && path == "/$token") {
            return respond(client, 200, "text/html; charset=utf-8",
                phoneFormHtml(token, defaultServer, defaultUser))
        }
        if (method == "POST" && path == "/$token/submit") {
            val length = headers["content-length"]?.toIntOrNull()?.coerceIn(0, 16 * 1024) ?: 0
            val body = String(readBody(input, length), Charsets.UTF_8)
            val credentials = parsePhoneForm(body)
                ?: return respond(client, 400, "text/html; charset=utf-8",
                    phoneDoneHtml(false, "请填写服务器地址和用户名"))
            runCatching { submit(credentials) }
            return respond(client, 200, "text/html; charset=utf-8",
                phoneDoneHtml(true, "请在电视上查看登录结果，可以关闭此页面"))
        }
        respond(client, 405, "text/plain; charset=utf-8", "Method not allowed")
    }

    private fun readHead(input: InputStream): String? {
        val bytes = ArrayList<Byte>(256)
        var matched = 0
        while (bytes.size < 8 * 1024) {
            val b = input.read()
            if (b < 0) return null
            bytes.add(b.toByte())
            matched = when {
                (matched == 0 || matched == 2) && b == '\r'.code -> matched + 1
                (matched == 1 || matched == 3) && b == '\n'.code -> matched + 1
                else -> if (b == '\r'.code) 1 else 0
            }
            if (matched == 4) break
        }
        return String(bytes.toByteArray(), Charsets.UTF_8).trimEnd('\r', '\n')
    }

    private fun readBody(input: InputStream, length: Int): ByteArray {
        val data = ByteArray(length)
        var offset = 0
        while (offset < length) {
            val count = input.read(data, offset, length - offset)
            if (count < 0) break
            offset += count
        }
        return if (offset == length) data else data.copyOf(offset)
    }

    private fun respond(client: Socket, code: Int, type: String, body: String) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        val reason = when (code) {
            200 -> "OK"
            204 -> "No Content"
            400 -> "Bad Request"
            404 -> "Not Found"
            405 -> "Method Not Allowed"
            else -> "Error"
        }
        val out = client.getOutputStream()
        out.write(("HTTP/1.1 $code $reason\r\nContent-Type: $type\r\n" +
            "Content-Length: ${bytes.size}\r\nConnection: close\r\n" +
            "Cache-Control: no-store\r\n\r\n").toByteArray(Charsets.US_ASCII))
        if (bytes.isNotEmpty()) out.write(bytes)
        out.flush()
    }
}

fun newPairingToken(): String = UUID.randomUUID().toString().replace("-", "").take(10)

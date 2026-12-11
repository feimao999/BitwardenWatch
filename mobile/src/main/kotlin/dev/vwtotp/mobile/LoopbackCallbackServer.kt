package dev.vwtotp.mobile

import dev.vwtotp.core.WearPaths
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.ServerSocket
import java.net.SocketException
import java.net.URLDecoder

data class LoopbackResult(
    val code: String? = null,
    val state: String? = null,
    val error: String? = null,
)

/**
 * Tiny localhost loopback HTTP server on ports 8065..8070 (Vaultwarden's supported desktop redirect_uri range).
 * Captures `/identity/connect/oidc-signin` -> `http://localhost:<port>?code=...&state=...` cleanly
 * without conflicting with the official Bitwarden app's `bitwarden://sso-callback`.
 */
class LoopbackCallbackServer {
    private var serverSocket: ServerSocket? = null
    var boundPort: Int = -1
        private set

    fun start(): String {
        stop()
        for (port in 8065..8070) {
            // Wildcard bind accepts both IPv4 127.0.0.1 and IPv6 ::1; non-loopback peers are rejected below.
            val sock = runCatching {
                ServerSocket(port, 4).apply {
                    reuseAddress = true
                    soTimeout = 300_000
                }
            }.getOrNull()
            if (sock != null) {
                serverSocket = sock
                boundPort = port
                return "http://localhost:$port"
            }
        }
        throw IllegalStateException("本地回调端口 8065~8070 均被占用")
    }

    suspend fun awaitCallback(): LoopbackResult? = withContext(Dispatchers.IO) {
        val sock = serverSocket ?: return@withContext null
        try {
            while (!sock.isClosed) {
                val client = sock.accept()
                client.use { s ->
                    if (!s.inetAddress.isLoopbackAddress) return@use
                    s.soTimeout = 5_000
                    val reader = BufferedReader(InputStreamReader(s.getInputStream(), Charsets.UTF_8))
                    val requestLine = reader.readLine().orEmpty()
                    val path = requestLine.split(' ').getOrNull(1).orEmpty()

                    // Ignore browser prefetch / favicon requests
                    if (path.startsWith("/favicon")) {
                        val notFound = "HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                        s.getOutputStream().write(notFound.toByteArray(Charsets.US_ASCII))
                        s.getOutputStream().flush()
                        return@use
                    }

                    val query = path.substringAfter('?', "")
                    val params = parseQuery(query)
                    val result = LoopbackResult(
                        code = params["code"],
                        state = params["state"],
                        error = params["error_description"] ?: params["error"],
                    )

                    val html = """
                        <!DOCTYPE html>
                        <html lang="zh-CN">
                        <head>
                          <meta charset="utf-8" />
                          <meta name="viewport" content="width=device-width, initial-scale=1" />
                          <title>授权完成</title>
                          <style>
                            body { font-family: sans-serif; background: #0f172a; color: #f8fafc;
                                   display: flex; align-items: center; justify-content: center;
                                   min-height: 100vh; margin: 0; text-align: center; padding: 24px; }
                            .btn { display: inline-block; margin-top: 16px; padding: 12px 24px;
                                   background: #2563eb; color: #fff; text-decoration: none;
                                   border-radius: 10px; font-weight: bold; }
                          </style>
                        </head>
                        <body>
                          <div>
                            <h2>✅ Authentik 授权已接收</h2>
                            <p>正在自动返回「BitwardenWatch 配对」继续二步验证...</p>
                            <a class="btn" href="${WearPaths.APP_RETURN_URI}">立即返回 App</a>
                          </div>
                          <script>
                            setTimeout(function() { window.location.replace("${WearPaths.APP_RETURN_URI}"); }, 150);
                          </script>
                        </body>
                        </html>
                    """.trimIndent()
                    val bodyBytes = html.toByteArray(Charsets.UTF_8)
                    val resp = buildString {
                        append("HTTP/1.1 200 OK\r\n")
                        append("Content-Type: text/html; charset=utf-8\r\n")
                        append("Content-Length: ").append(bodyBytes.size).append("\r\n")
                        append("Connection: close\r\n\r\n")
                    }
                    s.getOutputStream().write(resp.toByteArray(Charsets.US_ASCII))
                    s.getOutputStream().write(bodyBytes)
                    s.getOutputStream().flush()

                    if (!result.code.isNullOrBlank() || !result.error.isNullOrBlank()) {
                        return@withContext result
                    }
                }
            }
            null
        } catch (_: SocketException) {
            null
        } catch (_: Exception) {
            null
        } finally {
            stop()
        }
    }

    fun stop() {
        runCatching { serverSocket?.close() }
        serverSocket = null
        boundPort = -1
    }

    private fun parseQuery(rawQuery: String): Map<String, String> {
        if (rawQuery.isBlank()) return emptyMap()
        val map = mutableMapOf<String, String>()
        for (pair in rawQuery.split('&')) {
            val idx = pair.indexOf('=')
            if (idx > 0) {
                val k = URLDecoder.decode(pair.substring(0, idx), Charsets.UTF_8.name())
                val v = URLDecoder.decode(pair.substring(idx + 1), Charsets.UTF_8.name())
                map[k] = v
            }
        }
        return map
    }
}

package uz.arion.ai

import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
import kotlin.concurrent.thread

/**
 * Tiny loopback-only HTTP endpoint owned by ARION.
 * It binds exclusively to 127.0.0.1 and exposes health/model status, never the LAN.
 */
class ArionLocalHttpServer(private val core: ArionBpeNeuralCore, private val port: Int = 18765) {
    @Volatile private var server: ServerSocket? = null
    @Volatile private var active = false

    fun isRunning(): Boolean = active

    @Synchronized
    fun start() {
        if (active) return
        thread(name = "arion-local-http", isDaemon = true) {
            try {
                ServerSocket(port, 8, InetAddress.getByName("127.0.0.1")).use { socket ->
                    server = socket
                    active = true
                    while (active && !socket.isClosed) {
                        val client = try { socket.accept() } catch (_: Exception) { break }
                        thread(name = "arion-local-http-client", isDaemon = true) {
                            handle(client)
                        }
                    }
                }
            } catch (_: Exception) {
                active = false
                server = null
            } finally {
                active = false
                server = null
            }
        }
    }

    @Synchronized
    fun stop() {
        active = false
        runCatching { server?.close() }
        server = null
    }

    private fun handle(client: Socket) {
        client.use { socket ->
            try {
                socket.soTimeout = 3000
                val reader = BufferedReader(InputStreamReader(socket.getInputStream(), StandardCharsets.US_ASCII))
                val request = reader.readLine() ?: return
                val parts = request.split(" ")
                val method = parts.getOrNull(0).orEmpty()
                val path = parts.getOrNull(1).orEmpty()
                while (true) {
                    val line = reader.readLine() ?: break
                    if (line.isEmpty()) break
                }
                val payload = when {
                    method == "GET" && path == "/health" ->
                        """{"service":"ARION local server","status":"ok","bind":"127.0.0.1"}"""
                    method == "GET" && path == "/model/status" ->
                        """{"model":"ARION BPE Neural Core v1","trained":${core.isReady()}}"""
                    else -> """{"error":"Not found. Available: GET /health, GET /model/status"}"""
                }
                val status = if (method == "GET" && (path == "/health" || path == "/model/status")) "200 OK" else "404 Not Found"
                val bytes = payload.toByteArray(StandardCharsets.UTF_8)
                val header = "HTTP/1.1 $status\r\nContent-Type: application/json; charset=utf-8\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n"
                socket.getOutputStream().apply {
                    write(header.toByteArray(StandardCharsets.US_ASCII))
                    write(bytes)
                    flush()
                }
            } catch (_: Exception) {
                // A local client disconnect must not stop ARION.
            }
        }
    }
}

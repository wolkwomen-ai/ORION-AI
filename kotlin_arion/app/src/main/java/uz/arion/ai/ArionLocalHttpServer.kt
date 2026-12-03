package uz.arion.ai

import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
import kotlin.concurrent.thread

/**
 * Loopback-only HTTP endpoint owned by ARION.
 * It binds exclusively to 127.0.0.1 and never exposes the model to the LAN.
 */
class ArionLocalHttpServer(
    private val core: ArionBpeNeuralCore,
    private val port: Int = 18765,
    private val transformer: ArionTinyTransformer? = null,
    private val tokenizer: ArionBpeTokenizer? = null
) {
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
                        thread(name = "arion-local-http-client", isDaemon = true) { handle(client) }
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
                socket.soTimeout = 10_000
                val input = BufferedInputStream(socket.getInputStream())
                val headerBytes = ByteArrayOutputStream()
                var matched = 0
                val delimiter = byteArrayOf(13, 10, 13, 10)
                while (headerBytes.size() < 16 * 1024 && matched < delimiter.size) {
                    val value = input.read()
                    if (value < 0) return
                    headerBytes.write(value)
                    matched = when {
                        value == delimiter[matched].toInt() -> matched + 1
                        value == 13 -> 1
                        else -> 0
                    }
                }
                if (matched != delimiter.size) {
                    respond(socket, 431, "Request Header Fields Too Large", JSONObject().put("error", "Header hajmi katta."))
                    return
                }
                val headerText = String(headerBytes.toByteArray(), StandardCharsets.US_ASCII)
                val lines = headerText.split("\r\n")
                val request = lines.firstOrNull().orEmpty().split(" ")
                val method = request.getOrNull(0).orEmpty()
                val path = request.getOrNull(1).orEmpty()
                val headers = lines.drop(1).mapNotNull { line ->
                    val at = line.indexOf(':')
                    if (at <= 0) null else line.substring(0, at).trim().lowercase() to line.substring(at + 1).trim()
                }.toMap()
                val payload = when {
                    method == "GET" && path == "/health" ->
                        JSONObject().put("service", "ARION local server").put("status", "ok").put("bind", "127.0.0.1")
                    method == "GET" && path == "/model/status" ->
                        JSONObject().put("model", "ARION BPE Neural Core v1").put("trained", core.isReady())
                    method == "GET" && path == "/transformer/status" -> {
                        val model = transformer
                        JSONObject()
                            .put("model", "ARION Tiny Transformer")
                            .put("available", model != null && tokenizer != null)
                            .put("trained", model?.isFullyTrained() == true)
                            .put("training_steps", model?.fullTrainingStepCount() ?: 0L)
                            .put("description", model?.modelDescription() ?: "Tokenizer yoki Transformer fayli topilmadi.")
                    }
                    method == "POST" && path == "/transformer/generate" -> {
                        val length = headers["content-length"]?.toIntOrNull() ?: -1
                        if (length !in 1..8_192) {
                            respond(socket, 411, "Length Required", JSONObject().put("error", "Content-Length 1–8192 bayt bo‘lishi kerak."))
                            return
                        }
                        val body = ByteArray(length)
                        var offset = 0
                        while (offset < length) {
                            val count = input.read(body, offset, length - offset)
                            if (count < 0) {
                                respond(socket, 400, "Bad Request", JSONObject().put("error", "So‘rov tanasi to‘liq kelmadi."))
                                return
                            }
                            offset += count
                        }
                        val model = transformer
                        val bpe = tokenizer
                        if (model == null || bpe == null || !model.isFullyTrained()) {
                            respond(socket, 503, "Service Unavailable", JSONObject().put("error", "Transformer hali to‘liq o‘qitilmagan."))
                            return
                        }
                        val requestJson = runCatching { JSONObject(String(body, StandardCharsets.UTF_8)) }.getOrElse {
                            respond(socket, 400, "Bad Request", JSONObject().put("error", "JSON formati noto‘g‘ri."))
                            return
                        }
                        val prompt = requestJson.optString("prompt", "").trim()
                        if (prompt.isBlank()) {
                            respond(socket, 400, "Bad Request", JSONObject().put("error", "prompt bo‘sh bo‘lmasligi kerak."))
                            return
                        }
                        val promptIds = bpe.encode(prompt).takeLast(64).toIntArray()
                        if (promptIds.isEmpty()) {
                            respond(socket, 400, "Bad Request", JSONObject().put("error", "Prompt tokenlarga ajratilmadi."))
                            return
                        }
                        val maxTokens = requestJson.optInt("max_tokens", 16).coerceIn(1, 32)
                        val generated = model.generate(promptIds, maxTokens)
                        val answer = bpe.decode(generated.copyOfRange(promptIds.size, generated.size))
                        JSONObject()
                            .put("text", answer)
                            .put("model", "ARION Tiny Transformer")
                            .put("experimental", true)
                            .put("warning", "Bu kichik tajriba modeli; javob fakt sifatida tasdiqlanmagan.")
                    }
                    method == "POST" && path == "/generate" -> {
                        val length = headers["content-length"]?.toIntOrNull() ?: -1
                        if (length !in 1..16_384) {
                            respond(socket, 411, "Length Required", JSONObject().put("error", "Content-Length 1–16384 bayt bo‘lishi kerak."))
                            return
                        }
                        val body = ByteArray(length)
                        var offset = 0
                        while (offset < length) {
                            val count = input.read(body, offset, length - offset)
                            if (count < 0) {
                                respond(socket, 400, "Bad Request", JSONObject().put("error", "So‘rov tanasi to‘liq kelmadi."))
                                return
                            }
                            offset += count
                        }
                        if (!core.isReady()) {
                            respond(socket, 503, "Service Unavailable", JSONObject().put("error", "Model hali o‘qitilmagan."))
                            return
                        }
                        val requestJson = runCatching { JSONObject(String(body, StandardCharsets.UTF_8)) }.getOrElse {
                            respond(socket, 400, "Bad Request", JSONObject().put("error", "JSON formati noto‘g‘ri."))
                            return
                        }
                        val prompt = requestJson.optString("prompt", "").trim()
                        if (prompt.isBlank()) {
                            respond(socket, 400, "Bad Request", JSONObject().put("error", "prompt bo‘sh bo‘lmasligi kerak."))
                            return
                        }
                        val maxTokens = requestJson.optInt("max_tokens", 120).coerceIn(8, 160)
                        val generated = core.generate(prompt, maxTokens)
                        JSONObject().put("text", generated).put("model", "ARION BPE Neural Core v1")
                    }
                    else -> {
                        respond(socket, 404, "Not Found", JSONObject().put("error", "Mavjud: GET /health, GET /model/status, GET /transformer/status, POST /generate, POST /transformer/generate"))
                        return
                    }
                }
                respond(socket, 200, "OK", payload)
            } catch (_: Exception) {
                // A local client disconnect must not stop ARION.
            }
        }
    }

    private fun respond(socket: Socket, code: Int, reason: String, json: JSONObject) {
        val bytes = json.toString().toByteArray(StandardCharsets.UTF_8)
        val header = "HTTP/1.1 $code $reason\r\nContent-Type: application/json; charset=utf-8\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n"
        val output = BufferedOutputStream(socket.getOutputStream())
        output.write(header.toByteArray(StandardCharsets.US_ASCII))
        output.write(bytes)
        output.flush()
    }
}

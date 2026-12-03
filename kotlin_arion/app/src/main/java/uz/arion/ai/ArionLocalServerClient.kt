package uz.arion.ai

import android.content.Context
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Connector to the ARION Termux server running on this same phone.
 * The server listens on 127.0.0.1 only. Pairing token is kept in Android Keystore vault.
 */
class ArionLocalServerClient(context: Context) {
    private val vault = ArionPrivateStore(context.applicationContext)
    private val baseUrl = "http://127.0.0.1:8765"

    fun savePairingToken(token: String) {
        require(token.trim().length >= 32) { "Server tokeni noto‘g‘ri" }
        vault.put("termux_server_token", token.trim())
    }

    fun clearPairingToken() = vault.remove("termux_server_token")

    fun isPaired(): Boolean = !vault.get("termux_server_token").isNullOrBlank()

    fun health(): JSONObject = request("/health", authenticated = false)

    fun status(): JSONObject = request("/v1/status", authenticated = true)

    fun report(): JSONObject = request("/v1/report", authenticated = true)

    private fun request(path: String, authenticated: Boolean): JSONObject {
        val connection = (URL(baseUrl + path).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 2500
            readTimeout = 4000
            setRequestProperty("Accept", "application/json")
            if (authenticated) {
                val token = vault.get("termux_server_token")
                    ?: throw IllegalStateException("Termux server bilan juftlanmagan")
                setRequestProperty("Authorization", "Bearer $token")
            }
        }
        try {
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (code !in 200..299) throw IllegalStateException("Lokal server xatosi ($code): $body")
            return JSONObject(body)
        } finally {
            connection.disconnect()
        }
    }
}

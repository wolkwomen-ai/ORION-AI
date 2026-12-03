package uz.arion.ai

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.os.Build
import android.os.IBinder
import java.io.File
import kotlin.concurrent.thread

/**
 * Keeps ARION's loopback-only local HTTP endpoint alive independently of Activity recreation.
 * Android may still stop the process under severe resource or user force-stop conditions.
 */
class ArionLocalServerService : Service() {
    companion object {
        const val ACTION_START = "uz.arion.ai.action.LOCAL_SERVER_START"
        const val ACTION_RESTART = "uz.arion.ai.action.LOCAL_SERVER_RESTART"
        const val ACTION_STOP = "uz.arion.ai.action.LOCAL_SERVER_STOP"
        private const val CHANNEL_ID = "arion_local_server"
        private const val NOTIFICATION_ID = 5402
        private const val PREFS = "arion_local_service"
        private const val KEY_RUNNING = "running"
    }

    @Volatile private var localServer: ArionLocalHttpServer? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopLocalServer()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_RESTART -> stopLocalServer()
        }

        startForeground(NOTIFICATION_ID, buildNotification())
        if (localServer == null) {
            val core = ArionBpeNeuralCore(File(filesDir, "arion_neural/arion-phone-bpe.arn"), File(filesDir, "arion_neural/arion-tokenizer.bpe"))
            val tokenizerFile = File(filesDir, "arion_neural/arion-tokenizer.bpe")
            val transformerFile = File(filesDir, "arion_neural/arion-transformer.arn")
            val tokenizer = runCatching {
                if (tokenizerFile.isFile && transformerFile.isFile) ArionBpeTokenizer.load(tokenizerFile) else null
            }.getOrNull()
            val transformer = if (tokenizer != null) runCatching {
                ArionTinyTransformer(transformerFile, tokenizerFile, tokenizer.vocabularySize, 64)
            }.getOrNull() else null
            val server = ArionLocalHttpServer(core, transformer = transformer, tokenizer = tokenizer)
            localServer = server
            server.start()
            thread(name = "arion-server-health-check", isDaemon = true) {
                repeat(30) {
                    if (localServer !== server) return@thread
                    if (server.isRunning()) {
                        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean(KEY_RUNNING, true).apply()
                        return@thread
                    }
                    Thread.sleep(100)
                }
                if (localServer === server) {
                    getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean(KEY_RUNNING, false).apply()
                }
            }
        }
        return START_STICKY
    }

    private fun buildNotification(): Notification {
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        return builder
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle("ARION mahalliy serveri")
            .setContentText("Telefon ichidagi AI serveri faol")
            .setOngoing(true)
            .setCategory(Notification.CATEGORY_SERVICE)
            .build()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "ARION mahalliy serveri",
                NotificationManager.IMPORTANCE_LOW
            ).apply { description = "ARION telefon ichidagi mahalliy server holati" }
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    private fun stopLocalServer() {
        runCatching { localServer?.stop() }
        localServer = null
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean(KEY_RUNNING, false).apply()
    }

    override fun onDestroy() {
        stopLocalServer()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}

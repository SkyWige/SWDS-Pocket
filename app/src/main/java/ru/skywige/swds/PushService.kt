package ru.skywige.swds

import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.os.Build
import android.os.IBinder
import androidx.core.content.ContextCompat
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.io.IOException
import java.util.concurrent.ThreadLocalRandom

/**
 * Постоянное соединение с SWDS (Server-Sent Events): уведомления, вопросы, файлы, буфер обмена
 * приходят мгновенно. При обрыве — переподключение с паузой; при появлении сети — сразу.
 */
class PushService : Service() {
    @Volatile private var running = false
    @Volatile private var conn: HttpURLConnection? = null
    private var thread: Thread? = null
    private val wake = Object()
    private var netCb: ConnectivityManager.NetworkCallback? = null
    private var lastText = ""
    private val mainH = android.os.Handler(android.os.Looper.getMainLooper())
    private val folderRun = Runnable { if (Prefs(this).syncRules.length() > 0) SyncWorker.now(this, "folders") }
    /** Появилось новое фото или файл — через минуту синхронизируем папки, не дожидаясь планового запуска. */
    private val filesObserver = object : android.database.ContentObserver(mainH) {
        override fun onChange(selfChange: Boolean) {
            mainH.removeCallbacks(folderRun)
            mainH.postDelayed(folderRun, 60_000)
        }
    }
    private val powerRx = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) { reportAsync(1500) }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val n = Notifier.service(this, "Подключение…")
        if (Build.VERSION.SDK_INT >= 29) startForeground(Notifier.ID_SERVICE, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        else startForeground(Notifier.ID_SERVICE, n)
        val cm = getSystemService(ConnectivityManager::class.java)
        netCb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                kick(reconnect = true)
                ConnectionManager.retryNow()
                if (Prefs(this@PushService).subEnabled) SubKick.soon(this@PushService)   // связь появилась — слить офлайн-правки
            }
            override fun onLost(network: Network) {
                // Сам обрыв будет зафиксирован циклом SSE. Не считаем один и тот же обрыв дважды.
                kick(reconnect = true)
            }
        }
        runCatching { cm.registerDefaultNetworkCallback(netCb!!) }
        val f = IntentFilter().apply {
            addAction(Intent.ACTION_POWER_CONNECTED); addAction(Intent.ACTION_POWER_DISCONNECTED)
        }
        runCatching { ContextCompat.registerReceiver(this, powerRx, f, ContextCompat.RECEIVER_EXPORTED) }
        runCatching { contentResolver.registerContentObserver(android.provider.MediaStore.Files.getContentUri("external"), true, filesObserver) }
    }

    private fun reportAsync(delayMs: Long = 0) {
        PocketExecutors.execute("device-report") {
            if (delayMs > 0) Thread.sleep(delayMs)
            runCatching { Device.send(this) }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val p = Prefs(this)
        if (!p.paired || !p.persistentPush) { stopSelf(); return START_NOT_STICKY }
        if (intent?.getBooleanExtra("reconnect", false) == true) kick(reconnect = true)
        if (thread?.isAlive != true) {
            running = true
            thread = Thread({ loop() }, "swds-push").also { it.start() }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        running = false
        runCatching { conn?.disconnect() }
        kick(false)
        netCb?.let { runCatching { getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(it) } }
        runCatching { unregisterReceiver(powerRx) }
        runCatching { contentResolver.unregisterContentObserver(filesObserver) }
        mainH.removeCallbacks(folderRun)
        super.onDestroy()
    }

    private fun kick(reconnect: Boolean) {
        if (reconnect) runCatching { conn?.disconnect() }
        synchronized(wake) { wake.notifyAll() }
    }

    private fun status(text: String) {
        if (text == lastText) return
        lastText = text
        Notifier.post(this, Notifier.ID_SERVICE, Notifier.service(this, text))
    }

    private fun loop() {
        var backoff = 2L
        var firstConnect = true
        while (running) {
            val p = Prefs(this)
            if (!p.paired) { stopSelf(); return }
            try {
                if (firstConnect) {
                    runCatching { Events.catchUp(this) }
                    firstConnect = false
                }
                stream()
                backoff = 2
            } catch (e: ApiException) {
                if (e.status == 401) {
                    status("Телефон отвязан от сервера")
                    p.unpair(); stopSelf(); return
                }
                ConnectionManager.streamFailed(this, e.message ?: "Ошибка соединения")
                status("Нет связи с SWDS · повторное подключение")
            } catch (e: Exception) {
                ConnectionManager.streamFailed(this, e.message ?: "Поток событий прерван")
                status("Нет связи с SWDS · повторное подключение")
            }
            if (!running) break
            val jitter = ThreadLocalRandom.current().nextLong(0, maxOf(1, backoff / 3))
            synchronized(wake) { runCatching { wake.wait((backoff + jitter) * 1000) } }
            backoff = minOf((backoff * 2), 90)
            firstConnect = firstConnect || backoff > 30
        }
    }

    private fun stream() {
        val after = Prefs(this).lastQueueId
        Api.withServer(this, "/modules/mobile/api/stream?after=$after", "GET", 10000, 75000) { c ->
            conn = c
            try {
                c.setRequestProperty("Accept", "text/event-stream")
                val code = c.responseCode
                if (code == 401 || code == 403) throw ApiException("Нет доступа", 401)
                if (code >= 400) throw ApiException("Ошибка $code", code)
                val connectedUrl = c.url
                val server = "${connectedUrl.protocol}://${connectedUrl.authority}"
                // Api.withServer может подключить резервный адрес. Запоминаем именно тот,
                // который реально открыл SSE, а не прежний activeServer.
                Prefs(this).activeServer = server
                ServerTrust.pinIfMissing(this, server, c)
                status("На связи · ${server.substringAfter("://")}")
                ConnectionManager.streamConnected(this, server)
                reportAsync()
                PocketExecutors.execute("flush-pending") {
                    runCatching { if (OfflineQueue.count(this) > 0) OfflineQueue.flush(this) }
                    runCatching { FeedStore.flush(this) }
                }
                Prefs(this).lastStreamOk = System.currentTimeMillis()
                BufferedReader(InputStreamReader(c.inputStream, Charsets.UTF_8)).use { r ->
                    val data = StringBuilder()
                    while (running) {
                        val line = r.readLine() ?: break
                        when {
                            line.isEmpty() -> {
                                if (data.isNotEmpty()) {
                                    runCatching { Events.handle(this, JSONObject(data.toString())) }
                                    data.setLength(0)
                                }
                                Prefs(this).lastStreamOk = System.currentTimeMillis()
                            }
                            line.startsWith("data:") -> data.append(line.substring(5).trim())
                            line.startsWith(":") -> Prefs(this).lastStreamOk = System.currentTimeMillis()
                        }
                    }
                }
                if (running) throw IOException("Поток событий завершился")
            } finally {
                runCatching { c.disconnect() }
                if (conn === c) conn = null
            }
        }
    }

    companion object {
        fun start(ctx: Context, reconnect: Boolean = false) {
            val p = Prefs(ctx)
            if (!p.paired || !p.persistentPush) return
            val i = Intent(ctx, PushService::class.java).putExtra("reconnect", reconnect)
            try {
                if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i) else ctx.startService(i)
            } catch (e: Exception) {
                // из фона Android 12+ не даёт запустить службу — сработает WorkManager
                SyncWorker.now(ctx, "pending")
            }
        }

        fun stop(ctx: Context) {
            ctx.stopService(Intent(ctx, PushService::class.java))
        }
    }
}

package ru.skywige.swds

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.os.Build
import android.util.Log
import org.json.JSONObject
import java.net.HttpURLConnection
import java.security.cert.CertificateException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.ThreadLocalRandom
import java.util.concurrent.TimeUnit

/** Состояние именно связи с SWDS, а не просто наличия интернета на телефоне. */
enum class ConnectionPhase { UNKNOWN, CONNECTING, ONLINE, DEGRADED, OFFLINE, LOCAL, RECOVERING, AUTH_ERROR, TRUST_ERROR, UNPAIRED }

data class ConnectionSnapshot(
    val phase: ConnectionPhase = ConnectionPhase.UNKNOWN,
    val server: String = "",
    val latencyMs: Long = -1,
    val checkedAt: Long = 0,
    val lastSuccessAt: Long = 0,
    val failures: Int = 0,
    val detail: String = ""
) {
    fun json(): JSONObject = JSONObject()
        .put("phase", phase.name.lowercase())
        .put("server", server)
        .put("latency_ms", latencyMs)
        .put("checked_at", checkedAt)
        .put("last_success_at", lastSuccessAt)
        .put("failures", failures)
        .put("detail", detail)
}

/** Один центр мониторинга, повторов и публикации статуса для WebView и фоновых служб. */
object ConnectionManager {
    private val lock = Any()
    private val listeners = CopyOnWriteArrayList<(ConnectionSnapshot) -> Unit>()
    private val scheduler = ScheduledThreadPoolExecutor(1) { r -> Thread(r, "swds-connection").apply { isDaemon = true } }
    @Volatile private var current = ConnectionSnapshot()
    @Volatile private var app: Context? = null
    private var running = false
    private var scheduled: ScheduledFuture<*>? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    @Volatile private var failures = 0
    private var backoffSeconds = 2L
    private var lastDiscoveryAt = 0L

    fun snapshot(): ConnectionSnapshot = current

    fun observe(listener: (ConnectionSnapshot) -> Unit): AutoCloseable {
        listeners.add(listener)
        runCatching { listener(current) }
        return AutoCloseable { listeners.remove(listener) }
    }

    fun start(ctx: Context) {
        synchronized(lock) {
            app = ctx.applicationContext
            if (running) return
            running = true
            val cm = ctx.getSystemService(ConnectivityManager::class.java)
            networkCallback = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    publish(current.copy(phase = ConnectionPhase.RECOVERING, checkedAt = System.currentTimeMillis(), detail = "Сеть доступна, проверяем SWDS"))
                    retryNow()
                }
                override fun onLost(network: Network) {
                    if (current.phase == ConnectionPhase.ONLINE) {
                        publish(current.copy(phase = ConnectionPhase.DEGRADED, checkedAt = System.currentTimeMillis(), detail = "Сетевое подключение изменилось"))
                    }
                    retryNow()
                }
            }
            runCatching {
                if (Build.VERSION.SDK_INT >= 24) cm.registerDefaultNetworkCallback(networkCallback!!)
                else cm.registerNetworkCallback(android.net.NetworkRequest.Builder().build(), networkCallback!!)
            }.onFailure { Log.w("SWDS", "Не удалось подписаться на смену сети", it) }
            scheduleLocked(0)
        }
    }

    fun stop() {
        synchronized(lock) {
            running = false
            scheduled?.cancel(false); scheduled = null
            val cb = networkCallback; networkCallback = null
            if (cb != null) runCatching { app?.getSystemService(ConnectivityManager::class.java)?.unregisterNetworkCallback(cb) }
        }
    }

    fun retryNow() {
        synchronized(lock) {
            if (!running) return
            scheduled?.cancel(false)
            scheduleLocked(0)
        }
    }

    /** SSE подключился: это более сильный сигнал, чем одиночная проверка API. */
    fun streamConnected(ctx: Context, server: String) {
        app = ctx.applicationContext
        failures = 0
        backoffSeconds = 2
        val now = System.currentTimeMillis()
        publish(ConnectionSnapshot(ConnectionPhase.ONLINE, server, 0, now, now, 0, "Поток событий подключён"))
        synchronized(lock) { if (running) { scheduled?.cancel(false); scheduleLocked(25_000) } }
    }

    fun streamFailed(ctx: Context, detail: String) {
        app = ctx.applicationContext
        recordFailure(detail)
        retryNow()
    }

    fun mainFrameFailed(ctx: Context, detail: String) {
        app = ctx.applicationContext
        publish(current.copy(phase = if (failures == 0) ConnectionPhase.DEGRADED else current.phase,
            checkedAt = System.currentTimeMillis(), detail = detail.take(160)))
        retryNow()
    }

    private fun recordFailure(detail: String) {
        failures++
        val p = app?.let { Prefs(it) }
        val phase = when {
            failures < 2 -> ConnectionPhase.DEGRADED
            p?.subEnabled == true -> ConnectionPhase.LOCAL
            else -> ConnectionPhase.OFFLINE
        }
        publish(current.copy(phase = phase, checkedAt = System.currentTimeMillis(), failures = failures,
            detail = detail.take(160).ifEmpty { "Сервер временно недоступен" }))
    }

    private fun scheduleLocked(delayMs: Long) {
        scheduled?.cancel(false)
        scheduled = scheduler.schedule({ probe() }, delayMs.coerceAtLeast(0), TimeUnit.MILLISECONDS)
    }

    private fun scheduleNext(delayMs: Long) = synchronized(lock) {
        if (running) scheduleLocked(delayMs)
    }

    private fun probe() {
        val ctx = app ?: return
        val prefs = Prefs(ctx)
        if (!prefs.paired) {
            publish(ConnectionSnapshot(ConnectionPhase.UNPAIRED, checkedAt = System.currentTimeMillis(), detail = "Телефон не привязан к SWDS"))
            scheduleNext(60_000)
            return
        }
        publish(current.copy(phase = if (failures == 0) ConnectionPhase.CONNECTING else ConnectionPhase.RECOVERING,
            checkedAt = System.currentTimeMillis(), detail = "Проверяем доступность сервера"))

        val candidates = listOfNotNull(prefs.activeServer.takeIf { it.isNotBlank() }) + prefs.servers.filter { it != prefs.activeServer }
        var authFailure = false
        var trustFailure = false
        var serverResponded = false
        var lastError = "Нет ответа от известных адресов"
        for (base in candidates.distinct()) {
            var connection: HttpURLConnection? = null
            val startedAt = System.nanoTime()
            try {
                connection = Api.open(ctx, base, "/modules/mobile/api/hello", "GET", prefs.token, 2200, 2800, allowFirstUse = true)
                val code = connection.responseCode
                val latency = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAt)
                when {
                    code == 200 -> {
                        ServerTrust.pinIfMissing(ctx, base, connection)
                        prefs.activeServer = base
                        failures = 0; backoffSeconds = 2
                        val now = System.currentTimeMillis()
                        publish(ConnectionSnapshot(ConnectionPhase.ONLINE, base, latency, now, now, 0, "Сервер доступен"))
                        scheduleNext(25_000)
                        return
                    }
                    code == 401 || code == 403 -> {
                        ServerTrust.pinIfMissing(ctx, base, connection)
                        authFailure = true; serverResponded = true
                        lastError = "Сервер доступен, но отклонил авторизацию"
                    }
                    code in 200..499 -> {
                        ServerTrust.pinIfMissing(ctx, base, connection)
                        serverResponded = true
                        lastError = "Сервер ответил HTTP $code"
                    }
                    else -> { serverResponded = true; lastError = "Ошибка сервера HTTP $code" }
                }
            } catch (e: Exception) {
                lastError = e.message ?: e.javaClass.simpleName
                val chain = generateSequence(e as Throwable?) { it.cause }
                if (chain.any { cause ->
                        cause is CertificateException ||
                            cause.message.orEmpty().lowercase().let { msg ->
                                "certificate" in msg || "сертификат" in msg || "hostname" in msg || "отпечаток" in msg
                            }
                    }) {
                    trustFailure = true
                    serverResponded = true
                    lastError = "Сертификат сервера не совпадает с сохранённым или не подходит адресу"
                }
            } finally {
                runCatching { connection?.disconnect() }
            }
            if (authFailure) break
        }

        if (authFailure) {
            publish(current.copy(phase = ConnectionPhase.AUTH_ERROR, checkedAt = System.currentTimeMillis(), detail = lastError))
            scheduleNext(60_000)
            return
        }
        if (trustFailure) {
            publish(current.copy(phase = ConnectionPhase.TRUST_ERROR, checkedAt = System.currentTimeMillis(), detail = lastError))
            scheduleNext(60_000)
            return
        }

        // Поиск нового IP выполняется редко и только в фоне, не на каждом неудачном запросе.
        val now = System.currentTimeMillis()
        if (!serverResponded && now - lastDiscoveryAt >= 45_000) {
            lastDiscoveryAt = now
            if (runCatching { Discovery.heal(ctx) }.getOrDefault(false)) {
                scheduleNext(250)
                return
            }
        }

        recordFailure(lastError)
        val delay = if (failures <= 1) 3_000L else {
            val base = backoffSeconds.coerceAtMost(60)
            backoffSeconds = (backoffSeconds * 2).coerceAtMost(60)
            val jitter = ThreadLocalRandom.current().nextLong(0, maxOf(1, base / 3))
            (base + jitter) * 1000
        }
        scheduleNext(delay)
    }

    private fun publish(next: ConnectionSnapshot) {
        val old = current
        current = next
        val changed = old.phase != next.phase || old.server != next.server || old.detail != next.detail ||
            old.failures != next.failures || (old.latencyMs >= 0 && next.latencyMs >= 0 && kotlin.math.abs(old.latencyMs - next.latencyMs) >= 150)
        if (changed) listeners.forEach { listener -> runCatching { listener(next) } }
    }
}

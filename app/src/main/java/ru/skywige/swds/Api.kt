package ru.skywige.swds

import android.content.Context
import android.net.Uri
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import javax.net.ssl.HttpsURLConnection

class ApiException(message: String, val status: Int = 0, val transport: Boolean = false) : IOException(message)

/**
 * HTTP-клиент SWDS. Перебирает адреса сервера (домашняя сеть → внешний адрес) и запоминает рабочий.
 * Авторизация — токен устройства (выдаётся при привязке), заголовок Authorization: Bearer.
 */
object Api {
    const val UA = "SWDSPocket/" + BuildConfig.VERSION_NAME

    fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")

    private fun bases(p: Prefs): List<String> {
        val all = p.servers
        val first = p.activeServer.takeIf { it.isNotEmpty() && it in all }
        return listOfNotNull(first) + all.filter { it != first }
    }

    /** Открыть соединение. Для HTTPS используется системная проверка или закреплённый сертификат SWDS. */
    fun open(ctx: Context, base: String, path: String, method: String, token: String?, timeoutMs: Int = 15000,
             readTimeoutMs: Int = 30000, allowFirstUse: Boolean = false): HttpURLConnection {
        val normalized = base.trimEnd('/')
        val conn = URL(normalized + path).openConnection() as HttpURLConnection
        if (conn is HttpsURLConnection) ServerTrust.configure(ctx.applicationContext, normalized, conn, allowFirstUse)
        conn.requestMethod = method
        conn.connectTimeout = timeoutMs
        conn.readTimeout = readTimeoutMs
        conn.instanceFollowRedirects = false // не пересылаем Bearer-токен на адрес из HTTP-редиректа
        conn.useCaches = false
        conn.setRequestProperty("User-Agent", UA)
        conn.setRequestProperty("Accept", "application/json")
        conn.setRequestProperty("Connection", "keep-alive")
        if (!token.isNullOrEmpty()) conn.setRequestProperty("Authorization", "Bearer $token")
        return conn
    }

    /** Выполнить запрос с перебором адресов. block получает соединение и возвращает результат. */
    fun <T> withServer(ctx: Context, path: String, method: String, timeoutMs: Int = 12000, readTimeoutMs: Int = 30000,
                       block: (HttpURLConnection) -> T): T {
        try {
            return attempt(ctx, path, method, timeoutMs, readTimeoutMs, block)
        } catch (e: ApiException) {
            // ни один адрес не ответил — может, роутер выдал компьютеру новый IP: ищем SWDS в сети и пробуем ещё раз
            if (e.transport && Prefs(ctx).paired && Discovery.heal(ctx)) return attempt(ctx, path, method, timeoutMs, readTimeoutMs, block)
            throw e
        }
    }

    private fun <T> attempt(ctx: Context, path: String, method: String, timeoutMs: Int, readTimeoutMs: Int,
                            block: (HttpURLConnection) -> T): T {
        val p = Prefs(ctx)
        val list = bases(p)
        if (list.isEmpty()) throw ApiException("Телефон не привязан к SWDS")
        var last: Exception? = null
        for (base in list) {
            var conn: HttpURLConnection? = null
            try {
                // Адрес уже был привязан к этому телефону. При первом успешном ответе закрепляем TLS-сертификат.
                conn = open(ctx, base, path, method, p.token, timeoutMs, readTimeoutMs, allowFirstUse = true)
                val r = block(conn)
                ServerTrust.pinIfMissing(ctx, base, conn)
                if (p.activeServer != base) p.activeServer = base
                return r
            } catch (e: ApiException) {
                if (!e.transport || e.status in 400..599) {
                    conn?.let { ServerTrust.pinIfMissing(ctx, base, it) }
                    throw e     // прикладная ошибка или ответ сервера — повтор на другом адресе не поможет
                }
                last = e
            } catch (e: IOException) {
                last = e
            } finally {
                runCatching { conn?.disconnect() }
            }
        }
        throw ApiException("Нет связи с SWDS: " + (last?.message ?: "все адреса недоступны"), transport = true)
    }

    private fun readAll(s: InputStream?): String {
        if (s == null) return ""
        val out = ByteArrayOutputStream()
        s.use { it.copyTo(out) }
        return out.toString("UTF-8")
    }

    private fun result(conn: HttpURLConnection): JSONObject {
        val code = conn.responseCode
        val body = readAll(if (code >= 400) conn.errorStream else conn.inputStream)
        val json = runCatching { JSONObject(body) }.getOrNull()
        if (code == 401 || code == 403) throw ApiException(json?.optString("error")?.takeIf { it.isNotEmpty() }
            ?: "Нет доступа (токен устройства отозван?)", code)
        if (code >= 400) throw ApiException(json?.optString("error")?.takeIf { it.isNotEmpty() } ?: "Ошибка сервера $code", code)
        return json ?: JSONObject().put("ok", true).put("raw", body)
    }

    fun get(ctx: Context, path: String, timeoutMs: Int = 12000): JSONObject =
        withServer(ctx, path, "GET", timeoutMs) { result(it) }

    fun post(ctx: Context, path: String, body: JSONObject? = null, timeoutMs: Int = 12000,
             readTimeoutMs: Int = 60000): JSONObject =
        withServer(ctx, path, "POST", timeoutMs, readTimeoutMs) { conn ->
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            conn.outputStream.use { it.write((body ?: JSONObject()).toString().toByteArray(Charsets.UTF_8)) }
            result(conn)
        }

    /** GET со своими таймаутами: для долгого ожидания событий. */
    fun withServerGet(ctx: Context, path: String, timeoutMs: Int, readTimeoutMs: Int): JSONObject =
        withServer(ctx, path, "GET", timeoutMs, readTimeoutMs) { result(it) }

    /** POST двоичных данных (кадр экрана). */
    fun postBytes(ctx: Context, path: String, data: ByteArray, type: String, timeoutMs: Int, readTimeoutMs: Int): JSONObject =
        withServer(ctx, path, "POST", timeoutMs, readTimeoutMs) { conn ->
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", type)
            conn.setFixedLengthStreamingMode(data.size)
            conn.outputStream.use { it.write(data) }
            result(conn)
        }

    /** Выполнить команду SWDS (как /api/execute). */
    fun execute(ctx: Context, command: String, args: JSONObject = JSONObject()): JSONObject {
        val r = post(ctx, "/api/execute", JSONObject().put("name", command).put("args", args))
        val res = r.optJSONObject("result") ?: JSONObject()
        if (!r.optBoolean("ok", true) || res.optString("status") == "error")
            throw ApiException(r.optString("error").ifEmpty { res.optString("error", "Ошибка команды") })
        return res
    }

    /**
     * Загрузка файла multipart/form-data (поле file + текстовые поля). Потоковая — без чтения в память.
     * onProgress(отправлено, всего) — всего может быть -1.
     */
    fun upload(ctx: Context, path: String, fileName: String, mime: String, size: Long, input: () -> InputStream,
               fields: Map<String, String> = emptyMap(), fileField: String = "file",
               onProgress: ((Long, Long) -> Unit)? = null): JSONObject =
        withServer(ctx, path, "POST", 15000, 300000) { conn ->
            val boundary = "----swds" + System.currentTimeMillis()
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
            conn.setChunkedStreamingMode(256 * 1024)
            conn.outputStream.use { out ->
                for ((k, v) in fields) {
                    out.write("--$boundary\r\nContent-Disposition: form-data; name=\"$k\"\r\n\r\n".toByteArray())
                    out.write(v.toByteArray(Charsets.UTF_8)); out.write("\r\n".toByteArray())
                }
                val safe = fileName.replace("\"", "'").replace("\r", "").replace("\n", "")
                out.write(("--$boundary\r\nContent-Disposition: form-data; name=\"$fileField\"; filename=\"$safe\"\r\n" +
                        "Content-Type: ${mime.ifEmpty { "application/octet-stream" }}\r\n\r\n").toByteArray(Charsets.UTF_8))
                var sent = 0L
                var lastReport = 0L
                input().use { inp ->
                    val buf = ByteArray(128 * 1024)
                    while (true) {
                        val n = inp.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        sent += n
                        if (onProgress != null && sent - lastReport > 256 * 1024) { onProgress(sent, size); lastReport = sent }
                    }
                }
                onProgress?.invoke(sent, size)
                out.write("\r\n--$boundary--\r\n".toByteArray())
            }
            result(conn)
        }

    /** Скачать файл: block получает поток, имя файла (из Content-Disposition) и тип. */
    fun <T> download(ctx: Context, path: String, block: (InputStream, String, String, Long) -> T): T =
        withServer(ctx, path, "GET", 15000, 300000) { conn ->
            val code = conn.responseCode
            if (code >= 400) { result(conn); throw ApiException("Ошибка $code", code) }
            val cd = conn.getHeaderField("Content-Disposition") ?: ""
            val name = Regex("filename\\*=UTF-8''([^;]+)").find(cd)?.groupValues?.get(1)?.let { Uri.decode(it) }
                ?: Regex("filename=\"?([^\";]+)\"?").find(cd)?.groupValues?.get(1)
                ?: path.substringAfterLast('/').substringBefore('?')
            conn.inputStream.use { block(it, name, conn.contentType ?: "application/octet-stream", conn.contentLengthLong) }
        }

    /** Привязка: без токена, по коду с экрана SWDS. */
    fun pair(ctx: Context, base: String, code: String, name: String, model: String): JSONObject {
        val normalized = base.trimEnd('/')
        val conn = open(ctx, normalized, "/modules/mobile/api/pair", "POST", null, 10000, 20000, allowFirstUse = true)
        try {
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            val body = JSONObject().put("code", code.trim()).put("name", name).put("model", model)
                .put("app_version", BuildConfig.VERSION_NAME)
            conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val response = result(conn)
            if (response.optBoolean("ok")) ServerTrust.pinIfMissing(ctx, normalized, conn)
            return response
        } finally {
            runCatching { conn.disconnect() }
        }
    }
}

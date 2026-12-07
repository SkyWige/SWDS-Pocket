package ru.skywige.swds

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Локальная лента событий Pocket. Не сохраняет содержимое буфера обмена и другие секреты. */
object ActivityLog {
    private val lock = Any()
    private const val MAX_ITEMS = 160
    private const val MAX_AGE_MS = 14L * 24 * 60 * 60 * 1000

    private fun file(ctx: Context) = File(ctx.filesDir, "pocket_activity.jsonl")

    fun record(ctx: Context, event: JSONObject) {
        val kind = event.optString("kind")
        val (title, detail) = when (kind) {
            "notification" -> (event.optJSONObject("notification") ?: event).let {
                (it.optString("title").ifEmpty { "Уведомление SWDS" }) to "Получено уведомление"
            }
            "ask" -> "Новый запрос" to "SWDS ожидает ответа"
            "close" -> "Запрос завершён" to event.optString("status", "Обновлён статус запроса")
            "clipboard" -> "Буфер обмена обновлён" to "Текст получен с компьютера"
            "open" -> "Ссылка с компьютера" to "Получена команда открытия ссылки"
            "ring" -> "Поиск телефона" to "Компьютер запросил звуковой сигнал"
            "camera_wake" -> "Камера активирована" to "Получена команда пробуждения камеры"
            "outbox" -> "Новые файлы" to "Файлы готовы к получению"
            "widgets" -> "Виджеты обновлены" to "Получены новые данные виджетов"
            "theme" -> "Тема обновлена" to "Оформление синхронизировано с SWDS"
            "sync" -> "Синхронизация запрошена" to "Сервер запросил обновление данных"
            "sync_folders" -> "Синхронизация папок" to "Сервер запросил синхронизацию"
            "sync_offer" -> "Предложена папка" to "Доступна новая папка компьютера"
            "media_play" -> "Запуск медиа" to "Получена команда воспроизведения"
            "media" -> "Медиа обновлено" to "Получено событие медиаплеера"
            "remote_request" -> "Запрос удалённого доступа" to "Компьютер запросил подключение"
            "remote_end" -> "Удалённый сеанс завершён" to "Соединение закрыто"
            "unpaired" -> "Телефон отвязан" to "Требуется повторная привязка"
            else -> return
        }
        val item = JSONObject()
            .put("id", event.optLong("id", System.currentTimeMillis()))
            .put("kind", kind)
            .put("title", title.take(100))
            .put("detail", detail.take(180))
            .put("time", System.currentTimeMillis())
        synchronized(lock) {
            val f = file(ctx)
            val items = readLocked(f).filter { System.currentTimeMillis() - it.optLong("time", 0) <= MAX_AGE_MS }
            val next = (items + item).takeLast(MAX_ITEMS)
            f.writeText(next.joinToString("\n", postfix = if (next.isEmpty()) "" else "\n") { it.toString() })
        }
    }

    private fun readLocked(f: File): List<JSONObject> = if (!f.exists()) emptyList() else
        runCatching { f.readLines().mapNotNull { line -> if (line.isBlank()) null else runCatching { JSONObject(line) }.getOrNull() } }
            .getOrDefault(emptyList())

    fun list(ctx: Context, limit: Int = 80): JSONArray = synchronized(lock) {
        val f = file(ctx)
        val now = System.currentTimeMillis()
        val items = readLocked(f).filter { now - it.optLong("time", 0) <= MAX_AGE_MS }.takeLast(MAX_ITEMS)
        if (f.exists() && items.size != readLocked(f).size) {
            f.writeText(items.joinToString("\n", postfix = if (items.isEmpty()) "" else "\n") { it.toString() })
        }
        JSONArray(items.takeLast(limit.coerceIn(1, MAX_ITEMS)).asReversed())
    }

    fun clear(ctx: Context) = synchronized(lock) { file(ctx).delete(); Unit }
}

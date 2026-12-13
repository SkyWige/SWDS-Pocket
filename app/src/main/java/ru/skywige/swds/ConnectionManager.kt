package ru.skywige.swds

import android.content.Context
import java.net.HttpURLConnection
import java.io.IOException

internal object ConnectionManager {
    /** Выполнить запрос с перебором адресов. block получает соединение и возвращает результат. */
    fun <T> withServer(ctx: Context, path: String, method: String, timeoutMs: Int = 12000, readTimeoutMs: Int = 30000,
                       block: (HttpURLConnection) -> T): T {
        try {
            return attempt(ctx, path, method, timeoutMs, readTimeoutMs, block)
        } catch (e: ApiException) {
            // ни один адрес не ответил — может, роутер выдал компьютеру новый IP: ищем SWDS в сети и пробуем ещё раз
            if (e.status == 0 && Prefs(ctx).paired && Discovery.heal(ctx)) return attempt(ctx, path, method, timeoutMs, readTimeoutMs, block)
            throw e
        }
    }

    private fun <T> attempt(ctx: Context, path: String, method: String, timeoutMs: Int, readTimeoutMs: Int,
                            block: (HttpURLConnection) -> T): T {
        val p = Prefs(ctx)
        val owner=p.replicaId
        val token=p.token
        if(!ReplicaScope.accepts(owner))throw ApiException("Привязка изменена",409)
        val type=p.transport()
        val list=p.ordered(type)
        if (list.isEmpty()) throw ApiException("Телефон не привязан к SWDS")
        var last: Exception? = null
        for (base in list) {
            try {
                if(owner!=p.replicaId || token!=p.token)throw ApiException("Привязка изменена",409)
                val conn = Api.open(ctx, base, path, method, token, timeoutMs, readTimeoutMs)
                val r = block(conn)
                if(owner!=p.replicaId || token!=p.token)throw ApiException("Привязка изменена",409)
                if (p.activeServer != base) p.activeServer = base
                p.routeResult(type,base,true)
                return r
            } catch (e: javax.net.ssl.SSLException) {
                throw ApiException("Ошибка HTTPS. Проверьте сертификат SWDS и при необходимости повторите привязку.", 495)
            } catch (e: ApiException) {
                if (e.status in 400..599) throw e     // сервер ответил — другой адрес не поможет
                last = e
            } catch (e: IOException) {
                if(owner==p.replicaId)p.routeResult(type,base,false)
                last = e
            }
        }
        throw ApiException("Нет связи с SWDS: " + (last?.message ?: "все адреса недоступны"))
    }

}

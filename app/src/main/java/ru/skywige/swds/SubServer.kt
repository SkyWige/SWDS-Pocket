package ru.skywige.swds

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID


/**
 * Саб-сервер SWDS на телефоне.
 *
 * Телефон держит у себя актуальные данные основного сервера (задачи, покупки, календарь, заметки, траты — за выбранный
 * период) и работает с ними без сети: офлайн-приложение на локальном сервере (LocalServer) читает и пишет сюда.
 * Каждая правка помечается «не отправлено» (dirty) и хранит «базу» — какой запись была при прошлой синхронизации.
 * При появлении связи: сначала отправляем свои правки (сервер сливает их по полям и по уровням), потом забираем
 * чужие изменения с курсора. Уровень телефона (1–3) и период задаются в настройках; уровень 1 означает,
 * что в споре за одно поле правка телефона важнее правки сервера уровня 2+.
 */
class LocalStore private constructor(ctx: Context, val owner: String) : SQLiteOpenHelper(ctx, Prefs(ctx).databaseFor(owner), null, 2) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE records (dataset TEXT NOT NULL, uid TEXT NOT NULL, data TEXT, base TEXT, dirty INTEGER DEFAULT 0,
            deleted INTEGER DEFAULT 0, mtime INTEGER DEFAULT 0, PRIMARY KEY(dataset, uid))""")
        db.execSQL("CREATE TABLE meta (k TEXT PRIMARY KEY, v TEXT)")
        db.execSQL("CREATE TABLE kv (module TEXT NOT NULL, k TEXT NOT NULL, v TEXT, PRIMARY KEY(module, k))")
        onUpgrade(db, 1, 2)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldV: Int, newV: Int) {
        if (oldV < 2) db.execSQL("""CREATE TABLE IF NOT EXISTS media (id INTEGER PRIMARY KEY, title TEXT, artist TEXT, album TEXT,
            media_type TEXT, filename TEXT, path TEXT, size INTEGER DEFAULT 0, duration REAL DEFAULT 0, cover TEXT, added INTEGER)""")
    }

    // ── записи ──
    fun list(ds: String): JSONArray {
        val out = JSONArray()
        readableDatabase.rawQuery("SELECT uid, data, dirty, deleted, mtime FROM records WHERE dataset=? AND deleted=0", arrayOf(ds)).use { c ->
            while (c.moveToNext()) out.put(JSONObject().put("uid", c.getString(0)).put("data", JSONObject(c.getString(1) ?: "{}"))
                .put("dirty", c.getInt(2) == 1).put("mtime", c.getLong(4)))
        }
        return out
    }

    fun get(ds: String, uid: String): JSONObject? =
        readableDatabase.rawQuery("SELECT data, base, dirty, deleted FROM records WHERE dataset=? AND uid=?", arrayOf(ds, uid)).use { c ->
            if (!c.moveToFirst()) null else JSONObject().put("data", c.getString(0)).put("base", c.getString(1))
                .put("dirty", c.getInt(2) == 1).put("deleted", c.getInt(3) == 1)
        }

    /** Правка с телефона: запись становится «не отправлено». */
    @Synchronized
    fun upsertLocal(ds: String, uid0: String?, data: JSONObject, nodeId: String): String {
        val uid = uid0?.takeIf { it.isNotEmpty() } ?: "$nodeId:$ds:${UUID.randomUUID().toString().take(12)}"
        val cv = ContentValues().apply {
            put("dataset", ds); put("uid", uid); put("data", data.toString()); put("dirty", 1); put("deleted", 0)
            put("mtime", System.currentTimeMillis() / 1000)
        }
        val db = writableDatabase
        if (db.update("records", cv, "dataset=? AND uid=?", arrayOf(ds, uid)) == 0) db.insert("records", null, cv)
        return uid
    }

    @Synchronized
    fun deleteLocal(ds: String, uid: String) {
        val db = writableDatabase
        val cur = get(ds, uid) ?: return
        if (!cur.optBoolean("dirty") && (cur.optString("base").isEmpty() || cur.optString("base") == "null")) {
            db.delete("records", "dataset=? AND uid=?", arrayOf(ds, uid))      // сервер о ней не знал — просто стираем
            return
        }
        db.execSQL("UPDATE records SET deleted=1, dirty=1, mtime=? WHERE dataset=? AND uid=?", arrayOf<Any>(System.currentTimeMillis() / 1000, ds, uid))
    }

    /** Состояние после синхронизации: data = base = итог, не «грязная». */
    @Synchronized
    fun acknowledge(ds: String, sent: JSONObject, result: JSONObject) {
        val uid = sent.getString("uid")
        val cur = get(ds, uid) ?: return
        val canonical = result.optString("canonical").ifBlank { uid }
        if (result.optInt("conflicts")>0 || (result.optBoolean("deleted") && !sent.optBoolean("deleted"))) {
            val history = JSONArray(meta("conflict_history") ?: "[]")
            val local=sent.optJSONObject("data") ?: JSONObject()
            val remote=result.optJSONObject("data") ?: JSONObject()
            val entry=JSONObject().put("dataset",ds).put("time",System.currentTimeMillis())
                .put("title",local.optString("title").ifBlank { local.optString("note") }.take(100))
                .put("phone",if(sent.optBoolean("deleted"))"Удалено" else local.toString().take(600))
                .put("merged",if(result.optBoolean("deleted"))"Удалено" else remote.toString().take(600))
            val recent=JSONArray().put(entry)
            for(i in 0 until minOf(history.length(),11)) recent.put(history.getJSONObject(i))
            meta("conflict_history",recent.toString())
        }
        if (cur.optString("data") != sent.optJSONObject("data").toString() ||
            cur.optBoolean("deleted") != sent.optBoolean("deleted")) {
            // Edited during the request. Keep the newer local changes and advance only the merge base.
            writableDatabase.execSQL("UPDATE records SET base=? WHERE dataset=? AND uid=?",
                arrayOf<Any>(result.optJSONObject("data")?.toString() ?: "null", ds, uid))
            return
        }
        applySynced(ds, uid, result.optJSONObject("data"), result.optBoolean("deleted"), canonical)
    }

    @Synchronized
    fun mergeRemote(ds: String, x: JSONObject) {
        val uid = x.getString("uid")
        if (get(ds, uid)?.optBoolean("dirty") == true) return
        val deleted = x.optBoolean("deleted") || x.optBoolean("out_of_window")
        applySynced(ds, uid, if (deleted) null else x.getJSONObject("data"), deleted)
    }

    private fun applySynced(ds: String, uid: String, data: JSONObject?, deleted: Boolean, newUid: String? = null) {
        val db = writableDatabase
        if (newUid != null && newUid != uid) {
            db.delete("records", "dataset=? AND uid=?", arrayOf(ds, newUid))
            db.execSQL("UPDATE records SET uid=? WHERE dataset=? AND uid=?", arrayOf(newUid, ds, uid))
        }
        val u = newUid ?: uid
        if (deleted || data == null) { db.delete("records", "dataset=? AND uid=?", arrayOf(ds, u)); return }
        val cv = ContentValues().apply {
            put("dataset", ds); put("uid", u); put("data", data.toString()); put("base", data.toString()); put("dirty", 0); put("deleted", 0)
            put("mtime", System.currentTimeMillis() / 1000)
        }
        if (db.update("records", cv, "dataset=? AND uid=?", arrayOf(ds, u)) == 0) db.insert("records", null, cv)
    }

    fun dirty(ds: String): List<JSONObject> {
        val out = ArrayList<JSONObject>()
        readableDatabase.rawQuery("SELECT uid, data, base, deleted, mtime FROM records WHERE dataset=? AND dirty=1", arrayOf(ds)).use { c ->
            while (c.moveToNext()) {
                val base = c.getString(2)
                out.add(JSONObject().put("uid", c.getString(0)).put("data", JSONObject(c.getString(1) ?: "{}"))
                    .put("base", if (base.isNullOrEmpty()) JSONObject.NULL else JSONObject(base)).put("deleted", c.getInt(3) == 1)
                    .put("mtime", c.getLong(4)))
            }
        }
        return out
    }

    // Stage pages on disk. A disconnected phone keeps the previous complete view.
    fun startTransfer() {
        writableDatabase.execSQL("CREATE TABLE IF NOT EXISTS staged(uid TEXT PRIMARY KEY, payload TEXT NOT NULL)")
        writableDatabase.delete("staged",null,null)
    }

    private inline fun transaction(block: (SQLiteDatabase)->Unit) {
        val db=writableDatabase
        db.beginTransaction()
        try {
            block(db)
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }

    fun stage(page: JSONArray) = transaction { db ->
        for (i in 0 until page.length()) {
            val row=page.getJSONObject(i)
            val uid=row.getString("uid")
            require(uid.isNotEmpty())
            db.execSQL("INSERT OR REPLACE INTO staged(uid,payload) VALUES(?,?)",arrayOf<Any>(uid,row.toString()))
        }
    }

    @Synchronized
    fun finishTransfer(ds:String,reset:Boolean,cursor:Long,window:String,snapshot:JSONObject?) = transaction { db ->
        if(reset) db.delete("records","dataset=? AND dirty=0",arrayOf(ds))
        db.rawQuery("SELECT payload FROM staged",null).use { c ->
            while(c.moveToNext()) mergeRemote(ds,JSONObject(c.getString(0)))
        }
        if(snapshot!=null) meta("snapshot:$ds",snapshot.toString())
        meta("cursor:$ds",cursor.toString())
        meta("window:$ds",window)
        meta("refreshed:$ds",(System.currentTimeMillis()/1000).toString())
        db.delete("staged",null,null)
    }

    fun counts(): Map<String, IntArray> {
        val m = HashMap<String, IntArray>()
        readableDatabase.rawQuery("SELECT dataset, SUM(CASE WHEN deleted=0 THEN 1 ELSE 0 END), SUM(dirty) FROM records GROUP BY dataset", null).use { c ->
            while (c.moveToNext()) m[c.getString(0)] = intArrayOf(c.getInt(1), c.getInt(2))
        }
        return m
    }

    fun canWrite(ds: String): Boolean {
        if (ds in setOf("inventory","jobs","kufar")) return false
        val list = JSONArray(meta("datasets") ?: "[]")
        for (i in 0 until list.length()) {
            val item = list.getJSONObject(i)
            if (item.optString("name") == ds) return !item.optBoolean("read_only")
        }
        return false
    }

    fun meta(k: String): String? = readableDatabase.rawQuery("SELECT v FROM meta WHERE k=?", arrayOf(k)).use { if (it.moveToFirst()) it.getString(0) else null }
    fun meta(k: String, v: String) { writableDatabase.execSQL("INSERT OR REPLACE INTO meta(k, v) VALUES(?,?)", arrayOf(k, v)) }

    // ── хранилище своих офлайн-модулей ──
    fun kvGet(module: String, k: String): String? =
        readableDatabase.rawQuery("SELECT v FROM kv WHERE module=? AND k=?", arrayOf(module, k)).use { if (it.moveToFirst()) it.getString(0) else null }
    @Synchronized fun kvSet(module: String, k: String, v: String?) {
        if (v == null) writableDatabase.delete("kv", "module=? AND k=?", arrayOf(module, k))
        else writableDatabase.execSQL("INSERT OR REPLACE INTO kv(module, k, v) VALUES(?,?,?)", arrayOf(module, k, v))
    }
    fun kvKeys(module: String): JSONArray {
        val a = JSONArray()
        readableDatabase.rawQuery("SELECT k FROM kv WHERE module=?", arrayOf(module)).use { while (it.moveToNext()) a.put(it.getString(0)) }
        return a
    }

    // ── скачанные медиа ──
    fun mediaList(): JSONArray {
        val a = JSONArray()
        readableDatabase.rawQuery("SELECT id, title, artist, album, media_type, filename, size, duration FROM media ORDER BY added DESC", null).use { c ->
            while (c.moveToNext()) a.put(JSONObject().put("id", c.getLong(0)).put("title", c.getString(1)).put("artist", c.getString(2))
                .put("album", c.getString(3)).put("media_type", c.getString(4)).put("filename", c.getString(5)).put("size", c.getLong(6))
                .put("duration", c.getDouble(7)))
        }
        return a
    }
    fun mediaPath(id: Long): String? = readableDatabase.rawQuery("SELECT path FROM media WHERE id=?", arrayOf(id.toString())).use { if (it.moveToFirst()) it.getString(0) else null }
    fun mediaIds(): JSONArray { val a = JSONArray(); readableDatabase.rawQuery("SELECT id FROM media", null).use { while (it.moveToNext()) a.put(it.getLong(0)) }; return a }
    fun mediaPut(o: JSONObject, path: String, size: Long) {
        val cv = ContentValues().apply {
            put("id", o.optLong("id")); put("title", o.optString("title")); put("artist", o.optString("artist")); put("album", o.optString("album"))
            put("media_type", o.optString("media_type", "audio")); put("filename", o.optString("filename")); put("path", path); put("size", size)
            put("duration", o.optDouble("duration", 0.0)); put("added", System.currentTimeMillis() / 1000)
        }
        writableDatabase.insertWithOnConflict("media", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }
    fun mediaDelete(id: Long) { writableDatabase.delete("media", "id=?", arrayOf(id.toString())) }

    val packRoot: File = File(ctx.filesDir,"replicas/$owner").apply { mkdirs() }
    companion object {
        private val stores = mutableMapOf<String,LocalStore>()
        @Synchronized fun get(ctx: Context): LocalStore {
            val owner=Prefs(ctx).replicaId
            return stores.getOrPut(owner){ LocalStore(ctx.applicationContext,owner) }
        }
    }
}

object SubSync {
    val DATASETS = listOf("tasks", "shopping", "calendar", "notes", "wallet", "inventory", "jobs", "kufar")
    @Volatile var progress = 0
    @Volatile var phase = ""
    @Volatile var checked = 0L
    fun resetStatus() { progress=0; phase=""; checked=0; lastError=""; serverName=""; online=false }
    @Volatile var running = false
    @Volatile var lastError = ""
    @Volatile var serverName = ""
    @Volatile var online = false

    fun nodeId(ctx: Context): String {
        val p = Prefs(ctx)
        return p.subNodeId
    }

    /** Полный цикл: hello → (обновить офлайн-пакет) → отправить своё → забрать чужое. */
    @Synchronized
    fun sync(ctx: Context): JSONObject {
        val p = Prefs(ctx)
        if (!p.subEnabled) return JSONObject().put("ok",false).put("error","Саб-сервер выключен")
        val st = LocalStore.get(ctx)
        if (!p.paired) return JSONObject().put("ok", false).put("error", "Телефон не привязан к SWDS")
        running = true
        phase="Проверяю подключение"; progress=2; lastError=""
        val report = JSONObject()
        try {
            val info = JSONObject().put("model", android.os.Build.MODEL).put("lan", p.subLan).put("port", p.subPort)
            val hi = Api.post(ctx, "/api/sync/hello", JSONObject().put("node_id", nodeId(ctx)).put("name", p.deviceName).put("kind", "pocket")
                .put("level", p.subLevel).put("version", BuildConfig.VERSION_NAME).put("window_days", p.subWindowDays)
                .put("datasets", JSONArray(p.subDatasets)).put("info", info), 8000, 30000)
            val incoming = hi.getJSONObject("server").getString("node_id")
            val previous = st.meta("server")?.let { JSONObject(it).optString("node_id") }.orEmpty()
            check(previous.isEmpty() || incoming == previous) { "Эта копия данных принадлежит другому серверу. Синхронизация остановлена." }
            online = true
            checked=System.currentTimeMillis(); phase="Проверяю версии модулей"; progress=7
            serverName = hi.optJSONObject("server")?.optString("name").orEmpty()
            st.meta("server", hi.optJSONObject("server")?.toString() ?: "{}")
            val avail = HashSet<String>()
            hi.optJSONArray("datasets")?.let { a -> for (i in 0 until a.length()) a.optJSONObject(i)?.optString("name")?.let { avail.add(it) } }
            st.meta("datasets", hi.optJSONArray("datasets")?.toString() ?: "[]")
            val warnings = mutableListOf<String>()
            val missing=p.subDatasets.filter { it !in avail && st.dirty(it).isNotEmpty() }
            if (missing.isNotEmpty()) warnings.add("Сервер не принимает изменения: " + missing.joinToString())
            runCatching { updatePack(ctx, hi.optJSONObject("pack")) }.onFailure {
                warnings.add("Пакет не обновлён: ${it.message}")
            }
            val selected=p.subDatasets.filter { it in avail && it in DATASETS }
            val days=p.subWindowDays
            val date=java.time.LocalDate.now().toString()
            for ((index,ds) in selected.withIndex()) {
                check(st.owner == p.replicaId && p.subEnabled) { "Профиль изменён" }
                try {
                progress=ReplicaPolicy.progress(index,selected.size)
                phase="Отправляю изменения · $ds"
                var sent = 0
                var got = 0
                // 1) своё
                val pendingChanges = st.dirty(ds)
                val writable = st.canWrite(ds)
                if (!writable && pendingChanges.isNotEmpty()) warnings.add("$ds: нет прав на отправку")
                val mine = if (writable) pendingChanges else emptyList()
                for (chunk in mine.chunked(150)) {
                    val r = Api.post(ctx, "/api/sync/push", JSONObject().put("node_id", nodeId(ctx)).put("dataset", ds).put("records", JSONArray(chunk)), 8000, 120000)
                    check(r.optBoolean("ok")) { r.optString("error", "Ошибка отправки") }
                    val res = r.getJSONArray("results")
                    val pending = chunk.associateBy { it.getString("uid") }.toMutableMap()
                    for (i in 0 until res.length()) {
                        val x = res.getJSONObject(i)
                        val original = pending.remove(x.getString("uid")) ?: continue
                        if (x.optString("status") in listOf("", "error") || (!x.optBoolean("deleted") && x.optJSONObject("data") == null)) {
                            warnings.add("$ds: " + x.optString("error", "Запись не подтверждена"))
                            continue
                        }
                        st.acknowledge(ds, original, x)
                        sent++
                    }
                    if (pending.isNotEmpty()) warnings.add("$ds: нет ответа для ${pending.size} записей")
                }
                // 2) чужое
                val reset=ReplicaPolicy.fullRefresh(st.meta("window:$ds"),days,date)
                var cursor = if(reset) 0L else st.meta("cursor:$ds")?.toLongOrNull() ?: 0L
                st.startTransfer()
                while (true) {
                    check(st.owner == p.replicaId && p.subEnabled) { "Обмен остановлен" }
                    phase="Получаю · $ds · $got"
                    val r = Api.post(ctx, "/api/sync/pull", JSONObject().put("node_id",nodeId(ctx)).put("dataset",ds)
                        .put("cursor",cursor).put("window_days",days).put("bounded",true),8000,120000)
                    check(r.optBoolean("ok")) { r.optString("error","Ошибка получения") }
                    val records=r.getJSONArray("records")
                    val next=r.getLong("cursor")
                    val more=r.getBoolean("more")
                    check(ReplicaPolicy.validCursor(cursor,next,more)) { "Курсор не продвинулся: $ds" }
                    st.stage(records)
                    got+=records.length()
                    cursor=next
                    if(!more){
                        st.finishTransfer(ds,reset,cursor,"$days/$date",r.optJSONObject("snapshot"))
                        break
                    }
                }
                report.put(ds, JSONObject().put("sent", sent).put("received", got))
                st.meta("status:$ds","Получено $got · отправлено $sent")
                } catch(e: Exception) {
                    val details = e.message?.take(160) ?: "Ошибка обмена"
                    st.meta("status:$ds",details)
                    if(e is ApiException && (e.status==0 || e.status==401))throw e
                    warnings.add("$ds: $details")
                }
            }
            if (warnings.isNotEmpty()) {
                lastError = warnings.distinct().take(4).joinToString(" · ")
                return JSONObject().put("ok", false).put("error", lastError).put("report", report)
            }
            st.meta("last_sync", (System.currentTimeMillis() / 1000).toString())
            phase="Проверяю резервную копию";progress=96
            if (p.replicaBackup && selected.isNotEmpty()) runCatching { ReplicaBackup.daily(ctx,st) }.onFailure {
                lastError="Обмен завершён, не удалось создать копию: ${it.message}"
                progress=100
                return JSONObject().put("ok",false).put("error",lastError)
            }
            progress=100;phase="Обмен завершён"
            lastError = ""
            return JSONObject().put("ok", true).put("report", report)
                .put("message", "Синхронизировано: " + report.keys().asSequence().joinToString(", ") { k ->
                    val o = report.getJSONObject(k); "$k ⬆${o.optInt("sent")} ⬇${o.optInt("received")}" })
        } catch (e: Exception) {
            online = false
            lastError = e.message ?: "нет связи"
            return JSONObject().put("ok", false).put("error", lastError)
        } finally {
            if (lastError.isNotEmpty()) phase="Есть ошибки"
            running = false
            PocketWidgets.refresh(ctx)
        }
    }

    /** Офлайн-пакет (приложение + свои модули) с основного сервера: обновляется, когда меняется версия. */
    private fun updatePack(ctx: Context, pack: JSONObject?) {
        val ver = pack?.optString("version").orEmpty()
        val st = LocalStore.get(ctx)
        if (ver.isEmpty() || (ver == st.meta("pack_version") && File(OfflinePack.current(st.packRoot), "app/index.html").exists())) return
        val hashes = pack?.optJSONObject("sha256") ?: error("Обновите SWDS на компьютере для установки пакетов v2")
        val expected = hashes.keys().asSequence().associateWith { hashes.getString(it) }
        Api.withServer(ctx, "/api/sync/pack.zip", "GET", 8000, 120000) { conn ->
            try {
                if (conn.responseCode != 200) throw ApiException("pack ${conn.responseCode}", conn.responseCode)
                conn.inputStream.use { OfflinePack.install(st.packRoot, it, expected) }
            } finally { conn.disconnect() }
        }
        st.meta("pack_version", ver)
    }

    fun state(ctx: Context): JSONObject {
        val p = Prefs(ctx)
        val st = LocalStore.get(ctx)
        val counts = st.counts()
        val ds = JSONArray()
        val avail = runCatching { JSONArray(st.meta("datasets") ?: "[]") }.getOrDefault(JSONArray())
        val known = HashMap<String, JSONObject>()
        for (i in 0 until avail.length()) avail.optJSONObject(i)?.let { known[it.optString("name")] = it }
        var dirty = 0
        for (name in p.subDatasets) {
            val c = counts[name] ?: intArrayOf(0, 0)
            dirty += c[1]
            val k = known[name]
            ds.put(JSONObject().put("name", name).put("title", k?.optString("title") ?: name).put("icon", k?.optString("icon") ?: "📦")
                .put("details",st.meta("status:$name")?:"").put("available",k!=null).put("refreshed",st.meta("refreshed:$name")?.toLongOrNull()?:0L).put("count", c[0]).put("dirty", c[1]).put("read_only",!st.canWrite(name)))
        }
        val mods = JSONArray()
        val mdir = File(OfflinePack.current(st.packRoot), "modules")
        mdir.listFiles()?.sortedBy { it.name }?.forEach { d ->
            if (File(d, "index.html").exists()) {
                val meta = runCatching { JSONObject(File(d, "module.json").readText()) }.getOrDefault(JSONObject())
                mods.put(JSONObject().put("id", d.name).put("name", meta.optString("name", d.name)).put("icon", meta.optString("icon", "🧩"))
                    .put("description", meta.optString("description")))
            }
        }
        val server = runCatching { JSONObject(st.meta("server") ?: "{}") }.getOrDefault(JSONObject())
        return JSONObject().put("ok", true).put("node_id", nodeId(ctx)).put("node_name", p.deviceName).put("level", p.subLevel)
            .put("window_days", p.subWindowDays).put("server_name", server.optString("name", serverName)).put("server_level", server.optInt("level", 1))
            .put("conflicts",JSONArray(st.meta("conflict_history")?:"[]"))
            .put("progress",progress).put("phase",phase).put("checked",checked).put("server_online", online && System.currentTimeMillis()-checked < 120000).put("last_sync", st.meta("last_sync")?.toLongOrNull() ?: JSONObject.NULL)
            .put("wallet", if ("wallet" in p.subDatasets) st.meta("snapshot:wallet")?.let { JSONObject(it) } else null)
            .put("dirty", dirty).put("datasets", ds).put("modules", mods).put("media", st.mediaList().length())
            .put("running", running).put("error", lastError).put("pack_version", st.meta("pack_version") ?: "")
    }
}

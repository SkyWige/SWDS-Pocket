package ru.skywige.swds

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/** Local recovery points. Never restore old pending payments or deletions into the live outbox. */
internal object ReplicaBackup {
    private val fields = linkedMapOf(
        "records" to listOf("dataset","uid","data","base","dirty","deleted","mtime"),
        "kv" to listOf("module","k","v"),
        "meta" to listOf("k","v")
    )
    private val pattern = Regex("(auto|manual|undo)-[0-9]+[.]gz")
    private fun files(ctx:Context, st:LocalStore):List<File> =
        File(ctx.noBackupFilesDir,"replica/${st.owner}").listFiles().orEmpty()
            .filter { it.isFile && pattern.matches(it.name) }.sortedByDescending { it.lastModified() }
    fun list(ctx:Context):JSONArray {
        val out=JSONArray()
        for (f in files(ctx,LocalStore.get(ctx))) {
            out.put(JSONObject().put("id",f.name).put("time",f.lastModified()).put("bytes",f.length()))
        }
        return out
    }

    private fun write(ctx:Context,st:LocalStore,kind:String):File = synchronized(st) {
        check(Prefs(ctx).paired && st.owner==Prefs(ctx).replicaId)
        val dir=File(ctx.noBackupFilesDir,"replica/${st.owner}")
        check(dir.isDirectory || dir.mkdirs())
        val target=File(dir,"$kind-${System.currentTimeMillis()}.gz")
        val tmp=File(dir,"temp.part")
        val db=st.writableDatabase
        try {
            var n=0
            db.beginTransactionNonExclusive()
            try {
                GZIPOutputStream(tmp.outputStream()).bufferedWriter().use { out ->
                    out.appendLine("SWDS2:${st.owner}")
                    for ((table,cols) in fields) {
                        val where=if(table=="meta") " WHERE k LIKE 'snapshot:%' OR k='server' OR k='last_sync'" else ""
                        db.rawQuery("SELECT ${cols.joinToString()} FROM $table$where",null).use { c ->
                            while(c.moveToNext()){
                                val entry=JSONArray().put(table)
                                for(i in cols.indices) entry.put(if(c.isNull(i)) JSONObject.NULL else c.getString(i))
                                out.appendLine(entry.toString())
                                n++
                            }
                        }
                    }
                    out.appendLine("END:$n")
                }
                db.setTransactionSuccessful()
            } finally { db.endTransaction() }
            check(tmp.renameTo(target))
            files(ctx,st).filter{it.name.startsWith("$kind-")}.drop(if(kind=="undo")1 else 3).forEach{it.delete()}
            target
        } finally { tmp.delete() }
    }

    fun daily(ctx:Context,st:LocalStore) {
        val last=files(ctx,st).firstOrNull{it.name.startsWith("auto-")}?.lastModified()?:0L
        if(System.currentTimeMillis()-last>=86400000L) write(ctx,st,"auto")
    }

    fun save(ctx:Context):JSONObject {
        check(!SubSync.running) { "Дождитесь окончания обмена" }
        return synchronized(SubSync){
            val saved=write(ctx,LocalStore.get(ctx),"manual")
            JSONObject().put("ok",true).put("bytes",saved.length())
        }
    }

    fun restore(ctx:Context,id:String):JSONObject {
        check(!SubSync.running) { "Дождитесь окончания обмена" }
        return synchronized(SubSync) {
            val st=LocalStore.get(ctx)
            val file=files(ctx,st).firstOrNull{it.name==id}?:error("Копия не найдена")
            synchronized(st){
                val db=st.writableDatabase
                var count=0
                var skipped=0
                GZIPInputStream(file.inputStream()).bufferedReader().use { input ->
                    check(input.readLine()=="SWDS2:${st.owner}") { "Другая привязка" }
                    write(ctx,st,"undo")
                    db.beginTransaction()
                    try {
                        db.delete("records","dirty=0",null)
                        db.delete("meta","k LIKE 'cursor:%' OR k LIKE 'window:%' OR k LIKE 'snapshot:%' OR k LIKE 'refreshed:%' OR k='last_sync'",null)
                        db.delete("kv",null,null)
                        while(true) {
                            val line=input.readLine()?:error("Неполная резервная копия")
                            if(line=="END:$count") break
                            val row=JSONArray(line)
                            val table=row.getString(0)
                            val cols=fields[table]?:error("Неизвестный раздел")
                            check(row.length()==cols.size+1)
                            count++
                            if(table=="records" && row.getInt(5)==1){
                                skipped++
                                continue
                            }
                            if(table=="meta"){
                                val key=row.getString(1)
                                check(key.startsWith("snapshot:") || key=="server" || key=="last_sync")
                                if(key=="server"){
                                    val previous=st.meta("server")?.let{JSONObject(it).optString("node_id")}.orEmpty()
                                    check(previous.isBlank() || previous==JSONObject(row.getString(2)).getString("node_id"))
                                    if(st.meta("server")!=null)continue
                                }
                            }
                            val values=android.content.ContentValues(cols.size)
                            cols.forEachIndexed { i,col ->
                                if (row.isNull(i+1)) values.putNull(col) else values.put(col,row.getString(i+1))
                            }
                            if (table=="records" && st.get(row.getString(1),row.getString(2))?.optBoolean("dirty")==true) {
                                skipped++
                                continue
                            }
                            db.insertOrThrow(table,null,values)

                        }
                        check(input.readLine()==null)
                        check(st.owner==Prefs(ctx).replicaId)
                        db.setTransactionSuccessful()
                    }finally{db.endTransaction()}
                }
                SubSync.resetStatus()
                PocketWidgets.refresh(ctx)
                JSONObject().put("ok",true).put("skipped",skipped).put("read",count)
            }
        }
    }
}

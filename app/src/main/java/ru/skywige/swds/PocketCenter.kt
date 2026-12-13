package ru.skywige.swds

import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.view.WindowManager
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalTime

internal object PocketJournal {
    private const val LIMIT=500
    fun prefs(ctx:Context)=ctx.getSharedPreferences("journal_"+Prefs(ctx).replicaId,Context.MODE_PRIVATE)
    private fun db(st:LocalStore)=st.writableDatabase.apply{
        execSQL("""CREATE TABLE IF NOT EXISTS pocket_events (
          event_id TEXT PRIMARY KEY,stamp INTEGER NOT NULL,source TEXT NOT NULL,level TEXT NOT NULL,
          title TEXT NOT NULL,body TEXT NOT NULL,link TEXT NOT NULL,mode TEXT NOT NULL,seen INTEGER DEFAULT 0)""")
    }
    fun source(n:JSONObject)=PocketRules.channelKey(n.optString("event").substringBefore(".").ifEmpty{n.optString("group")})
    fun delivery(ctx:Context,n:JSONObject):String{
        val p=prefs(ctx)
        val quiet=p.getBoolean("quiet",false) && PocketRules.inQuiet(LocalTime.now().toSecondOfDay()/60,
            p.getInt("from",1380),p.getInt("until",480))
        val m=PocketRules.delivery(n.optString("level"),n.optBoolean("silent"),quiet,p.getString("rule:"+source(n),"normal")?:"normal")
        return if(m=="archive" && !p.getBoolean("history",true))"silent" else m
    }
    @Synchronized fun record(ctx:Context,n:JSONObject,mode:String,owner:String){
        val p=Prefs(ctx)
        if(!p.paired || owner!=p.replicaId || !prefs(ctx).getBoolean("history",true))return
        val st=LocalStore.get(ctx)
        if(st.owner!=owner)return
        val stamp=(n.optDouble("ts",n.optDouble("created",0.0))*1000).toLong().takeIf{it>0}?:System.currentTimeMillis()
        val key=if(n.optInt("progress",-1) in 0..100 && n.optString("group").isNotBlank())
            "progress:"+n.optString("group").take(100) else n.optLong("id").takeIf{it>0}?.toString()?:"t$stamp"
        val link=n.optString("url").takeIf{it.matches(Regex("/modules/[a-z][a-z0-9_]*/window"))} ?: ""
        val sql=db(st)
        val replace=if(mode=="import")"IGNORE" else "REPLACE"
        sql.execSQL("INSERT OR $replace INTO pocket_events(event_id,stamp,source,level,title,body,link,mode,seen) VALUES(?,?,?,?,?,?,?,?,?)",
            arrayOf<Any>(key,stamp,source(n),n.optString("level","info").take(20),n.optString("title").take(200),
                n.optString("body").take(3500),link,mode,if(mode=="import")1 else 0))
        sql.execSQL("DELETE FROM pocket_events WHERE rowid IN (SELECT rowid FROM pocket_events ORDER BY stamp DESC,rowid DESC LIMIT -1 OFFSET $LIMIT)")
    }
    @Synchronized fun read(st:LocalStore):JSONArray{
        val arr=JSONArray()
        db(st).rawQuery("SELECT * FROM pocket_events ORDER BY stamp DESC,rowid DESC LIMIT $LIMIT",null).use{ c->
            val cols=c.columnNames
            while(c.moveToNext()){
                val row=JSONObject()
                for(i in cols.indices)row.put(cols[i],c.getString(i))
                arr.put(row)
            }
        }
        return arr
    }
    @Synchronized fun change(st:LocalStore,id:String,clear:Boolean){
        val sql=db(st)
        when {
            clear->sql.delete("pocket_events",null,null)
            id.isBlank()->sql.execSQL("UPDATE pocket_events SET seen=1")
            else->sql.execSQL("UPDATE pocket_events SET seen=1 WHERE event_id=?",arrayOf<Any>(id))
        }
    }
}

class PocketCenterActivity : LocalPageActivity(){
    override val page="center"
    private val owner by lazy{Prefs(this).replicaId}
    override fun onCreate(savedInstanceState:android.os.Bundle?){
        owner
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
    }
    override fun onResume(){
        super.onResume()
        if(!Prefs(this).paired || owner!=Prefs(this).replicaId)finish()
    }
    override fun extraState()=JSONObject().put("tab",intent.getStringExtra("tab")?:"day")
    override fun handle(id:String,method:String,a:JSONObject):JSONObject?{
        val p=Prefs(this)
        if(!p.paired || p.replicaId!=owner)return err("Изменилась привязка. Откройте панель заново")
        val st=LocalStore.get(this)
        if(st.owner!=owner)return err("Сменился профиль")
        val opt=PocketJournal.prefs(this)
        when(method){
            "center_data"->{
                val data=JSONObject()
                val stamps=JSONObject()
                if(p.subEnabled) for(k in p.subDatasets.filter{it in SubSync.DATASETS}){
                    val all=st.list(k)
                    val rows=JSONArray()
                    val allowed=when(k){
                        "tasks"->"title due_date due_time status completed_at"
                        "shopping"->"title list done done_at"
                        "notes"->"title updated_at"
                        "calendar"->"title event_date event_time yearly"
                        "wallet"->"account amount type tx_date category currency note"
                        "inventory"->"name brand model location holder status place_type warranty_until"
                        "jobs"->"title company pay city stage"
                        else->"title address region price currency"
                    }.split(" ")
                    for(i in 0 until all.length()){
                        val row=all.getJSONObject(i)
                        val v=row.getJSONObject("data")
                        val small=JSONObject().put("uid",row.getString("uid")).put("dirty",row.optBoolean("dirty"))
                        for(field in allowed)if(!v.isNull(field))small.put(field,v.optString(field).take(160))
                        rows.put(small)
                    }
                    stamps.put(k,st.meta("refreshed:$k")?.toLongOrNull()?:0L)
                    data.put(k,rows)
                }
                val wallet=if(data.has("wallet"))st.meta("snapshot:wallet")?.let{JSONObject(it)} else null
                val out=JSONObject().put("data",data).put("times",stamps).put("wallet",wallet)
                    .put("last",st.meta("last_sync")?.toLongOrNull()?:0L).put("log",PocketJournal.read(st))
                    .put("options",JSONObject(opt.all)).put("connected",p.lastStreamOk)
                    .put("pending",st.counts().filterKeys{it in p.subDatasets}.values.sumOf{it[1]}+OfflineQueue.count(this))
                    .put("storage",getDatabasePath(p.databaseFor(owner)).length())
                return if(owner==p.replicaId)ok(out) else err("Сменился профиль")
            }
            "center_read"->{PocketJournal.change(st,a.optString("id"),a.optBoolean("clear"));return ok()}
            "center_options"->{
                val e=opt.edit()
                for(k in listOf("quiet","history","private","grouped"))if(a.has(k))e.putBoolean(k,a.optBoolean(k))
                for(k in listOf("from","until"))if(a.has(k))e.putInt(k,a.getInt(k).coerceIn(0,1439))
                if(a.has("source")){
                    val key="rule:"+PocketRules.channelKey(a.getString("source"))
                    when(val m=a.optString("mode")){
                        "silent","archive"->e.putString(key,m)
                        else->e.remove(key)
                    }
                }
                if(a.has("buttons")){
                    val buttons=a.getString("buttons").split(",").distinct()
                    require(buttons.size in 1..3 && buttons.all{it in setOf("day","feed","remote","expense","task","sync","help","note","panel")})
                    e.putString("buttons",buttons.joinToString(","))
                }
                e.apply()
                if(a.has("buttons") && p.persistentPush)PushService.start(this,reconnect=true)
                return ok()
            }
            "center_import"->{
                check(opt.getBoolean("history",true)){"История отключена"}
                val arr=ReplicaScope.runAs(owner){Api.get(this,"/modules/mobile/api/pocket_history").getJSONArray("items")}
                for(i in 0 until minOf(100,arr.length()))PocketJournal.record(this,arr.getJSONObject(i),"import",owner)
                return ok()
            }
            "center_sync"->{SyncWorker.now(this,"all",manual=true);return ok()}
            "center_status"->return ok(JSONObject().put("busy",SubSync.running).put("phase",SubSync.phase)
                .put("progress",SubSync.progress).put("error",SubSync.lastError).put("last",st.meta("last_sync")))
            "center_night"->{
                val stay=a.optBoolean("on")
                main.post{
                    if(stay)window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                }
                return ok()
            }
            "center_sounds"->{
                main.post{startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE,packageName))}
                return ok()
            }
        }
        return super.handle(id,method,a)
    }
}

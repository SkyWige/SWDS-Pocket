package ru.skywige.swds

import android.content.Context
import androidx.work.*
import java.time.LocalDateTime
import java.util.concurrent.TimeUnit

/** This work has no network constraint. Display only reminders from this pairing. */
class ReplicaReminders(ctx:Context, params:WorkerParameters):Worker(ctx,params) {
    override fun doWork():Result {
        val ctx=applicationContext
        val p=Prefs(ctx)
        if (!p.paired || !p.subEnabled || !p.replicaReminders) return Result.success()
        val now=LocalDateTime.now()
        val st=LocalStore.get(ctx)
        if (!androidx.core.app.NotificationManagerCompat.from(ctx).areNotificationsEnabled()) return Result.success()
        for (ds in listOf("tasks","calendar").filter { it in p.subDatasets }) {
            val rows=st.list(ds)
            val task=ds=="tasks"
            for(i in 0 until rows.length()){
                val row=rows.getJSONObject(i)
                val entry=row.getJSONObject("data")
                if(task && entry.optString("status") in setOf("done","completed","cancelled","canceled")) continue
                val date=entry.optString(if(task)"due_date" else "event_date")
                val clock=entry.optString(if(task)"due_time" else "event_time")
                val whenDue=ReplicaPolicy.due(date,clock,entry.optInt("yearly")==1,now)?:continue
                val key="reminded:$ds:"+row.getString("uid")
                if(st.meta(key)==whenDue.toString())continue
                if(st.owner!=p.replicaId || !p.replicaReminders) return Result.success()
                val id=0x40000000 or (key.hashCode() and 0xffffff)
                val section=if(task)"Задачи" else "Календарь"
                Notifier.simple(ctx,id,"$section · ${whenDue.toLocalTime()}",entry.optString("title"),
                    intent=Notifier.openIntent(ctx,"/pocket/local/$ds",id))
                st.meta(key,whenDue.toString())
            }
        }
        return Result.success()
    }
    companion object {
        fun schedule(ctx:Context){
            val p=Prefs(ctx)
            val wm=WorkManager.getInstance(ctx)
            if(!p.replicaReminders || !p.paired || !p.subEnabled){
                wm.cancelUniqueWork("pocket_local_reminders")
                return
            }
            wm.enqueueUniquePeriodicWork("pocket_local_reminders",ExistingPeriodicWorkPolicy.UPDATE,
                PeriodicWorkRequestBuilder<ReplicaReminders>(15, TimeUnit.MINUTES).build())
        }
    }
}

package ru.skywige.swds

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.temporal.ChronoUnit

internal object PocketWidgets {
    private val stack = listOf("calendar","inventory","shopping","sync")
    private val types=setOf("calendar","inventory","shopping","sync","wallet","expense","jobs","kufar","tasks","notes","pastime","album","wellness")
    fun pages(conf:JSONObject):List<String>{
        val arr=conf.optJSONArray("cards")?:return stack
        return (0 until minOf(arr.length(),16)).map{arr.optString(it)}.filter{it in types}.distinct().ifEmpty{stack}
    }
    fun refresh(ctx:Context){
        val app=ctx.applicationContext
        Thread({
            val p=Prefs(app)
            for(id in SwdsWidget.ids(app)){
                if(p.widgetFor(id)?.optString("wid")?.startsWith("local:")==true)
                    runCatching { SwdsWidget.fetch(app,id) }
            }
        },"pocket-widget").start()
    }

    fun build(ctx:Context, conf:JSONObject):JSONObject {
        val p=Prefs(ctx)
        val store=LocalStore.get(ctx)
        val rows=JSONArray()
        val key=conf.getString("wid").substringAfter(":")
        val stack=pages(conf)
        val kind=if(key=="stack")stack[Math.floorMod(conf.optInt("page"),stack.size)] else key
        var route=when(kind){
            "album"->"/modules/media_manager/window?pocket=roulette"
            "pastime"->"/modules/pastime/window"
            "wellness"->"/modules/habits/window"
            "frame"->"/pocket/home"
            "expense"->"/pocket/new/wallet"
            "sync"->"/pocket/sync"
            else->"/pocket/local/$kind"
        }
        fun item(icon:String,title:String,sub:String="",right:String="",action:JSONObject?=null){
            rows.put(JSONObject().put("t","item").put("icon",icon).put("text",title).put("sub",sub)
                .put("right",right).put("action",action?:JSONObject().put("open",route)))
        }
        val stamp=store.meta("last_sync")?.toLongOrNull()?:0L
        val title=when(kind){
            "wallet"->"Кошелёк"
            "album"->"Рулетка альбомов"
            "pastime"->"Чем заняться?"
            "wellness"->"Здоровье и привычки"
            "frame"->"Фоторамка"
            "tasks"->"Задачи"
            "notes"->"Заметки"
            "expense"->"Расход"
            "jobs"->"Вакансии"
            "kufar"->"Kufar"
            "calendar"->"До события"
            "inventory"->"Вне дома"
            "shopping"->"Купить"
            else->"Связь"
        }
        if(key=="stack")item("→","Следующая карточка",right="${conf.optInt("page")%stack.size+1}/${stack.size}",action=JSONObject().put("pocket_next",true))
        if(kind=="album"){
            item("♫","Крутить рулетку","Случайный альбом по порядку · нужен SWDS")
            item("▤","Медиатека",action=JSONObject().put("open","/modules/media_manager/window"))
        }else if(kind=="frame"){
            item("▧","Выберите фото заново")
        }else if(kind=="pastime"){
            val ideas=mutableListOf(
                Triple("Прогуляться без телефона","15 минут","/modules/pastime/window"),
                Triple("Сделать разминку","5 минут","/modules/pastime/window"),
                Triple("Вспомнить приятный момент","Записать в заметки","/pocket/new/notes"),
                Triple("Выбрать альбом","Послушать музыку · нужен SWDS","/modules/media_manager/window?pocket=roulette"),
                Triple("Наметить небольшой план на завтра","Добавить задачу","/pocket/new/tasks")
            )
            if(p.subEnabled && "tasks" in p.subDatasets){
                val tasks=store.list("tasks")
                for(i in 0 until tasks.length()){
                    val task=tasks.getJSONObject(i).getJSONObject("data")
                    if(task.optString("status") !in listOf("done","completed","cancelled","canceled") && task.optString("title").isNotBlank()){
                        ideas.add(Triple(task.getString("title"),"Из моих задач","/pocket/local/tasks"))
                        if(ideas.size>=12)break
                    }
                }
            }
            val pick=Math.floorMod(LocalDate.now().dayOfYear+conf.optInt("idea"),ideas.size)
            val (what,hint,where)=ideas[pick]
            item("✦",what,hint,action=JSONObject().put("open",where))
            item("↻","Другая идея",action=JSONObject().put("pocket_idea",true))
            item("▤","Вся подборка","Открыть на SWDS")
        }else if(kind=="wellness"){
            val health=runCatching{JSONObject(p.healthToday)}.getOrNull()
            if(health!=null && health.optString("date")==LocalDate.now().toString() && health.has("steps")){
                val goal=health.optInt("steps_goal",p.stepsGoal).coerceAtLeast(1000)
                val steps=health.optLong("steps")
                rows.put(JSONObject().put("t","progress").put("label","Шаги").put("right","$steps / $goal")
                    .put("progress",(steps.toDouble()/goal).coerceIn(0.0,1.0)).put("color","#25ab8d"))
                item("◷",if(steps>=goal)"Цель достигнута" else "Осталось ${goal-steps} шагов","Данные Health Connect",action=JSONObject().put("open","#health"))
            }else item("♡","Health Connect","Нет данных за сегодня",action=JSONObject().put("open","#health"))
            val bundle=runCatching{JSONObject(OfflineData.read(ctx))}.getOrNull()
            val habits=bundle?.optJSONArray("habits")
            val at=bundle?.optLong("fetched")?:0L
            if(habits!=null && at>0){
                val date=java.time.Instant.ofEpochMilli(at).atZone(java.time.ZoneId.systemDefault()).toLocalDate()
                val active=(0 until habits.length()).mapNotNull{habits.optJSONObject(it)}.filter{it.optString("type")=="do"}
                if(active.isNotEmpty()){
                    val done=active.count{it.optBoolean("checked_today") || it.optInt("checked_today")==1}
                    item("✓","Привычки · $done из ${active.size}","Снимок за $date")
                }
            }
            item("✓","Отметить привычки","Открыть на SWDS")
        }else if(kind=="sync"){
            val time=if(stamp>0)android.text.format.DateUtils.getRelativeTimeSpanString(stamp*1000L).toString() else "Нет копии"
            item("↻",if(SubSync.running)"Синхронизация…" else "Последняя копия",time)
            item("↑","К отправке",right=store.counts().filterKeys{it in p.subDatasets}.values.sumOf{it[1]}.toString())
            item("◉","Поток уведомлений",if(p.lastStreamOk>0)android.text.format.DateUtils.getRelativeTimeSpanString(p.lastStreamOk).toString() else "Нет данных")
            if(SubSync.lastError.isNotBlank())item("!","Ошибка обмена",SubSync.lastError.take(100))
        }else if(kind=="expense"){
            item("＋","Записать расход","Открыть ввод суммы")
        }else if(!p.subEnabled || kind !in p.subDatasets){
            route="/pocket/sync"
            item("↻","Настроить копию")
        }else{
            val list=store.list(kind)
            val records=(0 until list.length()).map{list.getJSONObject(it)}
            val data=records.map{it.getJSONObject("data")}
            when(kind){
                "tasks"->{
                    data.filter{it.optString("status") !in listOf("done","completed","cancelled","canceled")}
                        .sortedBy{it.optString("due_date").ifBlank{"9999"}}.take(8).forEach {
                            item("○",it.optString("title"),listOf("due_date","due_time").mapNotNull{field->if(it.isNull(field))null else it.optString(field)}.joinToString(" "))
                        }
                    item("＋","Добавить задачу",action=JSONObject().put("open","/pocket/new/tasks"))
                }
                "notes"->{
                    records.sortedByDescending{it.optLong("mtime")}.sortedByDescending{it.getJSONObject("data").optInt("pinned")}.take(6).forEach {
                        val note=it.getJSONObject("data")
                        item(if(note.optInt("pinned")==1)"●" else "▤",note.optString("title").ifBlank{"Без названия"})
                    }
                    item("＋","Создать заметку",action=JSONObject().put("open","/pocket/new/notes"))
                }
                "jobs"->data.sortedByDescending{it.optString("seen")}.take(6).forEach {
                    item("💼",it.optString("title"),listOf("company","city","pay").map{key->it.optString(key)}.filter(String::isNotBlank).joinToString(" · "))
                }
                "kufar"->data.sortedByDescending{it.optString("first_seen")}.take(6).forEach {
                    val price=if(it.isNull("price"))"" else it.optString("price")+" "+it.optString("currency")
                    item("⌂",it.optString("title"),it.optString("address").ifBlank{it.optString("region")},price)
                }
                "wallet"->{
                    val snapshot=store.meta("snapshot:wallet")?.let{JSONObject(it)}
                    val accounts=snapshot?.optJSONArray("accounts")?:JSONArray()
                    val at=snapshot?.optLong("as_of")?:0L
                    for(i in 0 until accounts.length()){
                        val a=accounts.getJSONObject(i)
                        val spend=data.filter{it.optString("account")==a.optString("name")&&it.optString("type")=="expense"&&it.optString("tx_date").startsWith(LocalDate.now().toString())}.sumOf{it.optDouble("amount",0.0)}
                        item("◉",a.optString("name"),"Траты сегодня · %.2f".format(spend),a.optString("balance")+" "+a.optString("currency"))
                    }
                    if(at>0)item("◷","Остатки на сервере",android.text.format.DateUtils.getRelativeTimeSpanString(at*1000L).toString())
                    item("＋","Добавить расход",action=JSONObject().put("open","/pocket/new/wallet"))
                }
                "inventory"->data.filter{it.optString("holder").isNotBlank()||it.optString("place_type") in listOf("person","work","other")||it.optString("status")=="loaned"}
                    .take(20).forEach{item("⌂",it.optString("name"),listOf(it.optString("location"),it.optString("holder")).filter{v->v.isNotBlank()}.joinToString(" · "))}
                "calendar"->{
                    val today=LocalDate.now()
                    data.mapNotNull{e->
                        val date=runCatching{LocalDate.parse(e.optString("event_date").take(10))}.getOrNull()?:return@mapNotNull null
                        var next=date
                        if(e.optInt("yearly")==1 && date<today){
                            next=date.withYear(today.year)
                            if(next<today) next=date.withYear(today.year+1)
                        }
                        if(next<today)null else next to e.optString("title")
                    }.sortedBy{it.first}.take(5).forEach{(date,name)->
                        val days=ChronoUnit.DAYS.between(today,date)
                        item("◷",name,date.toString(),if(days==0L)"Сегодня" else "$days дн.")
                    }
                }
                "shopping"->{
                    records.filter{it.getJSONObject("data").optInt("done")==0}.take(24).forEach{
                        val product=it.getJSONObject("data")
                        item("□",product.optString("title"),product.optString("list"),
                            action=JSONObject().put("pocket_bought",it.getString("uid")))
                    }
                    item("＋","Новая покупка",action=JSONObject().put("open","/pocket/new/shopping"))
                }
            }
            if(rows.length()==(if(key=="stack")1 else 0))item("·","Здесь пока пусто")
        }
        val source=if(kind=="expense")"wallet" else kind
        val updated=store.meta("refreshed:$source")?.toLongOrNull()?:0L
        return JSONObject().put("ok",true).put("sourceTime",updated*1000L).put("title",title).put("open",route).put("layout","list").put("rows",rows)
    }
}

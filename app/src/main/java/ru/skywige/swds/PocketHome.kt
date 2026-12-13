package ru.skywige.swds

import android.app.AlertDialog
import android.content.ClipData
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.DragEvent
import android.view.Gravity
import android.view.View
import android.widget.*
import android.text.Editable
import android.text.TextWatcher
import org.json.JSONObject
import java.util.Calendar

/** Phone-owned start page. No web server or network request is needed to draw it. */
internal class PocketHome(private val host: MainActivity, private val go: (String) -> Unit,
                          private val changed: () -> Unit) : FrameLayout(host) {
    private val config = host.getSharedPreferences("pocket_home", Context.MODE_PRIVATE)
    private val titles = linkedMapOf("tasks" to "Задачи","wallet" to "Кошелёк","calendar" to "Календарь",
        "notes" to "Заметки","shopping" to "Покупки","inventory" to "Где вещи","jobs" to "Вакансии","kufar" to "Kufar")
    private val icons = listOf("✓","◉","◫","✎","◈","⌂","▤","⌕")
    private var epoch = 0
    private var searchSeq = 0
    private var editing = false
    private val data = mutableMapOf<String,List<JSONObject>>()
    private var statusText = ""
    private var balance = ""
    private var pal = Theme.palette(host)
    private val selected get() = config.getString("cards",titles.keys.joinToString(",")).orEmpty()
        .split(",").filter { it in titles }.distinct().toMutableList()
    private val adaptive get() = config.getBoolean("adaptive",true)
    private fun dp(n:Int)=(n*resources.displayMetrics.density).toInt()
    private fun bg(c:Int,r:Int=19)=GradientDrawable().apply { setColor(c); cornerRadius=dp(r).toFloat() }
    private fun row(vertical:Boolean=false)=LinearLayout(host).apply {
        orientation=if(vertical) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        gravity=Gravity.CENTER_VERTICAL
    }
    private fun label(value:String,size:Int=14,color:Int=pal.text,bold:Boolean=false)=TextView(host).apply {
        text=value; textSize=size.toFloat();setTextColor(color)
        if(bold)setTypeface(Typeface.DEFAULT,Typeface.BOLD)
        setPadding(dp(6),dp(5),dp(6),dp(5))
    }
    private fun action(value:String, click:()->Unit)=label(value,14,pal.text,true).apply {
        gravity=Gravity.CENTER; background=bg(pal.surface,14); minHeight=dp(46)
        setOnClickListener { click() }
    }
    private fun cell()=LinearLayout.LayoutParams(0,-2,1f).apply {setMargins(dp(4),dp(4),dp(4),dp(4))}
    private fun full()=LinearLayout.LayoutParams(-1,-2).apply {setMargins(dp(4),dp(5),dp(4),dp(5))}
    private fun tip(msg:String)=Toast.makeText(host,msg,Toast.LENGTH_SHORT).show()
    private fun save(ids:List<String>){config.edit().putString("cards",ids.joinToString(",")).apply();drawPage()}
    private fun quick() {
        AlertDialog.Builder(host).setTitle("Быстрая запись")
            .setItems(arrayOf("Заметка","Задача","Расход","Покупка","Событие")) { _,n ->
                go("new:"+listOf("notes","tasks","wallet","shopping","calendar")[n])
            }.show()
    }
    fun refreshIfIdle() {
        if (!editing && findFocus() !is EditText) reload()
    }
    fun reload(){
        val seq=++epoch
        val p=Prefs(host)
        val enabled=p.subEnabled
        val allowed=p.subDatasets
        statusText=if(enabled) "Читаю данные телефона…" else "Включить саб-сервер в настройках"
        data.clear();balance=""
        drawPage()
        if(!enabled)return
        val app=host.applicationContext
        Thread({
            val rows=mutableMapOf<String,List<JSONObject>>()
            var money=""
            val status=runCatching {
                val store=LocalStore.get(app)
                for(key in allowed.filter { it in titles }){
                    val arr=store.list(key)
                    rows[key]=(0 until arr.length()).map { arr.getJSONObject(it).let { rec->rec.getJSONObject("data").put("_uid",rec.optString("uid")) } }
                }
                if("wallet" in allowed){
                    val accounts=store.meta("snapshot:wallet")?.let { JSONObject(it).optJSONArray("accounts") }
                    if(accounts!=null) money=(0 until accounts.length()).take(3).joinToString("\n"){ i ->
                        val a=accounts.getJSONObject(i)
                        a.optString("name")+" · "+a.optString("balance")+" "+a.optString("currency")
                    }
                }
                val time=store.meta("last_sync")?.toLongOrNull() ?: 0L
                val count=store.counts().filterKeys { it in allowed }.values.sumOf { it[1] }
                val stamp=if(time>0) android.text.format.DateUtils.getRelativeTimeSpanString(time*1000L).toString() else "ещё нет данных"
                "Копия · $stamp   /   В очереди $count"
            }.getOrElse { "Не удалось открыть копию · Проверить" }
            host.runOnUiThread {
                if(seq==epoch && !host.isDestroyed && visibility==View.VISIBLE){
                    data.clear();data.putAll(rows);balance=money;statusText=status
                    if(!editing && findFocus() !is EditText)drawPage()
                }
            }
        },"pocket-home").start()
    }

    private fun summary(k:String,d:JSONObject):String = when(k){
        "wallet" -> listOf(d.optString("tx_date"),d.optString("amount"),d.optString("note"),d.optString("account")).joinToString(" ")
        "inventory" -> listOf(d.optString("name"),d.optString("location"),d.optString("holder")).joinToString(" ")
        else -> d.optString("title").ifBlank { d.optString("name") }.ifBlank { d.optString("body").take(60) }
    }
    private fun item(id:String):LinearLayout {
        val records=data[id].orEmpty()
        val active=if(id=="tasks")records.filter{it.optString("status")!="done"} else records
        val info=when {
            id=="wallet" && balance.isNotEmpty() -> balance
            id !in data -> "Настроить копию"
            active.isEmpty() -> "Пока пусто"
            else -> active.take(2).joinToString("\n"){summary(id,it)}
        }
        val tile=row(true).apply {
            background=bg(pal.surface);setPadding(dp(10),dp(8),dp(10),dp(12))
            minimumHeight=dp(128)
            addView(label(icons[titles.keys.indexOf(id)]+"   "+titles[id],15,pal.text,true))
            addView(label(if(id=="wallet")"На сервере" else active.size.toString(),if(id=="wallet")12 else 22,pal.accent,true))
            addView(label(info,13,pal.muted).apply { maxLines=3;ellipsize=android.text.TextUtils.TruncateAt.END })
            setOnClickListener {
                if(editing) {
                    AlertDialog.Builder(host).setTitle(titles[id]).setItems(arrayOf("Изменить ширину","Убрать","В начало")){ _,n ->
                        val ids=selected
                        when(n){
                            0->config.edit().putBoolean("wide:$id",!wide(id)).apply()
                            1->ids.remove(id)
                            else->{ids.remove(id);ids.add(0,id)}
                        }
                        save(ids)
                    }.show()
                }else go("local:$id")
            }
        }
        if(editing){
            tile.setOnLongClickListener { it.startDragAndDrop(ClipData.newPlainText("card",id),View.DragShadowBuilder(it),id,0) }
            tile.setOnDragListener { v,event ->
                when(event.action){
                    DragEvent.ACTION_DRAG_ENTERED->v.alpha=.55f
                    DragEvent.ACTION_DRAG_EXITED,DragEvent.ACTION_DRAG_ENDED->v.alpha=1f
                    DragEvent.ACTION_DROP->{
                        val src=event.localState as? String
                        val ids=selected
                        if(src!=null && src!=id && src in ids){
                            val dest=ids.indexOf(id); ids.remove(src);ids.add(dest,src);save(ids)
                        }
                    }
                }
                event.localState is String
            }
        }
        return tile
    }
    private fun wide(id:String) = config.getBoolean("wide:$id",id=="wallet")
    private fun options(){
        val options=arrayOf("Тема SWDS","Цвета обоев · Android 12+","AMOLED","Учитывать время суток","Настроить нижнее меню","Вернуть все карточки")
        AlertDialog.Builder(host).setTitle("Главная · оформление").setItems(options){ _,i->
            when(i){
                0,1,2->config.edit().putInt("theme",i).apply()
                3->{config.edit().putBoolean("adaptive",!adaptive).apply();tip(if(adaptive)"По времени суток" else "Порядок закреплён")}
                4->{
                    val ids=destinations.keys.toList()
                    val flags=BooleanArray(ids.size){ids[it] in shortcuts(host)}
                    AlertDialog.Builder(host).setTitle("Выбери три раздела")
                        .setMultiChoiceItems(destinations.values.map{it.second}.toTypedArray(),flags){_,n,on->flags[n]=on}
                        .setPositiveButton("Применить"){_,_->if(flags.count{it}==3){
                            config.edit().putString("nav",ids.filterIndexed{n,_->flags[n]}.joinToString("|")).apply();changed()
                        }else tip("Нужно выбрать три раздела")}.show()
                }
                else->config.edit().remove("cards").apply()
            }
            drawPage()
        }.show()
    }

    private fun drawPage(){
        val base=Theme.palette(host)
        pal=when(config.getInt("theme",0)){
            1->Theme.wallpaper(host)?:base
            2->Palette(Color.BLACK,0xff141619.toInt(),Color.WHITE,0xffbac4ce.toInt(),0xff7ee8cf.toInt(),Color.BLACK,true)
            else->base
        }
        setBackgroundColor(pal.bg)
        removeAllViews()
        val scroll=ScrollView(host)
        val body=row(true).apply{isFocusableInTouchMode=true;setPadding(dp(12),dp(12),dp(12),dp(80))}
        scroll.addView(body,FrameLayout.LayoutParams(-1,-2));addView(scroll,FrameLayout.LayoutParams(-1,-1));body.requestFocus()
        val h=Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        val hello=when(h){in 5..10->"Доброе утро";in 11..16->"Добрый день";in 17..22->"Добрый вечер";else->"Доброй ночи"}
        val top=row()
        top.addView(label("SWDS    /    POCKET",12,pal.accent,true),cell())
        top.addView(action(if(editing)"Готово" else "Изменить"){editing=!editing;drawPage()})
        top.addView(action("⚙"){options()}.apply{contentDescription="Настройки главной"})
        body.addView(top,full())
        body.addView(label(if(editing)"Мои карточки" else hello,26,pal.text,true))
        body.addView(label(if(editing)"Удерживай и перетаскивай. Коснись для настройки размера." else statusText,13,pal.muted).apply{setOnClickListener{go("#sub")}},full())
        val result=row(true)
        val grid=row(true)
        val query=EditText(host).apply {
            hint="Поиск по данным телефона";setSingleLine();setTextColor(pal.text);setHintTextColor(pal.muted)
            setPadding(dp(16),dp(12),dp(16),dp(12));textSize=15f;background=bg(pal.surface,16)
        }
        if(!editing)body.addView(query,full())
        body.addView(result,full());body.addView(grid,full())
        val actions=row()
        actions.addView(action("Открыть SWDS"){go("/")},cell())
        actions.addView(action("Синхронизация"){go("#sub")},cell())
        grid.addView(actions)
        val center=row()
        center.addView(action("Мой день"){go("/pocket/center/day")},cell())
        center.addView(action("События"){go("/pocket/center/feed")},cell())
        center.addView(action("Помощь"){go("/pocket/center/help")},cell())
        grid.addView(center)
        val ids=selected
        if(!editing && adaptive && !config.contains("cards")){
            val first=when(h){in 5..10->"calendar";in 11..16->"tasks";else->"wallet"}
            if(ids.remove(first))ids.add(0,first)
        }
        var half:LinearLayout?=null
        for(id in ids){
            if(wide(id)||resources.configuration.screenWidthDp<340){
                half=null;grid.addView(item(id),full())
            }else{
                val line=half?:row().also{grid.addView(it)}
                line.addView(item(id),cell())
                half=if(half==null)line else null
            }
        }
        if(editing)for(id in titles.keys-ids)grid.addView(action("＋ "+titles[id]){save(ids+id)},full())
        query.addTextChangedListener(object:TextWatcher{
            override fun beforeTextChanged(s:CharSequence?,start:Int,count:Int,after:Int){}
            override fun onTextChanged(s:CharSequence?,start:Int,before:Int,count:Int){}
            override fun afterTextChanged(s:Editable?){
                val q=s.toString().trim()
                result.removeAllViews()
                grid.visibility=if(q.isEmpty())View.VISIBLE else View.GONE
                if(q.isEmpty())return
                val seq=++searchSeq
                val snapshot=data.toMap()
                query.postDelayed({
                    if (seq!=searchSeq || query.text.toString().trim()!=q) return@postDelayed
                    Thread({
                    val matches=snapshot.flatMap{(key,items)->items.asSequence().filter{entry->entry.keys().asSequence().any{f->f!="_uid" && entry.optString(f).contains(q,true)}}
                        .take(10).map{Triple(key,summary(key,it),it.optString("_uid"))}.toList()}
                    host.runOnUiThread {
                        if(seq==searchSeq && !host.isDestroyed && query.text.toString().trim()==q){
                            if(matches.isEmpty())result.addView(label("Совпадений нет",15,pal.muted))
                            matches.forEach{(key,t,uid)->result.addView(action(titles[key]+" · "+t.take(75)){go("/pocket/item/$key?uid="+android.net.Uri.encode(uid))},full())}
                        }
                    }
                },"pocket-search").start()
                },180L)
            }
        })
        if(!editing)addView(action("＋"){quick()}.apply{
            textSize=30f;contentDescription="Быстрая запись";background=bg(0xff126a60.toInt(),29);setTextColor(Color.WHITE)
        },FrameLayout.LayoutParams(dp(58),dp(58),Gravity.BOTTOM or Gravity.END).apply{setMargins(0,0,dp(20),dp(16))})
    }

    companion object {
        val destinations=linkedMapOf("/modules/mobile/remote" to ("🎛" to "Пульт"),"/modules/media_manager/window" to ("🎬" to "Медиа"),
            "/modules/mobile/window#files" to ("📂" to "Файлы"),"#sub" to ("↻" to "Синхр."),"#offline" to ("📱" to "Офлайн"),
            "#library" to ("📚" to "Книги"),"#health" to ("♥" to "Здоровье"),"#settings" to ("⚙" to "Параметры"))
        fun shortcuts(ctx:Context):List<String> = ctx.getSharedPreferences("pocket_home",Context.MODE_PRIVATE)
            .getString("nav",null)?.split("|")?.filter{it in destinations}?.takeIf{it.size==3} ?: destinations.keys.take(3)
    }
}

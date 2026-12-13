"use strict";
const M=CenterModel,state=P.state(),today=()=>M.iso(new Date());
const tabs={day:["◷","Мой день"],feed:["◉","События"],money:["◫","Отчёт"],help:["✦","Помощь"],rules:["☷","Правила"]};
const labels={tasks:"Задачи",notes:"Заметки",calendar:"Календарь",shopping:"Покупки",wallet:"Кошелёк",inventory:"Имущество",jobs:"Вакансии",kufar:"Kufar"};
let tab=Object.hasOwnProperty.call(tabs,state.extra?.tab)?state.extra.tab:"day",day=today(),period=7,filter="all",q="",question="",idea=0,limit=35,R,D,O,seq=0;
const time=n=>+n?new Date(+n).toLocaleString("ru",{day:"2-digit",month:"short",hour:"2-digit",minute:"2-digit"}):"нет данных";
const go=path=>P.call("open_main",{path});
const button=(txt,act,v="",cls="")=>`<button class="${cls}" data-do="${act}" data-v="${esc(v)}">${esc(txt)}</button>`;
const route=(title,path,sub="")=>`<button data-do="go" data-v="${esc(path)}">${esc(title)}<small>${esc(sub)}</small></button>`;
const item=x=>`<button class="entry" data-do="go" data-v="${esc(M.link(x))}"><i>${esc(x.time||x.what||labels[x.ds])}</i><span>${esc(x.title)}<small>${esc([x.time&&x.what,x.sub].filter(Boolean).join(" · "))}</small></span>›</button>`;
const hint=t=>`<p class="hint">${esc(t)}</p>`;
const cards=(list,msg)=>list.length?list.map(item).join(""):hint(msg);
const num=v=>(v/100).toLocaleString("ru",{minimumFractionDigits:2,maximumFractionDigits:2});
const auth=async(method,args)=>{const r=await P.call(method,args);if(!r.ok)throw Error(r.error||"Не удалось выполнить");return r};
const report=n=>M.report(D,R.wallet?.accounts||[],today(),n);
function daily(){
 const entries=M.timeline(D,day),warn=M.radar(D,today()),isToday=day===today();
 const stats=[["Дела",entries.filter(x=>x.ds==="tasks").length,"tasks"],["Купить",(D.shopping||[]).filter(x=>!+x.done).length,"shopping"],["События",entries.filter(x=>x.ds==="calendar").length,"calendar"]];
 return `<section class="hero"><div class="line"><button data-do="date" data-v="-1">‹</button><b>${isToday?"Сегодня":new Date(day+"T12:00").toLocaleDateString("ru",{day:"numeric",month:"long",weekday:"short"})}</b><button data-do="date" data-v="1">›</button></div>
 <div class="stats">${stats.map(([label,count,key])=>`<button data-do="go" data-v="/pocket/local/${key}"><strong>${D[key]?count:"—"}</strong><small>${label}</small></button>`).join("")}</div></section>
 <div class="wrapline">${button("＋ Расход","go","/pocket/new/wallet","cta") +button("＋ Дело","go","/pocket/new/tasks")+button("＋ Заметка","go","/pocket/new/notes")}</div>
 ${!isToday?button("К сегодняшнему дню","date","0","pill"):""}
 ${isToday?`<h2>Радар · ${warn.length}</h2>${cards(warn.slice(0,6),"В локальной копии нет просроченных дел и других сигналов.")}${warn.length>6?button("Показать все","radar"):""}`:""}
 <h2>Хронология · ${entries.length}</h2>${cards(entries,"Нет записей на этот день в загруженных наборах.")}
 <h2>Быстрый доступ</h2><div class="grid">${button("Ночные часы","night")+button("Сканировать QR","qr")+route("OLED","/modules/oled/window","Управление через ПК")+route("Пульт ПК","/modules/mobile/remote","Через SWDS")}</div>
 <h2>Локальные данные</h2><section class="panel">${hint(human(R.storage)+" · база телефона без медиа")}
 ${Object.keys(labels).map(k=>`<div class="line"><span>${labels[k]}<small>${D[k]?time(1000*R.times[k]):"Не выбрано"}</small></span>${button(D[k]?D[k].length+" ›":"Настроить","go",D[k]?"/pocket/local/"+k:"/pocket/sync","pill")}</div>`).join("")}
 <div class="wrapline">${button("Синхронизировать","sync")+button("Копии","go","/pocket/sync")}</div><div id="sync"></div></section>`
}
function feed(){
 return `<div class="wrapline">${[["all","Все"],["new","Новые"],["important","Важные"],["archive","Без показа"]].map(([k,t])=>button(t,"filter",k,k===filter?"active pill":"pill")).join("")}</div>
 <input type="search" id="search" placeholder="Поиск по тексту и источнику" value="${esc(q)}"><div class="wrapline">${button("Прочитать все","read","","pill")+button("Загрузить с ПК","import","","pill")}</div>
 ${hint("Последние 500 сообщений. Из очереди ПК можно добавить до 100 доступных сообщений без повторного показа.")}
 <div id="list"></div>`
}
function drawLog(){
 const log=R.log.filter(n=>(filter==="all"||filter==="new"&&!+n.seen||filter==="archive"&&n.mode==="archive"||filter==="important"&&["warning","critical"].includes(n.level))&&M.matches({source:n.source,title:n.title,body:n.body},q));
 let last="";
 $("list").innerHTML=log.slice(0,limit).map(n=>{
  const date=new Date(+n.stamp).toLocaleDateString("ru",{day:"numeric",month:"long",year:"numeric"});
  const head=last===date?"":`<h2>${date}</h2>`;last=date;
  return head+`<button class="entry ${+n.seen?"":"unread"} ${n.level==="critical"?"critical":""}" data-do="view" data-v="${esc(n.event_id)}"><span><small>${esc(n.source)} · ${time(n.stamp)} ${n.mode==="silent"?"· тихо":n.mode==="import"?"· с ПК":""}</small>${esc(n.title)}<small>${esc(n.body.slice(0,130))}</small></span>›</button>`
 }).join("")+(log.length>limit?button("Ещё","more"):log.length?"":hint("Сообщений по этим условиям нет."))
}
function money(){
 const values=report(period);
 return `<div class="wrapline">${[1,7,30].map(n=>button(n===1?"Сегодня":n+" дней","period",n,period===n?"active":"")).join("")}</div>
 ${hint("По операциям из копии, включая очередь телефона. Переводы исключены. Валюты разделены.")}
 ${values.map(v=>`<section class="hero"><small>Расходы · ${esc(v.unit)}</small><div class="big">${num(v.expense)}</div>
 <div class="line">Доходы <b>${num(v.income)}</b></div><div class="line">Разница <b>${num(v.income-v.expense)}</b></div>
 ${v.categories.slice(0,8).map(([k,c])=>`<div class="line"><span>${esc(k)}</span><b>${num(c)}</b></div><progress max="${v.expense||1}" value="${c}"></progress>`).join("")}
 ${v.categories.length?hint("Самая большая категория — "+v.categories[0][0]+". Если сократить её на 10%, останется дополнительно "+num(Math.round(v.categories[0][1]/10))+" "+v.unit+"."):""}
 ${v.pending?hint("В очереди · "+v.pending):""}</section>`).join("")||hint("За этот период в копии нет операций.")}
 <div class="grid">${route("＋ Расход","/pocket/new/wallet")+route("Кошелёк","/pocket/local/wallet")}</div>
 <h2>Недавние траты</h2>${cards((D.wallet||[]).filter(x=>x.type==="expense"&&x.tx_date?.slice(0,10)>=M.shift(today(),1-period)&&x.tx_date.slice(0,10)<=today()).sort((a,b)=>b.tx_date.localeCompare(a.tx_date)).slice(0,15).map(r=>M.entry("wallet",r)),"Нет трат")}`
}
function assistant(){
 return `<section class="hero"><h2>Что найти на телефоне?</h2>${hint("Поиск по локальной копии и короткие команды без нейросети. Можно разделить запросы точкой с запятой.")}
 <input type="search" id="ask" value="${esc(question)}" placeholder="Где вещи или расходы за неделю">
 <div class="wrapline">${["Что сегодня","Где вещи","Траты за неделю","Чем заняться","Радар"].map(t=>button(t,"ask",t,"pill")).join("")}</div></section>
 <div id="answer"></div><div class="grid">${button("QR вещи","qr")+route("Все занятия","/modules/pastime/window","Через SWDS")}</div>`
}
function answer(){
 $("answer").innerHTML=question.split(";").slice(0,5).map(raw=>{
  const x=M.fold(raw.trim());if(!x)return "";
  if(/^(что сегодня|сегодня|планы|завтра)/.test(x))return cards(M.timeline(D,x==="завтра"?M.shift(today(),1):today()),"Нет планов");
  if(x==="радар")return cards(M.radar(D,today()),"Сигналов нет");
  if(/^(траты|расходы|баланс)/.test(x)){
    const lines=x==="баланс"?(R.wallet?.accounts||[]).map(r=>r.name+" · "+r.balance+" "+r.currency):report(x.includes("недел")?7:x.includes("месяц")?30:1).map(r=>num(r.expense)+" "+r.unit);
    return `<section class="panel">${esc(lines.join(" / ")||"Нет сведений в копии")}${hint("По данным телефона")}${button("К отчёту","tab","money")}</section>`
  }
  if(/^(чем заняться|скучно)/.test(x)){
   const ideas=[["Пятнадцать минут на прогулку",""],["Описать лучший момент дня","/pocket/new/notes"],["Послушать случайный альбом · нужен ПК","/modules/media_manager/window?pocket=roulette"],...(D.tasks||[]).filter(r=>!M.done(r)).map(r=>[r.title,M.link(M.entry("tasks",r))])];
   const [label,path]=ideas[idea%ideas.length];return `<section class="panel"><h2>${esc(label)}</h2>${path?button("Открыть","go",path):""} ${button("Ещё идея","idea")}</section>`
  }
  const invent=x.startsWith("где "),words=invent?x.slice(4).replace(/^вещи$/,""):x;
  const found=Object.entries(D).filter(([ds])=>!invent||ds==="inventory").flatMap(([ds,rows])=>rows.filter(r=>M.matches(r,words)).map(r=>M.entry(ds,r)));
  return cards(found.slice(0,30),"В загруженных данных ничего не нашлось.")+(found.length>30?hint("Показаны первые 30. Уточните запрос."):"")
 }).join("")
}
function rules(){
 const clock=n=>M.pad(Math.floor(n/60))+":"+M.pad(n%60);
 const option=(k,title,def)=>`<label class="line"><span>${title}</span><input type="checkbox" data-opt="${k}" ${(O[k]??def)?"checked":""}></label>`;
 const sources=[...new Set([...R.log.map(n=>n.source),...Object.keys(O).filter(k=>k.startsWith("rule:")).map(k=>k.slice(5))])].sort();
 return `<section class="panel"><h2>На телефоне</h2>${option("history","Сохранять историю",true)+option("grouped","Группировать в шторке",true)+option("private","Скрывать на экране блокировки",true)+option("quiet","Тихие часы",false)}
 <div class="line"><input type="time" aria-label="Начало" data-opt="from" value="${clock(O.from??1380)}">до<input type="time" aria-label="Конец" data-opt="until" value="${clock(O.until??480)}"></div>
 ${hint("Одинаковые часы отключают интервал. Правила применяются к новым сообщениям SWDS. Критические предупреждения обходят местные фильтры. Вопросы, музыка и системные службы работают отдельно.")}
 ${button("Звуки и каналы Android","sounds")}</section>
 <section class="panel"><h2>Кнопки в шторке</h2>${hint("При включённой мгновенной доставке. Выберите три разных действия.")}
 ${(O.buttons||"panel,feed,note").split(",").map((b,i)=>`<label class="line"><span>Кнопка ${i+1}</span><select class="tray">${Object.entries({panel:"Панель",day:"Мой день",feed:"События",note:"Заметка",task:"Задача",expense:"Расход",remote:"Пульт ПК",sync:"Обмен",help:"Помощь"}).map(([k,t])=>`<option value="${k}" ${k===b?"selected":""}>${t}</option>`).join("")}</select></label>`).join("")}
 ${button("Применить кнопки","buttons")}</section>
 <section class="panel"><h2>По источникам</h2>${sources.map(n=>`<label class="line"><span>${esc(n)}</span><select data-source="${esc(n)}">${[["normal","Обычно"],["silent","Без звука"],["archive","В историю"]].map(([k,t])=>`<option value="${k}" ${O["rule:"+n]===k?"selected":""}>${t}</option>`).join("")}</select></label>`).join("")||hint("Источники появятся после получения уведомлений.")}
 ${hint("При отключённой истории режим «В историю» заменяется тихой доставкой.")}</section>
 <div class="wrapline">${button("Настройки Pocket","settings")+button("Очистить историю","clear")}</div>
 ${hint("В редакторе шторки Android можно добавить плитки «Мой день», «События SWDS», «Расход» и «Заметка».")}`
}
function draw(){
 const unread=R.log.filter(n=>!+n.seen).length;
 $("nav").innerHTML=Object.entries(tabs).map(([k,[i,t]])=>`<button data-do="tab" data-v="${k}" class="${tab===k?"active":""}"><span>${i}</span>${t}${k==="feed"&&unread?" "+unread:""}</button>`).join("");
 $("status").textContent="Копия · "+time(+R.last*1000)+"   /   В очереди "+R.pending;
 $("page").innerHTML=`<h1>${tabs[tab][1]}</h1>`+({day:daily,feed,money,help:assistant,rules})[tab]();
 if(tab==="feed")drawLog();
 if(tab==="help")answer()
}
async function reload(){
 const n=++seq,r=await auth("center_data");if(n!==seq)return;
 R=r;D=r.data;O=r.options;draw()
}
const fail=e=>{if(!R)$("status").textContent=e.message;toast(e.message)};
let timer;
function night(on){
 $("night").hidden=!on;P.call("center_night",{on});clearInterval(timer);
 if(!on)return;
 const tick=()=>{
   const date=new Date(),dateKey=M.iso(date),now=M.pad(date.getHours())+":"+M.pad(date.getMinutes());
   $("clock").textContent=now;
   $("date").textContent=date.toLocaleDateString("ru",{weekday:"long",day:"numeric",month:"long"});
   const next=M.timeline(D,dateKey).find(r=>["tasks","calendar"].includes(r.ds)&&r.time>=now&&!M.done(r.raw));
   $("next").textContent=next?next.time+" · "+next.title:"Нет ближайших событий сегодня"
 };
 tick();timer=setInterval(tick,10000)
}
async function action(op,v){
 if(op==="close")return P.call("close");
 if(op==="reload")return reload();
 if(!R)return;
 if(op==="tab"){tab=v;draw();window.scrollTo(0,0)}
 if(op==="go")return go(v);
 if(op==="date"){day=+v?M.shift(day,+v):today();draw()}
 if(op==="period"){period=+v;draw()}
 if(op==="filter"){filter=v;limit=35;draw()}
 if(op==="more"){limit+=35;drawLog()}
 if(op==="ask"||op==="radar"){question=op==="radar"?"Радар":v;tab="help";draw()}
 if(op==="idea"){idea++;answer()}
 if(op==="buttons"){
  const buttons=Array.from(document.querySelectorAll(".tray"),x=>x.value);
  if(new Set(buttons).size!==3)return toast("Выберите три разных действия");
  const joined=buttons.join(",");await auth("center_options",{buttons:joined});O.buttons=joined;return toast("Кнопки сохранены")
 }
 if(op==="settings")return P.call("open_settings");
 if(op==="sounds")return auth("center_sounds");
 if(op==="night"||op==="wake")night(op==="night");
 if(op==="qr"){
   const r=await auth("scan",{inventory:true});
   let path="";try{path=M.qr(r.text,state.servers,D)}catch(_){}
   if(!path)return toast("Нужен QR вещи или модуля привязанного SWDS");
   return go(path)
 }
 if(op==="sync"){
   await auth("center_sync");toast("Обмен запрошен");
   for(let i=0;i<30 && $("sync");i++){
    await new Promise(resolve=>setTimeout(resolve,1500));
    const s=await auth("center_status");if(!$("sync"))break;
    $("sync").innerHTML=hint(s.error||s.phase||"Ожидание сети")+`<progress max="100" value="${Number(s.progress)||0}"></progress>`;
    if(!s.busy && (s.last!=R.last||s.error)){if(!s.error)await reload();break}
   }
 }
 if(op==="import"){await auth("center_import");await reload();toast("История обновлена")}
 if(op==="read"||op==="clear"){
  if(op==="clear"&&!confirm("Удалить историю Pocket только с этого телефона?"))return;
  await auth("center_read",{clear:op==="clear"});await reload()
 }
 if(op==="view"){
   const n=R.log.find(x=>x.event_id===v);if(!n)return;
   await auth("center_read",{id:v});n.seen=1;
   $("page").innerHTML=button("← К списку","tab","feed")+`<section class="panel">${hint(n.source+" · "+time(n.stamp))}<h2>${esc(n.title)}</h2><p class="note">${esc(n.body)}</p>${n.link?button("Открыть в SWDS","go",n.link):""} ${button("Правила","tab","rules")}</section>`;
   window.scrollTo(0,0)
 }
}
document.addEventListener("click",e=>{const b=e.target.closest("[data-do]");if(b)action(b.dataset.do,b.dataset.v||"").catch(fail)});
document.addEventListener("input",e=>{
 if(e.target.id==="search"){q=e.target.value;limit=35;drawLog()}
 if(e.target.id==="ask"){question=e.target.value;answer()}
});
document.addEventListener("change",e=>{
 const el=e.target,k=el.dataset.opt,src=el.dataset.source;
 if(!k&&!src)return;
 if(k&&el.type==="time"&&!el.value){draw();return}
 const [h,m]=el.value.split(":").map(Number);
 const args=k?{[k]:el.type==="checkbox"?el.checked:h*60+m}:{source:src,mode:el.value};
 auth("center_options",args).then(()=>{if(k)O[k]=args[k];else O["rule:"+src]=el.value;toast("Сохранено")}).catch(fail)
});
reload().catch(fail);

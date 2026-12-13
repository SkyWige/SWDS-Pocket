"use strict";
const CenterModel=(()=>{
 const pad=n=>String(n).padStart(2,"0");
 const iso=d=>[d.getFullYear(),pad(d.getMonth()+1),pad(d.getDate())].join("-");
 const shift=(day,n)=>{const d=new Date(day+"T12:00:00");d.setDate(d.getDate()+n);return iso(d)};
 const fold=x=>String(x||"").toLowerCase().replace(/ё/g,"е");
 const done=r=>["done","completed","cancelled","canceled"].includes(r.status);
 function matches(r,q){
   const line=fold(Object.entries(r).filter(([k])=>k!=="uid"&&k!=="dirty").map(x=>x[1]).join(" "));
   return fold(q).trim().split(/\s+/).every(word=>line.includes(word))
 }
 function entry(ds,r){
   const sub={tasks:[r.due_date,r.due_time],calendar:[r.event_date,r.event_time],shopping:[r.list],
   notes:[r.updated_at],wallet:[r.account,r.amount],inventory:[r.location,r.holder],jobs:[r.company,r.pay],kufar:[r.address,r.price,r.currency]}[ds]||[];
   return {ds,uid:r.uid,title:r.name||r.title||r.note||r.category||"Без названия",sub:sub.filter(Boolean).join(" · ")+(r.dirty?" · в очереди":""),raw:r}
 }
 function timeline(data,day){
   const events=[];
   const add=(ds,r,dt,what)=>{if((dt||"").slice(0,10)===day)events.push({...entry(ds,r),time:dt.slice(11,16),what})};
   for(const r of data.tasks||[]){
    if(done(r))add("tasks",r,r.completed_at,"Готово");
    else add("tasks",r,(r.due_date||"")+" "+(r.due_time||""),"Задача")
   }
   for(const r of data.calendar||[]){
    let date=r.event_date||"";
    if(+r.yearly && date && date<day)date=day.slice(0,4)+date.slice(4);
    add("calendar",r,date+" "+(r.event_time||""),"Событие")
   }
   for(const [ds,key,name] of [["notes","updated_at","Заметка"],["shopping","done_at","Покупка"],["wallet","tx_date","Операция"]])
    for(const r of data[ds]||[])add(ds,r,r[key],name);
   return events.sort((a,b)=>(a.time||"99").localeCompare(b.time||"99"))
 }
 function radar(data,today){
   const alerts=[];
   const add=(ds,r,what)=>alerts.push({...entry(ds,r),what});
   for(const r of data.tasks||[])if(!done(r)&&r.due_date&&r.due_date<today)add("tasks",r,"Просрочено");
   for(const r of data.inventory||[]){
    if(r.warranty_until>=today&&r.warranty_until<=shift(today,30))add("inventory",r,"Гарантия до "+r.warranty_until);
    if(r.holder||r.status==="loaned")add("inventory",r,"Вне дома")
   }
   for(const r of data.jobs||[])if(["talk","offer"].includes(r.stage))add("jobs",r,r.stage==="talk"?"Собеседование":"Предложение");
   return alerts
 }
 function report(data,accounts,day,period){
   const since=shift(day,1-period);
   const buckets=new Map();
   for(const r of data.wallet||[]){
    const date=(r.tx_date||"").slice(0,10),sum=Math.round(Number(r.amount)*100);
    if(date<since||date>day||!Number.isSafeInteger(sum)||sum<0||!["income","expense"].includes(r.type))continue;
    const matched=accounts.filter(a=>a.name===r.account);
    const unit=r.currency||(matched.length===1&&matched[0].currency)||("Счёт "+(r.account||"без валюты"));
    if(!buckets.has(unit))buckets.set(unit,{unit,expense:0,income:0,pending:0,by:new Map()});
    const v=buckets.get(unit),cat=r.category||"Другое";v[r.type]+=sum;
    if(r.dirty)v.pending++;
    if(r.type==="expense")v.by.set(cat,(v.by.get(cat)||0)+sum)
   }
   return Array.from(buckets.values()).map(v=>({...v,categories:[...v.by].sort((a,b)=>b[1]-a[1])}))
 }
 function qr(text,servers,data){
   const u=new URL(text);
   if(!["https:","http:"].includes(u.protocol)||u.username||u.password||!servers.some(x=>{try{return new URL(x).origin===u.origin}catch(_){return false}}))return "";
   if(u.pathname==="/modules/home_inventory/window"){
     const id=u.searchParams.get("item");
     if(!/^[1-9]\d{0,14}$/.test(id))return "";
     const row=(data.inventory||[]).find(x=>x.uid.endsWith(":inventory:"+id));
     return row?link(entry("inventory",row)):u.pathname+"?item="+id
   }
   return /^\/modules\/[a-z][a-z0-9_]*\/window$/.test(u.pathname)?u.pathname:""
 }
 const link=x=>"/pocket/item/"+x.ds+"?uid="+encodeURIComponent(x.uid);
 return {pad,iso,shift,fold,done,entry,matches,timeline,radar,report,qr,link}
})();
if(typeof module!=="undefined")module.exports=CenterModel;

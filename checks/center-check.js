const assert=require("node:assert/strict");
const M=require("../app/src/main/assets/center-model.js");
const day="2026-01-01", data={
  tasks:[{title:"Звонок",due_date:day,due_time:"08:30",status:"pending"},{title:"Дело",due_date:"2025-12-30"}],
  calendar:[{title:"Дата",yearly:1,event_date:"2020-01-01",event_time:"08:00"}],
  inventory:[{name:"Ключи",location:"В рюкзаке",holder:"Сергей",uid:"srv-a:inventory:52"}],
  wallet:[["a",.1],["a",.2],["b",4],["a",3,"transfer"]].map(([account,amount,type="expense"])=>({account,amount,type,tx_date:"2025-12-31"}))
};
assert.deepEqual(M.timeline(data,day).map(x=>x.title),["Дата","Звонок"]);
assert.equal(M.radar(data,day).length,2);
assert.ok(M.matches(data.inventory[0],"КЛЮЧИ рюк"));
assert.deepEqual(M.report(data,[{name:"a",currency:"BYN"},{name:"b",currency:"USD"}],day,7).map(v=>v.expense),[30,400]);
assert.equal(M.report(data,[],day,1).length,0);
const url="https://pc:8079/modules/home_inventory/window?item=52";
assert.ok(M.qr(url,["https://pc:8079"],data).startsWith("/pocket/item/inventory?uid="));
assert.equal(M.qr(url,["https://pc"],data),"");
assert.equal(M.qr("https://pc/modules/mobile/api/answer",["https://pc"],data),"");
assert.equal(M.qr("javascript:alert(1)",["https://pc"],data),"");
console.log("Pocket Center OK");
const vm=require("node:vm"),fs=require("node:fs");
const el={},callbacks={};
const state={extra:{tab:"day"},servers:["https://pc"]};
const payload={ok:true,data,times:{},wallet:{accounts:[]},storage:50,pending:1,options:{},log:[{event_id:"4",seen:0,stamp:Date.now(),level:"info",title:"<script>",body:"<img src=x>",source:"Test"}]};
const context={window:{scrollTo(){}},document:{addEventListener:(k,fn)=>callbacks[k]=fn,querySelectorAll:()=>[]},
 CenterModel:M,P:{state:()=>state,call:async()=>payload},$:k=>el[k]??={},human:String,toast:console.log,
 esc:s=>String(s).replaceAll("<","&lt;").replaceAll('"',"&quot;"),URL,console};
vm.runInNewContext(fs.readFileSync("app/src/main/assets/center.js","utf8"),context);
(async()=>{
 await context.reload();
 assert.match(el.page.innerHTML,/Хронология/);
 await context.action("tab","feed");
 assert.ok(!el.list.innerHTML.includes("<script>"));
 await context.action("view","4");
 assert.ok(!el.page.innerHTML.includes("<img"));
 await context.action("tab","rules");
 assert.match(el.page.innerHTML,/Кнопка 3/);
 await context.action("tab","money");
 assert.match(el.page.innerHTML,/Траты|траты/);
 await context.action("tab","help");
 await context.action("ask","где ключи;траты за неделю");
 assert.match(el.answer.innerHTML,/рюкзаке/);
 console.log("Five tabs OK");
})().catch(err=>{console.error(err);process.exitCode=1});

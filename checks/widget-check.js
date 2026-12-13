const assert=require("node:assert/strict"),vm=require("node:vm"),fs=require("node:fs");
const code=fs.readFileSync("app/src/main/assets/widget_config.html","utf8").split("<script>")[1].split("</script>")[0];
const fields={},sent=[];
function el(id){
 return fields[id]??={hidden:id==="composer",value:"",innerHTML:"",querySelectorAll(sel){
   if(sel===".w")return this.items=Array.from(this.innerHTML.matchAll(/data-id="([^"]+)"/g),m=>({dataset:{id:m[1]}}));
   if(sel===".slot button")return this.btns=Array.from(this.innerHTML.matchAll(/data-(up|down|del)="(\d+)"/g),m=>({dataset:{[m[1]]:m[2]}}));
   return [];
 }};
}
const ctx={$:el,esc:s=>String(s).replaceAll("<","&lt;"),window:{scrollTo(){}},location:{},P:{
 state:()=>({extra:{current:{wid:"local:stack",cards:["notes","tasks","bad","tasks"]}}}),
 call:async(k,p)=>{sent.push([k,p]);return {ok:true,widgets:[{id:"forecast",name:"<Прогноз>",kind:"builtin"}]}}
}};
vm.runInNewContext(code,ctx);
setImmediate(()=>{
 const list=el("list"),find=el("find");
 assert.equal(list.items.length,16);
 assert.match(list.innerHTML,/&lt;Прогноз>/);
 find.value="ПРОГНОЗ";find.oninput();
 assert.deepEqual(list.items.map(x=>x.dataset.id),["forecast"]);
 find.value="";find.oninput();
 list.items.find(i=>i.dataset.id==="local:stack").onclick();
 const box=el("composer");
 assert.match(box.innerHTML,/стопка · 2/);
 box.btns.find(b=>b.dataset.down==="0").onclick();
 box.items.find(i=>i.dataset.id==="local:calendar").onclick();
 box.btns.find(b=>b.dataset.del==="1").onclick();
 el("saveStack").onclick();
 assert.deepEqual(Array.from(sent.at(-1)[1].cards),["tasks","calendar"]);
 assert.ok(!box.items.some(i=>i.dataset.id==="local:frame"));
 console.log("Widget catalog and stack OK");
});

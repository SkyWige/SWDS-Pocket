const assert=require("node:assert/strict"),vm=require("node:vm"),fs=require("node:fs");
const code=fs.readFileSync("app/src/main/assets/offline/app.js","utf8");
async function screen(tab,read_only=false){
 const fields={};
 const element=id=>fields[id]??={style:{},addEventListener(){},classList:{add(){},remove(){}},querySelectorAll(){return[]}};
 const ctx={document:{getElementById:element},URLSearchParams,location:{search:"?tab="+tab+"&new=1"},setTimeout(){},clearTimeout(){},setInterval(){},
 fetch:async path=>({ok:true,json:async()=>path.endsWith("state")?{
 datasets:[{name:tab,read_only}],wallet:{as_of:1781010011,accounts:[{name:"A<B",balance:10,currency:"BYN"}]}}:{
 records:[{uid:"a",dirty:true,data:{title:"Объект <A>",name:"Лампа",location:"Кухня",amount:3,account:"A<B",type:"expense",note:"<script>",holder:"Пётр"}}]}})};
 vm.runInNewContext(code,ctx);
 await new Promise(resolve=>setImmediate(resolve));
 return fields;
}
(async()=>{
 const wallet=await screen("wallet");
 assert.match(wallet.main.innerHTML,/7,00 BYN/);
 assert.match(wallet.main.innerHTML,/10,00 BYN/);
 assert.ok(!wallet.main.innerHTML.includes("<script>"));
 assert.ok(wallet["sheet-body"].innerHTML.includes("A&lt;B"));
 const view=await screen("wallet",true);
 assert.equal(view.fab.style.display,"none");
 const inventory=await screen("inventory");
 assert.equal(inventory.fab.style.display,"none");
 assert.match(inventory.main.innerHTML,/Пётр/);
 for(const tab of ["jobs","kufar"]){
   const list=await screen(tab);
   assert.equal(list.fab.style.display,"none");
   assert.match(list.main.innerHTML,/Объект &lt;A&gt;/);
 }
 console.log("UI OK");
})().catch(e=>{console.error(e);process.exitCode=1});

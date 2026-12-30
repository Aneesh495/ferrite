import assert from "node:assert/strict";import fs from "node:fs";import {chromium} from "playwright";const d=JSON.parse(fs.readFileSync(process.argv[2],"utf8")),url=process.argv[3];
const fmt=x=>Number(x.toFixed(6)).toString();
const browser=await chromium.launch({headless:true});try{for(const viewport of [{width:1280,height:720},{width:375,height:812}]){
 const p=await browser.newPage({viewport});let errors=[];p.on("pageerror",e=>errors.push(String(e)));await p.goto(url);await p.locator("#width option").first().waitFor({state:"attached"});
 assert.deepEqual(await p.locator("#width option").evaluateAll(es=>es.map(e=>Number(e.value))),[1000,2000]);
 assert.deepEqual(await p.locator("#mode option").evaluateAll(es=>es.map(e=>e.value)),["COUNT","SUM","MIN","MAX","AVG","STDDEV","LAST"]);
 assert.deepEqual(await p.locator("#samples .col").evaluateAll(es=>es.map(e=>[Number(e.dataset.timestamp),Number(e.dataset.value)])),d.samples.map(x=>[x.timestamp,x.value]));
 for(const c of d.cases){await p.locator("#width").selectOption(String(c.width));await p.locator("#mode").selectOption(c.mode);
 assert.deepEqual(await p.locator("#rollups .col").evaluateAll(es=>es.map(e=>[Number(e.dataset.timestamp),Number(e.dataset.value)])),c.buckets.map(b=>[b.start,b.value]));
 assert.deepEqual(await p.locator("#rows tr").evaluateAll(es=>es.map(e=>Array.from(e.cells).map(x=>x.textContent))),c.buckets.map(b=>[String(b.start),fmt(b.value)]));
 if(c.mode==="STDDEV")assert.match(await p.locator("#mode-detail").textContent(),/sample spread/i);
 if(c.mode==="LAST")assert.match(await p.locator("#mode-detail").textContent(),/last observed value/i);
 assert.equal(await p.evaluate(()=>document.documentElement.scrollWidth<=innerWidth),true);
 assert.match(await p.locator("#empty").textContent(),c.width===1000?/3000 ms/:/All represented windows/);
 }assert.deepEqual(errors,[]);await p.close();
}}finally{await browser.close()}
console.log("Ferrite: 14 native rollup combinations × two viewports verified");

"use strict";
const by=id=>document.getElementById(id), view=(tag,cls,label)=>{let e=document.createElement(tag);if(cls)e.className=cls;if(label!==undefined)e.textContent=label;return e;};
const format=x=>Number(x.toFixed(6)).toString();
function chart(id,entries,key,sample){
  by(id).replaceChildren();let max=Math.max(1,...entries.map(x=>x.value));
  for(const x of entries){
    const col=view("div","col"+(sample?" sample":"")),bar=view("div","column-bar");
    col.dataset.timestamp=String(x[key]);col.dataset.value=String(x.value);col.setAttribute("aria-label",x[key]+" ms: "+format(x.value));
    bar.style.height=(80*x.value/max)+"%";col.append(view("span","value",format(x.value)),bar,view("span","ticks",String(x[key])));by(id).append(col);
  }
}
function render(d){
  const width=Number(by("width").value),mode=by("mode").value;
  const c=d.cases.find(x=>x.width===width&&x.mode===mode);
  if(!c){by("result").textContent="Native result unavailable";by("rows").replaceChildren();by("rollups").replaceChildren();return;}
  by("result").textContent=mode+" · "+width+" ms windows";
  by("mode-detail").textContent=mode==="STDDEV"?"Sample spread (n − 1 denominator); a single observation has zero spread.":mode==="LAST"?"Last observed value in timestamp order.":mode==="SUM"?"Finite sums use the exact represented input values before rounding.":mode==="AVG"?"Finite means divide the exact represented sum before rounding.":"Only observations in each half-open window contribute.";
  chart("rollups",c.buckets,"start",false);by("rows").replaceChildren();
  for(const b of c.buckets){let row=view("tr");row.append(view("td","",String(b.start)),view("td","",format(b.value)));by("rows").append(row);}
  const missing=[];for(let t=0;t<=d.samples[d.samples.length-1].timestamp;t+=width)if(!c.buckets.some(b=>b.start===t))missing.push(t);
  by("empty").textContent=missing.length?"No samples in window"+(missing.length>1?"s":"")+" starting at "+missing.join(", ")+" ms. No bucket emitted.":"All represented windows contain samples.";
}
fetch("capture.json").then(r=>{if(!r.ok)throw Error();return r.json()}).then(d=>{
  if(d.schema!=="ferrite-rollups-v2"||d.cases.length!==14)throw Error();
  by("source").textContent="Native source "+d.source.slice(0,12)+" · "+d.cases.length+" verified query combinations";
  for(const v of [...new Set(d.cases.map(c=>c.width))]){const o=view("option","",v+" ms");o.value=String(v);by("width").append(o);}
  for(const v of [...new Set(d.cases.map(c=>c.mode))]){const o=view("option","",v);o.value=v;by("mode").append(o);}
  chart("samples",d.samples,"timestamp",true);by("width").onchange=by("mode").onchange=()=>render(d);render(d);
}).catch(()=>{by("source").textContent="Native output unavailable. Refresh to retry.";by("width").disabled=true;by("mode").disabled=true;});

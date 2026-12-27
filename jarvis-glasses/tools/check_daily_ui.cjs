/** Local UI contract smoke test. Executes the real JS without Android or the graphics renderer. */
'use strict';
const fs = require('node:fs'), vm = require('node:vm'), assert = require('node:assert/strict');
const root = __dirname + '/../android/app/src/main/';
const html = fs.readFileSync(root + 'assets/cc/index.html','utf8');
const code = fs.readFileSync(root + 'assets/cc/cc.js','utf8');
const model = fs.readFileSync(root + 'java/com/jarvis/glasses/ui/CcModel.kt','utf8');
const rows = [...model.matchAll(/tool\("([^"]+)", "([^"]+)"/g)].map(([,id,name]) => ({id,name,link:true}));
assert.equal(rows.length,25);
function element() {
  const flags = new Set();
  return {
    style:{}, dataset:{}, attrs:{}, events:{}, children:[], hidden:false, scrollTop:0, offsetParent:{},
    classList:{contains:n=>flags.has(n),toggle(n,b){ if(b) flags.add(n); else flags.delete(n); }},
    setAttribute(k,v){this.attrs[k]=v;}, addEventListener(k,f){this.events[k]=f;},
    click(){this.events.click();}, appendChild(el){this.children.push(el);}, append(...c){this.children.push(...c);},
    replaceChildren(){this.children=[];}, focus(){}, blur(){}, querySelector(){return null;}
  };
}
const elements = Object.fromEntries([...html.matchAll(/ id="([^"]+)"/g)].map(([,id])=>[id,element()]));
const nav = [...html.matchAll(/data-tab="([^"]+)"/g)].map(([,tab])=>Object.assign(element(),{dataset:{tab}}));
const document = {body:element(),getElementById:id=>elements[id],createElement:element,
  addEventListener(){},querySelectorAll:q=>q==='#nav button'?nav:[]};
const messages = [];
const window = {innerWidth:412,innerHeight:1006,addEventListener(){},JarvisBridge:{postMessage:m=>messages.push(JSON.parse(m))}};
let now=0, tick;
vm.runInNewContext(code.replace('eng = new Engine();','eng = null;'),{document,window,
  setInterval(){},clearInterval(){},setTimeout(f){tick=f;},clearTimeout(){},cancelAnimationFrame(){},performance:{now:()=>now}});
const cc=window.JarvisCC, el=elements;
assert.equal(messages.pop().type,'ready');
assert.equal(nav.length,5);
for (const [w,h,fold] of [[412,1006],[360,640],[320,360],[800,400],[412,1006,'half']]) {
  window.innerWidth=w; window.innerHeight=h;
  cc.layout({fold:fold||'flat',hingeTop:470,hingeBottom:495,insetTop:24,insetBottom:22});
  cc.apply({tab:'command',phase:'idle',timerMs:90000,page:null,actions:[],labels:{glasses:{name:'Glasses',meta:'Connected'}}});
  assert.equal(el.timerBtn.textContent,'01:30');
  now+=1000; tick(); assert.equal(el.timerBtn.textContent,'01:29');
  assert.ok(!el.nav.hidden && !el.panel.hidden && !el.quick.hidden);
  const space=h-parseFloat(el.panel.style.top)-parseFloat(el.panel.style.bottom);
  assert.ok(space>=136,'insufficient space '+space);
  el.videoBtn.click(); assert.equal(messages.pop().id,'daily.video');
  el.photoBtn.click(); assert.equal(messages.pop().id,'photo.shoot');
  assert.ok(el.camera.hidden);
  cc.apply({camera:{text:'מה לעשות עם התמונה?',seconds:30,actions:[{id:'photo.save:a1',label:'שמור'},{id:'photo.discard:a1',label:'מחק',danger:true}]}});
  assert.ok(!el.camera.hidden && el.cameraTime.textContent.startsWith('30'));
  now+=2000; tick(); assert.ok(el.cameraTime.textContent.startsWith('28'));
  el.cameraActs.children[0].click(); assert.equal(messages.pop().id,'photo.save:a1');
  cc.apply({actions:[{id:'confirm.yes',label:'אישור'}]});
  assert.ok(el.camera.hidden,'a PC approval stands alone');
  cc.apply({actions:[],camera:null}); assert.ok(el.camera.hidden && el.cameraTime.textContent==='');
  el.timerBtn.click(); assert.equal(messages.pop().id,'timer.open');
  el.claudeBtn.click(); assert.equal(messages.pop().id,'claude.menu');
  el.dailyBtn.click(); assert.equal(messages.pop().tab,'daily');
  cc.apply({tab:'daily',page:{id:'daily',title:'כלים',rows,back:true}});
  assert.ok(el.panel.hidden && !el.page.hidden && !el.categories.hidden);
  assert.equal(el.rows.children.length,25);
  assert.ok(parseFloat(el.rows.style.top) >= parseFloat(el.categories.style.top)+44);
  const shown = new Set();
  for (let i=1;i<=5;i++) {
    el.categories.children[i].click();
    assert.equal(el.rows.children.length,[0,13,5,4,3,3][i]);
    for (const row of el.rows.children) { row.children[0].click(); shown.add(messages.pop().id); }
  }
  assert.equal(shown.size,25);
  el.back.click(); assert.equal(messages.pop().type,'back');
  cc.apply({tab:'command',page:null,timerMs:0});
  el.typeBtn.click(); assert.ok(!el.askForm.hidden && el.quick.hidden);
  el.ask.value='טיימר לחמש דקות';
  el.askForm.events.submit({preventDefault(){}});
  assert.equal(messages.pop().text,el.ask.value || 'טיימר לחמש דקות');
  const follow=[{id:'follow.add:12',label:'הוסף חלב'}, {id:'follow.hour:12',label:'בעוד שעה'},
                {id:'follow.dismiss:12',label:'לא עכשיו'}];
  cc.apply({phase:'idle',actions:follow});
  assert.equal(el.actions.children.length,3);
  for (let i=0;i<3;i++) {
    const b=el.actions.children[i];
    assert.equal(b.textContent,follow[i].label);
    b.click(); assert.equal(messages.pop().id,follow[i].id);
  }
  cc.apply({tab:'reminders',page:{id:'reminders',back:true,title:'Reminders',rows:[
     {id:'r5',name:'Test',line:'Future',acts:[{id:'retime:7000',label:'שינוי זמן'},
       {id:'done',label:'סיום'},{id:'delete',label:'מחיקה',danger:true}]}]}});
  el.rows.children[0].children[0].click();
  const options=el.rows.children[0].children[1].children;
  assert.equal(options.length,3);
  options[0].click();
  const action=messages.pop();
  assert.equal(action.id,'retime:7000'); assert.equal(action.row,'r5'); assert.equal(action.page,'reminders');
  cc.apply({tab:'command',page:null,actions:[]});
  assert.ok(el.actions.hidden);
  cc.apply({phase:'notice',actions:[{id:'confirm.yes',label:'אישור'},{id:'confirm.no',label:'ביטול'}]});
  assert.ok(!el.actions.hidden && el.quick.hidden && el.typeBtn.hidden);
  el.actions.children[1].click(); assert.equal(messages.pop().id,'confirm.no');
}
console.log('PASS: 5 geometries, 25 tools, photo button, camera strip, filters, countdown, input, contextual actions, retiming, confirmation and cancellation');

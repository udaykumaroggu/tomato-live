'use strict';
const $=s=>document.querySelector(s);
const esc=v=>String(v??'').replace(/[&<>"']/g,c=>({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[c]));
const money=v=>new Intl.NumberFormat('en-IN',{style:'currency',currency:'INR',maximumFractionDigits:2}).format(Number(v)||0);
const short=id=>String(id||'').slice(0,8).toUpperCase();
const fmt=s=>String(s||'').replaceAll('_',' ').toLowerCase().replace(/\b\w/g,c=>c.toUpperCase());
const isDone=o=>['DELIVERED','CANCELLED'].includes(o.status);
const menu=[
 {id:'biryani',name:'Hyderabadi chicken biryani',price:249,img:'biryani.jpg',desc:'Fragrant basmati rice, spiced chicken and slow-cooked masala.'},
 {id:'paneer',name:'Paneer tikki',price:189,img:'paneer.jpg',desc:'Golden paneer patties with aromatic spices.'},
 {id:'pizza',name:'Margherita pizza',price:229,img:'pizza.jpg',desc:'Tomato, mozzarella and fresh basil on a baked crust.'},
 {id:'dosa',name:'Masala dosa',price:129,img:'dosa.jpg',desc:'Crisp dosa filled with seasoned potato masala.'}
];
const nav={customer:[['menu','Order food','⌂'],['orders','My orders','▤'],['support','Order support','?']],restaurant:[['kitchen','Kitchen orders','▤']],rider:[['deliveries','Delivery queue','↗']],admin:[['operations','Operations','▥'],['accounts','Create account','＋']]};
const initial=()=>({customer:[],restaurant:[],rider:[],admin:[]});
let accounts=initial(),role='customer',indices={},demo=false,positions={},config={evaluation_enabled:false},view='menu';
try{
 const saved=JSON.parse(sessionStorage.getItem('tomato-live-session-v1')||'null');
 if(saved){accounts={...initial(),...saved.accounts};indices=saved.indices||{};demo=!!saved.demo;positions=saved.positions||{};role=nav[saved.role]?saved.role:'customer';view=nav[role][0][0];}
}catch(_){}
let me=null,orders=[],restaurants=[],offers=[],route=null,ops=null,selected=null,tracking=null,stream=null,streamState='Disconnected',supportAnswer=null,cart={},formState={restaurant:'',lat:'17.448',lng:'78.402'},busy=false,refreshing=false,pingBusy=false,checkoutKey=null,checkoutPayload='',refreshTimer=null,toastTimer=null,sessionRevision=0;
function save(){try{sessionStorage.setItem('tomato-live-session-v1',JSON.stringify({accounts,indices,demo,positions,role}));}catch(_){}}
function actor(){return (accounts[role]||[])[indices[role]||0]||null}
function token(){return actor()?.token}
function toast(message,error=false){const t=$('#toast');t.textContent=message;t.className='toast'+(error?' error':'');t.hidden=false;clearTimeout(toastTimer);toastTimer=setTimeout(()=>t.hidden=true,4500)}
async function api(path,{method='GET',body,auth=token(),headers={}}={}){
 const h={...headers};if(auth)h.Authorization='Bearer '+auth;if(body!==undefined)h['Content-Type']='application/json';
 const r=await fetch(path,{method,headers:h,body:body===undefined?undefined:JSON.stringify(body),cache:'no-store'});
 let data;try{data=await r.json()}catch(_){data={}}
 if(!r.ok){let e=new Error(data.error?.message||('Request failed ('+r.status+')'));e.status=r.status;throw e}
 return data;
}
function head(title,desc,action=''){return '<div class="page-head"><div><h1>'+esc(title)+'</h1><p>'+esc(desc)+'</p></div>'+action+'</div>'}
function btn(label,action,extra='',cls='primary'){return '<button class="btn '+cls+'" data-action="'+action+'" '+extra+'>'+esc(label)+'</button>'}
function badge(status){return '<span class="status '+esc(String(status).toLowerCase())+'">'+esc(fmt(status))+'</span>'}
function empty(title,detail){return '<div class="empty"><strong>'+esc(title)+'</strong>'+esc(detail)+'</div>'}
function field(name,label,value,type='text',extra=''){return '<label class="field">'+esc(label)+'<input name="'+name+'" type="'+type+'" value="'+esc(value)+'" '+extra+'></label>'}
function selectControl(name,label,options,value){return '<label class="field">'+esc(label)+'<select name="'+name+'">'+options.map(o=>'<option value="'+esc(o.value)+'" '+(String(o.value)===String(value)?'selected':'')+'>'+esc(o.label)+'</option>').join('')+'</select></label>'}
function renderChrome(){
 $('#roles').innerHTML=Object.keys(nav).map(r=>'<button class="role '+(r===role?'active':'')+'" data-role="'+r+'">'+fmt(r)+'</button>').join('');
 $('#navigation').innerHTML=nav[role].map(([id,label,icon])=>'<button class="navitem '+(view===id?'active':'')+'" data-view="'+id+'"><span class="nav-icon" aria-hidden="true">'+icon+'</span>'+label+'</button>').join('');
 $('#loginBtn').textContent=actor()?'Account':'Sign in';
 $('#sessionLabel').textContent=demo?'Demo is active':(actor()?fmt(role)+' session':'Demo workspace');
 $('#sessionHint').textContent=demo?'Switch roles to follow the same order.':actor()?'Signed in to the backend.':'Start a demo to try the full delivery flow.';
 $('#demoBtn').textContent=demo?'New demo':'Start demo';
 $('#demoBtn').disabled=!config.evaluation_enabled||busy;
 if(!config.evaluation_enabled&&!demo)$('#sessionHint').textContent='Demo disabled. Sign in using your account.';
}
function captureForm(){
 const f=$('#checkout');if(f){formState.restaurant=f.restaurant.value;formState.lat=f.lat.value;formState.lng=f.lng.value}
}
function chooseRole(r,i){
 captureForm();if(stream)stream.abort();sessionRevision++;role=r;if(i!==undefined)indices[r]=i;view=nav[r][0][0];me=null;orders=[];restaurants=[];offers=[];route=null;ops=null;selected=null;tracking=null;supportAnswer=null;save();render();refresh(true);
}
function chooseView(v){captureForm();view=v;if(stream)stream.abort();supportAnswer=null;render();if(v==='orders'&&selected)connectTrack(selected);refresh(true)}
function gate(){return '<div class="notice">Sign in or start a demo to use this workspace. '+(config.evaluation_enabled?'Demo creates customer, restaurant and rider accounts.':'Evaluation mode is disabled on this server.')+'</div>'}
function render(){
 renderChrome();
 if(view==='menu')renderMenu();
 else if(view==='orders')renderOrders();
 else if(view==='kitchen')renderKitchen();
 else if(view==='deliveries')renderRider();
 else if(view==='operations')renderOps();
 else if(view==='accounts')renderAccounts();
 else if(view==='support')renderSupport();
}
function renderMenu(){
 const restaurantOptions=restaurants.map(r=>({value:r.id,label:r.username||('Demo kitchen · '+short(r.id))}));
 if(demo&&accounts.restaurant[0])restaurantOptions.sort((a,b)=>Number(b.value===accounts.restaurant[0].id)-Number(a.value===accounts.restaurant[0].id));
 if(!restaurantOptions.some(o=>o.value===formState.restaurant))formState.restaurant=restaurantOptions[0]?.value||'';
 const cards=menu.map(m=>'<article class="food-card"><img class="food-image" src="img/'+m.img+'" alt="'+esc(m.name)+'"><div class="food-body"><h3>'+esc(m.name)+'</h3><p>'+esc(m.desc)+'</p><div class="food-foot"><span class="price">'+money(m.price)+'</span>'+qty(m.id)+'</div></div></article>').join('');
 $('#main').innerHTML=head('Good food, on the way.','Order your favourites and track them from kitchen to doorstep.')+'<section class="hero"><div class="hero-content"><div class="hero-eyebrow">FRESHLY PREPARED · LIVE TRACKING</div><h2>From the kitchen<br>to your doorstep.</h2><p>Place an order, follow its progress, and see your rider’s latest location.</p></div></section>'+(actor()?'':gate())+'<div class="split spaced"><section><div class="section-head"><h2>Explore the menu</h2><span class="muted tiny">Sample menu · '+menu.length+' dishes</span></div><div class="menu-grid">'+cards+'</div></section><aside class="panel cart-panel"><div class="section-head"><h2>Your cart</h2><span id="cartCount" class="muted tiny"></span></div><div id="cartContent"></div><form id="checkout">'+selectControl('restaurant','Restaurant',restaurantOptions.length?restaurantOptions:[{value:'',label:'No restaurant available'}],formState.restaurant)+'<div class="divider"></div><h3>Delivery coordinates</h3><div class="two">'+field('lat','Latitude',formState.lat,'number','step="any" min="-90" max="90" required')+field('lng','Longitude',formState.lng,'number','step="any" min="-180" max="180" required')+'</div><p class="inline-note">The sample destination is in Hyderabad. You can edit the coordinates.</p><div class="divider"></div><button id="placeBtn" class="btn primary block" type="submit">Place order</button></form></aside></div>';
 updateCart();
}
function qty(id){const n=cart[id]||0;return n?'<div class="qty"><button data-action="quantity" data-id="'+id+'" data-delta="-1" aria-label="Remove one">−</button><span>'+n+'</span><button data-action="quantity" data-id="'+id+'" data-delta="1" aria-label="Add one">+</button></div>':btn('Add +','quantity','data-id="'+id+'" data-delta="1"','subtle small')}
function updateCart(){const count=Object.values(cart).reduce((a,b)=>a+b,0);const total=menu.reduce((sum,m)=>sum+(cart[m.id]||0)*m.price,0);
 if(!$('#cartContent'))return;
 $('#cartCount').textContent=count+' item'+(count===1?'':'s');
 $('#cartContent').innerHTML=(count?menu.filter(m=>cart[m.id]).map(m=>'<div class="cart-line"><div><strong>'+esc(m.name)+'</strong><br><span>'+cart[m.id]+' × '+money(m.price)+'</span></div><strong>'+money(cart[m.id]*m.price)+'</strong></div>').join(''):'<div class="cart-empty">Your cart is empty. Add something delicious.</div>')+'<div class="sum"><span>Total</span><span>'+money(total)+'</span></div>';
 $('#placeBtn').disabled=!count||!actor()||!formState.restaurant||busy;
}
function orderItems(o){return (o.items||[]).map(i=>esc(i.name||i.item_id||'Item')+' × '+esc(i.quantity||1)).join(' · ')||'No item details'}
function orderCard(o,mode){
 let actions='';
 if(mode==='customer'){
   actions+=btn('Track order','track','data-id="'+esc(o.id)+'"','subtle small');
   if(o.payment_status!=='PAID'&&o.status==='PLACED'&&config.evaluation_enabled)actions+=btn('Pay '+money(o.total)+' (mock)','pay','data-id="'+esc(o.id)+'"','primary small');
   if(['PLACED','ACCEPTED','READY'].includes(o.status))actions+=btn('Cancel','status','data-id="'+esc(o.id)+'" data-status="CANCELLED"','danger small');
 }else if(mode==='restaurant'){
   if(o.status==='PLACED'&&o.payment_status==='PAID')actions+=btn('Accept order','status','data-id="'+esc(o.id)+'" data-status="ACCEPTED"');
   if(o.status==='PLACED'&&o.payment_status!=='PAID')actions+='<span class="inline-note">Waiting for payment</span>';
   if(o.status==='ACCEPTED')actions+=btn('Mark ready','status','data-id="'+esc(o.id)+'" data-status="READY"');
   if(['PLACED','ACCEPTED','READY'].includes(o.status))actions+=btn('Cancel','status','data-id="'+esc(o.id)+'" data-status="CANCELLED"','danger small');
 }else if(mode==='rider'){
   if(o.status==='READY')actions+=btn('Confirm pickup','status','data-id="'+esc(o.id)+'" data-status="PICKED_UP"');
   if(o.status==='PICKED_UP')actions+=btn('Mark delivered','status','data-id="'+esc(o.id)+'" data-status="DELIVERED"');
 }
 return '<article class="order-card '+(mode==='customer'&&selected===o.id?'selected':'')+'"><div class="order-top"><h3>Order #'+short(o.id)+'</h3>'+badge(o.status)+'</div><div class="order-meta">'+orderItems(o)+'</div><div class="row-between"><strong>'+money(o.total)+'</strong>'+badge(o.payment_status||'PENDING')+'</div><div class="order-meta">'+(o.rider_id?'Rider #'+short(o.rider_id):'No rider assigned')+(o.created_at?' · '+new Date(o.created_at*1000).toLocaleString('en-IN',{dateStyle:'medium',timeStyle:'short'}):'')+'</div>'+(actions?'<div class="order-actions">'+actions+'</div>':'')+'</article>';
}
function metrics(items){return '<div class="metrics">'+items.map(([label,value])=>'<div class="metric"><span>'+esc(label)+'</span><strong>'+esc(value)+'</strong></div>').join('')+'</div>'}
function renderOrders(){
 if(selected&&!orders.some(o=>o.id===selected)){selected=null;tracking=null}
 if(!selected&&orders.length)selected=orders[0].id;
 $('#main').innerHTML=head('My orders','Stay up to date from placement to delivery.',btn('Order food','menu','','subtle'))+(actor()?'':gate())+'<div class="split spaced"><section><div class="section-head"><h2>Order history</h2><span class="muted tiny">'+orders.length+' orders</span></div><div class="orders-list">'+(orders.length?orders.map(o=>orderCard(o,'customer')).join(''):empty('No orders yet','Add something from the menu and place your first order.'))+'</div></section><aside id="trackingArea" class="panel tracking-panel"></aside></div>';
 renderTracking();
}
function renderTracking(){
 const el=$('#trackingArea');if(!el)return;const source=orders.find(o=>o.id===selected);
 if(!source){el.innerHTML='<h2>Live tracking</h2>'+empty('No order selected','Your rider’s location and delivery progress will appear here.');return}
 const o={...source,...(!isDone(source)&&tracking?.order_id===source.id?tracking:{})};
 if(isDone(o))streamState='Completed';
 const stages=[['PLACED','Order placed'],['ACCEPTED','Kitchen accepted'],['READY','Food ready'],['PICKED_UP','On the way'],['DELIVERED','Delivered']];
 const index=stages.findIndex(s=>s[0]===o.status);
 const eta=o.eta_seconds==null?'—':o.status==='DELIVERED'?'Delivered':Math.ceil(o.eta_seconds/60)+' min';
 el.innerHTML='<div class="row-between"><h2>Live tracking</h2><span class="tracking-tag">'+esc(streamState)+'</span></div><div class="order-meta">Order #'+short(o.id)+' · '+badge(o.status)+'</div><div class="tracking-eta"><div><div class="muted tiny">Estimated arrival</div><strong>'+eta+'</strong></div><div class="tiny muted">'+(o.rider_online?'Rider online':o.rider_id?'Rider offline / no signal':'Awaiting rider')+'</div></div>'+plot(o)+'<div class="progress">'+(o.status==='CANCELLED'?'<div class="notice">This order has been cancelled.</div>':stages.map((s,i)=>'<div class="step '+(i<index?'done':i===index?'current':'')+'"><span class="step-dot">'+(i<index?'✓':i===index?'●':'')+'</span>'+s[1]+'</div>').join(''))+'</div><div class="inline-note">ETA is a distance-based estimate, not live traffic navigation.'+(o.rider_location?' Latest GPS: '+Number(o.rider_location.lat).toFixed(5)+', '+Number(o.rider_location.lng).toFixed(5)+'.':'')+'</div>';
}
function plot(o){
 const pts=[{p:o.pickup,cls:'pickup',label:'P',name:'Pickup'},{p:o.dropoff,cls:'drop',label:'D',name:'Delivery'},{p:o.rider_location,cls:'rider',label:'R',name:'Rider'}].filter(x=>x.p&&Number.isFinite(Number(x.p.lat))&&Number.isFinite(Number(x.p.lng)));
 if(!pts.length)return '';
 const lats=pts.map(x=>+x.p.lat),lngs=pts.map(x=>+x.p.lng),minLat=Math.min(...lats),minLng=Math.min(...lngs),dy=Math.max(.001,Math.max(...lats)-minLat),dx=Math.max(.001,Math.max(...lngs)-minLng);
 return '<div><div class="map" aria-label="Live coordinate plot">'+pts.map(x=>'<span class="pin '+x.cls+'" title="'+x.name+'" style="left:'+(16+68*(x.p.lng-minLng)/dx)+'%;top:'+(84-68*(x.p.lat-minLat)/dy)+'%">'+x.label+'</span>').join('')+'</div><div class="map-legend">'+pts.map(x=>'<span><b>'+x.label+'</b> '+x.name+'</span>').join('')+'</div><div class="inline-note">Coordinate view · not a street map</div></div>';
}
async function connectTrack(id){
 if(stream)stream.abort();if(!token()||view!=='orders'||!id)return;
 if(orders.some(o=>o.id===id&&isDone(o))){tracking=null;streamState='Completed';renderTracking();return;}
 const controller=new AbortController();stream=controller;const auth=token();streamState='Connecting';renderTracking();
 try{
  const r=await fetch('/api/orders/'+encodeURIComponent(id)+'/track',{headers:{Authorization:'Bearer '+auth,Accept:'text/event-stream'},signal:controller.signal});
  if(!r.ok||!r.body)throw Error('Tracking unavailable');
  streamState='● Live';renderTracking();const reader=r.body.getReader(),decoder=new TextDecoder();let buffer='';
  while(!controller.signal.aborted){
   const result=await reader.read();if(result.done)break;buffer+=decoder.decode(result.value,{stream:true}).replace(/\r\n/g,'\n');
   let end;while((end=buffer.indexOf('\n\n'))>=0){const event=buffer.slice(0,end);buffer=buffer.slice(end+2);const data=event.split('\n').filter(s=>s.startsWith('data:')).map(s=>s.slice(5).trim()).join('\n');if(data){try{const payload=JSON.parse(data);if(payload.order_id===id&&selected===id&&stream===controller){tracking=payload;if(isDone(payload))streamState='Completed';renderTracking();}}catch(_){}}}
  }
 }catch(e){if(!controller.signal.aborted){streamState='Reconnecting';renderTracking()}}
 finally{if(stream===controller&&!controller.signal.aborted){stream=null;if(tracking?.order_id===id&&isDone(tracking)){streamState='Completed';renderTracking();return;}streamState='Reconnecting';renderTracking();setTimeout(()=>{if(view==='orders'&&selected===id&&!stream)connectTrack(id)},2500)}}
}
function renderKitchen(){
 const active=orders.filter(o=>!isDone(o));
 $('#main').innerHTML=head('Kitchen orders','Accept paid orders and notify dispatch when food is ready.')+(actor()?'':gate())+metrics([['To accept',active.filter(o=>o.status==='PLACED'&&o.payment_status==='PAID').length],['Preparing',active.filter(o=>o.status==='ACCEPTED').length],['Ready / in delivery',active.filter(o=>['READY','PICKED_UP'].includes(o.status)).length]])+'<div class="section-head"><h2>Incoming & active</h2><span class="muted tiny">Refreshes automatically</span></div><div class="orders-list">'+(active.length?active.map(o=>orderCard(o,'restaurant')).join(''):empty('Kitchen is clear','New customer orders appear here.'))+'</div><div class="section-head spaced"><h2>Completed</h2></div><div class="orders-list">'+(orders.filter(isDone).map(o=>orderCard(o,'restaurant')).join('')||empty('No completed orders','Delivered and cancelled orders will appear here.'))+'</div>';
}
function renderRider(){
 const a=actor();const riders=accounts.rider||[];const own=positions[a?.id]||me?.location||me||{lat:17.44,lng:78.39};
 const active=orders.filter(o=>!isDone(o));
 const gps='<form id="gpsForm"><div class="two">'+field('lat','Latitude',Number(own.lat||0).toFixed(5),'number','step="any" min="-90" max="90" required')+field('lng','Longitude',Number(own.lng||0).toFixed(5),'number','step="any" min="-180" max="180" required')+'</div><button class="btn primary block" type="submit" '+(!a?'disabled':'')+'>Send location</button></form>';
 const rideSelector=riders.length>1?selectControl('rider','Demo rider',riders.map((r,i)=>({value:i,label:'Rider '+(i+1)+' · '+short(r.id)})),indices.rider||0):'';
 $('#main').innerHTML=head('Delivery queue','Accept an offer, confirm pickup and complete the delivery.')+(actor()?'':gate())+metrics([['Open offers',offers.length],['Active deliveries',active.length],['Capacity',me?.capacity??a?.capacity??'—']])+'<div class="split"><section><div class="section-head"><h2>Incoming offers</h2><span class="muted tiny">Accept within 30 seconds</span></div><div class="stack">'+(offers.length?offers.map(o=>'<div class="offer"><div class="row-between"><strong>Order #'+short(o.order_id)+'</strong><span class="status placed">New offer</span></div>'+btn('Accept delivery','accept','data-id="'+esc(o.offer_id)+'"')+'</div>').join(''):empty('No active offers','Ready orders are dispatched to nearby online riders.'))+'</div><div class="section-head spaced"><h2>My deliveries</h2></div><div class="stack">'+(active.map(o=>orderCard(o,'rider')).join('')||empty('No assigned deliveries','Accept an offer to begin.'))+'</div><div class="section-head spaced"><h2>Completed</h2></div><div class="stack">'+(orders.filter(isDone).map(o=>orderCard(o,'rider')).join('')||empty('No completed deliveries','Completed orders appear here.'))+'</div></section><aside class="stack"><div class="panel"><div class="row-between"><h2>Rider location</h2>'+badge(me?.online?'ONLINE':'OFFLINE')+'</div>'+rideSelector+'<p class="inline-note spaced">'+(demo?'Simulated demo GPS sends each demo rider a location every 5 seconds. A picked-up rider moves toward the delivery coordinate.':'Send your latest coordinates; a rider becomes offline after 60 seconds with no pings.')+'</p>'+gps+'</div><div class="panel"><div class="row-between"><h2>Delivery route</h2>'+(route?.batched?badge('BATCHED'):'')+'</div><p class="inline-note spaced">'+(route?Number(route.distance_km||0).toFixed(2)+' km · '+Math.ceil((route.eta_seconds||0)/60)+' min estimated':'No active route')+'</p>'+((route?.stops||[]).map((s,i)=>'<div class="route-stop"><b>'+(i+1)+'</b><span>'+esc(fmt(s.type))+' #'+short(s.order_id)+'<br><span class="muted">'+Number(s.lat).toFixed(4)+', '+Number(s.lng).toFixed(4)+'</span></span></div>').join('')||'<p class="inline-note spaced">Stops will appear after assignment.</p>')+'</div></aside></div>';
}
function renderSupport(){
 const opts=orders.map(o=>({value:o.id,label:'Order #'+short(o.id)+' · '+fmt(o.status)}));if(!opts.some(o=>o.value===selected))selected=opts[0]?.value||null;
 $('#main').innerHTML=head('Order support','Get answers grounded in your order’s actual status and rider data.')+(actor()?'':gate())+'<div class="split spaced"><section class="panel"><h2>Ask Tomato Live</h2><form id="supportForm">'+selectControl('order_id','Select order',opts.length?opts:[{value:'',label:'No orders available'}],selected)+field('question','Your question','Where is my order?','text','maxlength="1000" required')+'<div class="order-actions">'+btn('Where is my order?','question','data-question="Where is my order?"','subtle small')+btn('Why is it late?','question','data-question="Why is it late?"','subtle small')+'</div><button class="btn primary block spaced" type="submit" '+(!actor()||!opts.length?'disabled':'')+'>Ask support</button></form></section><aside class="panel"><h2>Support response</h2><div id="supportResponse" class="spaced">'+supportHtml()+'</div></aside></div>';
}
function supportHtml(){if(!supportAnswer)return empty('Ask a question','The response will use the selected order’s live data.'); const a=supportAnswer;return '<div class="support-answer">'+esc(a.answer)+'</div><div class="spaced row-between">'+badge(a.status||'UNKNOWN')+'<span class="tiny muted">'+esc(fmt(a.delay_reason||'Not classified'))+'</span></div><p class="inline-note spaced">Order #'+short(a.order_id)+' · '+(a.eta_seconds==null?'No current ETA':Math.ceil(a.eta_seconds/60)+' min ETA')+'</p>'}
function renderOps(){
 const reasons=ops?.delay_reasons||{};
 $('#main').innerHTML=head('Operations','Monitor order flow, dispatch and delay classifications.',btn('Create account','accounts','','subtle'))+(actor()?'':gate())+metrics([['Active orders',ops?.active_orders??'—'],['Awaiting rider',orders.filter(o=>o.status==='READY'&&!o.rider_id).length],['Delivered (latest 100)',orders.filter(o=>o.status==='DELIVERED').length]])+'<div class="split"><div class="panel"><h2>Latest orders</h2><div class="table-wrap spaced">'+(orders.length?'<table><thead><tr><th>Order</th><th>Status</th><th>Payment</th><th>Rider</th><th>Total</th></tr></thead><tbody>'+orders.map(o=>'<tr><td>#'+short(o.id)+'</td><td>'+badge(o.status)+'</td><td>'+badge(o.payment_status)+'</td><td>'+(o.rider_id?'#'+short(o.rider_id):'—')+'</td><td>'+money(o.total)+'</td></tr>').join('')+'</tbody></table>':empty('No orders','Order history will appear here.'))+'</div></div><div class="panel"><h2>Delay reasons</h2><div class="stack spaced">'+(Object.keys(reasons).length?Object.entries(reasons).map(([k,v])=>'<div class="row-between"><span>'+esc(fmt(k))+'</span><strong>'+esc(v)+'</strong></div>').join(''):empty('No delay classifications','Active orders are classified from real backend data.'))+'</div></div></div>';
}
function renderAccounts(){
 $('#main').innerHTML=head('Create account','Provision a new customer, restaurant, rider or admin account.')+(actor()?'':gate())+'<section class="panel" style="max-width:580px"><form id="accountForm">'+selectControl('role','Role',['customer','restaurant','rider','admin'].map(r=>({value:r,label:fmt(r)})),'customer')+field('username','Username','','text','minlength="3" maxlength="100" required')+field('password','Password','','password','minlength="10" maxlength="72" required')+'<div class="two">'+field('lat','Latitude','17.44','number','step="any" min="-90" max="90" required')+field('lng','Longitude','78.39','number','step="any" min="-180" max="180" required')+'</div>'+field('capacity','Rider capacity','2','number','min="1" max="20" required')+'<p class="inline-note">Capacity applies to riders only. Use a unique password for each account.</p><button class="btn primary block spaced" type="submit" '+(!actor()?'disabled':'')+'>Create account</button></form><div id="accountResult"></div></section>';
}
function orderFingerprint(xs){return JSON.stringify(xs.map(o=>[o.id,o.status,o.payment_status,o.rider_id,o.updated_at]))}
async function refresh(force=false){
 if(refreshing)return;const a=actor();if(!a)return;refreshing=true;const rev=sessionRevision,auth=a.token;
 try{
  const [identity,list,...extra]=await Promise.all([api('/api/ui/me',{auth}),api('/api/orders',{auth}),...(role==='customer'?[api('/api/ui/restaurants',{auth})]:role==='rider'?[api('/api/riders/'+a.id+'/offers',{auth}),api('/api/riders/'+a.id+'/route',{auth}).catch(e=>{if(e.status===409)return null;throw e})]:role==='admin'?[api('/api/admin/delays',{auth})]:[])]);
  if(rev!==sessionRevision)return;
  const changed=orderFingerprint(orders)!==orderFingerprint(list.orders||[])||me?.online!==identity.online||me===null;
  me=identity;orders=list.orders||[];let extraChanged=false;
  if(role==='customer'){const next=extra[0]?.restaurants||[];extraChanged=JSON.stringify(next)!==JSON.stringify(restaurants);restaurants=next}
  if(role==='rider'){const next=extra[0]?.offers||[];extraChanged=JSON.stringify(next)!==JSON.stringify(offers)||JSON.stringify(route)!==JSON.stringify(extra[1]);offers=next;route=extra[1]}
  if(role==='admin'){extraChanged=JSON.stringify(ops)!==JSON.stringify(extra[0]);ops=extra[0]}
  if(force||changed||extraChanged){
   if(view==='menu'&&(force||extraChanged)){captureForm();renderMenu()}
   else if(view==='orders'){renderOrders();if(selected&&!orders.some(o=>o.id===selected&&isDone(o))&&(!stream||stream.signal.aborted))connectTrack(selected)}
   else if(view==='kitchen')renderKitchen();
   else if(view==='deliveries'&&(!document.activeElement?.closest('#gpsForm')))renderRider();
   else if(view==='operations')renderOps();
   else if(view==='support'&&force)renderSupport();
  }else if(view==='orders'){if(selected&&!stream&&!orders.some(o=>o.id===selected&&isDone(o)))connectTrack(selected);renderTracking()}
 }catch(e){if(rev===sessionRevision&&force)toast(e.message,true)}
 finally{refreshing=false;if(rev!==sessionRevision)refresh(true)}
}
async function pingDemo(){
 if(!demo||pingBusy)return;pingBusy=true;
 try{const activeRiders=accounts.rider||[];const currentAccounts=accounts;await Promise.allSettled(activeRiders.map(async a=>{
    let point=positions[a.id]||{lat:17.44,lng:78.39};
    let assigned=[];try{assigned=(await api('/api/orders',{auth:a.token})).orders||[]}catch(_){}
    const moving=assigned.find(o=>o.status==='PICKED_UP');const target=moving?.dropoff;
    if(target){point={lat:point.lat+(target.lat-point.lat)*.24,lng:point.lng+(target.lng-point.lng)*.24};}
    if(accounts!==currentAccounts||!demo)return;positions[a.id]=point;await api('/api/riders/'+a.id+'/location',{method:'POST',body:point,auth:a.token});
  }));save();
 }finally{pingBusy=false}
}
async function startDemo(){
 if(!config.evaluation_enabled)return;
 if(demo&&!confirm('Create a new demo workspace? Existing orders remain in the database.'))return;
 busy=true;renderChrome();
 try{const data=await api('/api/eval/actors',{method:'POST',auth:null,body:{riders:2,restaurants:1,customers:1,near:{lat:17.44,lng:78.39},rider_capacity:2}});
  const admin=accounts.admin;accounts={customer:data.customers,restaurant:data.restaurants,rider:data.riders,admin};positions={};data.riders.forEach((a,i)=>positions[a.id]={lat:17.44+i*.001,lng:78.39+i*.001});demo=true;indices={};cart={};checkoutKey=null;formState={restaurant:data.restaurants[0].id,lat:'17.448',lng:'78.402'};chooseRole('customer');await pingDemo();toast('Demo is ready. Add food to your cart.');
 }catch(e){toast(e.message,true)}finally{busy=false;renderChrome();updateCart()}
}
async function doAction(action,b){
 const id=b.dataset.id;
 if(action==='quantity'){captureForm();cart[id]=Math.min(100,Math.max(0,(cart[id]||0)+Number(b.dataset.delta)));renderMenu();return}
 if(action==='menu'){chooseView('menu');return}
 if(action==='accounts'){chooseView('accounts');return}
 if(action==='question'){const f=$('#supportForm');if(f)f.question.value=b.dataset.question;return}
 if(action==='track'){selected=id;tracking=null;renderOrders();connectTrack(id);return}
 if(!actor())return toast('Sign in first.',true);
 if(action==='status'&&b.dataset.status==='CANCELLED'&&!confirm('Cancel this order?'))return;
 if(busy)return;busy=true;b.disabled=true;
 try{
  if(action==='pay'){await api('/api/ui/mock-payments/'+id,{method:'POST'});toast('Signed mock payment received.')}
  if(action==='status'){await api('/api/orders/'+id+'/status',{method:'POST',body:{status:b.dataset.status}});toast('Order '+fmt(b.dataset.status).toLowerCase()+'.')}
  if(action==='accept'){await api('/api/riders/'+actor().id+'/offers/'+id+'/accept',{method:'POST'});toast('Delivery accepted.')}
  await refresh(true);
 }catch(e){toast(e.message,true);await refresh(true)}finally{busy=false;b.disabled=false}
}
document.addEventListener('click',e=>{const b=e.target.closest('button');if(!b)return;if(b.dataset.role)chooseRole(b.dataset.role);else if(b.dataset.view)chooseView(b.dataset.view);else if(b.dataset.action){e.preventDefault();doAction(b.dataset.action,b)}});
document.addEventListener('change',e=>{if(e.target.closest('#checkout')){captureForm();updateCart()}if(e.target.name==='rider'&&view==='deliveries')chooseRole('rider',Number(e.target.value));if(e.target.name==='order_id'&&view==='support')selected=e.target.value});
document.addEventListener('submit',async e=>{
 const f=e.target;if(!['checkout','gpsForm','supportForm','accountForm'].includes(f.id))return;e.preventDefault();if(busy||!actor())return;busy=true;
 const submit=f.querySelector('button[type=submit]');if(submit)submit.disabled=true;
 try{
  if(f.id==='checkout'){
   captureForm();const items=menu.filter(m=>cart[m.id]).map(m=>({item_id:m.id,name:m.name,quantity:cart[m.id],price:m.price}));if(!items.length||!formState.restaurant)throw Error('Choose a restaurant and add food.');
   const body={restaurant_id:formState.restaurant,items,dropoff:{lat:Number(formState.lat),lng:Number(formState.lng)}};
   const fingerprint=JSON.stringify(body);if(fingerprint!==checkoutPayload||!checkoutKey){checkoutKey=globalThis.crypto?.randomUUID?.()||('order-'+Date.now()+'-'+Math.random().toString(36).slice(2));checkoutPayload=fingerprint}
   const o=await api('/api/orders',{method:'POST',body,headers:{'Idempotency-Key':checkoutKey}});cart={};checkoutKey=null;selected=o.id;orders=[o,...orders.filter(x=>x.id!==o.id)];chooseView('orders');toast('Order placed. Complete the mock payment to continue.');
  }else if(f.id==='gpsForm'){
   const point={lat:Number(f.lat.value),lng:Number(f.lng.value)};await api('/api/riders/'+actor().id+'/location',{method:'POST',body:point});positions[actor().id]=point;save();toast('Location updated.');await refresh(true);
  }else if(f.id==='supportForm'){
   selected=f.order_id.value;supportAnswer=await api('/api/support/ask',{method:'POST',body:{order_id:selected,question:f.question.value}});$('#supportResponse').innerHTML=supportHtml();
  }else if(f.id==='accountForm'){
   const data=await api('/api/admin/actors',{method:'POST',body:{role:f.role.value,username:f.username.value,password:f.password.value,capacity:Number(f.capacity.value),location:{lat:Number(f.lat.value),lng:Number(f.lng.value)}}});
   f.reset();$('#accountResult').innerHTML='<div class="notice ok spaced">Account created. ID: <span class="wrap-id">'+esc(data.id)+'</span>. Sign in with the username and password you chose.</div>';toast('Account created.');
  }
 }catch(err){toast(err.message,true)}finally{busy=false;if(submit)submit.disabled=false;updateCart()}
});
$('#demoBtn').addEventListener('click',startDemo);
$('#loginBtn').addEventListener('click',()=>{$('#signOut').hidden=!actor()&&!demo;$('#loginDialog').showModal()});
$('#closeLogin').addEventListener('click',()=>$('#loginDialog').close());
$('#signOut').addEventListener('click',()=>{accounts=initial();demo=false;positions={};indices={};cart={};checkoutKey=null;$('#loginDialog').close();chooseRole('customer');toast('Signed out.')});
$('#loginForm').addEventListener('submit',async e=>{
 e.preventDefault();const f=e.target;try{const user=await api('/api/auth/login',{method:'POST',auth:null,body:{username:f.username.value,password:f.password.value}});accounts[user.role]=[user];indices[user.role]=0;if(user.role!=='admin'){demo=false;positions={}}f.reset();$('#loginDialog').close();chooseRole(user.role);toast('Signed in as '+fmt(user.role)+'.')}catch(err){toast(err.message,true)}
});
async function init(){render();try{config=await api('/api/ui/config',{auth:null});$('#connection').className='connection online';$('#connection').innerHTML='<i></i> API online';renderChrome();if(actor())await refresh(true);if(demo)await pingDemo()}catch(e){$('#connection').textContent='API unavailable';toast(e.message,true)}refreshTimer=setInterval(()=>refresh(false),2200);setInterval(pingDemo,5000)}
init();


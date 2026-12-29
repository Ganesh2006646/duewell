"""Hosted Owner Admin & Promo Code Web Dashboard HTML (zero external dependencies, strict CSP)."""

import json

COMMON_CSS = """
:root{--bg:#070b11;--panel:rgba(20,29,40,0.88);--alt:rgba(31,43,58,0.86);--line:rgba(255,255,255,0.12);
--rim:rgba(184,239,219,0.28);--ink:#f2f6f9;--muted:#93a5b6;--mint:#b8efdb;--mintDark:#081c15;--ember:#ff7e58;--teal:#1c6684;}
*{box-sizing:border-box}
body{margin:0;min-height:100vh;color:var(--ink);font-family:system-ui,-apple-system,Segoe UI,Roboto,sans-serif;
background:radial-gradient(900px 540px at 88% 8%,rgba(112,230,190,0.16),transparent 62%),
radial-gradient(760px 520px at 10% 24%,rgba(28,102,132,0.20),transparent 60%),
radial-gradient(640px 460px at 82% 88%,rgba(255,126,88,0.12),transparent 60%),var(--bg);}
.wrap{max-width:1120px;margin:0 auto;padding:24px 16px 64px}
.glass{background:var(--panel);border:1px solid var(--line);border-top-color:var(--rim);border-radius:22px;
box-shadow:0 20px 50px rgba(0,0,0,0.42);backdrop-filter:blur(16px);padding:20px}
.topbar{display:flex;align-items:center;justify-content:space-between;gap:14px;flex-wrap:wrap;margin-bottom:22px}
.brand{display:flex;align-items:center;gap:12px}
.mark{width:44px;height:44px;border-radius:14px;display:grid;place-items:center;font-weight:800;font-size:20px;
color:var(--mint);background:linear-gradient(155deg,#1d3347,#0d1722);border:1px solid rgba(184,239,219,0.45);
box-shadow:0 10px 24px rgba(0,0,0,0.45)}
.muted{color:var(--muted);font-size:13px}
.mono{font-variant-numeric:tabular-nums}
.pill{display:inline-flex;align-items:center;gap:6px;padding:4px 11px;border-radius:999px;font-size:12px;font-weight:600;
border:1px solid var(--line);background:rgba(255,255,255,0.06);color:var(--ink)}
.pill.ok{background:rgba(184,239,219,0.18);color:var(--mint);border-color:rgba(184,239,219,0.35)}
.pill.warn{background:rgba(255,126,88,0.16);color:#ffab92;border-color:rgba(255,126,88,0.35)}
.pill.dim{color:var(--muted)}
button,.btn{appearance:none;border:1px solid var(--line);border-radius:999px;padding:10px 18px;font-size:13.5px;font-weight:650;
cursor:pointer;color:var(--ink);background:linear-gradient(180deg,rgba(45,59,75,0.95),rgba(25,34,46,0.95));
transition:transform .12s ease,opacity .15s ease;text-decoration:none;display:inline-flex;align-items:center;justify-content:center;gap:8px}
button:hover,.btn:hover{transform:translateY(-1px)}
button:active,.btn:active{transform:scale(0.97)}
button.primary,.btn.primary{color:var(--mintDark);border-color:rgba(255,255,255,0.55);
background:linear-gradient(180deg,#d1fae9,#8ee1c3);box-shadow:0 8px 22px rgba(142,225,195,0.22)}
button.danger{color:#ffd8ce;border-color:rgba(255,126,88,0.42);background:linear-gradient(180deg,rgba(102,41,31,0.9),rgba(60,24,20,0.9))}
button.small{padding:7px 13px;font-size:12px}
.kpis{display:grid;grid-template-columns:repeat(4,minmax(0,1fr));gap:12px;margin-bottom:18px}
@media(max-width:780px){.kpis{grid-template-columns:repeat(2,minmax(0,1fr))}}
.kpi .val{font-size:28px;font-weight:750;margin-top:6px}
.tabs{display:flex;gap:8px;flex-wrap:wrap;margin-bottom:18px}
.tab{background:rgba(255,255,255,0.04);color:var(--muted)}
.tab.active{color:var(--mintDark);background:linear-gradient(180deg,#d1fae9,#8ee1c3);border-color:rgba(255,255,255,0.5)}
.section{display:none}.section.active{display:block}
.grid2{display:grid;grid-template-columns:1.15fr 0.85fr;gap:14px}
@media(max-width:860px){.grid2{grid-template-columns:1fr}}
.item{background:var(--alt);border:1px solid var(--line);border-radius:16px;padding:14px;margin-bottom:10px}
.row{display:flex;align-items:center;justify-content:space-between;gap:10px;flex-wrap:wrap}
.actions{display:flex;gap:8px;flex-wrap:wrap;margin-top:10px}
label{display:block;font-size:12px;font-weight:600;color:var(--muted);margin:10px 0 4px}
input,select{width:100%;padding:10px 12px;border-radius:12px;border:1px solid var(--line);background:rgba(9,14,20,0.88);
color:var(--ink);font-size:14px;outline:none}
input:focus,select:focus{border-color:var(--mint)}
.form-grid{display:grid;grid-template-columns:1fr 1fr;gap:10px}
@media(max-width:560px){.form-grid{grid-template-columns:1fr}}
table{width:100%;border-collapse:collapse;font-size:13px}
th,td{text-align:left;padding:10px 8px;border-bottom:1px solid rgba(255,255,255,0.08);vertical-align:middle}
th{color:var(--muted);font-weight:600;font-size:12px}
.table-wrap{overflow-x:auto}
.qr-frame{background:#fff;border-radius:18px;padding:12px;display:inline-block;margin-top:10px}
.qr-frame img{display:block;width:210px;height:210px;object-fit:contain}
.toast{position:fixed;right:18px;bottom:18px;padding:12px 18px;border-radius:14px;background:#101c26;color:#fff;
border:1px solid rgba(184,239,219,0.45);box-shadow:0 12px 32px rgba(0,0,0,0.5);font-size:13px;display:none;z-index:50}
.toast.show{display:block}
.center-card{max-width:460px;margin:10vh auto;text-align:center}
"""


def render_login_page(message="", is_error=False):
    msg_html = ""
    if message:
        cls = "pill warn" if is_error else "pill ok"
        msg_html = f'<div style="margin:14px 0"><span class="{cls}">{_esc(message)}</span></div>'
    return f"""<!doctype html><html lang="en"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>Duewell Owner Console</title><style>{COMMON_CSS}</style></head>
<body><div class="wrap"><div class="glass center-card">
<div class="mark" style="margin:0 auto 14px">D</div>
<h1 style="margin:0 0 8px;font-size:26px">Duewell Owner Console</h1>
<p class="muted" style="margin:0 0 20px">Approve subscription payments, configure promo codes, and manage member access.</p>
{msg_html}
<button id="loginBtn" class="primary" style="width:100%;padding:13px 18px">Sign in with Google</button>
<p class="muted" style="margin-top:16px;font-size:12px">Restricted to verified Owner Gmail account.</p>
</div></div>
<script>
document.getElementById('loginBtn').addEventListener('click',async()=>{{
  const btn=document.getElementById('loginBtn');
  btn.disabled=true;btn.textContent='Redirecting to Google...';
  try{{
    const r=await fetch('/auth/start',{{method:'POST',headers:{{'Content-Type':'application/json'}},body:JSON.stringify({{mode:'admin'}})}});
    const j=await r.json();
    if(!r.ok) throw new Error(j.error||'Sign-in unavailable');
    location.href=j.url;
  }}catch(e){{btn.disabled=false;btn.textContent='Sign in with Google';alert(e.message);}}
}});
</script></body></html>"""


def render_oauth_app_done():
    return f"""<!doctype html><html lang="en"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>Signed in — Duewell</title><style>{COMMON_CSS}</style></head>
<body><div class="wrap"><div class="glass center-card">
<div class="mark" style="margin:0 auto 14px">D</div>
<span class="pill ok" style="margin-bottom:12px">Google sign-in completed</span>
<h1 style="margin:6px 0 8px;font-size:24px">Return to Duewell</h1>
<p class="muted" style="margin:0 0 20px">Your account is verified. Switch back to the Duewell app to continue to your payment or dashboard screen.</p>
<a class="btn primary" href="duewell://auth-done" style="width:100%">Open Duewell app</a>
<p class="muted" style="margin-top:14px;font-size:12px">If the app doesn't open automatically, switch back manually from recents.</p>
</div></div></body></html>"""


def render_public_home(plan_label, price_inr, plan_months):
    return f"""<!doctype html><html lang="en"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>Duewell API & Owner Console</title><style>{COMMON_CSS}</style></head>
<body><div class="wrap"><div class="glass center-card" style="max-width:520px">
<div class="mark" style="margin:0 auto 14px">D</div>
<span class="pill ok" style="margin-bottom:10px">Service online</span>
<h1 style="margin:4px 0 8px;font-size:28px">{_esc(plan_label)}</h1>
<p class="muted" style="margin:0 0 20px">Personal INR receivables ledger with Telugu reminders, UPI payment detection, dynamic QR passes, and encrypted local storage.</p>
<div class="item" style="text-align:left">
  <div class="row"><span class="muted">Membership</span><strong class="mono">₹{int(price_inr)} / {int(plan_months)} months</strong></div>
</div>
<a class="btn primary" href="/admin" style="width:100%;margin-top:8px">Open Owner Console</a>
</div></div></body></html>"""


def render_admin_dashboard(owner_name, owner_email, csrf_token):
    json_csrf = json.dumps(str(csrf_token or "")).replace("<", "\\u003c")
    return f"""<!doctype html><html lang="en"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>Duewell Owner Dashboard</title><style>{COMMON_CSS}</style></head>
<body>
<div class="wrap">
  <div class="topbar">
    <div class="brand">
      <div class="mark">D</div>
      <div>
        <div style="font-size:20px;font-weight:750">Duewell Owner Console</div>
        <div class="muted">{_esc(owner_name)} · {_esc(owner_email)}</div>
      </div>
    </div>
    <div style="display:flex;gap:8px;flex-wrap:wrap">
      <button id="refreshBtn" class="small">Refresh</button>
      <button id="logoutBtn" class="small danger">Sign out</button>
    </div>
  </div>

  <div class="kpis">
    <div class="glass kpi"><div class="muted">Pending approvals</div><div class="val mono" id="kPending" style="color:var(--ember)">0</div></div>
    <div class="glass kpi"><div class="muted">Active members</div><div class="val mono" id="kActive" style="color:var(--mint)">0</div></div>
    <div class="glass kpi"><div class="muted">Approved revenue</div><div class="val mono" id="kRev">₹0</div></div>
    <div class="glass kpi"><div class="muted">Promo uses</div><div class="val mono" id="kPromo">0</div></div>
  </div>

  <div class="tabs">
    <button class="tab active" data-tab="approvals">Approvals</button>
    <button class="tab" data-tab="promos">Promo codes</button>
    <button class="tab" data-tab="members">Members</button>
    <button class="tab" data-tab="settings">QR & Plan</button>
    <button class="tab" data-tab="audit">History</button>
  </div>

  <div id="sec-approvals" class="section active">
    <div class="glass">
      <div class="row" style="margin-bottom:12px">
        <h2 style="margin:0;font-size:18px">Pending UPI payment references</h2>
        <span class="pill warn" id="pendBadge">0 pending</span>
      </div>
      <div id="pendingList"><p class="muted">Loading...</p></div>
    </div>
  </div>

  <div id="sec-promos" class="section">
    <div class="grid2">
      <div class="glass">
        <h2 style="margin:0 0 10px;font-size:18px">Create or update promo code</h2>
        <form id="promoForm">
          <div class="form-grid">
            <div><label>Code (3–24 chars)</label><input id="pCode" placeholder="WELCOME20" maxlength="24" required></div>
            <div><label>Discount type</label>
              <select id="pType">
                <option value="percent">Percent off (%)</option>
                <option value="flat">Flat INR off (₹)</option>
                <option value="free_days">Free access (days)</option>
              </select>
            </div>
            <div><label id="pValLbl">Value (%)</label><input id="pVal" type="number" min="1" max="365" value="20" required></div>
            <div><label>Max uses (0 = unlimited)</label><input id="pMax" type="number" min="0" max="100000" value="50"></div>
            <div><label>Expiry date (optional)</label><input id="pExp" type="date"></div>
            <div><label>Note (optional)</label><input id="pNote" placeholder="Launch offer" maxlength="80"></div>
          </div>
          <label style="display:flex;align-items:center;gap:8px;margin-top:12px;color:var(--ink)">
            <input id="pActive" type="checkbox" checked style="width:auto"> Active right away
          </label>
          <div class="actions"><button type="submit" class="primary">Save promo code</button></div>
        </form>
      </div>
      <div class="glass">
        <h2 style="margin:0 0 10px;font-size:18px">Quick presets</h2>
        <p class="muted">Tap a preset to populate the form cleanly:</p>
        <div class="actions">
          <button type="button" class="small" data-preset="LAUNCH50,percent,50,100,50% off launch">50% Off</button>
          <button type="button" class="small" data-preset="SAVE20,flat,20,100,Flat ₹20 off">₹20 Off</button>
          <button type="button" class="small" data-preset="FREETRIAL7,free_days,7,50,7-day free trial">7-Day Trial</button>
          <button type="button" class="small" data-preset="VIPFREE,percent,100,10,100% VIP pass">100% Free</button>
        </div>
      </div>
    </div>
    <div class="glass" style="margin-top:14px">
      <h2 style="margin:0 0 10px;font-size:18px">Configured promo codes</h2>
      <div class="table-wrap"><table id="promoTable"><thead>
        <tr><th>Code</th><th>Offer</th><th>Uses</th><th>Expires</th><th>Status</th><th>Actions</th></tr>
      </thead><tbody></tbody></table></div>
    </div>
  </div>

  <div id="sec-members" class="section">
    <div class="glass">
      <div class="row" style="margin-bottom:10px">
        <h2 style="margin:0;font-size:18px">Members directory</h2>
        <input id="memberSearch" placeholder="Search name or Gmail..." style="max-width:260px">
      </div>
      <div class="table-wrap"><table id="memberTable"><thead>
        <tr><th>Name</th><th>Email</th><th>Status</th><th>Valid until</th><th>Actions</th></tr>
      </thead><tbody></tbody></table></div>
    </div>
  </div>

  <div id="sec-settings" class="section">
    <div class="grid2">
      <div class="glass">
        <h2 style="margin:0 0 10px;font-size:18px">Premium QR & Plan Settings</h2>
        <form id="settingsForm">
          <label>Owner UPI ID</label><input id="sUpi" placeholder="9398469928@ibl" required>
          <label>Payee display name</label><input id="sPayee" placeholder="Duewell" required>
          <div class="form-grid">
            <div><label>Base plan price (₹)</label><input id="sPrice" type="number" min="1" max="50000" required></div>
            <div><label>Duration (months)</label><input id="sMonths" type="number" min="1" max="24" required></div>
          </div>
          <label>Plan label</label><input id="sLabel" placeholder="Duewell Pro" maxlength="40" required>
          <div class="actions"><button type="submit" class="primary">Save settings</button></div>
        </form>
        <p class="muted" style="margin-top:12px">Dynamic QR codes in the Android app automatically use this UPI ID, payee name, and discounted price after any promo code.</p>
      </div>
      <div class="glass" style="text-align:center">
        <h2 style="margin:0 0 6px;font-size:18px">Hosted Base QR Preview</h2>
        <p class="muted" style="margin:0">Served via <code>/qr</code></p>
        <div id="qrBox"></div>
      </div>
    </div>
  </div>

  <div id="sec-audit" class="section">
    <div class="glass">
      <h2 style="margin:0 0 10px;font-size:18px">Recent payment decisions</h2>
      <div class="table-wrap"><table id="auditTable"><thead>
        <tr><th>Email</th><th>Ref</th><th>Promo</th><th>Amount</th><th>Status</th><th>Validity / Reason</th></tr>
      </thead><tbody></tbody></table></div>
    </div>
  </div>
</div>
<div class="toast" id="toast"></div>
<script>
const CSRF={json_csrf};
let DATA=null;
function toast(msg){{const t=document.getElementById('toast');t.textContent=msg;t.classList.add('show');setTimeout(()=>t.classList.remove('show'),3200);}}
function el(tag,attrs,text){{const n=document.createElement(tag);if(attrs)for(const[k,v]of Object.entries(attrs))n.setAttribute(k,v);if(text!=null)n.textContent=String(text);return n;}}
async function api(path,body){{
  const opts={{credentials:'same-origin',headers:{{}}}};
  if(body!==undefined){{opts.method='POST';opts.headers['Content-Type']='application/json';opts.headers['X-CSRF-Token']=CSRF;opts.body=JSON.stringify(body);}}
  const r=await fetch(path,opts);
  const j=await r.json().catch(()=>({{}}));
  if(!r.ok)throw new Error(j.error||('HTTP '+r.status));
  return j;
}}
document.querySelectorAll('.tab').forEach(btn=>btn.addEventListener('click',()=>{{
  document.querySelectorAll('.tab').forEach(b=>b.classList.toggle('active',b===btn));
  document.querySelectorAll('.section').forEach(s=>s.classList.toggle('active',s.id==='sec-'+btn.dataset.tab));
}}));
document.getElementById('pType').addEventListener('change',e=>{{
  const lbl=document.getElementById('pValLbl');
  const inp=document.getElementById('pVal');
  if(e.target.value==='percent'){{lbl.textContent='Value (%)';inp.max='100';}}
  else if(e.target.value==='flat'){{lbl.textContent='Discount (₹)';inp.max='50000';}}
  else{{lbl.textContent='Free days';inp.max='365';}}
}});
document.querySelectorAll('[data-preset]').forEach(btn=>btn.addEventListener('click',()=>{{
  const[code,type,val,max,note]=btn.dataset.preset.split(',');
  document.getElementById('pCode').value=code;
  document.getElementById('pType').value=type;
  document.getElementById('pVal').value=val;
  document.getElementById('pMax').value=max;
  document.getElementById('pNote').value=note;
  document.getElementById('pType').dispatchEvent(new Event('change'));
}}));
document.getElementById('promoForm').addEventListener('submit',async e=>{{
  e.preventDefault();
  try{{
    await api('/admin/promos/save',{{
      code:document.getElementById('pCode').value.trim(),
      discountType:document.getElementById('pType').value,
      value:Number(document.getElementById('pVal').value),
      maxUses:Number(document.getElementById('pMax').value||0),
      expires:document.getElementById('pExp').value.trim(),
      note:document.getElementById('pNote').value.trim(),
      active:document.getElementById('pActive').checked
    }});
    toast('Promo code saved');e.target.reset();document.getElementById('pActive').checked=true;load();
  }}catch(err){{toast(err.message);}}
}});
document.getElementById('settingsForm').addEventListener('submit',async e=>{{
  e.preventDefault();
  try{{
    await api('/admin/settings',{{
      ownerUpiId:document.getElementById('sUpi').value.trim(),
      ownerPayee:document.getElementById('sPayee').value.trim(),
      priceInr:Number(document.getElementById('sPrice').value),
      planMonths:Number(document.getElementById('sMonths').value),
      planLabel:document.getElementById('sLabel').value.trim()
    }});
    toast('Settings updated');load();
  }}catch(err){{toast(err.message);}}
}});
document.getElementById('memberSearch').addEventListener('input',renderMembers);
document.getElementById('refreshBtn').addEventListener('click',load);
document.getElementById('logoutBtn').addEventListener('click',async()=>{{
  await api('/logout',{{}}).catch(()=>{{}});location.href='/admin';
}});

function renderPending(items){{
  const root=document.getElementById('pendingList');root.innerHTML='';
  document.getElementById('pendBadge').textContent=items.length+' pending';
  if(!items.length){{root.appendChild(el('p',{{class:'muted'}},'All caught up — no pending UPI references.'));return;}}
  for(const item of items){{
    const card=el('div',{{class:'item'}});
    const top=el('div',{{class:'row'}});
    const left=el('div');
    left.appendChild(el('div',{{style:'font-weight:700;font-size:15px'}},(item.name||'Member')+' · '+item.email));
    left.appendChild(el('div',{{class:'muted mono',style:'margin-top:3px'}},'UTR: '+item.ref+' · '+String(item.created||'').slice(0,16).replace('T',' ')+' UTC'));
    const right=el('div',{{style:'text-align:right'}});
    right.appendChild(el('div',{{class:'mono',style:'font-size:20px;font-weight:800;color:var(--mint)'}},'₹'+item.payableInr));
    if(item.promoCode)right.appendChild(el('span',{{class:'pill ok'}},item.promoCode+' (-₹'+item.discountInr+')'));
    top.appendChild(left);top.appendChild(right);card.appendChild(top);
    const acts=el('div',{{class:'actions'}});
    const ap=el('button',{{class:'primary small'}},'Approve ₹'+item.payableInr);
    ap.addEventListener('click',async()=>{{
      if(!confirm('Confirm ₹'+item.payableInr+' received for '+item.ref+'?'))return;
      try{{await api('/admin/review',{{id:item.id,decision:'Approved'}});toast('Approved '+item.ref);load();}}catch(e){{toast(e.message);}}
    }});
    const rj=el('button',{{class:'danger small'}},'Reject');
    rj.addEventListener('click',async()=>{{
      const reason=prompt('Optional reject reason (shown to user):','Reference not found in bank statement');
      if(reason===null)return;
      try{{await api('/admin/review',{{id:item.id,decision:'Rejected',reason}});toast('Rejected '+item.ref);load();}}catch(e){{toast(e.message);}}
    }});
    const cp=el('button',{{class:'small'}},'Copy UTR');
    cp.addEventListener('click',()=>{{navigator.clipboard?.writeText(item.ref);toast('Copied '+item.ref);}});
    acts.appendChild(ap);acts.appendChild(rj);acts.appendChild(cp);card.appendChild(acts);
    root.appendChild(card);
  }}
}}

function renderPromos(promos){{
  const tb=document.querySelector('#promoTable tbody');tb.innerHTML='';
  if(!promos.length){{const tr=el('tr');const td=el('td',{{colspan:'6',class:'muted'}},'No promo codes yet.');tr.appendChild(td);tb.appendChild(tr);return;}}
  for(const p of promos){{
    const tr=el('tr');
    tr.appendChild(el('td',{{class:'mono',style:'font-weight:700'}},p.code));
    const offer=p.discountType==='percent'?(p.value+'% off'):p.discountType==='flat'?('₹'+p.value+' off'):(p.value+' free days');
    tr.appendChild(el('td',null,offer+(p.note?' · '+p.note:'')));
    tr.appendChild(el('td',{{class:'mono'}},p.usedCount+' / '+(p.maxUses===0?'∞':p.maxUses)));
    tr.appendChild(el('td',{{class:'mono'}},p.expires||'Never'));
    const stTd=el('td');stTd.appendChild(el('span',{{class:'pill '+(p.active?'ok':'dim')}},p.active?'Active':'Paused'));tr.appendChild(stTd);
    const ac=el('td');ac.style.display='flex';ac.style.gap='6px';
    const tg=el('button',{{class:'small'}},p.active?'Pause':'Enable');
    tg.addEventListener('click',async()=>{{try{{await api('/admin/promos/toggle',{{code:p.code,active:!p.active}});load();}}catch(e){{toast(e.message);}}}});
    const dl=el('button',{{class:'small danger'}},'Delete');
    dl.addEventListener('click',async()=>{{if(!confirm('Delete or retire promo '+p.code+'?'))return;try{{await api('/admin/promos/delete',{{code:p.code}});toast('Removed '+p.code);load();}}catch(e){{toast(e.message);}}}});
    ac.appendChild(tg);ac.appendChild(dl);tr.appendChild(ac);tb.appendChild(tr);
  }}
}}

function renderMembers(){{
  const tb=document.querySelector('#memberTable tbody');tb.innerHTML='';
  const q=(document.getElementById('memberSearch').value||'').toLowerCase();
  const list=(DATA?.members||[]).filter(m=>(m.name+' '+m.email).toLowerCase().includes(q));
  if(!list.length){{const tr=el('tr');tr.appendChild(el('td',{{colspan:'5',class:'muted'}},'No matching members.'));tb.appendChild(tr);return;}}
  for(const m of list){{
    const tr=el('tr');
    tr.appendChild(el('td',{{style:'font-weight:600'}},m.name));
    tr.appendChild(el('td',{{class:'muted'}},m.email));
    const st=el('td');
    st.appendChild(el('span',{{class:'pill '+(m.owner||m.active?'ok':'dim')}},m.owner?'Owner':(m.active?'Active':'Unpaid')));
    tr.appendChild(st);
    tr.appendChild(el('td',{{class:'mono'}},m.owner?'Lifetime':(m.end||'—')));
    const ac=el('td');
    if(!m.owner){{
      ac.style.display='flex';ac.style.gap='6px';
      const g=el('button',{{class:'small primary'}},'+90d');
      g.addEventListener('click',async()=>{{if(!confirm('Grant 90 days to '+m.email+'?'))return;try{{await api('/admin/member/grant',{{sub:m.sub,days:90}});toast('Granted 90d');load();}}catch(e){{toast(e.message);}}}});
      ac.appendChild(g);
      if(m.active){{
        const rv=el('button',{{class:'small danger'}},'Revoke');
        rv.addEventListener('click',async()=>{{if(!confirm('Revoke active access for '+m.email+'?'))return;try{{await api('/admin/member/grant',{{sub:m.sub,days:0,revoke:true}});toast('Revoked access');load();}}catch(e){{toast(e.message);}}}});
        ac.appendChild(rv);
      }}
    }}
    tr.appendChild(ac);tb.appendChild(tr);
  }}
}}

function renderAudit(items){{
  const tb=document.querySelector('#auditTable tbody');tb.innerHTML='';
  if(!items.length){{const tr=el('tr');tr.appendChild(el('td',{{colspan:'6',class:'muted'}},'No decisions recorded yet.'));tb.appendChild(tr);return;}}
  for(const r of items){{
    const tr=el('tr');
    tr.appendChild(el('td',null,r.email));
    tr.appendChild(el('td',{{class:'mono'}},r.ref));
    tr.appendChild(el('td',{{class:'mono'}},r.promoCode||'—'));
    tr.appendChild(el('td',{{class:'mono'}},'₹'+r.payableInr));
    const st=el('td');st.appendChild(el('span',{{class:'pill '+(r.status==='Approved'?'ok':(r.status==='Rejected'?'warn':'dim'))}},r.status));tr.appendChild(st);
    tr.appendChild(el('td',{{class:'muted mono'}},r.status==='Approved'?(r.start+' → '+r.end):(r.rejectReason||'—')));
    tb.appendChild(tr);
  }}
}}

async function load(){{
  try{{
    DATA=await api('/admin/overview');
    document.getElementById('kPending').textContent=DATA.kpis.pendingCount;
    document.getElementById('kActive').textContent=DATA.kpis.activeMembers;
    document.getElementById('kRev').textContent='₹'+DATA.kpis.approvedRevenueInr;
    document.getElementById('kPromo').textContent=DATA.kpis.promoRedemptions;
    renderPending(DATA.pending);
    renderPromos(DATA.promos);
    renderMembers();
    renderAudit(DATA.recent);
    document.getElementById('sUpi').value=DATA.settings.ownerUpiId||'';
    document.getElementById('sPayee').value=DATA.settings.ownerPayee||'Duewell';
    document.getElementById('sPrice').value=DATA.settings.priceInr||50;
    document.getElementById('sMonths').value=DATA.settings.planMonths||3;
    document.getElementById('sLabel').value=DATA.settings.planLabel||'Duewell Pro';
    const qb=document.getElementById('qrBox');qb.innerHTML='';
    if(DATA.qrAvailable){{const f=el('div',{{class:'qr-frame'}});const img=el('img',{{src:'/qr?t='+Date.now(),alt:'Owner UPI QR'}});f.appendChild(img);qb.appendChild(f);}}
    else qb.appendChild(el('p',{{class:'muted'}},'No OWNER_QR_FILE mounted on server. Android app renders dynamic QR using UPI ID above.'));
  }}catch(e){{toast(e.message);}}
}}
load();
</script></body></html>"""


def _esc(s):
    return (str(s or "")
            .replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace('"', "&quot;")
            .replace("'", "&#39;"))

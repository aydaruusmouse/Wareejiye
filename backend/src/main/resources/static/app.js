// Wareejiye Admin Portal — manage businesses, their app credentials, yearly payments and activity.
const $ = (s) => document.querySelector(s);
const $$ = (s) => document.querySelectorAll(s);
try { localStorage.removeItem("hage_admin_token"); } catch (e) {}
const S = { user: localStorage.getItem("hage_admin_user"), page: "overview", biz: null, sub: "summary", payFilter: "all", plans: [], businesses: [] };

const money = (n, cur = "USD") => (cur === "SLSH" ? "SLSH " + Number(n || 0).toLocaleString() : "$" + Number(n || 0).toLocaleString(undefined, { minimumFractionDigits: 2, maximumFractionDigits: 2 }));
const num = (n) => Number(n || 0).toLocaleString();
const esc = (s) => String(s ?? "").replace(/[&<>"']/g, (c) => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;" }[c]));
const when = (iso) => (iso ? new Date(iso).toLocaleString() : "—");
const day = (iso) => (iso ? new Date(iso).toLocaleDateString() : "—");
const ymd = (d) => d.toISOString().slice(0, 10);
const initials = (n) => String(n || "?").trim().split(/\s+/).slice(0, 2).map((w) => w[0]).join("").toUpperCase();
const stateBadge = (s) => `<span class="state st-${esc(s)}">${esc(s)}</span>`;

async function api(path, opts = {}) {
  const res = await fetch(path, { ...opts, credentials: "same-origin", headers: { "Content-Type": "application/json" } });
  if (res.status === 401) { logout(); throw new Error("Signed out"); }
  const body = await res.json().catch(() => ({}));
  if (!res.ok) throw new Error(body.error || res.statusText);
  return body;
}
const post = (p, b) => api(p, { method: "POST", body: JSON.stringify(b || {}) });

// ---------------- Login ----------------
$("#loginForm").addEventListener("submit", async (e) => {
  e.preventDefault(); $("#loginError").textContent = "";
  const res = await fetch("/api/admin/login", { method: "POST", credentials: "same-origin", headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ username: $("#username").value, password: $("#password").value, code: $("#code").value.trim() }) });
  const r = await res.json().catch(() => ({}));
  if (!res.ok) {
    if (r.need_code) { $("#codeField").classList.remove("hidden"); $("#code").focus(); }
    $("#loginError").textContent = r.error || "Wrong username or password"; return;
  }
  S.user = `${r.name} · ${r.role}`;
  localStorage.setItem("hage_admin_user", S.user);
  $("#code").value = ""; $("#codeField").classList.add("hidden");
  start();
});
function logout() {
  clearInterval(S.timer);
  $("#app").classList.add("hidden"); $("#login").classList.remove("hidden");
}
$("#logout").onclick = async () => { await fetch("/api/admin/logout", { method: "POST", credentials: "same-origin" }).catch(() => {}); logout(); };

// ---------------- Two-step login ----------------
$("#security").onclick = async () => {
  const me = await api("/api/admin/me");
  if (me.two_step === "true") {
    modal("Two-step login is ON", [
      { html: `<p>Each sign-in asks for the 6-digit code from your authenticator app.</p><p class="muted">To turn it off, enter a current code.</p>` },
      { name: "code", label: "Current 6-digit code", required: true },
    ], async (d) => { await post("/api/admin/2fa/disable", { code: d.code }); closeModal(); alert("Two-step login is now OFF"); }, "Turn off");
    return;
  }
  const s = await post("/api/admin/2fa/setup");
  modal("Turn on two-step login", [
    { html: `<ol class="steps"><li>Install <b>Google Authenticator</b> (or Microsoft Authenticator) on your phone.</li>
      <li>Tap <b>+</b> → <b>Enter a setup key</b>. Account: <b>Wareejiye</b>, key:</li></ol>
      <p class="creds"><b style="letter-spacing:2px;word-break:break-all">${esc(s.secret.replace(/(.{4})/g, "$1 ").trim())}</b></p>
      <p class="muted">Keep this key private. Then type the 6-digit code the app shows:</p>` },
    { name: "code", label: "6-digit code", required: true },
  ], async (d) => { await post("/api/admin/2fa/enable", { code: d.code }); closeModal(); alert("Two-step login is ON. Sign-ins now need the code."); }, "Turn on");
};

// ---------------- Navigation ----------------
function show(page) {
  S.page = page;
  $$(".sidebar nav button").forEach((b) => b.classList.toggle("active", b.dataset.page === page || (page === "business" && b.dataset.page === "businesses")));
  const title = TITLES[page] || page; $("#pageTitle").textContent = title; $("#crumb").textContent = title;
  $$("[data-for]").forEach((b) => (b.dataset.for === page ? $("#headActions") : $("#actionPool")).appendChild(b));
  $$(".page").forEach((p) => p.classList.add("hidden"));
  $("#page-" + page).classList.remove("hidden");
  load();
}
const TITLES = { overview: "Dashboard", businesses: "Businesses", business: "Business details", payments: "Payments", referrals: "Referrals", plans: "Plans", rates: "Exchange rates", activity: "Activity log" };
$$(".sidebar nav button").forEach((b) => (b.onclick = () => show(b.dataset.page)));
$$("[data-goto]").forEach((b) => (b.onclick = () => show(b.dataset.goto)));
$("#globalSearch").addEventListener("keydown", (e) => { if (e.key === "Enter") { $("#bizSearch").value = e.target.value; show("businesses"); } });
$("#bell").onclick = () => { S.payFilter = "unassigned"; $$("[data-pay]").forEach((x) => x.classList.toggle("active", x.dataset.pay === "unassigned")); show("payments"); };
document.addEventListener("click", (e) => { $$("details.menu[open]").forEach((d) => { if (!d.contains(e.target) || e.target.closest(".menu-list")) d.removeAttribute("open"); }); });

// Icon KPI card: label, value, sub text, colour, icon name, optional tag
const ICONS = {
  biz: '<path d="M4 21V7l8-4 8 4v14M9 21v-5h6v5"/>', money: '<rect x="3" y="6" width="18" height="13" rx="2"/><path d="M3 10h18M7 15h3"/>',
  send: '<path d="M4 12l16-8-6 16-3-7z"/>', alert: '<path d="M12 3l10 18H2zM12 10v4M12 17v.5"/>',
  ok: '<circle cx="12" cy="12" r="9"/><path d="M8 12l3 3 5-6"/>', x: '<circle cx="12" cy="12" r="9"/><path d="M9 9l6 6M15 9l-6 6"/>', clock: '<circle cx="12" cy="12" r="9"/><path d="M12 7v5l3 2"/>',
  users: '<circle cx="9" cy="8" r="3.5"/><path d="M2 20c0-4 3-6 7-6s7 2 7 6M16 4a3.5 3.5 0 0 1 0 7M18 14c2.5.5 4 2.5 4 6"/>', box: '<path d="M12 3l9 5v8l-9 5-9-5V8zM3 8l9 5 9-5M12 13v8"/>',
};
const kpiCard = (label, value, sub, color, icon, tag) => `<div class="kpi"><div class="top"><div class="ico" style="background:${color}1a;color:${color}"><svg viewBox="0 0 24 24">${ICONS[icon] || ICONS.box}</svg></div>
  <div class="label">${label}</div>${tag ? `<span class="tag" style="background:${color}1a;color:${color}">${tag}</span>` : ""}</div><div class="value">${value}</div><div class="sub">${sub || "&nbsp;"}</div></div>`;
$("#backToList").onclick = () => show("businesses");

async function load() {
  try {
    if (S.page === "overview") await loadOverview();
    if (S.page === "businesses") await loadBusinesses();
    if (S.page === "business") await loadBusiness();
    if (S.page === "payments") await loadPayments();
    if (S.page === "plans") await loadPlans();
    if (S.page === "rates") await loadRates();
    if (S.page === "referrals") await loadReferrals();
    if (S.page === "activity") await loadActivity();
  } catch (e) { console.error(e); }
}

// ---------------- Exchange rates (all businesses) ----------------
async function loadRates() {
  const r = await api("/api/admin/rates");
  S.rates = r.rates.length ? r.rates : [{ from: "USD", min: 1, max: 0, rate: 0 }];
  $("#ratesInfo").textContent = r.updated_at ? "Last saved " + when(r.updated_at) : "Not set yet: phones use their own rates";
  renderRates();
}
const rex = (r) => [r.rate > 0 ? `$10 → SLSH ${num(Math.floor(10 * r.rate))}` : "", r.sell > 0 ? `SLSH 100,000 → $${(Math.floor(100000 / r.sell * 100) / 100).toFixed(2)}` : ""].filter(Boolean).join(" · ") || "—";
function renderRates() {
  const inp = (i, k, v) => `<input type="number" step="any" min="0" data-ri="${i}" data-rk="${k}" value="${v}" style="width:130px" />`;
  $("#ratesTable").innerHTML = `<tr><th>From $ (min)</th><th>To $ (max, 0 = no max)</th><th>Receive $ → pay SLSH<br><small>SLSH per $1</small></th><th>Receive SLSH → pay $<br><small>SLSH per $1</small></th><th>Example</th><th></th></tr>` +
    S.rates.map((r, i) => `<tr><td>${inp(i, "min", r.min)}</td><td>${inp(i, "max", r.max)}</td><td>${inp(i, "rate", r.rate)}</td><td>${inp(i, "sell", r.sell || 0)}</td>
      <td class="muted" data-rex="${i}">${rex(r)}</td><td><button class="btn ghost sm" data-rdel="${i}">Delete</button></td></tr>`).join("");
  $$("[data-ri]").forEach((x) => (x.oninput = () => {
    const r = S.rates[x.dataset.ri]; r[x.dataset.rk] = parseFloat(x.value) || 0;
    $(`[data-rex="${x.dataset.ri}"]`).textContent = rex(r);
  }));
  $$("[data-rdel]").forEach((x) => (x.onclick = () => { S.rates.splice(+x.dataset.rdel, 1); renderRates(); }));
}
$("#rateAdd").onclick = () => { const last = S.rates[S.rates.length - 1]; S.rates.push({ from: "USD", min: last ? last.max || 0 : 1, max: 0, rate: last ? last.rate : 0, sell: last ? last.sell || 0 : 0 }); renderRates(); };
$("#rateSave").onclick = async () => {
  try {
    const body = S.rates.map((x) => ({ from: "USD", min: +x.min || 0, max: +x.max || 0, rate: +x.rate || 0, sell: +x.sell || 0 }));
    const r = await api("/api/admin/rates", { method: "PUT", body: JSON.stringify(body) });
    S.rates = r.rates; renderRates(); $("#ratesInfo").textContent = "Saved " + when(r.updated_at) + ". Phones update at their next sync";
  } catch (e) { alert(e.message); }
};

// ---------------- Confirmation dialog (replaces the browser's confirm/prompt/alert) ----------------
// ask({ title, message, ok, danger, typeToConfirm }) → Promise<boolean>
function ask({ title, message, ok = "Confirm", danger = false, typeToConfirm = "", cancel = "Cancel" }) {
  return new Promise((resolve) => {
    const wrap = document.createElement("div");
    wrap.className = "modal";
    wrap.innerHTML = `<div class="modal-card confirm-card">
      <div class="confirm-body">
        <div class="confirm-ico ${danger ? "bad" : ""}"><svg viewBox="0 0 24 24">${danger ? '<path d="M3 6h18M8 6V4h8v2M6 6l1 14h10l1-14M10 11v6M14 11v6"/>' : '<circle cx="12" cy="12" r="9"/><path d="M12 8v5M12 16v.5"/>'}</svg></div>
        <div><h3>${esc(title)}</h3><p class="muted">${message}</p>
        ${typeToConfirm ? `<label class="field"><span>Type <b>${esc(typeToConfirm)}</b> to confirm</span><input id="askText" autocomplete="off" /></label>` : ""}</div>
      </div>
      <div class="modal-actions">${cancel ? `<button type="button" class="btn ghost" data-a="no">${esc(cancel)}</button>` : ""}
        <button type="button" class="btn ${danger ? "danger-solid" : ""}" data-a="yes">${esc(ok)}</button></div></div>`;
    document.body.appendChild(wrap);
    const yes = wrap.querySelector('[data-a="yes"]'), input = wrap.querySelector("#askText");
    const done = (v) => { wrap.remove(); document.removeEventListener("keydown", key); resolve(v); };
    const key = (e) => { if (e.key === "Escape") done(false); if (e.key === "Enter" && !yes.disabled) done(true); };
    document.addEventListener("keydown", key);
    if (input) { yes.disabled = true; input.oninput = () => (yes.disabled = input.value.trim() !== typeToConfirm); setTimeout(() => input.focus(), 30); }
    yes.onclick = () => done(true);
    wrap.querySelector('[data-a="no"]')?.addEventListener("click", () => done(false));
    wrap.onclick = (e) => { if (e.target === wrap) done(false); };
  });
}
const notify = (title, message) => ask({ title, message: esc(message), ok: "OK", cancel: "" });

// ---------------- Modal helper ----------------
function modal(title, fields, onOk, okLabel = "Save") {
  $("#modalTitle").textContent = title; $("#modalError").textContent = ""; $("#modalOk").textContent = okLabel;
  $("#modalOk").classList.toggle("hidden", !onOk); $("#modalCancel").textContent = onOk ? "Cancel" : "Close";
  $("#modalBody").innerHTML = fields.map((f) => {
    if (f.html) return f.html;
    if (f.options) return `<label>${esc(f.label)}<select name="${f.name}">${f.options.map((o) => `<option value="${esc(o.value)}" ${o.value === f.value ? "selected" : ""}>${esc(o.label)}</option>`).join("")}</select></label>`;
    return `<label>${esc(f.label)}<input name="${f.name}" type="${f.type || "text"}" value="${esc(f.value ?? "")}" ${f.required ? "required" : ""} ${f.step ? `step="${f.step}"` : ""} placeholder="${esc(f.placeholder || "")}"/></label>`;
  }).join("");
  $("#modal").classList.remove("hidden");
  $("#modalForm").onsubmit = async (e) => {
    e.preventDefault();
    const data = Object.fromEntries(new FormData($("#modalForm")));
    try { await onOk(data); } catch (err) { $("#modalError").textContent = err.message; }
  };
}
const closeModal = () => $("#modal").classList.add("hidden");
$("#modalCancel").onclick = closeModal;
function showCredentials(title, c, extra = "") {
  modal(title, [{ html: `<div class="creds">${extra}<p>Give these to the business. The password is shown only now.</p>
    <p>Username: <b>${esc(c.username)}</b></p><p>Password: <b>${esc(c.password)}</b></p></div>` }], null);
  $("#modalCancel").textContent = "Done";
}

// ---------------- Overview ----------------
// Income per month for the last 12 months (USD; SLSH converted at 8,500 per $1)
async function incomeChart() {
  const pays = await api("/api/admin/payments");
  const now = new Date(), months = [];
  for (let i = 11; i >= 0; i--) { const d = new Date(now.getFullYear(), now.getMonth() - i, 1); months.push({ key: d.getFullYear() + "-" + d.getMonth(), label: d.toLocaleString(undefined, { month: "short" }), v: 0 }); }
  pays.forEach((p) => { if (!p.business_id) return; const d = new Date(p.paid_at); const m = months.find((x) => x.key === d.getFullYear() + "-" + d.getMonth());
    if (m) m.v += p.currency === "SLSH" ? p.amount / 8500 : p.amount; });
  const max = Math.max(10, ...months.map((m) => m.v)), top = Math.ceil(max / 4) * 4, total = months.reduce((t, m) => t + m.v, 0);
  $("#incTotals").textContent = money(total) + " in 12 months";
  $("#incChart").innerHTML = [0, 1, 2, 3, 4].map((i) => `<span class="yl" style="bottom:calc(26px + ${i * 25}% - ${i * 32 / 4}px)">$${num((top * i) / 4)}</span>`).join("") +
    months.map((m) => `<div class="col" title="${m.label}: ${money(m.v)}"><i style="height:${(m.v / top) * 100}%"></i><span>${m.label}</span></div>`).join("");
}
// Sales of every business in the chosen period
S.salesRange = "month";
function periodOf(kind) {
  const t = new Date(); let f = new Date();
  if (kind === "7") f.setDate(t.getDate() - 6);
  if (kind === "month") f = new Date(t.getFullYear(), t.getMonth(), 1);
  if (kind === "year") f = new Date(t.getFullYear(), 0, 1);
  return `from=${ymd(f)}&to=${ymd(t)}`;
}
const slsh = (n) => "SLSH " + Number(n || 0).toLocaleString(undefined, { maximumFractionDigits: 0 });
const usd = (n) => money(n);
const STATUS_LABEL = { Successful: "Transferred", TimedOut: "Unsuccessful", Scheduled: "Pending", PreOrder: "Pending" };
const stLabel = (s) => STATUS_LABEL[s] || s;
/** Two-way flow: $ in → SLSH out, SLSH in → $ out. */
function flowHtml(f, extra = "") {
  const lane = (inV, outV, cls, title) => `<div class="lane ${cls}"><div class="lt">${title}</div><div class="lr"><div><small>Received</small><b>${inV}</b></div><span class="arr">&rarr;</span><div><small>Paid out</small><b>${outV}</b></div></div></div>`;
  return `<div class="flow">${lane(usd(f.usd_in), slsh(f.slsh_out), "l-usd", "Dollar &rarr; Shilling")}${lane(slsh(f.slsh_in), usd(f.usd_out), "l-slsh", "Shilling &rarr; Dollar")}</div>${extra}`;
}
const counts = (ok, bad, pen) => `<td class="n-ok">${ok}</td><td class="n-bad">${bad}</td><td class="n-pen">${pen}</td>`;
async function loadSales() {
  const rows = await api(`/api/admin/sales?${periodOf(S.salesRange)}`);
  const sum = (k) => rows.reduce((t, r) => t + r[k], 0);
  $("#salesTable").innerHTML = `<tr><th>Business</th><th>State</th><th>Volume</th><th>$ received</th><th>SLSH received</th><th>Orders</th><th>Customers</th><th>Transferred</th><th>Unsuccessful</th><th>Waiting</th></tr>` +
    (rows.map((r) => `<tr class="click" data-biz="${r.id}"><td><div class="cell-biz"><div class="avatar">${esc(initials(r.name))}</div><b>${esc(r.name)}</b></div></td><td>${stateBadge(r.state)}</td><td><b>${usd(r.sales)}</b></td><td>${usd(r.usd_in)}</td><td>${slsh(r.slsh_in)}</td><td>${r.transfers}</td><td>${r.customers}</td>${counts(r.successful, r.unsuccessful, r.pending)}</tr>`).join("") +
      (rows.length > 1 ? `<tr class="tot"><td>Total</td><td></td><td>${usd(sum("sales"))}</td><td>${usd(sum("usd_in"))}</td><td>${slsh(sum("slsh_in"))}</td><td>${sum("transfers")}</td><td>${sum("customers")}</td>${counts(sum("successful"), sum("unsuccessful"), sum("pending"))}</tr>` : "") ||
      `<tr><td colspan="10" class="empty">No businesses yet</td></tr>`);
  bindBizClicks();
}
$$("[data-sr]").forEach((b) => (b.onclick = () => { S.salesRange = b.dataset.sr; $$("[data-sr]").forEach((x) => x.classList.toggle("active", x === b)); loadSales(); }));

function renderCustStats() {
  const q = $("#custStatSearch").value.toLowerCase();
  const rows = (S.custStats || []).filter((c) => !q || [c.sender, c.recharge].join(" ").toLowerCase().includes(q));
  $("#sCust").innerHTML = `<tr><th>Sender</th><th>Receive number</th><th>Orders</th><th>Volume</th><th>$ received</th><th>SLSH received</th><th>Transferred</th><th>Unsuccessful</th><th>Waiting</th><th>Last</th></tr>` +
    (rows.map((c) => `<tr><td><b>${esc(c.sender)}</b></td><td>${esc(c.recharge) || "—"}</td><td>${c.count}</td><td><b>${usd(c.total)}</b></td><td>${usd(c.usd_in)}</td><td>${slsh(c.slsh_in)}</td>${counts(c.successful, c.unsuccessful, c.pending)}<td>${when(c.last_at)}</td></tr>`).join("") ||
      `<tr><td colspan="10" class="empty">No customers in this period</td></tr>`);
}
$("#custStatSearch").oninput = renderCustStats;

async function loadOverview() {
  const o = await api("/api/admin/overview");
  $("#ovKpis").innerHTML =
    kpiCard("Businesses", o.businesses, `${o.active} active · ${o.suspended} suspended`, "#0F172A", "biz", o.phones_online + " online") +
    kpiCard("Income this month", money(o.income_month), `${money(o.income_year)} this year`, "#0D9488", "money") +
    kpiCard("Exchanges today", num(o.transfers_today), `${o.waiting_now} waiting right now`, "#059669", "send", o.success_rate_today + "% ok") +
    kpiCard("Needs attention", o.pending + o.expiring + o.expired, `${o.pending} pending · ${o.expiring} expiring · ${o.expired} expired`, "#DC2626", "alert", o.pending ? o.pending + " to approve" : "");
  const tiers = (o.rates || []).filter((r) => r.rate > 0 || r.sell > 0);
  const range = (r) => r.max > 0 ? `$${num(r.min)} – $${num(r.max)}` : `$${num(r.min)} and more`;
  $("#rbWhen").textContent = o.rates_updated_at ? "Applied to every business · updated " + when(o.rates_updated_at) : "Applied to every business";
  $("#rateBoard").innerHTML = tiers.length ? `<div class="rb">${tiers.map((r) => `<div class="rb-row"><span class="rb-range">${range(r)}</span>
      <span class="rb-buy" title="Customer sends $">$1 &rarr; <b>${r.rate > 0 ? num(r.rate) : "—"}</b></span>
      <span class="rb-sell" title="Customer sends SLSH">${r.sell > 0 ? `<b>${num(r.sell)}</b> &rarr; $1` : "—"}</span>
      <span class="rb-gap">${r.rate > 0 && r.sell > 0 ? "margin " + num(r.sell - r.rate) : ""}</span></div>`).join("")}</div>
      <div class="rb-key"><span class="k-buy">Customer sends $, gets SLSH</span><span class="k-sell">Customer sends SLSH, gets $</span></div>`
    : `<div class="empty">No rates yet — <button class="link" data-goto="rates">set the rates</button>; until then phones keep orders waiting.</div>`;
  $("#ovFlow").innerHTML = flowHtml({ usd_in: o.usd_in_today, slsh_in: o.slsh_in_today, usd_out: o.usd_out_today, slsh_out: o.slsh_out_today });
  $$("#page-overview [data-goto]").forEach((b) => (b.onclick = () => show(b.dataset.goto)));
  const st = [["Active", o.active, "#059669"], ["Expiring", o.expiring, "#D97706"], ["Expired", o.expired, "#DC2626"], ["Suspended", o.suspended, "#6B7280"], ["Pending", o.pending || 0, "#2F6FEB"]];
  const tot = st.reduce((t, x) => t + x[1], 0); let acc = 0;
  const grad = tot ? st.map(([, v, c]) => { const a0 = acc; acc += (v / tot) * 360; return `${c} ${a0}deg ${acc}deg`; }).join(",") : "#EEF0F5 0deg 360deg";
  $("#stateDonut").innerHTML = `<div class="donut-wrap"><div class="donut" data-label="${tot}" style="background:conic-gradient(${grad})"></div>
    <div class="legend">${st.map(([n, v, c]) => `<div><i style="background:${c}"></i>${n}<b>${v}</b></div>`).join("")}</div></div>`;
  $("#ovMini").innerHTML = `<div>Phones online<b>${o.phones_online}</b></div><div>Unassigned payments<b>${o.unassigned_payments}</b></div>`;
  incomeChart().catch(() => {});
  loadSales().catch(() => {});
  const left = (d, st) => (st === "pending" ? `<span style="color:#2F6FEB;font-weight:600">Approve</span>` : d < 0 ? `<span class="n-bad">${-d}d ago</span>` : `<span class="n-pen">${d}d left</span>`);
  $("#ovExpiring").innerHTML = `<tr><th>Business</th><th>Status</th><th class="num">Expires</th></tr>` +
    (o.expiring_soon.map((b) => `<tr class="click" data-biz="${b.id}"><td><b>${esc(b.name)}</b></td><td>${stateBadge(b.state)}</td><td class="num">${left(b.days_left, b.state)}</td></tr>`).join("") || `<tr><td colspan="3" class="empty">Nothing expiring soon</td></tr>`);
  $("#ovPayments").innerHTML = `<tr><th>Business</th><th>Method</th><th class="num">Amount</th></tr>` +
    (o.recent_payments.map((p) => `<tr><td><b>${p.business_name ? esc(p.business_name) : '<span class="n-bad">Unassigned</span>'}</b><br><small class="muted">${day(p.paid_at)}</small></td><td>${esc(p.method)}</td><td class="num"><b>${money(p.amount, p.currency)}</b></td></tr>`).join("") || `<tr><td colspan="3" class="empty">No payments yet</td></tr>`);
  bindBizClicks();
  S.collectorKey = o.collector_key;
  $("#unassignedBadge").textContent = o.unassigned_payments; $("#unassignedBadge").classList.toggle("hidden", !o.unassigned_payments);
  $("#bellDot").classList.toggle("hidden", !o.unassigned_payments);
}
$("#showKey").onclick = () => { $("#collectorKey").textContent = $("#collectorKey").textContent.startsWith("•") ? S.collectorKey : "••••••••"; };

function bindBizClicks() { $$("[data-biz]").forEach((tr) => (tr.onclick = () => openBusiness(tr.dataset.biz))); }

// ---------------- Businesses ----------------
async function loadBusinesses() {
  S.businesses = await api("/api/admin/businesses");
  renderBusinesses();
}
function renderBusinesses() {
  const q = $("#bizSearch").value.toLowerCase(), st = $("#bizState").value;
  const rows = S.businesses.filter((b) => (!st || b.state === st) && (!q || [b.name, b.owner_name, b.phone, b.username].join(" ").toLowerCase().includes(q)));
  $("#bizTable").innerHTML = `<tr><th>Name</th><th>Phone</th><th>Plan</th><th>Status</th><th>Expires</th><th>App user</th><th>Phone app</th></tr>` +
    (rows.map((b) => `<tr class="click" data-biz="${b.id}"><td><div class="cell-biz"><div class="avatar">${esc(initials(b.name))}</div><div><b>${esc(b.name)}</b><small>${esc(b.email) || ""}</small></div></div></td><td>${esc(b.phone) || "—"}</td>
      <td>${esc(b.plan_name)} · ${money(b.yearly_price)}/yr</td><td>${stateBadge(b.state)}</td><td>${day(b.expires_at)} <span class="muted">(${b.days_left}d)</span></td>
      <td>${esc(b.username)}</td><td><span class="${b.online ? "dot-on" : "dot-off"}"></span>${b.last_sync ? when(b.last_sync) : "never synced"}</td></tr>`).join("") ||
      `<tr><td colspan="8" class="empty">No accounts yet — click “+ Add business”.</td></tr>`);
  bindBizClicks();
}
$("#bizSearch").oninput = renderBusinesses; $("#bizState").onchange = renderBusinesses;

const planOptions = () => S.plans.map((p) => ({ value: p.id, label: `${p.name} — ${money(p.yearly_price)}/year, ${p.max_devices} phone(s)` }));
async function ensurePlans() { if (!S.plans.length) S.plans = await api("/api/admin/plans"); }

$("#addBiz").onclick = async () => {
  await ensurePlans();
  modal("Add business", [
    { name: "name", label: "Full name", required: true },
    { name: "phone", label: "Contact phone" },
    { name: "email", label: "Email (can sign in with it)", type: "email" },
    { name: "plan_id", label: "Plan", options: planOptions(), value: S.plans[0]?.id },
    { name: "username", label: "App username (blank = from name)" },
    { name: "trial_days", label: "Free trial days", type: "number", value: 7 },
    { name: "notes", label: "Notes" },
  ], async (d) => {
    const r = await post("/api/admin/businesses", { ...d, trial_days: Number(d.trial_days || 0) });
    S.biz = r.business.id;
    showCredentials("Business created", r.credentials, `<p><b>${esc(r.business.name)}</b> — sign in on their Wareejiye app with:</p>`);
    loadBusinesses();
  });
};

// ---------------- Business detail ----------------
function openBusiness(id) { S.biz = id; S.sub = "summary"; setRange("month", false); show("business"); }

async function loadBusiness() {
  const b = await api(`/api/admin/businesses/${S.biz}`);
  S.current = b;
  $("#bName").textContent = b.name; $("#bAvatar").textContent = initials(b.name);
  $("#crumb").textContent = "Businesses / " + b.name;
  $("#bState").innerHTML = `${stateBadge(b.state)}<span><span class="${b.online ? "dot-on" : "dot-off"}"></span>${b.online ? "Phone online" : "Phone offline"}</span>`;
  const fact = (l, v) => `<div><small>${l}</small><b>${v}</b></div>`;
  $("#bMeta").innerHTML = fact("Contact", esc(b.phone) || "—") + fact("App username", esc(b.username)) +
    fact("Plan", `${esc(b.plan_name)} · ${money(b.yearly_price)}/yr`) +
    fact("Expires", `${day(b.expires_at)} <span class="muted">(${b.days_left} days)</span>`);
  $("#bToggle").textContent = b.status === "suspended" ? "Activate business" : b.status === "pending" ? "Reject (suspend)" : "Suspend business";
  $("#bApprove").classList.toggle("hidden", b.status !== "pending");
  $$("#subtabs button").forEach((x) => x.classList.toggle("active", x.dataset.sub === S.sub));
  $$(".sub").forEach((s) => s.classList.add("hidden"));
  $("#sub-" + S.sub).classList.remove("hidden");
  $("#periodBar").classList.toggle("hidden", !["summary", "transactions"].includes(S.sub));
  await loadSub();
}
$$("#subtabs button").forEach((b) => (b.onclick = () => { S.sub = b.dataset.sub; loadBusiness(); }));

function setRange(kind, reload = true) {
  const t = new Date(); let f = new Date();
  if (kind === "7") f.setDate(t.getDate() - 6);
  if (kind === "month") f = new Date(t.getFullYear(), t.getMonth(), 1);
  if (kind === "year") f = new Date(t.getFullYear(), 0, 1);
  $("#from").value = ymd(f); $("#to").value = ymd(t);
  $$("[data-range]").forEach((x) => x.classList.toggle("active", x.dataset.range === kind));
  if (reload) loadSub();
}
$$("[data-range]").forEach((b) => (b.onclick = () => setRange(b.dataset.range)));
$("#from").onchange = $("#to").onchange = () => { $$("[data-range]").forEach((x) => x.classList.remove("active")); loadSub(); };
const range = () => `from=${$("#from").value}&to=${$("#to").value}`;

async function loadSub() {
  const base = `/api/admin/businesses/${S.biz}`;
  if (S.sub === "summary") {
    const s = await api(`${base}/summary?${range()}`);
    const f = s.flow || {};
    const rateLine = [f.avg_buy_rate ? `avg $1 &rarr; ${num(Math.round(f.avg_buy_rate))}` : "", f.avg_sell_rate ? `avg ${num(Math.round(f.avg_sell_rate))} &rarr; $1` : ""].filter(Boolean).join(" · ");
    $("#sFlow").innerHTML = flowHtml(f, `<div class="mini">${rateLine ? `<div>Rates used<b>${rateLine}</b></div>` : ""}<div>Kept in customer wallets<b>${usd(f.usd_held)} · ${slsh(f.slsh_held)}</b></div><div>Refunded<b>${usd(f.usd_refunded)} · ${slsh(f.slsh_refunded)}</b></div></div>`);
    $("#sSims").innerHTML = s.sims.map((x) => `<div><span>${esc(x.sim_no)} <small>${esc(x.service || "")}</small></span><b>${num(x.balance)}</b></div>`).join("") || `<p class="muted small">No SIMs synced yet</p>`;
    const c = (n) => (s.counts[n] || 0), a = (n) => ((s.status_amounts || {})[n] || 0);
    $("#sKpis").innerHTML = kpiCard("Volume", usd(s.sales), "transferred orders, value in $", "#0D9488", "money") + kpiCard("Customers", s.customers, `registered · ${s.active_customers ?? 0} exchanged in this period`, "#0F172A", "users") +
      kpiCard("Transferred", c("Transferred") + c("Successful"), usd(a("Transferred") + a("Successful")), "#059669", "ok") +
      kpiCard("Unsuccessful", c("Unsuccessful") + c("TimedOut"), usd(a("Unsuccessful") + a("TimedOut")), "#DC2626", "x") +
      kpiCard("Waiting", c("Pending") + c("Processing"), "pending or awaiting ZAAD SMS", "#D97706", "clock") +
      kpiCard("Refunded", c("Refunded"), usd(a("Refunded")) + (c("Cancelled") ? ` · ${c("Cancelled")} cancelled` : ""), "#7C3AED", "alert");
    S.custStats = s.customer_stats || []; renderCustStats();
    const top = Math.max(4, Math.ceil(Math.max(0, ...s.daily_sales.map((d) => d.amount)) / 4) * 4);
    $("#sChart").innerHTML = s.daily_sales.length
      ? [0, 1, 2, 3, 4].map((i) => `<span class="yl" style="bottom:calc(26px + ${i * 25}% - ${i * 32 / 4}px)">${num((top * i) / 4)}</span>`).join("") +
        s.daily_sales.map((d) => `<div class="col" title="${d.day}: ${usd(d.amount)} (${d.count} orders)"><i style="height:${(d.amount / top) * 100}%"></i><span>${d.day.slice(8)}</span></div>`).join("")
      : `<div class="empty">No transferred orders in this period</div>`;
    $("#sTop").innerHTML = `<tr><th>Size</th><th>Orders</th><th class="num">Volume</th></tr>` + (s.top_packages.map((p) => `<tr><td><b>${esc(p.day)}</b></td><td>${p.count}</td><td class="num">${usd(p.amount)}</td></tr>`).join("") || `<tr><td colspan="3" class="empty">—</td></tr>`);
  }
  if (S.sub === "transactions") {
    const rows = await api(`${base}/transactions?${range()}&status=${encodeURIComponent($("#txStatus").value)}&q=${encodeURIComponent($("#txSearch").value.trim())}`);
    const amt = (v, cur) => (cur === "SLSH" ? slsh(v) : usd(v));
    const tix = (r) => (r && !r.startsWith("await:") ? esc(r) : "—");
    const held = { below_minimum: "Kept in wallet", refund_requested: "Refund queued", no_exchange_rate: "No rate", auto_send_off: "Sending off" };
    $("#txTable").innerHTML = `<tr><th>Time</th><th>Status</th><th>Sender</th><th>Receive number</th><th class="num">Received</th><th class="num">Rate</th><th class="num">Paid out</th><th>Tix</th><th>Note</th></tr>` +
      (rows.map((t) => `<tr><td>${when(t.created_at)}</td><td><span class="badge s-${esc(stLabel(t.status))}">${esc(stLabel(t.status))}</span></td><td>${esc(t.sender)}</td><td>${esc(t.recharge) || "—"}</td>
        <td class="num"><b>${amt(t.price, t.currency)}</b></td><td class="num">${t.exchange_rate ? num(t.exchange_rate) : "—"}</td><td class="num">${t.payout_amount ? amt(t.payout_amount, t.payout_currency) : "—"}</td>
        <td>${tix(t.payout_ref)}</td><td class="muted">${esc(held[t.hold_reason] || t.failure_reason || "")}</td></tr>`).join("") || `<tr><td colspan="9" class="empty">No orders</td></tr>`);
  }
  if (S.sub === "customers") {
    const rows = await api(`${base}/customers`); S.custRows = rows; S.custShow = 10;
    const wallet = (c) => [Number(c.usd_held) ? usd(c.usd_held) : "", Number(c.slsh_held) ? slsh(c.slsh_held) : ""].filter(Boolean).join(" · ");
    $("#custTable").innerHTML = `<tr><th>Name</th><th>Sender</th><th>Receive number</th><th>Orders</th><th class="num">$ received</th><th class="num">SLSH received</th><th>In wallet</th><th>Last order</th><th>Status</th></tr>` +
      (rows.map((c) => `<tr><td>${esc(c.name) || "—"}</td><td>${esc(c.phone)}</td><td>${esc(c.recharge) || "—"}</td><td>${esc(c.orders)}</td><td class="num">${usd(c.usd_in)}</td><td class="num">${slsh(c.slsh_in)}</td>
        <td>${wallet(c) ? `<span class="wallet-chip">${wallet(c)}</span>` : "—"}</td><td>${when(c.last_at)}</td><td>${esc(c.status)}</td></tr>`).join("") || `<tr><td colspan="9" class="empty">No customers synced yet</td></tr>`);
  }
  if (S.sub === "bpayments") $("#bPayTable").innerHTML = payRows(await api(`${base}/payments`), false);
  if (S.sub === "devices") {
    const rows = await api(`${base}/devices`);
    $("#devTable").innerHTML = `<tr><th>Phone</th><th>Signed in</th><th>Last sync</th><th>App</th><th>Status</th><th></th></tr>` +
      (rows.map((d) => `<tr><td>${esc(d.name)}</td><td>${when(d.created_at)}</td><td>${when(d.last_sync)}</td><td>${esc(d.app_version) || "—"}</td>
        <td>${d.revoked ? "Signed out" : "Active"}</td><td>${d.revoked ? "" : `<button class="btn small danger" data-revoke="${d.id}">Sign out</button>`}</td></tr>`).join("") || `<tr><td colspan="6" class="empty">No phone has signed in yet</td></tr>`);
    $$("[data-revoke]").forEach((b) => (b.onclick = async () => { if (await ask({ title: "Sign this phone out?", message: "The phone must sign in again before it can sync.", ok: "Sign out", danger: true })) { await post(`${base}/devices/${b.dataset.revoke}/revoke`); loadSub(); } }));
  }
  if (S.sub === "bactivity") $("#bAuditTable").innerHTML = auditRows(await api(`${base}/audit`));
  applyTableFilters();
}
/** Customers table: show 10 at a time; "View more" adds 10 (search/status filter look at all rows). */
function pageCustomers() {
  const t = $("#custTable"); if (!t) return;
  const rows = [...t.querySelectorAll("tr")].slice(1).filter((r) => !r.classList.contains("no-match") && !r.querySelector(".empty") && r.style.display !== "none");
  rows.forEach((r, i) => r.classList.toggle("paged-out", i >= (S.custShow || 10)));
  let more = $("#custMore");
  if (!more) { more = document.createElement("button"); more.id = "custMore"; more.className = "btn ghost"; more.style.cssText = "display:block;margin:12px auto";
    more.onclick = () => { S.custShow = (S.custShow || 10) + 10; pageCustomers(); }; t.parentElement.after(more); }
  const left = rows.length - (S.custShow || 10);
  more.style.display = left > 0 ? "block" : "none";
  more.textContent = `View more (${Math.min(10, left)} of ${left} remaining)`;
}
/** Client-side search + status filter for the business tabs (Customers, Payments, Phones, Activity). */
function applyTableFilters() {
  $$("input.tfilter").forEach((inp) => {
    const t = document.getElementById(inp.dataset.table); if (!t) return;
    const q = inp.value.trim().toLowerCase();
    const sel = document.querySelector(`select.tfilter-sel[data-table="${inp.dataset.table}"]`);
    const st = sel ? sel.value.toLowerCase() : "";
    const rows = [...t.querySelectorAll("tr")].slice(1).filter((r) => !r.classList.contains("no-match"));
    if (!rows.length || rows[0].querySelector(".empty")) return;
    let shown = 0;
    rows.forEach((r) => {
      const cells = [...r.cells].map((c) => c.textContent.trim().toLowerCase());
      const ok = (!q || cells.join(" ").includes(q)) && (!st || cells.includes(st));
      r.style.display = ok ? "" : "none"; if (ok) shown++;
    });
    let none = t.querySelector("tr.no-match");
    if (!none) { none = t.insertRow(); none.className = "no-match"; none.innerHTML = `<td colspan="${rows[0].cells.length}" class="empty">No matches</td>`; }
    none.style.display = shown ? "none" : "";
  });
  pageCustomers();
}
$$("input.tfilter").forEach((i) => (i.oninput = applyTableFilters));
$$("select.tfilter-sel").forEach((s) => (s.onchange = applyTableFilters));
$("#custExport").onclick = () => {
  const q = $('input.tfilter[data-table="custTable"]').value.trim().toLowerCase();
  const st = $('select.tfilter-sel[data-table="custTable"]').value.toLowerCase();
  const pick = (c) => [c.name, c.phone, c.recharge, c.orders, c.usd_in, c.slsh_in, c.usd_held, c.slsh_held, c.last_at, c.status];
  const rows = (S.custRows || []).filter((c) => {
    const vals = pick(c).map((v) => String(v ?? "").toLowerCase());
    return (!q || vals.join(" ").includes(q)) && (!st || vals[9] === st);
  });
  const cell = (v) => { const x = String(v ?? ""); return /[",\n]/.test(x) ? `"${x.replace(/"/g, '""')}"` : x; };
  const lines = [["Name", "Sender", "Receive number", "Orders", "USD received", "SLSH received", "USD in wallet", "SLSH in wallet", "Last order", "Status"].join(",")]
    .concat(rows.map((c) => pick(c).map(cell).join(",")));
  const blob = new Blob(["﻿" + lines.join("\r\n")], { type: "text/csv;charset=utf-8" });
  const a = document.createElement("a");
  a.href = URL.createObjectURL(blob);
  a.download = `${(S.current?.name || "business").replace(/[^\w-]+/g, "_")}_customers_${new Date().toISOString().slice(0, 10)}.csv`;
  a.click(); setTimeout(() => URL.revokeObjectURL(a.href), 1000);
};
$("#txStatus").onchange = () => loadSub();
let txTimer; $("#txSearch").oninput = () => { clearTimeout(txTimer); txTimer = setTimeout(loadSub, 300); };

function isoDay(iso) { const t = new Date(iso); if (isNaN(t)) return ""; const p = (n) => String(n).padStart(2, "0"); return `${t.getFullYear()}-${p(t.getMonth() + 1)}-${p(t.getDate())}`; }
$("#bEdit").onclick = async () => {
  await ensurePlans(); const b = S.current;
  modal("Edit business", [
    { name: "name", label: "Full name", value: b.name, required: true },
    { name: "phone", label: "Contact phone", value: b.phone },
    { name: "email", label: "Email (can sign in with it)", type: "email", value: b.email },
    { name: "plan_id", label: "Plan", options: planOptions(), value: b.plan_id },
    { name: "expires_on", label: "Expiry date (sending stops after this day)", type: "date", value: isoDay(b.expires_at) },
    { name: "notes", label: "Notes", value: b.notes },
  ], async (d) => { await api(`/api/admin/businesses/${b.id}`, { method: "PUT", body: JSON.stringify(d) }); closeModal(); loadBusiness(); });
};
$("#bReset").onclick = async () => {
  if (!(await ask({ title: "Reset app password?", message: "A new password is created. The business's phone is signed out and must sign in with the new one.", ok: "Reset password" }))) return;
  showCredentials("New app password", await post(`/api/admin/businesses/${S.biz}/reset-password`));
};
$("#bToggle").onclick = async () => {
  const suspend = S.current.status !== "suspended";
  if (suspend && !(await ask({ title: `Suspend ${S.current.name}?`, message: "Their app stops paying out exchanges until you activate them again.", ok: "Suspend", danger: true }))) return;
  await post(`/api/admin/businesses/${S.biz}/${suspend ? "suspend" : "activate"}`); loadBusiness();
};
$("#bDelete").onclick = async () => {
  if (!(await ask({ title: `Delete ${S.current.name}?`, message: "This permanently removes the business, its app login, phones, payments and all synced sales and customers. This cannot be undone.", ok: "Delete business", danger: true, typeToConfirm: "DELETE" }))) return;
  await api(`/api/admin/businesses/${S.biz}`, { method: "DELETE" }); show("businesses");
};
$("#bPay").onclick = () => paymentModal(S.biz);
$("#bApprove").onclick = async () => {
  if (!(await ask({ title: `Approve ${S.current.name}?`, message: "Their app can start exchanging and the free trial starts today.", ok: "Approve" }))) return;
  await post(`/api/admin/businesses/${S.biz}/activate`); loadBusiness();
};

// ---------------- Payments ----------------
function payRows(rows, assign) {
  return `<tr><th>Date</th><th>Business</th><th>Amount</th><th>Method</th><th>From</th><th>Ref</th><th>+Days</th><th>By</th>${assign ? "<th></th>" : ""}</tr>` +
    (rows.map((p) => `<tr><td>${when(p.paid_at)}</td><td>${p.business_name ? esc(p.business_name) : '<span style="color:#DC2626">Unassigned</span>'}</td>
      <td><b>${money(p.amount, p.currency)}</b></td><td>${esc(p.method)} <span class="muted">(${p.source === "sms" ? "auto SMS" : "manual"})</span></td>
      <td>${esc(p.payer_phone) || "—"}${p.source === "claim" || /Claimed in app by/.test(p.note || "") ? `<div class="muted small" style="color:#D97706">${esc((p.note.match(/Claimed in app by ([^\[]+)/) || [])[1] || "claim")} says they paid — confirm</div>` : ""}</td><td>${esc(p.reference) || "—"}</td><td>${p.days_added}</td><td>${esc(p.recorded_by)}</td>
      ${assign ? `<td>${!p.business_id ? `<button class="btn small" data-assign="${p.id}">Assign</button>` : ""} <button class="btn small danger" data-delpay="${p.id}">Delete</button></td>` : ""}</tr>`).join("") ||
      `<tr><td colspan="${assign ? 9 : 8}" class="empty">No payments</td></tr>`);
}
async function loadPayments() {
  const rows = await api(`/api/admin/payments${S.payFilter === "unassigned" ? "?unassigned=1" : ""}`);
  $("#payTable").innerHTML = payRows(rows, true);
  $$("[data-assign]").forEach((b) => (b.onclick = async () => {
    if (!S.businesses.length) S.businesses = await api("/api/admin/businesses");
    const row = rows.find((r) => r.id === b.dataset.assign) || {};
    const claimed = ((row.note || "").match(/Claimed in app by [^\[]*\[([^\]]+)\]/) || [])[1];
    modal("Assign payment to business", [{ name: "business_id", label: "Business", value: claimed, options: S.businesses.map((x) => ({ value: x.id, label: x.name })) }],
      async (d) => { await post(`/api/admin/payments/${b.dataset.assign}/assign`, d); closeModal(); loadPayments(); }, "Assign");
  }));
  $$("[data-delpay]").forEach((b) => (b.onclick = async () => {
    if (!(await ask({ title: "Delete this payment?", message: "Any subscription days it added are removed from the business.", ok: "Delete payment", danger: true }))) return;
    try { await api(`/api/admin/payments/${b.dataset.delpay}`, { method: "DELETE" }); loadPayments(); } catch (e) { notify("Could not delete", e.message); }
  }));
}
$$("[data-pay]").forEach((b) => (b.onclick = () => { S.payFilter = b.dataset.pay; $$("[data-pay]").forEach((x) => x.classList.toggle("active", x === b)); loadPayments(); }));
$("#addPayment").onclick = () => paymentModal(null);

async function paymentModal(bizId) {
  if (!S.businesses.length) S.businesses = await api("/api/admin/businesses");
  const fields = [];
  if (!bizId) fields.push({ name: "business_id", label: "Business", options: S.businesses.map((x) => ({ value: x.id, label: x.name })) });
  fields.push(
    { name: "amount", label: "Amount", type: "number", step: "0.01", required: true },
    { name: "currency", label: "Currency", options: [{ value: "USD", label: "USD ($)" }, { value: "SLSH", label: "SLSH" }], value: "USD" },
    { name: "method", label: "Method", options: ["Cash", "ZAAD", "EVC", "Bank"].map((m) => ({ value: m, label: m })), value: "Cash" },
    { name: "reference", label: "Reference / receipt no." },
    { name: "days_added", label: "Days to add (blank = from yearly price)", type: "number" },
    { name: "note", label: "Note" },
  );
  modal("Record payment", fields, async (d) => {
    await post("/api/admin/payments", { ...d, business_id: bizId || d.business_id, amount: Number(d.amount), days_added: d.days_added ? Number(d.days_added) : null });
    closeModal(); load();
  });
}

// ---------------- Plans ----------------
async function loadPlans() {
  S.plans = await api("/api/admin/plans");
  $("#planTable").innerHTML = `<tr><th>Plan</th><th>Yearly price</th><th>Phones</th><th></th></tr>` +
    S.plans.map((p) => `<tr><td><b>${esc(p.name)}</b></td><td>${money(p.yearly_price)}</td><td>${p.max_devices}</td><td><button class="btn small outline" data-plan="${p.id}">Edit</button></td></tr>`).join("");
  $$("[data-plan]").forEach((b) => (b.onclick = () => planModal(S.plans.find((p) => p.id === b.dataset.plan))));
}
function planModal(p) {
  modal(p ? "Edit plan" : "Add plan", [
    { name: "name", label: "Plan name", value: p?.name, required: true },
    { name: "yearly_price", label: "Yearly price (USD)", type: "number", step: "0.01", value: p?.yearly_price, required: true },
    { name: "max_devices", label: "Phones allowed", type: "number", value: p?.max_devices ?? 1 },
  ], async (d) => { await post("/api/admin/plans", { id: p?.id || "", name: d.name, yearly_price: Number(d.yearly_price), max_devices: Number(d.max_devices || 1) }); closeModal(); loadPlans(); });
}
$("#addPlan").onclick = () => planModal(null);

// ---------------- Activity ----------------
const auditRows = (rows) => `<tr><th>When</th><th>Who</th><th>Action</th><th>Detail</th></tr>` +
  (rows.map((a) => `<tr><td>${when(a.at)}</td><td>${esc(a.actor)}</td><td>${esc(a.action)}</td><td class="muted">${esc(a.detail)}</td></tr>`).join("") || `<tr><td colspan="4" class="empty">No activity</td></tr>`);
async function loadActivity() { $("#auditTable").innerHTML = auditRows(await api("/api/admin/audit")); }

// ---------------- Start ----------------
async function start() {
  $("#login").classList.add("hidden"); $("#app").classList.remove("hidden");
  const [nm, role] = (S.user || "Admin · owner").split(" · ");
  $("#whoName").textContent = nm; $("#who").textContent = role ? role[0].toUpperCase() + role.slice(1) : "";
  $$(".avatar.sm, .side-foot .avatar").forEach((a) => (a.textContent = initials(nm)));
  await ensurePlans().catch(() => {});
  show("overview");
  clearInterval(S.timer); S.timer = setInterval(() => { if ($("#modal").classList.contains("hidden")) load(); }, 20_000);
}
api("/api/admin/me").then((me) => { S.user = `${me.name} · ${me.role}`; start(); }).catch(() => logout());

// Renewal: where businesses pay (ZAAD / eDahab merchant), period prices and grace days — shown in the app's Renew page.
$("#renewSettings").onclick = async () => {
  const v = await api("/api/admin/renew-settings");
  modal("Renewal payments", [
    { name: "renew_zaad_merchant", label: "ZAAD merchant number", value: v.renew_zaad_merchant, placeholder: "e.g. 123456" },
    { name: "renew_edahab_merchant", label: "eDahab merchant number", value: v.renew_edahab_merchant, placeholder: "e.g. 654321" },
    { name: "renew_zaad_ussd", label: "ZAAD pay code (optional, {MERCHANT} {AMOUNT})", value: v.renew_zaad_ussd, placeholder: "blank = app shows the number only" },
    { name: "renew_edahab_ussd", label: "eDahab pay code (optional, {MERCHANT} {AMOUNT})", value: v.renew_edahab_ussd, placeholder: "blank = app shows the number only" },
    { name: "renew_pct_month", label: "1 month price (% of yearly, 0 = hide)", value: v.renew_pct_month, type: "number", step: "0.1" },
    { name: "renew_pct_6month", label: "6 months price (% of yearly, 0 = hide)", value: v.renew_pct_6month, type: "number", step: "0.1" },
    { name: "renew_grace_days", label: "Grace days after expiry (still sending)", value: v.renew_grace_days, type: "number" },
    { name: "renew_remind_days", label: "Daily reminder starts N days before expiry", value: v.renew_remind_days, type: "number" },
    { name: "renew_remind_time", label: "Reminder time (phone's local time)", value: v.renew_remind_time, type: "time" },
  ], async (d) => { await post("/api/admin/renew-settings", d); closeModal(); notify("Saved", "Phones get the new details on their next sync"); }, "Save");
};

// ---------------- Referrals ----------------
// Each business has its own code; when a business that signed up with it pays for the first time, the code owner earns a reward
// in their referral wallet. They ask for a withdrawal in the app; the admin sends the money and marks it Paid.
async function loadReferrals() {
  const r = await api("/api/admin/referrals"); S.ref = r;
  const st = r.settings, rows = r.referrers, pays = r.payouts;
  const waiting = pays.filter((p) => p.status === "requested");
  const badge = $("#payoutBadge"); badge.textContent = waiting.length; badge.classList.toggle("hidden", !waiting.length);
  const sum = (a, f) => a.reduce((t, x) => t + f(x), 0);
  $("#refKpis").innerHTML =
    kpiCard("Referral rewards", st.enabled ? "On" : "Off", st.enabled ? (st.bonus_type === "percent" ? st.bonus_percent + "% of first payment" : money(st.bonus_usd) + " per business") : "Turn on in Referral settings", st.enabled ? "#16A34A" : "#64748B", st.enabled ? "ok" : "x") +
    kpiCard("Referred businesses", num(sum(rows, (x) => x.referred)), num(sum(rows, (x) => x.converted)) + " have paid", "#2563EB", "users") +
    kpiCard("Rewards earned", money(sum(rows, (x) => x.earned_usd)), money(sum(rows, (x) => x.paid_usd)) + " paid out", "#7C3AED", "money") +
    kpiCard("Waiting to send", money(sum(waiting, (x) => x.amount_usd)), waiting.length + " withdrawal(s) · " + money(sum(rows, (x) => x.wallet_usd)) + " still in wallets", "#EA580C", "clock", waiting.length ? "Action" : "");
  const stBadge = (s) => `<span class="state st-${s === "paid" ? "active" : s === "rejected" ? "suspended" : "expiring"}">${esc(s)}</span>`;
  $("#payoutTable").innerHTML = `<tr><th>Asked</th><th>Business</th><th>Amount</th><th>Send to</th><th>Status</th><th>Tix / note</th><th></th></tr>` +
    (pays.map((p) => `<tr><td>${when(p.created_at)}</td><td>${esc(p.business_name)}</td><td><b>${money(p.amount_usd)}</b></td>
      <td>${esc(p.method)} <b>${esc(p.number)}</b></td><td>${stBadge(p.status)}</td><td class="muted">${esc([p.reference, p.note].filter(Boolean).join(" · "))}</td>
      <td>${p.status === "requested" ? `<button class="btn" data-paid="${p.id}">Mark paid</button> <button class="btn ghost" data-reject="${p.id}">Reject</button>` : ""}</td></tr>`).join("")
      || `<tr><td colspan="7" class="empty">No withdrawals yet</td></tr>`);
  $$("[data-paid]").forEach((b) => (b.onclick = () => {
    const p = pays.find((x) => x.id === b.dataset.paid);
    modal("Mark withdrawal as paid", [
      { html: `<p>Send <b>${money(p.amount_usd)}</b> by <b>${esc(p.method)}</b> to <b>${esc(p.number)}</b> (${esc(p.business_name)}), then enter the transaction ID.</p>` },
      { name: "reference", label: "Transaction ID (Tix)", required: true },
      { name: "note", label: "Note (optional)" },
    ], async (d) => { await post(`/api/admin/referrals/payouts/${p.id}/paid`, d); closeModal(); notify("Marked paid", ""); loadReferrals(); }, "Mark paid");
  }));
  $$("[data-reject]").forEach((b) => (b.onclick = () => {
    modal("Reject withdrawal", [{ html: `<p>The money goes back to the business's referral wallet.</p>` }, { name: "note", label: "Reason", required: true }],
      async (d) => { await post(`/api/admin/referrals/payouts/${b.dataset.reject}/reject`, d); closeModal(); loadReferrals(); }, "Reject");
  }));
  const q = ($("#refSearch").value || "").toLowerCase();
  const list = rows.filter((x) => !q || (x.name + " " + x.code).toLowerCase().includes(q));
  $("#refTable").innerHTML = `<tr><th>Business</th><th>Code</th><th>Referred by</th><th>Brought</th><th>Paid</th><th>Earned</th><th>Wallet</th><th>Paid out</th><th></th></tr>` +
    (list.map((x) => `<tr><td><b>${esc(x.name)}</b></td><td><code>${esc(x.code)}</code></td><td>${esc(x.referred_by) || '<span class="muted">—</span>'}</td>
      <td>${num(x.referred)}</td><td>${num(x.converted)}</td><td>${money(x.earned_usd)}</td><td>${money(x.wallet_usd)}</td><td>${money(x.paid_usd)}</td>
      <td><button class="btn ghost" data-setref="${x.business_id}">Set referrer</button></td></tr>`).join("") || `<tr><td colspan="9" class="empty">No businesses</td></tr>`);
  $$("[data-setref]").forEach((b) => (b.onclick = () => {
    const x = rows.find((y) => y.business_id === b.dataset.setref);
    modal("Who referred " + x.name + "?", [
      { html: `<p class="muted">Enter the code of the business that brought them (blank = none). Not possible after the reward was given.</p>` },
      { name: "code", label: "Referral code", placeholder: "e.g. TTAB3CD" },
    ], async (d) => { await post(`/api/admin/businesses/${x.business_id}/referrer`, { code: d.code }); closeModal(); loadReferrals(); }, "Save");
  }));
}
$("#refSearch").addEventListener("input", () => loadReferrals());
$("#refSettings").onclick = async () => {
  const st = (await api("/api/admin/referrals")).settings;
  modal("Referral settings", [
    { name: "enabled", label: "Referral rewards", value: st.enabled ? "1" : "0", options: [{ value: "1", label: "On" }, { value: "0", label: "Off" }] },
    { name: "bonus_type", label: "Reward type", value: st.bonus_type, options: [{ value: "fixed", label: "Fixed amount per business" }, { value: "percent", label: "% of the new business's first payment" }] },
    { name: "bonus_usd", label: "Fixed reward (USD)", type: "number", step: "0.01", value: st.bonus_usd },
    { name: "bonus_percent", label: "Reward % of first payment", type: "number", step: "0.1", value: st.bonus_percent },
    { name: "min_friend_payment_usd", label: "New business must pay at least (USD, 0 = any)", type: "number", step: "0.01", value: st.min_friend_payment_usd },
    { name: "friend_bonus_days", label: "Extra days for the new business (0 = none)", type: "number", value: st.friend_bonus_days },
    { name: "min_payout_usd", label: "Smallest withdrawal (USD)", type: "number", step: "0.01", value: st.min_payout_usd },
    { name: "max_per_month", label: "Max rewards per business per month (0 = no limit)", type: "number", value: st.max_per_month },
  ], async (d) => {
    await post("/api/admin/referrals/settings", { enabled: d.enabled === "1", bonus_type: d.bonus_type, bonus_usd: Number(d.bonus_usd || 0),
      bonus_percent: Number(d.bonus_percent || 0), min_friend_payment_usd: Number(d.min_friend_payment_usd || 0), friend_bonus_days: Number(d.friend_bonus_days || 0),
      min_payout_usd: Number(d.min_payout_usd || 0), max_per_month: Number(d.max_per_month || 0) });
    closeModal(); notify("Saved", "Phones see the new offer next time they open Refer & earn"); loadReferrals();
  }, "Save");
};

// Wareejiye Portal — manage businesses, their app credentials, yearly payments and activity.
const $ = (s) => document.querySelector(s);
const $$ = (s) => document.querySelectorAll(s);
try { localStorage.removeItem("hage_admin_token"); } catch (e) {}
const S = { user: localStorage.getItem("hage_admin_user"), page: "overview", biz: null, sub: "summary", payFilter: "all", plans: [], businesses: [] };

const money = (n, cur = "USD") => (cur === "SLSH" ? "SLSH " + Number(n || 0).toLocaleString() : "$" + Number(n || 0).toLocaleString(undefined, { minimumFractionDigits: 2, maximumFractionDigits: 2 }));
const num = (n) => Number(n || 0).toLocaleString();
const esc = (s) => String(s ?? "").replace(/[&<>"']/g, (c) => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;" }[c]));
/** Customer category chip; the default ("Qof caadi ah") plain, others highlighted. Blank = phone not on app 1.13 yet. */
const catChip = (c) => (!c ? "—" : c === "Qof caadi ah" ? esc(c) : `<span class="wallet-chip">${esc(c)}</span>`);
const when = (iso) => (iso ? new Date(iso).toLocaleString() : "—");
const day = (iso) => (iso ? new Date(iso).toLocaleDateString() : "—");
const ymd = (d) => d.toISOString().slice(0, 10);
const initials = (n) => String(n || "?").trim().split(/\s+/).slice(0, 2).map((w) => w[0]).join("").toUpperCase();
const stateBadge = (s) => `<span class="state st-${esc(s)}">${esc(s)}</span>`;

async function api(path, opts = {}, pw) {
  const headers = { "Content-Type": "application/json" }; if (pw) headers["X-Confirm-Password"] = pw;
  const res = await fetch(path, { ...opts, credentials: "same-origin", headers });
  if (res.status === 401) { logout(); throw new Error("Signed out"); }
  const body = await res.json().catch(() => ({}));
  // Risky actions (delete business/payment, dollar rate, merchant numbers) need the password again.
  if (res.status === 403 && body.need_password) {
    const again = await askPassword(pw ? "Wrong password — try again" : "This is a sensitive change. Enter your password to confirm.");
    if (!again) throw new Error("Cancelled");
    return api(path, opts, again);
  }
  if (!res.ok) throw new Error(body.error || res.statusText);
  return body;
}
/** Small password box on top of everything (works even while another dialog is open). */
function askPassword(message) {
  return new Promise((done) => {
    const w = document.createElement("div"); w.className = "pw-confirm";
    w.innerHTML = `<form class="card"><h3>Confirm it's you</h3><p class="muted">${esc(message)}</p>
      <input type="password" autocomplete="current-password" placeholder="Your password" required />
      <div class="modal-actions"><button type="button" class="btn ghost">Cancel</button><button class="btn">Confirm</button></div></form>`;
    document.body.appendChild(w); const inp = w.querySelector("input"); inp.focus();
    const end = (v) => { w.remove(); done(v); };
    w.querySelector(".ghost").onclick = () => end(null);
    w.querySelector("form").onsubmit = (e) => { e.preventDefault(); end(inp.value); };
  });
}
// Signed out after 30 minutes with no mouse or keyboard use (the server also ends idle sessions).
{ let last = Date.now();
  ["mousemove", "keydown", "click", "scroll", "touchstart"].forEach((ev) => addEventListener(ev, () => { last = Date.now(); }, { passive: true }));
  setInterval(() => { if (Date.now() - last > 30 * 60_000 && !$("#app").classList.contains("hidden")) {
    fetch("/api/admin/logout", { method: "POST", credentials: "same-origin" }).catch(() => {}); logout(); last = Date.now(); } }, 30_000); }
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
$("#umEverywhere").onclick = async () => {
  if (!(await ask({ title: "Sign out everywhere?", message: "Every browser where you are signed in — including this one — is signed out.", ok: "Sign out everywhere" }))) return;
  await fetch("/api/admin/signout-everywhere", { method: "POST", credentials: "same-origin" }).catch(() => {}); logout();
};
// Bell: security alerts (owners / user managers) and unassigned payments.
$("#bell").onclick = async (e) => {
  e.stopPropagation(); const pop = $("#alertPop");
  if (!pop.classList.contains("hidden")) return pop.classList.add("hidden");
  const list = await api("/api/admin/alerts").catch(() => []); const un = Number($("#unassignedBadge").textContent || 0);
  localStorage.setItem("tt_alert_seen", list[0]?.at || "");
  const LBL = { new_ip: "New sign-in address", locked: "Login locked", money_settings: "Money settings changed", roles_changed: "Roles changed", role_change: "User role changed",
    user_deleted: "User deleted", business_deleted: "Business deleted", payment_deleted: "Payment deleted", portal_on: "Business portal allowed", portal_off: "Business portal turned off" };
  pop.innerHTML = `<div class="ap-h">Notifications</div>${un ? `<button class="ap-row" id="apPay"><b>${un} unassigned payment${un === 1 ? "" : "s"}</b><small>Match them to a business</small></button>` : ""}
    ${list.map((a) => `<div class="ap-row"><b>${esc(LBL[a.kind] || a.kind)}</b><small>${esc(a.detail)}</small><small class="muted">${esc(a.actor)} · ${when(a.at)}</small></div>`).join("") || (un ? "" : '<div class="ap-row muted">No alerts</div>')}`;
  pop.classList.remove("hidden");
  $("#apPay")?.addEventListener("click", () => { pop.classList.add("hidden"); S.payFilter = "unassigned"; $$("[data-pay]").forEach((x) => x.classList.toggle("active", x.dataset.pay === "unassigned")); show("payments"); });
  $("#bellDot").classList.toggle("hidden", !un);
};
document.addEventListener("click", (e) => { if (!e.target.closest("#alertPop")) $("#alertPop")?.classList.add("hidden"); });
async function checkAlerts() { const l = await api("/api/admin/alerts").catch(() => []);
  if (l[0] && l[0].at !== localStorage.getItem("tt_alert_seen")) $("#bellDot").classList.remove("hidden"); }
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
const TITLES = { overview: "Dashboard", businesses: "Businesses", business: "Business details", payments: "Payments", reports: "Reports", referrals: "Referrals", config: "Configuration", plans: "Plans", activity: "Activity log" };
$$(".sidebar nav button").forEach((b) => (b.onclick = () => show(b.dataset.page)));
$$("[data-goto]").forEach((b) => (b.onclick = () => show(b.dataset.goto)));
$("#globalSearch").addEventListener("keydown", (e) => { if (e.key === "Enter") { $("#bizSearch").value = e.target.value; show("businesses"); } });
const _oldBell = () => { S.payFilter = "unassigned"; $$("[data-pay]").forEach((x) => x.classList.toggle("active", x.dataset.pay === "unassigned")); show("payments"); };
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
    if (S.page === "config") await loadConfig();
    if (S.page === "referrals") await loadReferrals();
    if (S.page === "reports") await loadReports();
    if (S.page === "activity") await loadActivity();
  } catch (e) { console.error(e); }
}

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
// Income per month for the last 12 months (USD; SLSH converted at the dollar rate set in Renewal settings)
async function incomeChart() {
  try { S.rate = Number((await api("/api/admin/renew-settings")).slsh_per_usd) || 8500; } catch (e) {}
  const pays = await api("/api/admin/payments");
  const now = new Date(), months = [];
  for (let i = 11; i >= 0; i--) { const d = new Date(now.getFullYear(), now.getMonth() - i, 1); months.push({ key: d.getFullYear() + "-" + d.getMonth(), label: d.toLocaleString(undefined, { month: "short" }), v: 0 }); }
  pays.forEach((p) => { if (!p.business_id) return; const d = new Date(p.paid_at); const m = months.find((x) => x.key === d.getFullYear() + "-" + d.getMonth());
    if (m) m.v += p.currency === "SLSH" ? p.amount / (S.rate || 8500) : p.amount; });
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
  $("#salesTable").innerHTML = `<tr><th>Business</th><th>State</th><th>Total sales</th><th>Orders</th><th>Customers</th><th>Successful</th><th>Unsuccessful</th><th>Pending</th></tr>` +
    (rows.map((r) => `<tr class="click" data-biz="${r.id}"><td><div class="cell-biz"><div class="avatar">${esc(initials(r.name))}</div><b>${esc(r.name)}</b></div></td><td>${stateBadge(r.state)}</td><td><b>${num(r.sales)}</b></td><td>${r.transfers}</td><td>${r.customers}</td>${counts(r.successful, r.unsuccessful, r.pending)}</tr>`).join("") +
      (rows.length > 1 ? `<tr class="tot"><td>Total</td><td></td><td>${num(sum("sales"))}</td><td>${sum("transfers")}</td><td>${sum("customers")}</td>${counts(sum("successful"), sum("unsuccessful"), sum("pending"))}</tr>` : "") ||
      `<tr><td colspan="8" class="empty">No businesses yet</td></tr>`);
  bindBizClicks();
}
($$("[data-sr]") || []).forEach((b) => (b.onclick = () => { S.salesRange = b.dataset.sr; $$("[data-sr]").forEach((x) => x.classList.toggle("active", x === b)); loadSales(); }));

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
  loadDash().catch((e) => console.error(e));
  $("#ovMini").innerHTML = `<div>Phones online<b>${o.phones_online}</b></div><div>Unassigned payments<b>${o.unassigned_payments}</b></div>`;
  const left = (d, st) => (st === "pending" ? `<span style="color:#2F6FEB;font-weight:600">Approve</span>` : d < 0 ? `<span class="n-bad">${-d}d ago</span>` : `<span class="n-pen">${d}d left</span>`);
  $("#ovExpiring").innerHTML = `<tr><th>Business</th><th>Status</th><th class="num">Expires</th></tr>` +
    (o.expiring_soon.map((b) => `<tr class="click" data-biz="${b.id}"><td><b>${esc(b.name)}</b></td><td>${stateBadge(b.state)}</td><td class="num">${left(b.days_left, b.state)}</td></tr>`).join("") || `<tr><td colspan="3" class="empty">Nothing expiring soon</td></tr>`);
  $("#ovPayments").innerHTML = `<tr><th>Business</th><th>Method</th><th class="num">Amount</th></tr>` +
    (o.recent_payments.map((p) => `<tr><td><b>${p.business_name ? esc(p.business_name) : '<span class="n-bad">Unassigned</span>'}</b><br><small class="muted">${day(p.paid_at)}</small></td><td>${esc(p.method)}</td><td class="num"><b>${money(p.amount, p.currency)}</b></td></tr>`).join("") || `<tr><td colspan="3" class="empty">No payments yet</td></tr>`);
  bindBizClicks();
  S.collectorKey = o.collector_key;
  $("#unassignedBadge").textContent = o.unassigned_payments; $("#unassignedBadge").classList.toggle("hidden", !o.unassigned_payments);
  $("#bellDot").classList.toggle("hidden", !o.unassigned_payments); checkAlerts();
}
$("#showKey").onclick = () => { $("#collectorKey").textContent = $("#collectorKey").textContent.startsWith("•") ? S.collectorKey : "••••••••"; };

function bindBizClicks() { $$("[data-biz]").forEach((tr) => (tr.onclick = () => openBusiness(tr.dataset.biz))); }

// ---------------- Businesses ----------------
async function loadBusinesses() {
  S.businesses = await api("/api/admin/businesses");
  renderBusinesses();
}
/** Balance = billed − paid: red "owes", green "advance" credit, or "paid up". */
function balTag(b) { const v = Number(b.balance_usd || 0);
  return v > 0.004 ? `<span style="color:#DC2626;font-weight:700">${money(v)} due</span>` : v < -0.004 ? `<span style="color:#16A34A;font-weight:700">${money(-v)} advance</span>` : '<span class="muted">Paid up</span>'; }
function renderBusinesses() {
  const q = $("#bizSearch").value.toLowerCase(), st = $("#bizState").value;
  const rows = S.businesses.filter((b) => (!st || b.state === st) && (!q || [b.name, b.owner_name, b.phone, b.username].join(" ").toLowerCase().includes(q)));
  $("#bizTable").innerHTML = `<tr><th>Name</th><th>Phone</th><th>Plan</th><th>Balance</th><th>Status</th><th>Expires</th><th>App user</th><th>Phone app</th></tr>` +
    (rows.map((b) => `<tr class="click" data-biz="${b.id}"><td><div class="cell-biz"><div class="avatar">${esc(initials(b.name))}</div><div><b>${esc(b.name)}</b><small>${esc(b.email) || ""}</small></div></div></td><td>${esc(b.phone) || "—"}</td>
      <td>${esc(b.plan_name)} · ${money(b.yearly_price)}/yr</td><td>${balTag(b)}</td><td>${stateBadge(b.state)}</td><td>${day(b.expires_at)} <span class="muted">(${b.days_left}d)</span></td>
      <td>${esc(b.username)}</td><td><span class="${b.online ? "dot-on" : "dot-off"}"></span>${b.last_sync ? when(b.last_sync) : "never synced"}</td></tr>`).join("") ||
      `<tr><td colspan="9" class="empty">No accounts yet — click “+ Add business”.</td></tr>`);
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
    fact("Balance", `${balTag(b)} <small class="muted">billed ${money(b.billed_usd)} · paid ${money(b.paid_usd)}</small>${can("payments.add") ? ' <button class="link" id="bCharge" type="button">Bill renewal</button>' : ""}`) +
    fact("Expires", `${day(b.expires_at)} ${new Date(b.expires_at).toLocaleTimeString([], { hour: "2-digit", minute: "2-digit" })} <span class="muted">(${timeLeft(b.expires_at)})</span>`);
  $("#bCharge")?.addEventListener("click", () => modal("Bill a renewal", [
    { html: `<p class="wide">Adds a charge to <b>${esc(b.name)}</b>'s balance. Their payments (or advance credit) pay it off.</p>` },
    { name: "amount_usd", label: "Amount (USD)", type: "number", step: "0.01", value: b.yearly_price, required: true },
    { name: "note", label: "Note", value: `${b.plan_name} plan — next year` },
  ], async (d) => { await post(`/api/admin/businesses/${b.id}/charge`, { amount_usd: Number(d.amount_usd), note: d.note }); closeModal(); loadBusiness(); }, "Bill"));

  $("#bToggle").textContent = b.status === "suspended" ? "Activate business" : b.status === "pending" ? "Reject (suspend)" : "Suspend business";
  $("#bApprove").classList.toggle("hidden", b.status !== "pending");
  $$("#subtabs button").forEach((x) => x.classList.toggle("active", x.dataset.sub === S.sub));
  $$(".sub").forEach((s) => s.classList.add("hidden"));
  $("#sub-" + S.sub).classList.remove("hidden");
  $("#periodBar").classList.toggle("hidden", !["summary", "transactions", "duplicates"].includes(S.sub));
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
  if (S.sub === "merchant") {
    const curName = (c) => c === "840" ? "Dollar" : c === "706" ? "Shilling" : "\u2014";
    const symOf = (c) => c === "840" ? "$" : "SLSH";
    // state -> [label, color, dot class]
    const SI = {
      ACTIVE: ["Active", "var(--ok)", "on"],
      RENEWING: ["Renewing\u2026", "var(--warn)", "warn"],
      NEEDS_OTP: ["Waiting for code", "var(--warn)", "warn"],
      NEEDS_LOGIN: ["Logged out", "var(--bad)", "off"],
      OFF: ["Off", "var(--muted)", "off"],
    };
    const initials = (n) => ((n || "").split(/\s+/).filter(Boolean).slice(0, 2).map((w) => w[0]).join("").toUpperCase() || "\u2014");
    const renderM = (m) => {
      const online = m.mode === "ONLINE";
      const src = m.inSource || (online ? "BOTH" : "SMS");
      const sm = m.sendMode || "OFF";
      const keep = m.offlineKeep || "GRACE";
      // One operating mode per business: FULL (report-only money-in + merchant-API payout),
      // VERIFIED (SMS detects, report confirms money-in, USSD pays), SMS (no verify, USSD).
      const opMode = sm === "LIVE" ? "FULL" : (src === "SMS" ? "SMS" : "VERIFIED");
      const inCur = m.inCurrency || "840";
      // One clear session verdict: Live only when every needed leg is Active.
      const legs = [m.state, online ? m.inState : "OFF"];
      const sInfo = !m.configured ? ["\u25CF Not set up", "var(--muted)"]
        : !online ? ["\u25CF SMS only", "var(--muted)"]
        : (m.state === "ACTIVE" && m.inState === "ACTIVE") ? ["\u25CF Live", "var(--ok)"]
        : legs.some((s) => s === "RENEWING" || s === "NEEDS_OTP" || s === "NEEDS_LOGIN") ? ["\u25CF Connecting\u2026", "#C77700"]
        : ["\u25CF Offline", "var(--muted)"];
      const balText = (c) => {
        const want = symOf(c) === "$" ? "$" : "SLSH";
        const b = (m.balances || []).find((x) => (x.symbol || "").toUpperCase().includes(want));
        return b ? `${esc(b.symbol)}${esc(b.amount)}` : "\u2014";
      };
      const leg = (title, cur, state, cap) => {
        const [lbl, col, dot] = SI[state] || [state || "\u2014", "var(--muted)", "off"];
        return `<div class="mp-leg" style="--c:${col}">
          <div class="mp-leg-h"><span class="mp-dot ${dot}"></span>${title}<span class="tag">${curName(cur)}</span></div>
          <div class="mp-leg-state" style="color:${col}">${esc(lbl)}</div>
          <div class="mp-leg-bal">${balText(cur)}</div>
          <div class="mp-leg-cap">${cap}</div>
        </div>`;
      };
      const lastRead = m.lastOkAtMs ? when(new Date(m.lastOkAtMs).toISOString()) : "\u2014";
      $("#merchantPanel").innerHTML = `<div class="mp">
        <div class="mp-hero">
          <div class="mp-ava">${esc(initials(m.merchantName))}</div>
          <div class="mp-hero-main">
            <div class="mp-name">${esc(m.merchantName || "Not connected")}</div>
            <div class="mp-sub">Telesom merchant \u00b7 <b style="color:${sInfo[1]};font-weight:700">${sInfo[0]}</b></div>
          </div>
        </div>
        <div class="mp-legs">
          ${leg("Payout", m.currency, m.state, "Sends &amp; confirms the payout")}
          ${leg("Money-in", inCur, online ? m.inState : "OFF", "Reads incoming " + curName(inCur).toLowerCase() + " into orders")}
        </div>
        <div class="mp-facts">
          <div><small>Last read</small><b>${lastRead}</b></div>
          <div><small>Credentials</small><b>${m.configured ? "Saved" : "Not set"}</b></div>
          ${m.lastError ? `<div><small>Last note</small><b style="font-size:12px;color:var(--muted);font-weight:500">${esc(m.lastError)}</b></div>` : ""}
        </div>
        <div class="mp-send">
          <span class="mp-send-l">Operating mode</span>
          <div class="mp-sendseg">
            <button data-op="SMS" class="${opMode === "SMS" ? "on" : ""}" title="Trust the SMS, USSD pays \u2014 no verification">SMS only</button>
            <button data-op="VERIFIED" class="${opMode === "VERIFIED" ? "on" : ""}" title="SMS detects, the report confirms money-in, USSD pays">Verified</button>
            <button data-op="FULL" class="${opMode === "FULL" ? "on" : ""}" title="Report-only money-in, merchant API pays (real money)">Full merchant</button>
          </div>
        </div>
        <div class="mp-send-hint">${opMode === "FULL" ? "Report-only money-in \u00b7 merchant API pays (real money)" : opMode === "VERIFIED" ? "SMS detects \u00b7 report confirms money-in \u00b7 USSD pays" : "SMS trusted \u00b7 USSD pays \u00b7 no verification"}</div>
        <div class="mp-send">
          <span class="mp-send-l">On SMS, the merchant login</span>
          <div class="mp-sendseg">
            <button data-keep="GRACE" class="${keep === "GRACE" ? "on" : ""}" title="Stay connected ~30 min after switching to SMS, then release \u2014 a quick switch back needs no new code">Keep ~30 min</button>
            <button data-keep="KEEP" class="${keep === "KEEP" ? "on" : ""}" title="Stay connected always; an occasional code keeps it alive \u2014 switching back is always instant">Stay connected</button>
            <button data-keep="DROP" class="${keep === "DROP" ? "on" : ""}" title="Disconnect at once \u2014 every switch back to Verified/Full asks a new code">Disconnect</button>
          </div>
        </div>
        <div class="mp-send-hint">${keep === "KEEP" ? "Stays logged in on SMS \u2014 switching back to Verified/Full is instant" : keep === "DROP" ? "Disconnects on SMS \u2014 switching back needs a new code" : "Stays ready ~30 min after switching to SMS \u2014 a quick switch back needs no new code"}</div>
        <div class="mp-dry">
          <div class="mp-dry-h">Dry-run send <span>resolves the recipient &amp; shows what it would send \u2014 no money moves</span></div>
          <div class="mp-dry-row">
            <select id="dryType">
              <option value="person">Person (b2p)</option>
              <option value="merchant">Merchant (b2b)</option>
            </select>
            <input id="dryMobile" placeholder="Recipient mobile (2526\u2026)" />
            <input id="dryAmount" placeholder="SLSH amount" />
            <button id="dryBtn">Dry-run</button>
          </div>
          <div id="dryOut" class="mp-dry-out"></div>
        </div>
      </div>`;
      $("#dryType").onchange = () => {
        $("#dryMobile").placeholder = $("#dryType").value === "merchant" ? "Merchant ID (e.g. 490479)" : "Recipient mobile (2526\u2026)";
      };
      $("#dryBtn").onclick = async () => {
        const type = $("#dryType").value, mobile = $("#dryMobile").value.trim(), amount = $("#dryAmount").value.trim();
        const out = $("#dryOut");
        if (!mobile || !amount) { out.textContent = "Enter a recipient and amount."; out.style.color = "var(--muted)"; return; }
        out.textContent = "Checking\u2026"; out.style.color = "var(--muted)";
        const r = await post(`${base}/merchant/drysend`, { mobile, amount, type });
        const ok = r.state === "WOULD_SEND";
        out.textContent = ok ? `\u2713 Would send SLSH ${r.amount} to ${type === "merchant" ? "merchant " : ""}${mobile} \u2014 ${r.name} (no money moved)` : `\u2717 ${r.state}: ${r.text}`;
        out.style.color = ok ? "var(--ok)" : "#C0392B";
      };
      $$("#merchantPanel .mp-sendseg [data-op]").forEach((btn) => (btn.onclick = async () => {
        const mode = btn.dataset.op;
        if (mode === opMode) return;
        if (mode === "FULL") {
          if (!(await ask({ title: "Switch to Full merchant?", message: "The merchant API will pay shilling payouts with REAL money (USSD stops), and money-in comes only from the report. The AdminPin must be set on the phone (Settings \u2192 Security pins).", ok: "Switch to Full", danger: true }))) return;
        }
        try { renderM(await post(`${base}/merchant/opmode`, { mode })); }
        catch (e) { notify("Mode not changed", e.message || String(e)); }
      }));
      $$("#merchantPanel .mp-sendseg [data-keep]").forEach((btn) => (btn.onclick = async () => {
        const v = btn.dataset.keep;
        if (v === keep) return;
        try { renderM(await post(`${base}/merchant/offlinekeep`, { offlineKeep: v })); }
        catch (e) { notify("Setting not changed", e.message || String(e)); }
      }));
    };
    renderM(await api(`${base}/merchant`));
    $("#mRefresh").onclick = async () => renderM(await api(`${base}/merchant`));
    $("#mLog").onclick = async () => {
      const el = $("#merchantLog");
      if (el.style.display !== "none") { el.style.display = "none"; return; }
      const r = await api(`${base}/merchant/log`);
      el.textContent = (r.log || "").trim() || "No session events logged yet.";
      el.style.display = "block";
    };
    $("#mLogout").onclick = async () => {
      if (await ask({ title: "Log out the Telesom session?", message: "The server drops the session and signs back in (a new OTP is needed). For testing renewal.", ok: "Log out", danger: true }))
        renderM(await post(`${base}/merchant/logout`));
    };
    return;
  }
  if (S.sub === "summary") {
    const s = await api(`${base}/summary?${range()}`);
    const f = s.flow || {};
    const rateLine = [f.avg_buy_rate ? `avg $1 &rarr; ${num(Math.round(f.avg_buy_rate))}` : "", f.avg_sell_rate ? `avg ${num(Math.round(f.avg_sell_rate))} &rarr; $1` : ""].filter(Boolean).join(" · ");
    $("#sFlow").innerHTML = flowHtml(f, `<div class="mini">${rateLine ? `<div>Rates used<b>${rateLine}</b></div>` : ""}<div>Kept in customer wallets<b>${usd(f.usd_held)} · ${slsh(f.slsh_held)}</b></div><div>Refunded<b>${usd(f.usd_refunded)} · ${slsh(f.slsh_refunded)}</b></div></div>`);
    const c = (n) => (s.counts[n] || 0), a = (n) => ((s.status_amounts || {})[n] || 0);
    $("#sKpis").innerHTML = kpiCard("Volume", usd(s.sales), "transferred orders, value in $", "#1D4ED8", "money") + kpiCard("Customers", s.customers, `registered · ${s.active_customers ?? 0} exchanged in this period`, "#0B1F4B", "users") +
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
    const mBadge = `<span style="display:inline-block;background:#D1FAE5;color:#059669;font-size:.72em;font-weight:700;padding:1px 6px;border-radius:6px;margin-top:3px">&#10003; merchant</span>`;
    $("#txTable").innerHTML = `<tr><th>Received at</th><th>Status</th><th>Sender</th><th>Receive number</th><th>Category</th><th class="num">Received</th><th class="num">Paid out</th><th class="num">Rate</th><th>Note</th></tr>` +
      (rows.map((t) => {
        const payinTix = t.pay_in_ref ? `<div class="muted" style="font-weight:400;font-size:.85em">Tix ${esc(t.pay_in_ref)}</div>` : "";
        const payoutTix = t.payout_ref && !t.payout_ref.startsWith("await:") ? ` <span>Tix ${esc(t.payout_ref)}</span>` : "";
        const payoutAt = t.process_time ? ` <span>${when(t.process_time)}</span>` : "";
        const paidOut = t.payout_amount
          ? `<b>${amt(t.payout_amount, t.payout_currency)}</b><div class="muted" style="font-weight:400;font-size:.85em">${payoutTix}${payoutAt}</div>`
          : "\u2014";
        return `<tr><td>${when(t.created_at)}</td><td><span class="badge s-${esc(stLabel(t.status))}">${esc(stLabel(t.status))}</span>${t.merchant_confirmed ? `<div>${mBadge}</div>` : ""}</td><td>${esc(t.sender)}</td><td>${esc(t.recharge) || "—"}</td><td>${catChip(t.category)}</td>
        <td class="num"><b>${amt(t.price, t.currency)}</b>${payinTix}</td><td class="num">${paidOut}</td><td class="num">${t.exchange_rate ? num(t.exchange_rate) : "—"}</td>
        <td class="muted">${esc(held[t.hold_reason] || t.failure_reason || "")}</td></tr>`;
      }).join("") || `<tr><td colspan="9" class="empty">No orders</td></tr>`);
  }
  if (S.sub === "duplicates") {
    const groups = await api(`${base}/duplicates?${range()}`);
    const amt = (v, cur) => (cur === "SLSH" ? slsh(v) : usd(v));
    const lost = groups.reduce((s, g) => s + (g.lost_usd || 0), 0);
    const recovered = groups.reduce((s, g) => s + (g.recovered_usd || 0), 0);
    $("#dupTotal").innerHTML = groups.length
      ? `<b style="color:#DC2626">${usd(lost)}</b> likely lost${recovered > 0 ? ` · <b style="color:#059669">${usd(recovered)}</b> returned` : ""} · ${groups.length} group(s)`
      : "";
    const payLine = (o) => {
      const payTix = o.payout_ref && !o.payout_ref.startsWith("await:") ? esc(o.payout_ref) : "—";
      const inSide = o.received > 0
        ? `${amt(o.received, o.received_currency)}${o.pay_in_ref ? ` <span style="opacity:.65">Tix ${esc(o.pay_in_ref)}</span>` : ""}`
        : (o.returned
            ? `<span style="color:#059669">&#8617; returned${o.return_ref ? ` Tix ${esc(o.return_ref)}` : ""}</span>`
            : `<span style="color:#DC2626">no $ received</span>`);
      const outSide = `${amt(o.payout_amount, o.payout_currency)} <span style="opacity:.65">Tix ${payTix}</span>`;
      return `${inSide} &rarr; ${outSide} <span style="opacity:.55">@ ${when(o.created_at)}</span>`;
    };
    $("#dupTable").innerHTML = `<tr><th>Sender</th><th>Receive number</th><th class="num">Received</th><th class="num">Paid out (each)</th><th class="num">Times</th><th class="num">Lost</th><th>Each payout — $ received (Tix) &rarr; SLSH paid (Tix) @ time</th></tr>` +
      (groups.map((g) => `<tr><td>${esc(g.sender)}</td><td>${esc(g.recipient) || "—"}</td>
        <td class="num">${amt(g.received, g.currency)}</td><td class="num"><b>${amt(g.payout_amount, g.payout_currency)}</b></td>
        <td class="num">${g.count}&times;</td><td class="num">${g.lost_usd > 0 ? `<b style="color:#DC2626">${usd(g.lost_usd)}</b>${g.recovered_usd > 0 ? `<div class="muted" style="font-size:.8em;color:#059669">+${usd(g.recovered_usd)} back</div>` : ""}` : `<span style="color:#059669">$0 &middot; returned</span>`}</td>
        <td class="muted">${g.orders.map(payLine).join("<br>")}</td></tr>`).join("") || `<tr><td colspan="7" class="empty">No suspected double-sends in this period</td></tr>`);
  }
  if (S.sub === "customers") {
    const rows = await api(`${base}/customers`); S.custRows = rows; S.custShow = 10;
    const wallet = (c) => [Number(c.usd_held) ? usd(c.usd_held) : "", Number(c.slsh_held) ? slsh(c.slsh_held) : ""].filter(Boolean).join(" · ");
    const rates = (c) => [c.usd_rate ? `$1 &rarr; ${num(Number(c.usd_rate))}` : "", c.slsh_rate ? `${num(Number(c.slsh_rate))} &rarr; $1` : ""].filter(Boolean).join("<br>");
    $("#custTable").innerHTML = `<tr><th>Name</th><th>Sender</th><th>Receive number</th><th>Category</th><th>Orders</th><th class="num">$ received</th><th class="num">SLSH received</th><th>Rate given</th><th>In wallet</th><th>Last order</th><th>Status</th></tr>` +
      (rows.map((c) => `<tr><td>${esc(c.name) || "—"}</td><td>${esc(c.phone)}</td><td>${esc(c.recharge) || "—"}</td><td>${catChip(c.category)}</td><td>${esc(c.orders)}</td><td class="num">${usd(c.usd_in)}</td><td class="num">${slsh(c.slsh_in)}</td>
        <td class="small">${rates(c) || "—"}</td><td>${wallet(c) ? `<span class="wallet-chip">${wallet(c)}</span>` : "—"}</td><td>${when(c.last_at)}</td><td>${esc(c.status)}</td></tr>`).join("") || `<tr><td colspan="11" class="empty">No customers synced yet</td></tr>`);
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
  if (S.sub === "blogs") {
    const rows = await api(`${base}/logs`);
    $("#bLogTable").innerHTML = `<tr><th>When</th><th>Level</th><th>Phone</th><th>What happened</th></tr>` +
      (rows.map((l) => `<tr class="log-${esc(l.level)}"><td>${when(l.at)}</td><td>${esc(l.level)}</td><td>${esc(l.phone)}</td><td style="white-space:pre-wrap">${esc(l.message)}</td></tr>`).join("")
        || `<tr><td colspan="4" class="empty">No phone logs yet — they arrive with the phone's next sync (app 1.9 or later)</td></tr>`);
  }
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
  const pick = (c) => [c.name, c.phone, c.recharge, c.orders, c.usd_in, c.slsh_in, c.usd_rate, c.slsh_rate, c.usd_held, c.slsh_held, c.last_at, c.status];
  const rows = (S.custRows || []).filter((c) => {
    const vals = pick(c).map((v) => String(v ?? "").toLowerCase());
    return (!q || vals.join(" ").includes(q)) && (!st || vals[11] === st);
  });
  const cell = (v) => { const x = String(v ?? ""); return /[",\n]/.test(x) ? `"${x.replace(/"/g, '""')}"` : x; };
  const lines = [["Name", "Sender", "Receive number", "Orders", "USD received", "SLSH received", "Rate $1 to SLSH", "SLSH rate per $1", "USD in wallet", "SLSH in wallet", "Last order", "Status"].join(",")]
    .concat(rows.map((c) => pick(c).map(cell).join(",")));
  const blob = new Blob(["﻿" + lines.join("\r\n")], { type: "text/csv;charset=utf-8" });
  const a = document.createElement("a");
  a.href = URL.createObjectURL(blob);
  a.download = `${(S.current?.name || "business").replace(/[^\w-]+/g, "_")}_customers_${new Date().toISOString().slice(0, 10)}.csv`;
  a.click(); setTimeout(() => URL.revokeObjectURL(a.href), 1000);
};
$("#txStatus").onchange = () => loadSub();
let txTimer; $("#txSearch").oninput = () => { clearTimeout(txTimer); txTimer = setTimeout(loadSub, 300); };

function timeLeft(iso) { let m = Math.floor((Date.parse(iso) - Date.now()) / 60000); if (isNaN(m)) return "—"; const past = m < 0; m = Math.abs(m);
  const d = Math.floor(m / 1440), h = Math.floor(m % 1440 / 60), mm = m % 60;
  const t = d ? `${d} day${d === 1 ? "" : "s"} ${h} h` : h ? `${h} h ${mm} min` : `${mm} min`; return past ? `expired ${t} ago` : `${t} left`; }
function isoDayTime(iso) { const t = new Date(iso); if (isNaN(t)) return ""; const p = (n) => String(n).padStart(2, "0"); return `${isoDay(iso)}T${p(t.getHours())}:${p(t.getMinutes())}`; }
function isoDay(iso) { const t = new Date(iso); if (isNaN(t)) return ""; const p = (n) => String(n).padStart(2, "0"); return `${t.getFullYear()}-${p(t.getMonth() + 1)}-${p(t.getDate())}`; }
$("#bEdit").onclick = async () => {
  await ensurePlans(); const b = S.current;
  modal("Edit business", [
    { name: "name", label: "Full name", value: b.name, required: true },
    { name: "phone", label: "Contact phone", value: b.phone },
    { name: "email", label: "Email (can sign in with it)", type: "email", value: b.email },
    { name: "username", label: "App username (sign-in name)", value: b.username, required: true },
    { name: "plan_id", label: "Plan", options: planOptions(), value: b.plan_id },
    { name: "expires_on", label: "Expiry date and time (sending stops then)", type: "datetime-local", value: isoDayTime(b.expires_at) },
    { html: `<div class="appctl">
      <div class="appctl-h"><span class="appctl-ic"><svg viewBox="0 0 24 24"><rect x="6" y="2" width="12" height="20" rx="3"/><path d="M11 18h2"/></svg></span>
        <div><b>App controls</b><small>What this business's phone shows. Applied at its next sync.</small></div></div>
      <label class="appctl-row"><span><b>USSD step details</b><small>Off = only the Merchant / Normal number choice</small></span>
        <span class="switch"><input type="checkbox" name="steps_visible" value="show" ${b.steps_visible === false ? "" : "checked"}/><i></i></span></label>
      <label class="appctl-row"><span><b>Minimum to receive in the app</b><small>On = the business can see and change it</small></span>
        <span class="switch"><input type="checkbox" name="min_visible" value="show" ${b.min_visible === false ? "" : "checked"}/><i></i></span></label>
      <label class="appctl-row"><span><b>Online / merchant setting</b><small>On = the business can connect the merchant login and pick SMS / Verified / Full</small></span>
        <span class="switch"><input type="checkbox" name="merchant_visible" value="show" ${b.merchant_visible === true ? "checked" : ""}/><i></i></span></label>
      <div class="appctl-min"><div class="appctl-sub">Modes the business may pick <small>Applies when Online / merchant is on \u2014 tick the ones this business is allowed to choose</small></div>
        <div style="display:flex;gap:18px;flex-wrap:wrap;margin-top:6px">
          ${[["SMS","SMS only"],["VERIFIED","Verified"],["FULL","Full merchant"]].map(([v,t]) => { const on = (b.allowed_modes || "SMS").split(",").includes(v); return `<label style="display:flex;align-items:center;gap:7px;font-size:13px;cursor:pointer"><input type="checkbox" name="mode_${v}" value="1" ${on ? "checked" : ""}/> ${t}</label>`; }).join("")}
        </div></div>
      <div class="appctl-min"><div class="appctl-sub">Minimum to receive <small>0 = no minimum</small></div>
        <div class="appctl-grid">
          <div class="appctl-amt"><span class="cur slsh">SLSH</span><input name="min_slsh" type="number" step="any" min="0" value="${esc(b.min_slsh ?? 0)}"/></div>
          <div class="appctl-amt"><span class="cur usd">$</span><input name="min_usd" type="number" step="any" min="0" value="${esc(b.min_usd ?? 0)}"/></div>
        </div></div>
      <div class="appctl-min"><div class="appctl-sub">Send delay after payment <small>The order stays Pending this long before it is sent — time to cancel</small></div>
        <select name="send_delay_seconds" class="appctl-sel">
          ${[[0,"Send immediately"],[5,"5 seconds"],[10,"10 seconds"],[15,"15 seconds"],[20,"20 seconds"],[25,"25 seconds"],[30,"30 seconds"],[60,"1 minute"],[120,"2 minutes"],[180,"3 minutes"]].map(([v,t])=>`<option value="${v}" ${(+(b.send_delay_seconds||0))===v?"selected":""}>${t}</option>`).join("")}
        </select></div>
      <div class="appctl-min"><div class="appctl-sub">Rates the app can set <small>Which exchange the business can offer and configure in its app</small></div>
        <select name="exchange_rates" class="appctl-sel">
          ${[["both","Both dollar and shilling"],["usd","Dollar only (receive $ → pay SLSH)"],["slsh","Shilling only (receive SLSH → pay $)"]].map(([v,t])=>`<option value="${v}" ${((b.exchange_rates||"both")===v)?"selected":""}>${t}</option>`).join("")}
        </select></div>
    </div>` },
    { name: "notes", label: "Notes", value: b.notes },
  ], async (d) => { if (d.expires_on) d.expires_on = new Date(d.expires_on).toISOString();
    for (const k of ["min_slsh", "min_usd"]) d[k] = Math.max(0, parseFloat(d[k]) || 0);
    d.send_delay_seconds = parseInt(d.send_delay_seconds, 10) || 0;
    if (!["both","usd","slsh"].includes(d.exchange_rates)) d.exchange_rates = "both";
    d.steps_visible = d.steps_visible ? "show" : "hide"; d.min_visible = d.min_visible ? "show" : "hide";
    d.merchant_visible = d.merchant_visible ? "show" : "hide";
    d.allowed_modes = ["SMS","VERIFIED","FULL"].filter((m) => d["mode_" + m]).join(",") || "SMS";
    ["SMS","VERIFIED","FULL"].forEach((m) => delete d["mode_" + m]);
    await api(`/api/admin/businesses/${b.id}`, { method: "PUT", body: JSON.stringify(d) }); closeModal(); loadBusiness(); });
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

// The 1-month / 3-month / 6-month / 1-year plans for a business: amounts are a % of its yearly
// price (same maths as the phone app's Renew page), days are the period length.
function periodPlans(biz) {
  const y = Number(biz?.yearly_price || 0); if (!y) return [];
  const cfg = S.cfg || {};
  const gm = (k, d) => Number(cfg[k]) || d;
  const gp = (k) => Number(cfg[k]) || 0;
  const daysFor = (m) => Math.round((m * 365) / 12);
  const amtFor = (pct) => Math.max(1, Math.round((y * pct) / 100));
  const shorts = [
    [gm("renew_months_0", 1), gp("renew_pct_0month")],
    [gm("renew_months_1", 3), gp("renew_pct_month")],
    [gm("renew_months_2", 6), gp("renew_pct_6month")],
  ].sort((a, b) => a[0] - b[0]).filter(([, pct]) => pct > 0)
    .map(([m, pct]) => ({ label: m === 1 ? "1 month" : `${m} months`, amount: amtFor(pct), days: daysFor(m) }));
  shorts.push({ label: "1 year", amount: Math.round(y), days: 365 });
  return shorts;
}
const periodOpts = (ps) => [{ value: "", label: "Custom amount" }, ...ps.map((p, i) => ({ value: String(i), label: `${p.label} — ${money(p.amount)}` }))];

async function paymentModal(bizId) {
  S.businesses = await api("/api/admin/businesses");
  if (!S.cfg) S.cfg = await api("/api/admin/renew-settings").catch(() => ({}));
  const fields = [];
  const owe = (x) => Number(x?.balance_usd || 0);
  const balLine = (x) => !x ? "" : owe(x) > 0.004 ? `Outstanding: <b style="color:#DC2626">${money(owe(x))}</b> — anything paid above this is kept as advance credit.`
    : owe(x) < -0.004 ? `Already paid in advance: <b style="color:#16A34A">${money(-owe(x))}</b>.` : "Nothing outstanding — this payment is kept as advance credit.";
  const first = bizId ? (S.current?.id === bizId ? S.current : S.businesses.find((x) => x.id === bizId)) : S.businesses[0];
  if (!bizId) fields.push({ name: "business_id", label: "Business", options: S.businesses.map((x) => ({ value: x.id, label: `${x.name}${owe(x) > 0.004 ? ` — owes ${money(owe(x))}` : ""}` })) });
  fields.push({ html: `<div class="callout wide" id="payBal">${balLine(first)}</div>` });
  let periods = periodPlans(first);
  fields.push(
    { name: "period", label: "Period (fills amount + days)", options: periodOpts(periods), value: "" },
    { name: "amount", label: "Amount", type: "number", step: "0.01", required: true, value: owe(first) > 0.004 ? owe(first).toFixed(2) : "" },
    { name: "currency", label: "Currency", options: [{ value: "USD", label: "USD ($)" }, { value: "SLSH", label: "SLSH" }], value: "USD" },
    { name: "method", label: "Method", options: ["Cash", "ZAAD", "EVC", "Bank"].map((m) => ({ value: m, label: m })), value: "Cash" },
    { name: "reference", label: "Reference / receipt no." },
    { name: "days_added", label: "Days to add (blank = from yearly price)", type: "number" },
    { name: "note", label: "Note" },
  );
  modal("Record payment", fields, async (d) => {
    const { period, ...rest } = d;
    await post("/api/admin/payments", { ...rest, business_id: bizId || d.business_id, amount: Number(d.amount), days_added: d.days_added ? Number(d.days_added) : null });
    closeModal(); load();
  });
  const amtEl = $('#modalBody [name="amount"]'), daysEl = $('#modalBody [name="days_added"]'), curEl = $('#modalBody [name="currency"]'), perSel = $('#modalBody [name="period"]');
  if (perSel) perSel.onchange = () => { const p = periods[Number(perSel.value)]; if (p) { amtEl.value = p.amount.toFixed(2); daysEl.value = p.days; if (curEl) curEl.value = "USD"; } };
  const sel = $('#modalBody [name="business_id"]');
  if (sel) sel.onchange = () => {
    const x = S.businesses.find((y) => y.id === sel.value);
    $("#payBal").innerHTML = balLine(x);
    periods = periodPlans(x);
    if (perSel) { perSel.innerHTML = periodOpts(periods).map((o) => `<option value="${o.value}">${esc(o.label)}</option>`).join(""); perSel.value = ""; }
    amtEl.value = owe(x) > 0.004 ? owe(x).toFixed(2) : "";
    daysEl.value = "";
  };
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
  clearInterval(S.timer); S.timer = setInterval(() => { if ($("#modal").classList.contains("hidden") && S.page !== "users") load(); }, 20_000);
}
api("/api/admin/me").then((me) => { S.user = `${me.name} · ${me.role}`; start(); }).catch(() => logout());

// Renewal: where businesses pay (ZAAD / eDahab merchant), period prices and grace days — shown in the app's Renew page.
if ($("#renewSettings")) $("#renewSettings").onclick = async () => {
  const v = await api("/api/admin/renew-settings");
  modal("Renewal payments & dollar rate", [
    { name: "slsh_per_usd", label: "Dollar rate: SLSH for $1 (e.g. 11500)", value: v.slsh_per_usd, type: "number", step: "1", required: true },
    { name: "renew_zaad_merchant", label: "ZAAD merchant number", value: v.renew_zaad_merchant, placeholder: "e.g. 123456" },
    { name: "renew_edahab_merchant", label: "eDahab merchant number", value: v.renew_edahab_merchant, placeholder: "e.g. 654321" },
    { name: "renew_zaad_ussd", label: "ZAAD pay code (optional, {MERCHANT} {AMOUNT})", value: v.renew_zaad_ussd, placeholder: "blank = app shows the number only" },
    { name: "renew_edahab_ussd", label: "eDahab pay code (optional, {MERCHANT} {AMOUNT})", value: v.renew_edahab_ussd, placeholder: "blank = app shows the number only" },
    { name: "renew_months_0", label: "Plan 1 — months (e.g. 1)", value: v.renew_months_0, type: "number", step: "1" },
    { name: "renew_pct_0month", label: "Plan 1 price (% of yearly, 0 = hide)", value: v.renew_pct_0month, type: "number", step: "0.1" },
    { name: "renew_months_1", label: "Plan 2 — months (e.g. 3)", value: v.renew_months_1, type: "number", step: "1" },
    { name: "renew_pct_month", label: "Plan 2 price (% of yearly, 0 = hide)", value: v.renew_pct_month, type: "number", step: "0.1" },
    { name: "renew_months_2", label: "Plan 3 — months (e.g. 6)", value: v.renew_months_2, type: "number", step: "1" },
    { name: "renew_pct_6month", label: "Plan 3 price (% of yearly, 0 = hide)", value: v.renew_pct_6month, type: "number", step: "0.1" },
    { name: "renew_grace_days", label: "Grace days after expiry (still sending)", value: v.renew_grace_days, type: "number" },
    { name: "renew_remind_days", label: "Daily reminder starts N days before expiry", value: v.renew_remind_days, type: "number" },
    { name: "renew_remind_time", label: "Reminder time (phone's local time)", value: v.renew_remind_time, type: "time" },
  ], async (d) => { await post("/api/admin/renew-settings", d); closeModal(); notify("Saved", "Phones get the new details on their next sync"); }, "Save");
};

// ---------------- Referrals ----------------
// Each business has its own code; when a business that signed up with it pays for the first time, the code owner earns a reward
// in their referral wallet. They ask for a withdrawal in the app; the admin sends the money and marks it Paid.
// ---------------- Referrals: KPIs, tabs (withdrawals / codes / program settings) ----------------
S.rtab = "payouts"; S.pf = "requested";
$$("[data-rtab]").forEach((b) => (b.onclick = () => { S.rtab = b.dataset.rtab; refTabs(); }));
$$("[data-pf]").forEach((b) => (b.onclick = () => { S.pf = b.dataset.pf; $$("[data-pf]").forEach((x) => x.classList.toggle("active", x === b)); drawPayouts(); }));
function refTabs() {
  $$("[data-rtab]").forEach((b) => b.classList.toggle("active", b.dataset.rtab === S.rtab));
  $$("[data-rpane]").forEach((p) => p.classList.toggle("hidden", p.dataset.rpane !== S.rtab));
  if (S.rtab === "settings" && S.ref && !S.refDirty) fillRefForm(S.ref.settings);
}
// Standard row actions: small icon buttons with a tooltip, always visible (no menus that get cut off).
const iconBtn = (act, title, icon, cls = "") => `<button class="ib ${cls}" data-act="${act}" title="${title}" aria-label="${title}"><svg viewBox="0 0 24 24">${icon}</svg></button>`;
const IC = {
  edit: '<path d="M4 20h4L19 9l-4-4L4 16z"/><path d="M14 6l4 4"/>', key: '<circle cx="8" cy="15" r="4"/><path d="M11 12l9-9M17 6l3 3"/>',
  shield: '<path d="M12 3l8 3v6c0 5-3.5 8-8 9-4.5-1-8-4-8-9V6z"/><path d="M9 12l2 2 4-4"/>', power: '<path d="M12 3v9M6.3 7.5a8 8 0 1 0 11.4 0"/>',
  trash: '<path d="M4 7h16M10 11v6M14 11v6M6 7l1 13h10l1-13M9 7V4h6v3"/>', check: '<path d="M5 12l5 5L20 7"/>', x: '<path d="M6 6l12 12M18 6L6 18"/>',
  link: '<path d="M10 14a4 4 0 0 0 5.7 0l3-3a4 4 0 0 0-5.7-5.7l-1 1M14 10a4 4 0 0 0-5.7 0l-3 3a4 4 0 0 0 5.7 5.7l1-1"/>',
  copy: '<rect x="9" y="9" width="11" height="11" rx="2"/><path d="M5 15V5a1 1 0 0 1 1-1h10"/>',
};

async function loadReferrals() {
  const r = await api("/api/admin/referrals"); S.ref = r;
  const st = r.settings, rows = r.referrers, pays = r.payouts;
  const waiting = pays.filter((p) => p.status === "requested");
  const badge = $("#payoutBadge"); badge.textContent = waiting.length; badge.classList.toggle("hidden", !waiting.length);
  const sum = (a, f) => a.reduce((t, x) => t + f(x), 0);
  $("#refKpis").innerHTML =
    kpiCard("Program", st.enabled ? "Active" : "Paused", st.enabled ? (st.bonus_type === "percent" ? st.bonus_percent + "% of first payment" : money(st.bonus_usd) + " per new business") : "Turn on in Program settings", st.enabled ? "#16A34A" : "#64748B", st.enabled ? "ok" : "x") +
    kpiCard("Referred businesses", num(sum(rows, (x) => x.referred)), num(sum(rows, (x) => x.converted)) + " have paid", "#2563EB", "users") +
    kpiCard("Rewards earned", money(sum(rows, (x) => x.earned_usd)), money(sum(rows, (x) => x.paid_usd)) + " paid out · " + money(sum(rows, (x) => x.wallet_usd)) + " in wallets", "#7C3AED", "money") +
    kpiCard("Waiting to send", money(sum(waiting, (x) => x.amount_usd)), waiting.length + " withdrawal request" + (waiting.length === 1 ? "" : "s"), "#EA580C", "clock", waiting.length ? "Action" : "");
  $("#rtPayouts").textContent = waiting.length || ""; $("#rtCodes").textContent = rows.length || "";
  drawPayouts(); drawCodes(); refTabs();
}

function drawPayouts() {
  const pays = (S.ref?.payouts || []).filter((p) => S.pf === "all" || p.status === S.pf);
  const stBadge = (s) => `<span class="state st-${s === "paid" ? "active" : s === "rejected" ? "suspended" : "expiring"}">${s === "requested" ? "waiting" : esc(s)}</span>`;
  $("#payoutTable").innerHTML = `<tr><th>Requested</th><th>Business</th><th>Amount</th><th>Method</th><th>Send to</th><th>Status</th><th>Tix / note</th><th class="ta-r">Actions</th></tr>` +
    (pays.map((p) => `<tr data-id="${p.id}"><td>${when(p.created_at)}</td><td><b>${esc(p.business_name)}</b></td><td><b>${money(p.amount_usd)}</b></td>
      <td>${esc(p.method)}</td><td><code>${esc(p.number)}</code></td><td>${stBadge(p.status)}</td><td class="muted">${esc([p.reference, p.note].filter(Boolean).join(" · ")) || "—"}</td>
      <td class="acts">${p.status === "requested" && can("referrals.payouts") ? iconBtn("paid", "Mark paid", IC.check, "ok") + iconBtn("reject", "Reject", IC.x, "bad") : ""}</td></tr>`).join("")
      || `<tr><td colspan="8" class="empty">${S.pf === "requested" ? "No withdrawals waiting — all caught up" : "Nothing here"}</td></tr>`);
  $$("#payoutTable [data-act]").forEach((b) => (b.onclick = () => {
    const p = S.ref.payouts.find((x) => x.id === b.closest("tr").dataset.id);
    if (b.dataset.act === "paid") modal("Mark withdrawal as paid", [
      { html: `<div class="callout">Send <b>${money(p.amount_usd)}</b> by <b>${esc(p.method)}</b> to <b>${esc(p.number)}</b> (${esc(p.business_name)}), then enter the transaction ID.</div>` },
      { name: "reference", label: "Transaction ID (Tix)", required: true },
      { name: "note", label: "Note (optional)" },
    ], async (d) => { await post(`/api/admin/referrals/payouts/${p.id}/paid`, d); closeModal(); toastOk("Marked paid"); loadReferrals(); }, "Mark paid");
    else modal("Reject withdrawal", [{ html: `<div class="callout">${money(p.amount_usd)} goes back to ${esc(p.business_name)}'s referral wallet.</div>` }, { name: "note", label: "Reason", required: true }],
      async (d) => { await post(`/api/admin/referrals/payouts/${p.id}/reject`, d); closeModal(); loadReferrals(); }, "Reject");
  }));
}

function drawCodes() {
  const rows = S.ref?.referrers || [];
  $("#refTable").innerHTML = `<tr><th>Business</th><th>Code</th><th>Referred by</th><th>Brought</th><th>Paid</th><th>Earned</th><th>Wallet</th><th>Paid out</th><th class="ta-r">Actions</th></tr>` +
    (rows.map((x) => `<tr data-id="${x.business_id}"><td><div class="ucell"><div class="avatar">${esc(initials(x.name))}</div><b>${esc(x.name)}</b></div></td>
      <td><span class="code-chip">${esc(x.code)}</span></td><td>${esc(x.referred_by) || '<span class="muted">—</span>'}</td>
      <td>${num(x.referred)}</td><td>${num(x.converted)}</td><td>${money(x.earned_usd)}</td><td><b>${money(x.wallet_usd)}</b></td><td>${money(x.paid_usd)}</td>
      <td class="acts">${iconBtn("copy", "Copy code", IC.copy)}${can("businesses.referrer") ? iconBtn("setref", "Set who referred them", IC.link) : ""}</td></tr>`).join("") || `<tr><td colspan="9" class="empty">No businesses</td></tr>`);
  $$("#refTable [data-act]").forEach((b) => (b.onclick = () => {
    const x = rows.find((y) => y.business_id === b.closest("tr").dataset.id);
    if (b.dataset.act === "copy") { navigator.clipboard?.writeText(x.code); return toastOk("Copied " + x.code); }
    modal("Who referred " + x.name + "?", [
      { html: `<p class="muted">Enter the code of the business that brought them (blank = none). Not possible after the reward was given.</p>` },
      { name: "code", label: "Referral code", placeholder: "e.g. TTAB3CD" },
    ], async (d) => { await post(`/api/admin/businesses/${x.business_id}/referrer`, { code: d.code }); closeModal(); toastOk("Saved"); loadReferrals(); }, "Save");
  }));
}

// Program settings form
const RF = $("#refForm");
function fillRefForm(st) {
  RF.enabled.checked = !!st.enabled;
  [...RF.querySelectorAll("[name=bonus_type]")].forEach((r) => (r.checked = r.value === (st.bonus_type || "fixed")));
  ["bonus_usd", "bonus_percent", "min_friend_payment_usd", "friend_bonus_days", "min_payout_usd", "max_per_month"].forEach((k) => (RF.elements[k].value = st[k] ?? 0));
  S.refDirty = false; refPreview();
  const ro = !can("referrals.settings"); [...RF.elements].forEach((e) => (e.disabled = ro));
}
function refForm() {
  const n = (k) => Number(RF.elements[k].value || 0);
  return { enabled: RF.enabled.checked, bonus_type: RF.querySelector("[name=bonus_type]:checked")?.value || "fixed", bonus_usd: n("bonus_usd"), bonus_percent: n("bonus_percent"),
    min_friend_payment_usd: n("min_friend_payment_usd"), friend_bonus_days: n("friend_bonus_days"), min_payout_usd: n("min_payout_usd"), max_per_month: n("max_per_month") };
}
function refPreview() {
  const v = refForm();
  $$("[data-for-type]").forEach((x) => x.classList.toggle("dim", x.dataset.forType !== v.bonus_type));
  const reward = v.bonus_type === "percent" ? `${v.bonus_percent}% of that first payment (e.g. ${money(120 * v.bonus_percent / 100)} on a $120 plan)` : money(v.bonus_usd);
  $("#refPreview").innerHTML = (v.enabled ? [
    `<b>Share</b> — a business shares its code (like <span class="code-chip">TT9WB5B</span>) from <i>Refer &amp; earn</i> in the app.`,
    `<b>Sign up</b> — the new business enters the code when it creates its account${v.friend_bonus_days ? ` and gets <b>${v.friend_bonus_days} extra days</b>` : ""}.`,
    `<b>First payment</b> — when it pays${v.min_friend_payment_usd ? ` at least <b>${money(v.min_friend_payment_usd)}</b>` : ""}, the code owner earns <b>${reward}</b>${v.max_per_month ? ` (max ${v.max_per_month} rewards a month)` : ""}.`,
    `<b>Withdraw</b> — from <b>${money(v.min_payout_usd)}</b> they ask to send it to ZAAD / eDahab; you pay and mark it Paid here.`,
  ] : [`<b>Paused</b> — codes are still saved at sign-up, but no rewards are given until you turn the program on.`]).map((x) => `<li>${x}</li>`).join("");
}
RF.addEventListener("input", () => { S.refDirty = true; $("#refDirty").textContent = "Unsaved changes"; refPreview(); });
$("#refReset").onclick = () => { fillRefForm(S.ref.settings); $("#refDirty").textContent = ""; };
RF.onsubmit = async (e) => {
  e.preventDefault();
  try { await post("/api/admin/referrals/settings", refForm()); S.refDirty = false; $("#refDirty").textContent = ""; toastOk("Saved — phones see the new offer in Refer & earn"); loadReferrals(); }
  catch (err) { alert(err.message); }
};
$("#refSettings").onclick = () => { S.rtab = "settings"; refTabs(); };

// ================= Dashboard & Reports: period filters, KPIs vs previous period, charts =================
const PERIODS = [["today", "Today"], ["7d", "7 days"], ["30d", "30 days"], ["month", "This month"], ["lastmonth", "Last month"], ["quarter", "90 days"], ["year", "This year"], ["custom", "Custom"]];
const F = { dash: { p: "month", from: "", to: "", biz: "" }, rep: { p: "month", from: "", to: "", biz: "" } };
try { const saved = JSON.parse(localStorage.getItem("hage_filters") || "{}"); ["dash", "rep"].forEach((k) => saved[k] && Object.assign(F[k], saved[k])); } catch (e) {}
const saveFilters = () => { try { localStorage.setItem("hage_filters", JSON.stringify(F)); } catch (e) {} };

function rangeOf(f) {
  const t = new Date(); const d0 = new Date(t.getFullYear(), t.getMonth(), t.getDate());
  const back = (n) => new Date(d0.getFullYear(), d0.getMonth(), d0.getDate() - n);
  switch (f.p) {
    case "today": return [d0, d0];
    case "7d": return [back(6), d0];
    case "30d": return [back(29), d0];
    case "quarter": return [back(89), d0];
    case "lastmonth": return [new Date(d0.getFullYear(), d0.getMonth() - 1, 1), new Date(d0.getFullYear(), d0.getMonth(), 0)];
    case "year": return [new Date(d0.getFullYear(), 0, 1), d0];
    case "custom": return [f.from ? new Date(f.from) : back(29), f.to ? new Date(f.to) : d0];
    default: return [new Date(d0.getFullYear(), d0.getMonth(), 1), d0];
  }
}
const iso = (d) => `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, "0")}-${String(d.getDate()).padStart(2, "0")}`;
const nice = (d) => d.toLocaleDateString(undefined, { day: "numeric", month: "short", year: "numeric" });

async function ensureBizList() { if (!S.businesses?.length) S.businesses = await api("/api/admin/businesses").catch(() => []); return S.businesses; }

async function renderFilterBar(key, onChange) {
  const el = document.querySelector(`[data-filter="${key}"]`); if (!el) return;
  const f = F[key]; const biz = await ensureBizList();
  const [a, b] = rangeOf(f);
  el.innerHTML = `<div class="chips">${PERIODS.map(([v, l]) => `<button class="pchip ${f.p === v ? "on" : ""}" data-p="${v}">${l}</button>`).join("")}</div>
    <div class="fb-right">
      <span class="fb-dates ${f.p === "custom" ? "" : "hidden"}"><input type="date" data-k="from" value="${iso(a)}"/><span>→</span><input type="date" data-k="to" value="${iso(b)}"/></span>
      <select data-k="biz"><option value="">All businesses</option>${biz.map((x) => `<option value="${esc(x.id)}" ${x.id === f.biz ? "selected" : ""}>${esc(x.name)}</option>`).join("")}</select>
      <button class="icon-btn fb-refresh" title="Refresh"><svg viewBox="0 0 24 24"><path d="M20 11a8 8 0 1 0-2.3 5.7M20 4v7h-7"/></svg></button>
    </div>`;
  el.querySelectorAll("[data-p]").forEach((x) => (x.onclick = () => { f.p = x.dataset.p; if (f.p === "custom" && !f.from) { f.from = iso(a); f.to = iso(b); } saveFilters(); renderFilterBar(key, onChange); onChange(); }));
  el.querySelectorAll("input[data-k]").forEach((x) => (x.onchange = () => { f[x.dataset.k] = x.value; saveFilters(); onChange(); }));
  el.querySelector("select").onchange = (e) => { f.biz = e.target.value; saveFilters(); onChange(); };
  el.querySelector(".fb-refresh").onclick = onChange;
}

async function fetchReport(key) {
  const f = F[key]; const [a, b] = rangeOf(f);
  return api(`/api/admin/report?from=${iso(a)}&to=${iso(b)}${f.biz ? "&business=" + encodeURIComponent(f.biz) : ""}`);
}

function delta(k, invert = false) {
  if (!k) return "";
  const { value: v, previous: p } = k;
  if (!p && !v) return `<span class="delta flat">—</span>`;
  if (!p) return `<span class="delta up">new</span>`;
  const pct = ((v - p) / Math.abs(p)) * 100; const good = invert ? pct < 0 : pct > 0;
  if (Math.abs(pct) < 0.5) return `<span class="delta flat">0%</span>`;
  return `<span class="delta ${good ? "up" : "down"}">${pct > 0 ? "▲" : "▼"} ${Math.abs(pct).toFixed(Math.abs(pct) < 10 ? 1 : 0)}%</span>`;
}
function spark(values, color) {
  if (!values.length || values.every((v) => !v)) return `<svg class="spark" viewBox="0 0 100 28"></svg>`;
  const max = Math.max(...values), min = Math.min(...values), r = max - min || 1, n = values.length;
  const pts = values.map((v, i) => `${n === 1 ? 50 : (i / (n - 1)) * 100},${26 - ((v - min) / r) * 22}`).join(" ");
  return `<svg class="spark" viewBox="0 0 100 28" preserveAspectRatio="none"><polyline points="0,28 ${pts} 100,28" style="fill:${color}22;stroke:none"/><polyline points="${pts}" style="stroke:${color};stroke-width:1.6;fill:none" vector-effect="non-scaling-stroke"/></svg>`;
}
function kpiTile(label, value, k, color, icon, series, sub, invert) {
  return `<div class="kpi kpi2" style="--c:${color}"><div class="top"><div class="ico" style="background:${color}1a;color:${color}"><svg viewBox="0 0 24 24">${ICONS[icon] || ICONS.box}</svg></div>
    <div class="label">${label}</div>${delta(k, invert)}</div><div class="value">${value}</div>${spark(series, color)}<div class="sub">${sub || "&nbsp;"}</div></div>`;
}
function kpiRow(r) {
  const s = (key) => r.series.map((x) => x[key]);
  const prev = `vs ${nice(new Date(r.prev_from))} – ${nice(new Date(r.prev_to))}`;
  return kpiTile("Subscription income", money(r.income.value), r.income, "#1D4ED8", "money", s("income_usd"), `${num(r.payments.value)} payments · was ${money(r.income.previous)}`) +
    kpiTile("Exchange volume", money(r.sales_usd.value), r.sales_usd, "#7C3AED", "box", s("sales_usd"), `$ value of transferred orders · was ${money(r.sales_usd.previous)}`) +
    kpiTile("Orders", num(r.transfers.value), r.transfers, "#0E9F94", "send", s("transfers"), `was ${num(r.transfers.previous)}`) +
    kpiTile("Success rate", r.success_rate.value.toFixed(1) + "%", r.success_rate, "#059669", "ok", r.series.map((x) => (x.transfers ? (x.successful * 100) / x.transfers : 0)), `was ${r.success_rate.previous.toFixed(1)}%`) +
    kpiTile("Customers served", num(r.customers.value), r.customers, "#EA580C", "users", [], `unique senders · was ${num(r.customers.previous)}`) +
    kpiTile("New businesses", num(r.new_businesses.value), r.new_businesses, "#2563EB", "biz", s("new_businesses"), `was ${num(r.new_businesses.previous)}`) +
    kpiTile("Active businesses", `${num(r.active_businesses)}<small>/${num(r.total_businesses)}</small>`, null, "#0B1F4B", "biz", [], `${num(r.phones_online)} ${r.phones_online === 1 ? "phone" : "phones"} online now`) +
    kpiTile("Referral rewards", money(r.referral_rewards.value), r.referral_rewards, "#DB2777", "money", [], prev, true);
}

function areaChart(el, series, key, fmt) {
  const vals = series.map((x) => x[key] || 0); const n = vals.length;
  if (!n) { el.innerHTML = `<div class="empty">No data</div>`; return; }
  const W = 640, H = 220, P = { l: 48, r: 12, t: 12, b: 28 };
  const max = Math.max(...vals, 0) || 1, step = (W - P.l - P.r) / Math.max(n - 1, 1);
  const x = (i) => P.l + (n === 1 ? (W - P.l - P.r) / 2 : i * step), y = (v) => P.t + (H - P.t - P.b) * (1 - v / max);
  const line = vals.map((v, i) => `${x(i)},${y(v)}`).join(" ");
  const grid = [0, 0.25, 0.5, 0.75, 1].map((g) => `<line x1="${P.l}" x2="${W - P.r}" y1="${y(max * g)}" y2="${y(max * g)}" class="gl"/><text x="${P.l - 8}" y="${y(max * g) + 4}" class="ax" text-anchor="end">${fmt(max * g, true)}</text>`).join("");
  const every = Math.ceil(n / 8);
  const labels = series.map((s, i) => (i % every === 0 || i === n - 1) ? `<text x="${x(i)}" y="${H - 8}" class="ax" text-anchor="${n > 1 && i === n - 1 ? "end" : i === 0 && n > 1 ? "start" : "middle"}">${esc(shortLabel(s.label))}</text>` : "").join("");
  const dots = vals.map((v, i) => `<circle cx="${x(i)}" cy="${y(v)}" r="${n > 40 ? 0 : 3}" class="dot"><title>${esc(s0(series[i].label))}: ${fmt(v)}</title></circle>`).join("");
  const hits = vals.map((v, i) => `<rect x="${x(i) - step / 2}" y="${P.t}" width="${Math.max(step, 6)}" height="${H - P.t - P.b}" class="hit"><title>${esc(s0(series[i].label))}: ${fmt(v)}</title></rect>`).join("");
  el.innerHTML = `<svg viewBox="0 0 ${W} ${H}" class="area"><defs><linearGradient id="ag" x1="0" y1="0" x2="0" y2="1"><stop offset="0" stop-color="#1D4ED8" stop-opacity=".28"/><stop offset="1" stop-color="#1D4ED8" stop-opacity="0"/></linearGradient></defs>
    ${grid}<polygon points="${x(0)},${y(0)} ${line} ${x(n - 1)},${y(0)}" fill="url(#ag)" stroke="none"/><polyline points="${line}" class="ln"/>${dots}${labels}${hits}</svg>`;
}
const s0 = (l) => (l.length === 7 ? new Date(l + "-01").toLocaleDateString(undefined, { month: "long", year: "numeric" }) : new Date(l).toLocaleDateString(undefined, { weekday: "short", day: "numeric", month: "short" }));
const shortLabel = (l) => (l.length === 7 ? new Date(l + "-01").toLocaleDateString(undefined, { month: "short" }) : new Date(l).toLocaleDateString(undefined, { day: "numeric", month: "short" }));
const fmtUsd = (v, short) => (short && v >= 1000 ? "$" + (v / 1000).toFixed(1) + "k" : money(v));
const fmtNum = (v, short) => (short && v >= 1000 ? (v / 1000).toFixed(1) + "k" : num(Math.round(v)));

const PALETTE = ["#1D4ED8", "#0E9F94", "#7C3AED", "#EA580C", "#DB2777", "#059669", "#D97706", "#64748B"];
const STATUS_COLORS = { Successful: "#059669", Unsuccessful: "#DC2626", TimedOut: "#B91C1C", Pending: "#D97706", Processing: "#2563EB", Scheduled: "#7C3AED", Cancelled: "#64748B", Combined: "#94A3B8", Invalid: "#F59E0B", Blocked: "#111827", PreOrder: "#0EA5E9",
  active: "#059669", expiring: "#D97706", grace: "#F59E0B", expired: "#DC2626", suspended: "#6B7280", pending: "#2F6FEB" };
function donutOf(el, items, center) {
  const tot = items.reduce((t, x) => t + x.value, 0); let acc = 0;
  const grad = tot ? items.map((x, i) => { const a0 = acc; acc += (x.value / tot) * 360; return `${STATUS_COLORS[x.name] || PALETTE[i % 8]} ${a0}deg ${acc}deg`; }).join(",") : "#EEF0F5 0deg 360deg";
  el.innerHTML = `<div class="donut-wrap"><div class="donut" data-label="${esc(center ?? num(tot))}" style="background:conic-gradient(${grad})"></div>
    <div class="legend">${items.map((x, i) => `<div><i style="background:${STATUS_COLORS[x.name] || PALETTE[i % 8]}"></i>${esc(x.name)}<b>${num(x.value)}</b><small class="muted">${tot ? Math.round((x.value * 100) / tot) : 0}%</small></div>`).join("") || '<div class="muted">No data</div>'}</div></div>`;
}
function hbars(el, items, fmt) {
  const max = Math.max(...items.map((x) => x.value), 0) || 1;
  el.innerHTML = items.map((x, i) => `<div class="hb"><div class="hb-top"><span>${esc(x.name)}</span><b>${fmt(x)}</b></div><div class="hb-track"><div class="hb-fill" style="width:${(x.value / max) * 100}%;background:${PALETTE[i % 8]}"></div></div></div>`).join("") || `<div class="empty">No data in this period</div>`;
}
function bizTable(rows, compact) {
  const maxSales = Math.max(...rows.map((r) => r.sales_usd), 0) || 1;
  return `<tr><th>#</th><th>Business</th><th>Status</th><th class="num">Volume</th><th class="num">Orders</th><th class="num">Success</th><th class="num">Customers</th><th class="num">Paid to you</th>${compact ? "" : '<th class="num">Failed</th><th>Last sync</th>'}</tr>` +
    (rows.map((r, i) => `<tr class="click" data-biz="${r.id}"><td class="rank">${i + 1}</td><td><div class="cell-biz"><div class="avatar">${esc(initials(r.name))}</div><div><b>${esc(r.name)}</b><div class="mini-bar"><span style="width:${(r.sales_usd / maxSales) * 100}%"></span></div></div></div></td>
      <td>${stateBadge(r.state)}</td><td class="num"><b>${money(r.sales_usd)}</b></td><td class="num">${num(r.transfers)}</td>
      <td class="num"><span class="pill ${r.success_rate >= 90 ? "ok" : r.success_rate >= 70 ? "warn" : r.transfers ? "bad" : ""}">${r.transfers ? r.success_rate + "%" : "—"}</span></td>
      <td class="num">${num(r.customers)}</td><td class="num">${money(r.paid_usd)}</td>${compact ? "" : `<td class="num">${num(r.failed)}</td><td>${r.last_sync ? when(r.last_sync) : "never"}</td>`}</tr>`).join("") ||
      `<tr><td colspan="10" class="empty">No businesses</td></tr>`);
}
function rangeTitle(r) { const a = new Date(r.from), b = new Date(r.to); return r.from === r.to ? nice(a) : `${nice(a)} – ${nice(b)}`; }

// ---- Dashboard
async function loadDash() {
  await renderFilterBar("dash", () => loadDash());
  const r = await fetchReport("dash"); S.dashReport = r;
  const bizName = F.dash.biz ? (S.businesses.find((b) => b.id === F.dash.biz)?.name || "") : "";
  $("#heroRange").textContent = (PERIODS.find((p) => p[0] === F.dash.p)?.[1] || "") + " · " + rangeTitle(r);
  $("#heroTitle").textContent = bizName ? bizName : "Business performance";
  $("#heroSub").textContent = bizName ? "Exchange volume, orders and payments for this business" : `${num(r.total_businesses)} ${r.total_businesses === 1 ? "business" : "businesses"} · ${num(r.phones_online)} ${r.phones_online === 1 ? "phone" : "phones"} online now`;
  $("#heroStats").innerHTML = [["Income", money(r.income.value), delta(r.income)], ["Exchange volume", money(r.sales_usd.value), delta(r.sales_usd)], ["Orders", num(r.transfers.value), delta(r.transfers)]]
    .map(([l, v, d]) => `<div class="hs"><small>${l}</small><b>${v}</b>${d}</div>`).join("");
  $("#ovKpis").innerHTML = kpiRow(r);
  drawTrend();
  donutOf($("#statusDonut"), r.transfers_by_status, num(r.transfers.value));
  donutOf($("#stateDonut"), r.business_states.map((x) => ({ ...x, name: x.name })), num(r.total_businesses));
  hbars($("#topBundles"), r.top_bundles, (x) => `${num(x.count)} · ${money(x.value)}`);
  hbars($("#byMethod"), r.income_by_method, (x) => `${money(x.value)} · ${num(x.count)}`);
  $("#salesTable").innerHTML = bizTable(r.businesses.slice(0, 10), true);
  bindBizClicks();
}
function drawTrend() {
  const r = S.dashReport; if (!r) return;
  const m = $("#trendMetric .active")?.dataset.m || "income_usd";
  const money_ = m === "income_usd" || m === "sales_usd";
  const total = r.series.reduce((t, x) => t + (x[m] || 0), 0);
  $("#trendTitle").textContent = { income_usd: "Subscription income", sales_usd: "Exchange volume", transfers: "Orders", new_businesses: "New businesses" }[m];
  $("#trendSub").textContent = `${r.granularity === "month" ? "Per month" : "Per day"} · total ${money_ ? money(total) : num(total)}`;
  areaChart($("#trendChart"), r.series, m, money_ ? fmtUsd : fmtNum);
}
$$("#trendMetric button").forEach((b) => (b.onclick = () => { $$("#trendMetric button").forEach((x) => x.classList.toggle("active", x === b)); drawTrend(); }));

// ---- Reports
async function loadReports() {
  await renderFilterBar("rep", () => loadReports());
  const r = await fetchReport("rep"); S.repReport = r;
  $("#repKpis").innerHTML = kpiRow(r);
  $("#repRangeNote").textContent = `${rangeTitle(r)} · compared with ${nice(new Date(r.prev_from))} – ${nice(new Date(r.prev_to))} · SLSH ${num(r.slsh_per_usd)} = $1`;
  $("#repBizTable").innerHTML = bizTable(r.businesses, false);
  $("#repSeriesTitle").textContent = r.granularity === "month" ? "By month" : "By day";
  $("#repSeriesTable").innerHTML = `<tr><th>${r.granularity === "month" ? "Month" : "Day"}</th><th class="num">Income</th><th class="num">Volume</th><th class="num">Orders</th><th class="num">Successful</th><th class="num">New businesses</th></tr>` +
    r.series.slice().reverse().map((x) => `<tr><td>${esc(s0(x.label))}</td><td class="num">${money(x.income_usd)}</td><td class="num">${money(x.sales_usd)}</td><td class="num">${num(x.transfers)}</td><td class="num">${num(x.successful)}</td><td class="num">${num(x.new_businesses)}</td></tr>`).join("") +
    `<tr class="total"><td>Total</td><td class="num">${money(r.income.value)}</td><td class="num">${money(r.sales_usd.value)}</td><td class="num">${num(r.transfers.value)}</td><td class="num">${num(r.series.reduce((t, x) => t + x.successful, 0))}</td><td class="num">${num(r.new_businesses.value)}</td></tr>`;
  if ($("#repBundleTable")) $("#repBundleTable").innerHTML = `<tr><th>Order size</th><th class="num">Orders</th><th class="num">Volume</th></tr>` +
    (r.top_bundles.map((x) => `<tr><td>${esc(x.name)}</td><td class="num">${num(x.count)}</td><td class="num">${money(x.value)}</td></tr>`).join("") || `<tr><td colspan="3" class="empty">No bundles sent</td></tr>`);
  bindBizClicks();
}
function downloadCsv(name, rows) {
  const csv = rows.map((r) => r.map((c) => { const s = String(c ?? ""); return /[",\n]/.test(s) ? `"${s.replace(/"/g, '""')}"` : s; }).join(",")).join("\n");
  const a = document.createElement("a"); a.href = URL.createObjectURL(new Blob(["﻿" + csv], { type: "text/csv" })); a.download = name; a.click(); URL.revokeObjectURL(a.href);
}
const repName = (k) => { const r = S.repReport; return `wareejiye-${k}-${r.from}_to_${r.to}.csv`; };
$("#repCsvBiz").onclick = () => { const r = S.repReport; if (!r) return;
  downloadCsv(repName("businesses"), [["Business", "Status", "Exchange volume USD", "Orders", "Successful", "Failed", "Success %", "Customers", "Paid to you USD", "Last sync"],
    ...r.businesses.map((b) => [b.name, b.state, b.sales_usd.toFixed(2), b.transfers, b.successful, b.failed, b.success_rate, b.customers, b.paid_usd.toFixed(2), b.last_sync || ""])]); };
$("#repCsvSeries").onclick = () => { const r = S.repReport; if (!r) return;
  downloadCsv(repName(r.granularity === "month" ? "by-month" : "by-day"), [["Period", "Income USD", "Exchange volume USD", "Orders", "Successful", "New businesses"],
    ...r.series.map((x) => [x.label, x.income_usd.toFixed(2), x.sales_usd.toFixed(2), x.transfers, x.successful, x.new_businesses])]); };
if ($("#repCsvBundles")) $("#repCsvBundles").onclick = () => { const r = S.repReport; if (!r) return;
  downloadCsv(repName("order-sizes"), [["Order size", "Orders", "Volume USD"], ...r.top_bundles.map((x) => [x.name, x.count, x.value.toFixed(2)])]); };
$("#repPrint").onclick = () => window.print();

// ---------------- Configuration page: dollar rate, payment collector, renewal numbers, periods & reminders ----------------
async function loadConfig() {
  const v = await api("/api/admin/renew-settings"); S.cfg = v;
  ["#cfgRate", "#cfgMerchant", "#cfgSupport", "#cfgPrices"].forEach((f) => $$(`${f} [name]`).forEach((i) => (i.value = v[i.name] ?? "")));
  cfgPreview();
  const o = await api("/api/admin/overview").catch(() => null);
  if (o) { S.collectorKey = o.collector_key; $("#ovMini").innerHTML = `<div>Phones online<b>${o.phones_online}</b></div><div>Unassigned payments<b>${o.unassigned_payments}</b></div>`; }
  loadReleases();
}

// App update (APK): one upload form per brand. Businesses pull the new build in-app.
async function loadReleases() {
  const host = $("#cfgReleases"); if (!host) return;
  const rels = await api("/api/admin/app-releases").catch(() => []);
  const byFlavor = Object.fromEntries((rels || []).map((r) => [r.flavor, r]));
  const brands = [["wareejiye", "Wareejiye"], ["habeeye", "Habeeye"]];
  const fmtSize = (n) => (n > 0 ? `${(n / 1048576).toFixed(1)} MB` : "");
  host.innerHTML = brands.map(([fl, label]) => {
    const r = byFlavor[fl] || {};
    const cur = r.available
      ? `Current: <b>v${esc(r.version_name)}</b> (code ${r.version_code}) · ${r.mandatory ? '<b style="color:#DC2626">mandatory</b>' : "optional"}${r.size_bytes ? " · " + fmtSize(r.size_bytes) : ""}${r.uploaded_at ? " · " + when(r.uploaded_at) : ""}`
      : `<span class="muted">No APK published yet</span>`;
    return `<div class="rel-flavor" data-flavor="${fl}" style="padding:12px 0;border-top:1px solid var(--line)">
      <div style="display:flex;align-items:center;justify-content:space-between;gap:10px;flex-wrap:wrap">
        <h4 style="margin:0">${label}</h4><div class="small">${cur}</div></div>
      <form class="rel-form cfg-fields" style="margin-top:8px">
        <label class="full">APK file<input type="file" accept=".apk,application/vnd.android.package-archive" required/></label>
        <label>Version name <small class="muted">e.g. 3.24</small><input name="version_name" placeholder="3.24"/></label>
        <label>Version code <small class="muted">e.g. 49 — must be higher</small><input name="version_code" type="number" min="1" step="1" required/></label>
        <label class="full">What's new <small class="muted">optional</small><textarea name="notes" rows="2" placeholder="Shown to the business"></textarea></label>
        <label class="full" style="display:flex;align-items:center;gap:8px"><input type="checkbox" name="mandatory"/> Mandatory — force the update before the app can be used</label>
        <div class="cfg-actions full"><button class="btn">Publish ${label} APK</button><span class="cfg-ok"></span></div>
      </form>
    </div>`;
  }).join("");
  host.querySelectorAll(".rel-flavor").forEach((block) => {
    const fl = block.dataset.flavor;
    block.querySelector("form").onsubmit = async (e) => {
      e.preventDefault();
      const form = e.target, ok = form.querySelector(".cfg-ok"); ok.className = "cfg-ok"; ok.textContent = "Uploading…";
      try {
        const file = form.querySelector('input[type="file"]').files[0];
        if (!file) throw new Error("Choose the APK file");
        if (!(Number(form.version_code.value) > 0)) throw new Error("Enter the version code");
        const fd = new FormData();
        fd.append("flavor", fl);
        fd.append("version_code", form.version_code.value.trim());
        fd.append("version_name", form.version_name.value.trim());
        fd.append("notes", form.notes.value);
        fd.append("mandatory", form.mandatory.checked ? "true" : "false");
        fd.append("file", file);
        const res = await fetch("/api/admin/app-release", { method: "POST", credentials: "same-origin", body: fd });
        const body = await res.json().catch(() => ({}));
        if (res.status === 401) { logout(); throw new Error("Signed out"); }
        if (!res.ok) throw new Error(body.error || res.statusText);
        ok.classList.add("good"); ok.textContent = `✓ Published v${body.version_name} (code ${body.version_code})`;
        loadReleases();
      } catch (err) { ok.classList.add("bad"); ok.textContent = err.message; }
    };
  });
}
function cfgPreview() {
  const rate = Number($('#cfgRate [name="slsh_per_usd"]').value) || 0;
  $("#cfgRateEx").textContent = rate ? `Example: a $25 renewal = SLSH ${num(Math.round((25 * rate) / 100) * 100)} · SLSH 100,000 = ${money(100000 / rate)}` : "";
  const yearly = (S.plans || [])[0]?.yearly_price || 0;
  const g = (n) => Number($(`#cfgPrices [name="${n}"]`).value) || 0;
  const lbl = (n) => (n === 1 ? "1 month" : `${n} months`);
  const plans = [
    [g("renew_months_0") || 1, g("renew_pct_0month")],
    [g("renew_months_1") || 3, g("renew_pct_month")],
    [g("renew_months_2") || 6, g("renew_pct_6month")],
  ].sort((a, b) => a[0] - b[0]);
  const parts = plans.map(([mo, pct]) => (pct ? `${lbl(mo)} <b>${money((yearly * pct) / 100)}</b>` : `${lbl(mo)} hidden`));
  $("#cfgPreview").innerHTML = yearly ? `<b>${esc(S.plans[0].name)}</b> (${money(yearly)}/year): ${parts.join(" · ")} · 1 year <b>${money(yearly)}</b>` : "";
}
$$("#cfgRate input, #cfgPrices input").forEach((i) => i.addEventListener("input", cfgPreview));
// One-time cleanup: erase every business's old overdue and bill a fresh year at its plan price.
$("#cfgResetBalances")?.addEventListener("click", async () => {
  if (!(await ask({ title: "Reset all balances?", message: "Every business's old overdue is erased and this year is billed at its plan price. Payments made this year count towards it. This cannot be undone.", ok: "Reset all balances", danger: true, typeToConfirm: "RESET" }))) return;
  const ok = $("#cfgResetOk"); ok.className = "cfg-ok"; ok.textContent = "Resetting…";
  try {
    const r = await post("/api/admin/reset-balances");
    ok.classList.add("good"); ok.textContent = `✓ Done — ${r.count} business(es) billed for this year at their plan price`;
  } catch (e) { ok.classList.add("bad"); ok.textContent = e.message; }
});
["#cfgRate", "#cfgMerchant", "#cfgSupport", "#cfgPrices"].forEach((sel) => {
  $(sel).addEventListener("submit", async (e) => {
    e.preventDefault();
    const ok = $(`${sel} .cfg-ok`); ok.className = "cfg-ok"; ok.textContent = "Saving…";
    try {
      const data = Object.fromEntries(new FormData(e.target));
      if (data.slsh_per_usd !== undefined && !(Number(data.slsh_per_usd) > 0)) throw new Error("Enter the SLSH for $1");
      S.cfg = await post("/api/admin/renew-settings", { ...S.cfg, ...data });
      ok.classList.add("good"); ok.textContent = sel === "#cfgSupport" ? "✓ Saved — phones update at their next sync" : "✓ Saved — used for subscription prices";
    } catch (err) { ok.classList.add("bad"); ok.textContent = err.message; }
  });
});

// ================= Smart tables: search, column filters, date range, sorting, row count and CSV on every list =================
// Works on the rendered rows, so every table keeps its own loading code; re-applied whenever a table is redrawn.
const SMART = {};
const SMART_SKIP = new Set(["sTop", "repSeriesTable", "rolesTable"]);                 // tiny / already-aggregated tables: sorting only
const DATE_COL = /^(when|date|asked|paid|paid at|expires|last sync|created|joined|day|time)$/i;
const SMART_NAMES = { bizTable: "businesses", txTable: "orders", custTable: "customers", bPayTable: "business-payments", devTable: "phones",
  bAuditTable: "business-activity", payTable: "payments", payoutTable: "withdrawals", refTable: "referral-codes", repBizTable: "business-report",
  repBundleTable: "bundles", planTable: "plans", auditTable: "activity-log", salesTable: "leaderboard", ovExpiring: "expiring", ovPayments: "recent-payments", sCust: "top-customers" };

const cellText = (c) => (c?.innerText ?? c?.textContent ?? "").replace(/\s+/g, " ").trim();
function smartHeaders(t) { const h = t.rows[0]; return h && h.querySelector("th") ? [...h.cells].map(cellText) : null; }
function smartRows(t) { return [...t.rows].slice(1).filter((r) => !r.classList.contains("no-match") && !r.classList.contains("total") && !r.querySelector("td.empty") && r.cells.length > 1); }
function asNumber(s) { const m = String(s).replace(/[,\s]/g, "").match(/^[$]?(-?\d+(?:\.\d+)?)%?$|^SLSH(-?\d+(?:\.\d+)?)$/i); return m ? Number(m[1] ?? m[2]) : null; }
function asDate(s) { if (!s || s === "—") return null; const d = Date.parse(s); return isNaN(d) ? null : d; }

function smartInit(t) {
  if (t.dataset.smart) return; t.dataset.smart = "1";
  const id = t.id, st = (SMART[id] = { q: "", cols: {}, from: "", to: "", sort: null, dir: 1 });
  const wrap = t.closest(".table-wrap"); const card = t.closest(".card");
  const small = SMART_SKIP.has(id) || !!t.closest(".grid3");
  if (!small && wrap) {
    const hasOwnSearch = !!card?.querySelector(".card-h input:not([type=date])");
    const bar = document.createElement("div"); bar.className = "smartbar"; bar.dataset.sb = id;
    bar.innerHTML = `${hasOwnSearch ? "" : `<div class="sb-search"><svg viewBox="0 0 24 24"><circle cx="11" cy="11" r="7"/><path d="M20 20l-4-4"/></svg>
        <input type="search" placeholder="Search… (tip: status:failed, who:khalid)"/></div>`}
      <div class="sb-cols"></div>
      <span class="sb-dates hidden"><input type="date" data-k="from" title="From"/><span>→</span><input type="date" data-k="to" title="To"/></span>
      <span class="sb-count"></span>
      <button type="button" class="btn ghost sm sb-clear hidden">Clear</button>
      <button type="button" class="btn ghost sm sb-csv" title="Export the rows shown">⬇ CSV</button>`;
    wrap.parentNode.insertBefore(bar, wrap);
    bar.querySelector(".sb-search input")?.addEventListener("input", (e) => { st.q = e.target.value; smartApply(t); });
    bar.querySelectorAll(".sb-dates input").forEach((i) => i.addEventListener("change", () => { st[i.dataset.k] = i.value; smartApply(t); }));
    bar.querySelector(".sb-clear").onclick = () => {
      st.q = ""; st.cols = {}; st.from = st.to = ""; bar.querySelectorAll("input").forEach((i) => (i.value = "")); smartBuildCols(t); smartApply(t);
    };
    bar.querySelector(".sb-csv").onclick = () => smartCsv(t);
  }
  new MutationObserver(() => { if (t._smartBusy) return; smartRefresh(t); }).observe(t, { childList: true, subtree: true });
  smartRefresh(t);
}

// Columns with a handful of distinct values get a dropdown (Status, Method, Action, Who …).
function smartBuildCols(t) {
  const bar = document.querySelector(`.smartbar[data-sb="${t.id}"]`); if (!bar) return;
  const st = SMART[t.id], heads = smartHeaders(t) || [], rows = smartRows(t);
  const box = bar.querySelector(".sb-cols"); let html = ""; let hasDate = false;
  heads.forEach((h, i) => {
    if (!h || h === "#") return;
    const vals = rows.map((r) => cellText(r.cells[i])).filter(Boolean);
    if (DATE_COL.test(h) && vals.some(asDate)) { hasDate = true; return; }
    const uniq = [...new Set(vals)];
    const numeric = vals.length && vals.every((v) => asNumber(v) !== null);
    if (uniq.length < 2 || uniq.length > 12 || numeric || uniq.some((v) => v.length > 40)) { if (!st.cols[i]) return; }
    const cur = st.cols[i] || "";
    const opts = [...new Set([...uniq, ...(cur ? [cur] : [])])].sort();
    html += `<label class="sb-col ${cur ? "on" : ""}"><span>${esc(h)}</span><select data-col="${i}"><option value="">All</option>${opts.map((v) => `<option ${v === cur ? "selected" : ""}>${esc(v)}</option>`).join("")}</select></label>`;
  });
  box.innerHTML = html;
  box.querySelectorAll("select").forEach((s) => (s.onchange = () => { if (s.value) st.cols[s.dataset.col] = s.value; else delete st.cols[s.dataset.col]; s.parentNode.classList.toggle("on", !!s.value); smartApply(t); }));
  bar.querySelector(".sb-dates").classList.toggle("hidden", !hasDate);
}

function smartRefresh(t) {
  const heads = smartHeaders(t); if (!heads) return;
  // Sortable headers
  [...t.rows[0].cells].forEach((th, i) => {
    if (th.dataset.sortable) return; th.dataset.sortable = "1"; th.classList.add("sortable");
    th.onclick = () => { const st = SMART[t.id]; st.dir = st.sort === i ? -st.dir : 1; st.sort = i; smartApply(t); };
  });
  smartBuildCols(t); smartApply(t);
}

function smartMatch(r, heads, st) {
  const cells = [...r.cells].map(cellText);
  for (const [i, v] of Object.entries(st.cols)) if (cells[i] !== v) return false;
  if (st.from || st.to) {
    const di = heads.findIndex((h) => DATE_COL.test(h));
    const d = di >= 0 ? asDate(cells[di]) : null;
    if (d == null) return false;
    if (st.from && d < new Date(st.from + "T00:00").getTime()) return false;
    if (st.to && d > new Date(st.to + "T23:59:59").getTime()) return false;
  }
  const terms = st.q.toLowerCase().split(/\s+/).filter(Boolean);
  const all = cells.join(" ").toLowerCase();
  return terms.every((term) => {
    const m = term.match(/^([a-z ]+):(.+)$/);
    if (m) { const ci = heads.findIndex((h) => h.toLowerCase().startsWith(m[1])); if (ci >= 0) return (cells[ci] || "").toLowerCase().includes(m[2]); }
    return all.includes(term);
  });
}

function smartApply(t) {
  const st = SMART[t.id]; const heads = smartHeaders(t); if (!st || !heads) return;
  t._smartBusy = true;
  try {
    const rows = smartRows(t);
    if (st.sort != null && rows.length > 1) {
      const i = st.sort, key = (r) => { const s = cellText(r.cells[i]); const n = asNumber(s); if (n !== null) return n; const d = DATE_COL.test(heads[i]) ? asDate(s) : null; return d ?? s.toLowerCase(); };
      const sorted = rows.slice().sort((a, b) => { const x = key(a), y = key(b); return (typeof x === typeof y ? (x > y ? 1 : x < y ? -1 : 0) : typeof x === "number" ? -1 : 1) * st.dir; });
      const body = rows[0].parentNode; const tail = [...t.rows].slice(1).filter((r) => !rows.includes(r));
      sorted.forEach((r) => body.appendChild(r)); tail.forEach((r) => body.appendChild(r));
      [...t.rows[0].cells].forEach((th, k) => th.setAttribute("data-dir", k === i ? (st.dir > 0 ? "asc" : "desc") : ""));
    }
    let shown = 0;
    rows.forEach((r) => { const ok = smartMatch(r, heads, st); r.classList.toggle("sb-hide", !ok); if (ok) shown++; });
    const filtering = !!(st.q || st.from || st.to || Object.keys(st.cols).length);
    let none = t.querySelector("tr.sb-none");
    if (filtering && rows.length && !shown) {
      if (!none) { none = t.insertRow(); none.className = "sb-none"; }
      none.innerHTML = `<td colspan="${heads.length}" class="empty">No rows match these filters</td>`;
    } else if (none) none.remove();
    const bar = document.querySelector(`.smartbar[data-sb="${t.id}"]`);
    if (bar) {
      bar.querySelector(".sb-count").innerHTML = rows.length ? (filtering ? `<b>${num(shown)}</b> of ${num(rows.length)}` : `${num(rows.length)} rows`) : "";
      bar.querySelector(".sb-clear").classList.toggle("hidden", !filtering);
    }
  } finally { setTimeout(() => (t._smartBusy = false), 0); }
}

function smartCsv(t) {
  const heads = smartHeaders(t) || []; const keep = heads.map((h, i) => (h ? i : -1)).filter((i) => i >= 0);
  const rows = smartRows(t).filter((r) => !r.classList.contains("sb-hide") && r.style.display !== "none");
  downloadCsv(`wareejiye-${SMART_NAMES[t.id] || t.id}-${new Date().toISOString().slice(0, 10)}.csv`,
    [keep.map((i) => heads[i]), ...rows.map((r) => keep.map((i) => cellText(r.cells[i])))]);
}

// Turn every table in the portal into a smart table (also ones added later).
function smartAll() { $$("table[id]").forEach(smartInit); }
smartAll();

// ======================= Theme: accent colour + light / dark =======================
const ACCENTS = [
  { k: "indigo", name: "Indigo", sub: "Focused and familiar", c: "#4F46E5" },
  { k: "ocean", name: "Ocean", sub: "Calm and clear", c: "#0E9AA7" },
  { k: "forest", name: "Forest", sub: "Grounded and warm", c: "#3E8A5E" },
  { k: "sunset", name: "Sunset", sub: "Energetic and bright", c: "#E5703A" },
  { k: "slate", name: "Slate", sub: "Quiet and precise", c: "#556479" },
  { k: "navy", name: "Navy", sub: "The Wareejiye classic", c: "#1D4ED8" },
];
const TH = Object.assign({ accent: "indigo", mode: "light" }, JSON.parse(localStorage.getItem("hage_theme") || "{}"));
const darkMq = window.matchMedia("(prefers-color-scheme: dark)");
function applyTheme() {
  const dark = TH.mode === "dark" || (TH.mode === "system" && darkMq.matches);
  document.documentElement.dataset.accent = TH.accent;
  document.documentElement.dataset.mode = dark ? "dark" : "light";
  localStorage.setItem("hage_theme", JSON.stringify(TH));
  const mb = $("#modeBtn"); if (mb) mb.querySelector("span").textContent = dark ? "Light mode" : "Dark mode";
  $$("#tpAccents .tp-acc").forEach((b) => b.classList.toggle("on", b.dataset.k === TH.accent));
  $$(".tp-mode button").forEach((b) => b.classList.toggle("active", b.dataset.mode === TH.mode));
  if (typeof S !== "undefined" && S.page === "overview" && typeof drawTrend === "function") { try { drawTrend(); } catch (e) {} }
}
darkMq.addEventListener?.("change", applyTheme);
$("#tpAccents").innerHTML = ACCENTS.map((a) => `<button class="tp-acc" data-k="${a.k}"><i style="background:${a.c}"></i><span><b>${a.name}</b><small>${a.sub}</small></span><em>✓</em></button>`).join("");
$$("#tpAccents .tp-acc").forEach((b) => (b.onclick = () => { TH.accent = b.dataset.k; applyTheme(); }));
$$(".tp-mode button").forEach((b) => (b.onclick = () => { TH.mode = b.dataset.mode; applyTheme(); }));
$("#themeBtn").onclick = (e) => { e.stopPropagation(); $("#themePop").classList.toggle("hidden"); };
document.addEventListener("click", (e) => { if (!e.target.closest("#themePop, #themeBtn")) $("#themePop").classList.add("hidden"); });
$("#modeBtn").onclick = () => {
  const dark = document.documentElement.dataset.mode === "dark"; TH.mode = dark ? "light" : "dark"; applyTheme();
};
applyTheme();

// ======================= Signed-in user: menu, permissions =======================
S.perms = new Set();
let can = (p) => S.perms.has(p);
const PAGE_PERM = { overview: "dashboard.view", reports: "reports.view", businesses: "businesses.view", business: "businesses.view",
  payments: "payments.view", referrals: "referrals.view", config: "config.rate", activity: "activity.view", users: "users.view" };
const ACTION_PERM = { addBiz: "businesses.add", addPayment: "payments.add", addPlan: "plans.add", refSettings: "referrals.settings", addUser: "users.add" };

async function loadMe() {
  const me = await api("/api/admin/me");
  S.me = me; S.perms = new Set(me.perms || []);
  S.user = `${me.name} · ${me.roleLabel || me.role}`; localStorage.setItem("hage_admin_user", S.user);
  $("#helloName").textContent = `Hello, ${me.name.split(" ")[0]} 👋`; $("#helloRole").textContent = me.roleLabel || me.role;
  $("#whoName").textContent = me.name; $("#who").textContent = me.roleLabel || me.role;
  $$(".avatar.sm, .side-foot .avatar").forEach((a) => (a.textContent = initials(me.name)));
  $$(".sidebar nav button[data-page]").forEach((b) => b.classList.toggle("hidden", !!PAGE_PERM[b.dataset.page] && !can(PAGE_PERM[b.dataset.page])));
  $$("[data-perm]").forEach((x) => { if (!x.dataset.page) x.classList.toggle("hidden", !can(x.dataset.perm)); });
  // Hide a section label when every item under it is hidden.
  $$(".sidebar .nav-label").forEach((l) => { const n = l.nextElementSibling; if (n?.tagName === "NAV") l.classList.toggle("hidden", ![...n.children].some((c) => !c.classList.contains("hidden"))); });
  Object.entries(ACTION_PERM).forEach(([id, p]) => $("#" + id)?.classList.toggle("perm-off", !can(p)));
  document.body.classList.toggle("ro-businesses", !can("businesses.edit"));
  document.body.classList.toggle("ro-payments", !can("payments.add"));
  return me;
}
const firstAllowedPage = () => ["overview", "businesses", "payments", "reports", "referrals", "activity", "config", "users"].find((p) => can(PAGE_PERM[p])) || "overview";

// Wrap show(): never open a page this user may not see.
const _show = show;
show = function (page) { if (S.perms.size && PAGE_PERM[page] && !can(PAGE_PERM[page])) page = firstAllowedPage(); _show(page); };
$$(".sidebar nav button").forEach((b) => (b.onclick = () => show(b.dataset.page)));

// Start: read permissions first, then open the first page this user may see.
const _start = start;
start = async function () {
  await loadMe().catch(() => {});
  $("#login").classList.add("hidden"); $("#app").classList.remove("hidden");
  await ensurePlans().catch(() => {});
  show(can("dashboard.view") ? "overview" : firstAllowedPage());
  clearInterval(S.timer); S.timer = setInterval(() => { if ($("#modal").classList.contains("hidden") && S.page !== "users") load(); }, 20_000);
};

$("#umLogout").onclick = () => $("#logout").click();
$("#umSecurity").onclick = () => $("#security").click();
$("#umPassword").onclick = () => modal("Change my password", [
  { name: "current", label: "Current password", type: "password", required: true },
  { name: "new", label: "New password (8+ characters, letters and numbers)", type: "password", required: true },
  { name: "again", label: "New password again", type: "password", required: true },
], async (d) => {
  if (d.new !== d.again) throw new Error("The two new passwords are not the same");
  await post("/api/admin/password", { current: d.current, new: d.new }); closeModal(); toastOk("Password changed");
}, "Change password");
function toastOk(msg) {
  let t = $("#toast"); if (!t) { t = document.createElement("div"); t.id = "toast"; document.body.appendChild(t); }
  t.textContent = msg; t.className = "show"; clearTimeout(t._h); t._h = setTimeout(() => (t.className = ""), 2600);
}

// ======================= Users & Roles page =======================
TITLES.users = "Users & Roles";
const _load = load;
load = async function () { if (S.page === "users") { try { await loadUsers(); } catch (e) { console.error(e); } return; } return _load(); };
S.utab = "users";
$$("[data-utab]").forEach((b) => (b.onclick = () => { S.utab = b.dataset.utab; S.permUser = null; loadUsers(); }));

const ago = (iso) => {
  if (!iso) return "Never";
  const m = Math.round((Date.now() - Date.parse(iso)) / 60000);
  return m < 1 ? "Just now" : m < 60 ? `${m} min ago` : m < 1440 ? `${Math.round(m / 60)} h ago` : m < 43200 ? `${Math.round(m / 1440)} days ago` : day(iso);
};
const ROLE_TONE = { owner: "#7C3AED", admin: "#2563EB", finance: "#0E9F94", staff: "#D97706", viewer: "#64748B" };
const roleChip = (name, label) => `<span class="role-chip" style="--rc:${ROLE_TONE[name] || "#475569"}">${esc(label || name)}</span>`;

async function loadUsers() {
  $$("[data-utab]").forEach((b) => b.classList.toggle("active", b.dataset.utab === S.utab));
  const [users, rd] = await Promise.all([api("/api/admin/users"), api("/api/admin/roles")]);
  S.users = users; S.roles = rd.roles; S.permDefs = rd.perms;
  const showPerm = !!S.permUser;
  $("#usersPane").classList.toggle("hidden", S.utab !== "users" || showPerm);
  $("#rolesPane").classList.toggle("hidden", S.utab !== "roles" || showPerm);
  $("#permPane").classList.toggle("hidden", !showPerm);
  $(".users-tabs").classList.toggle("hidden", showPerm);
  if (showPerm) return renderUserPerms(users.find((u) => u.id === S.permUser));
  if (S.utab === "roles") return renderRoles();
  const roleLabel = (n) => S.roles.find((r) => r.name === n)?.label || n;
  const act = users.filter((u) => u.active).length;
  $("#uKpis").innerHTML = [
    ["Users", users.length, "users"], ["Active", act, "ok"], ["Switched off", users.length - act, "x"],
    ["Two-step on", users.filter((u) => u.twoStep).length, "clock"], ["Roles", S.roles.length, "box"],
  ].map(([l, v, i]) => `<div class="ukpi"><svg viewBox="0 0 24 24">${ICONS[i]}</svg><div><b>${v}</b><small>${l}</small></div></div>`).join("");
  $("#usersTable").innerHTML = `<tr><th>User</th><th>Role</th><th>Status</th><th>Permissions</th><th>Two-step</th><th>Last sign-in</th><th>Created</th><th class="ta-r">Actions</th></tr>` +
    users.map((u) => {
      const ov = Object.keys(u.overrides || {}).length;
      const me = u.username === S.me?.username;
      return `<tr data-id="${u.id}"><td><div class="ucell"><div class="avatar">${esc(initials(u.fullName || u.username))}</div><div><b>${esc(u.fullName || u.username)}</b>${me ? ' <span class="you">You</span>' : ""}<small>@${esc(u.username)}</small></div></div></td>
        <td>${roleChip(u.role, roleLabel(u.role))}</td>
        <td>${u.active ? '<span class="state st-active">active</span>' : '<span class="state st-suspended">off</span>'}</td>
        <td><span class="pcount">${u.effective.length}/${S.permDefs.length}</span>${ov ? ` <span class="muted small">· ${ov} individual</span>` : ""}</td>
        <td>${u.twoStep ? "On" : '<span class="muted">Off</span>'}</td><td>${ago(u.lastLogin)}</td><td>${day(u.createdAt)}</td>
        <td class="acts">${can("users.edit") ? iconBtn("edit", "Edit user", IC.edit) + iconBtn("perms", "Permissions", IC.shield) : ""}${can("users.password") ? iconBtn("pw", "Set password", IC.key) : ""}
          ${me ? "" : (can("users.edit") ? iconBtn("toggle", u.active ? "Switch off" : "Switch on", IC.power, u.active ? "warn" : "ok") : "") + (can("users.delete") ? iconBtn("del", "Delete user", IC.trash, "bad") : "")}</td></tr>`;
    }).join("");
  $$("#usersTable [data-act]").forEach((b) => (b.onclick = () => userAction(b.dataset.act, users.find((u) => u.id === b.closest("tr").dataset.id))));
}

const roleOptions = () => S.roles.filter((r) => r.name !== "owner" || S.me?.role === "owner").map((r) => ({ value: r.name, label: r.label }));
const saveUser = (u, patch) => api(`/api/admin/users/${u.id}`, { method: "PUT", body: JSON.stringify({ username: u.username, fullName: u.fullName, role: u.role, active: u.active, overrides: u.overrides, ...patch }) });

$("#addUser").onclick = () => modal("Add portal user", [
  { name: "fullName", label: "Full name", required: true, placeholder: "e.g. Abdi Hassan" },
  { name: "username", label: "Username (to sign in)", required: true, placeholder: "e.g. abdi" },
  { name: "role", label: "Role", options: roleOptions(), value: "staff" },
  { name: "password", label: "Password (8+ characters, letters and numbers)", type: "password", required: true },
  { html: `<p class="muted small">You can fine-tune this user's permissions after saving (Grant / Deny).</p>` },
], async (d) => { await post("/api/admin/users", { ...d, active: true }); closeModal(); toastOk("User added"); loadUsers(); }, "Add user");

async function userAction(a, u) {
  if (a === "edit") return modal(`Edit ${u.fullName || u.username}`, [
    { name: "fullName", label: "Full name", value: u.fullName },
    { name: "role", label: "Role", options: roleOptions().concat(roleOptions().some((o) => o.value === u.role) ? [] : [{ value: u.role, label: u.role }]), value: u.role },
  ], async (d) => { await saveUser(u, d); closeModal(); toastOk("Saved"); loadUsers(); });
  if (a === "pw") return modal(`New password for @${u.username}`, [
    { name: "password", label: "New password (8+ characters, letters and numbers)", type: "password", required: true },
  ], async (d) => { await post(`/api/admin/users/${u.id}/password`, d); closeModal(); toastOk("Password set — give it to the user privately"); });
  if (a === "perms") { S.permUser = u.id; return loadUsers(); }
  if (a === "toggle") {
    if (!(await ask({ title: u.active ? "Switch off this user?" : "Switch on this user?", message: u.active ? `@${u.username} will be signed out and cannot sign in until switched on again.` : `@${u.username} can sign in again.`, ok: u.active ? "Switch off" : "Switch on", danger: u.active }))) return;
    await saveUser(u, { active: !u.active }).catch((e) => alert(e.message)); return loadUsers();
  }
  if (a === "del") {
    if (!(await ask({ title: "Delete user?", message: `@${u.username} will lose access for good. Their past actions stay in the activity log.`, ok: "Delete", danger: true, typeToConfirm: u.username }))) return;
    await api(`/api/admin/users/${u.id}`, { method: "DELETE" }).catch((e) => alert(e.message)); return loadUsers();
  }
}

// Per-user permissions: Role (follow the role) / Grant / Deny — like the screenshot the owner asked for.
function renderUserPerms(u) {
  if (!u) { S.permUser = null; return loadUsers(); }
  const role = S.roles.find((r) => r.name === u.role) || { perms: [], label: u.role };
  const draft = { ...(u.overrides || {}) };
  const isOwner = u.role === "owner";
  const groups = [...new Set(S.permDefs.map((p) => p.group))];
  const draw = () => {
    const eff = (k) => (isOwner ? true : draft[k] === "grant" ? true : draft[k] === "deny" ? false : role.perms.includes(k));
    const n = S.permDefs.filter((p) => eff(p.key)).length;
    $("#permPane").innerHTML = `<div class="perm-head"><div><button class="link" id="permBack">← Users</button>
        <h2>Permissions — ${esc(u.fullName || u.username)}</h2>
        <p class="muted">“Role” uses what the user's role allows. “Grant” adds a permission for this user only; “Deny” removes it even if the role allows it.</p>
        <div class="perm-meta">Role: ${roleChip(u.role, role.label)} <span class="muted">${n} effective permissions · ${Object.keys(draft).length} individual overrides</span></div></div>
        <div class="row-actions"><button class="btn ghost" id="permReset">Reset</button><button class="btn" id="permSave" ${isOwner ? "disabled" : ""}>Save</button></div></div>
      ${isOwner ? '<div class="note">Owners always have every permission.</div>' : ""}
      ${groups.map((g) => `<div class="card perm-card"><div class="perm-g">${esc(g)}</div><div class="perm-grid">${S.permDefs.filter((p) => p.group === g).map((p) => {
        const v = draft[p.key] || "role";
        return `<div class="perm-row"><i class="dot ${eff(p.key) ? "on" : ""}"></i><div><b>${esc(p.label)}</b><small>Role: ${role.perms.includes(p.key) || isOwner ? "allowed" : "not allowed"}</small></div>
          <div class="rgd ${isOwner ? "dis" : ""}" data-k="${p.key}">${["role", "grant", "deny"].map((o) => `<button data-v="${o}" class="${v === o ? "on " + o : ""}">${o[0].toUpperCase() + o.slice(1)}</button>`).join("")}</div></div>`;
      }).join("")}</div></div>`).join("")}`;
    $("#permBack").onclick = () => { S.permUser = null; loadUsers(); };
    $("#permReset").onclick = () => { Object.keys(draft).forEach((k) => delete draft[k]); draw(); };
    $("#permSave").onclick = async () => { try { await saveUser(u, { overrides: draft }); toastOk("Permissions saved — they apply right away"); S.permUser = null; loadUsers(); } catch (e) { alert(e.message); } };
    if (!isOwner) $$("#permPane .rgd button").forEach((b) => (b.onclick = () => { const k = b.parentNode.dataset.k; if (b.dataset.v === "role") delete draft[k]; else draft[k] = b.dataset.v; draw(); }));
  };
  draw();
}

// Roles: role cards on the left, the chosen role's permissions as switch groups on the right.
const GROUP_ICON = { "Dashboard & reports": "box", Businesses: "biz", Payments: "money", Referrals: "users", Settings: "clock", Administration: "ok" };
function renderRoles() {
  const roles = S.roles.map((r) => ({ ...r, perms: [...r.perms] }));
  const total = S.permDefs.length; const ro = !can("roles.manage");
  $("#addRole").classList.toggle("hidden", ro);
  let sel = roles.find((r) => r.name === S.roleSel) ? S.roleSel : (roles.find((r) => r.name !== "owner") || roles[0]).name;
  let dirty = false;
  const groups = [...new Set(S.permDefs.map((p) => p.group))];
  const drawList = () => {
    $("#roleCards").innerHTML = roles.map((r) => {
      const pct = Math.round((r.name === "owner" ? total : r.perms.length) / total * 100);
      return `<button class="role-card ${r.name === sel ? "on" : ""}" data-r="${esc(r.name)}" style="--rc:${ROLE_TONE[r.name] || "#475569"}">
        <span class="rc-dot">${esc(initials(r.label.replace(/[^\p{L}\s]/gu, "")))}</span>
        <span class="rc-body"><b>${esc(r.label)}${r.name === "owner" ? ' <em class="lock">locked</em>' : r.builtIn ? "" : ' <em class="custom">custom</em>'}</b>
          <small>${r.users} user${r.users === 1 ? "" : "s"} · ${r.name === "owner" ? total : r.perms.length}/${total} permissions</small>
          <span class="rc-bar"><i style="width:${pct}%"></i></span></span></button>`;
    }).join("");
    $$("#roleCards [data-r]").forEach((b) => (b.onclick = () => { sel = b.dataset.r; S.roleSel = sel; drawList(); drawEdit(); }));
  };
  const drawEdit = () => {
    const r = roles.find((x) => x.name === sel); const locked = r.name === "owner";
    const has = (k) => locked || r.perms.includes(k); const fixed = locked || ro;
    const n = locked ? total : r.perms.length;
    $("#roleEdit").innerHTML = `<div class="re-head" style="--rc:${ROLE_TONE[r.name] || "#475569"}">
        <span class="rc-dot lg">${esc(initials(r.label.replace(/[^\p{L}\s]/gu, "")))}</span>
        <div class="re-title">${r.builtIn ? `<h2>${esc(r.label)}</h2>` : `<input class="re-name" value="${esc(r.label)}" aria-label="Role name"/>`}
          <small class="muted">${locked ? "Owners can do everything. This role cannot be changed." : `${r.users} user${r.users === 1 ? "" : "s"} have this role · changes apply to them right away after saving`}</small></div>
        <div class="re-ring" style="--p:${n / total * 100}"><b>${n}</b><small>of ${total}</small></div></div>
      <div class="re-groups">${groups.map((g) => {
        const ps = S.permDefs.filter((p) => p.group === g); const on = ps.filter((p) => has(p.key)).length;
        return `<div class="re-group"><div class="rg-h"><span class="rg-ico"><svg viewBox="0 0 24 24">${ICONS[GROUP_ICON[g]] || ICONS.box}</svg></span><b>${esc(g)}</b><span class="rg-n">${on}/${ps.length}</span>
            ${fixed ? "" : `<button type="button" class="link" data-all="${esc(g)}">${on === ps.length ? "None" : "All"}</button>`}</div>
          ${ps.map((p) => `<label class="rg-row ${fixed ? "dis" : ""}"><span>${esc(p.label)}</span><span class="switch"><input type="checkbox" data-k="${p.key}" ${has(p.key) ? "checked" : ""} ${fixed ? "disabled" : ""}/><i></i></span></label>`).join("")}</div>`;
      }).join("")}</div>
      <div class="set-foot"><span class="muted small">${dirty ? "Unsaved changes" : ""}</span>
        ${!r.builtIn ? `<button type="button" class="btn danger" id="delRole">Delete role</button>` : ""}
        <button type="button" class="btn ghost ${ro ? "hidden" : ""}" id="resetRoles">Reset</button><button type="button" class="btn ${ro ? "hidden" : ""}" id="saveRoles" ${dirty ? "" : "disabled"}>Save roles</button></div>`;
    const touch = () => { dirty = true; drawList(); drawEdit(); };
    $$("#roleEdit input[data-k]").forEach((c) => (c.onchange = () => { r.perms = c.checked ? [...r.perms, c.dataset.k] : r.perms.filter((x) => x !== c.dataset.k); touch(); }));
    $$("#roleEdit [data-all]").forEach((b) => (b.onclick = () => {
      const ks = S.permDefs.filter((p) => p.group === b.dataset.all).map((p) => p.key); const all = ks.every((k) => r.perms.includes(k));
      r.perms = all ? r.perms.filter((k) => !ks.includes(k)) : [...new Set([...r.perms, ...ks])]; touch();
    }));
    const nm = $("#roleEdit .re-name"); if (nm) nm.oninput = () => { r.label = nm.value; dirty = true; drawList(); $("#saveRoles").disabled = false; };
    $("#resetRoles").onclick = () => { S.roleSel = sel; renderRoles(); };
    $("#delRole")?.addEventListener("click", () => {
      if (r.users) return alert("Move this role's users to another role first.");
      roles.splice(roles.indexOf(r), 1); sel = roles.find((x) => x.name !== "owner").name; dirty = true; drawList(); drawEdit();
    });
    $("#saveRoles").onclick = async () => {
      try { const res = await post("/api/admin/roles", { roles: roles.filter((x) => x.name !== "owner") }); S.roles = res.roles; S.roleSel = sel; toastOk("Roles saved — they apply right away"); loadMe(); loadUsers(); }
      catch (e) { alert(e.message); }
    };
  };
  $("#addRole").onclick = () => modal("New role", [{ name: "label", label: "Role name", required: true, placeholder: "e.g. Support" },
    { name: "copy", label: "Start from", options: roles.filter((x) => x.name !== "owner").map((x) => ({ value: x.name, label: x.label })).concat([{ value: "", label: "Nothing (empty)" }]), value: "viewer" }], async (d) => {
    const name = d.label.trim().toLowerCase().replace(/[^a-z0-9_-]+/g, "-").slice(0, 16);
    if (!name) throw new Error("Enter a name");
    if (roles.some((x) => x.name === name)) throw new Error("There is already a role with that name");
    roles.push({ name, label: d.label.trim(), perms: [...(roles.find((x) => x.name === d.copy)?.perms || [])], builtIn: false, users: 0 });
    sel = name; dirty = true; closeModal(); drawList(); drawEdit();
  }, "Add role");
  drawList(); drawEdit();
}

// ======================= Landing page (shown when signed out) =======================
const openSignin = () => { $("#signin").classList.remove("hidden"); setTimeout(() => $("#username").focus(), 50); };
const closeSignin = () => $("#signin").classList.add("hidden");
$$("[data-signin]").forEach((b) => (b.onclick = openSignin));
if (location.hash === "#signin") openSignin();
$("#ldMode").onclick = () => { TH.mode = document.documentElement.dataset.mode === "dark" ? "light" : "dark"; applyTheme(); };

// ======================= Configuration tabs: General / Plans =======================
S.ctab = "general";
function cfgTabs() {
  if (!can(CFG_ANY)) S.ctab = "plans"; else if (!can(PLAN_ANY) && S.ctab === "plans") S.ctab = "general";
  $$("[data-ctab]").forEach((b) => { b.classList.toggle("active", b.dataset.ctab === S.ctab); b.classList.toggle("hidden", !can(b.dataset.ctab === "plans" ? PLAN_ANY : b.dataset.ctab === "ussd" ? "config.ussd" : CFG_ANY)); });
  $$("[data-cpane]").forEach((p) => p.classList.toggle("hidden", p.dataset.cpane !== S.ctab));
}
$$("[data-ctab]").forEach((b) => (b.onclick = () => { S.ctab = b.dataset.ctab; cfgTabs(); load(); }));
// The Configuration page is open to anyone who may change settings or plans.
PAGE_PERM.config = "config.rate|config.merchant|config.prices|plans.add|plans.edit";
const _can = can;
can = (p) => String(p).split("|").some((x) => _can(x));
const _loadCfg = loadConfig;
loadConfig = async function () {
  cfgTabs();
  if (S.ctab === "plans") { await loadPlans(); $("#ctPlans").textContent = (S.plans || []).length || ""; return; }
  if (S.ctab === "ussd") { await loadUssd(); return; }
  return _loadCfg();
};

const CFG_ANY = "config.rate|config.merchant|config.prices|config.ussd", PLAN_ANY = "plans.add|plans.edit";

// ---- USSD steps: set here for every business phone (phones download them and cannot edit them).
const USSD_TYPES = [["merchant", "Merchant"], ["number", "Normal number"]];
const USSD_KEYS = [["steps_SLSH", "Send Shilling (222)"], ["steps_USD", "Send Dollar (898)"], ["bsteps_SLSH", "Shilling balance"], ["bsteps_USD", "Dollar balance"]];
async function loadUssd() {
  const r = await api("/api/admin/ussd-steps"); S.ussd = r.steps || {};
  $("#ussdWhen").textContent = r.updated_at ? "Every business phone downloads these at its next sync · updated " + when(r.updated_at) : "Every business phone downloads these at its next sync";
  renderUssd();
}
function renderUssd() {
  const edit = can("config.ussd");
  $("#ussdGrid").innerHTML = USSD_TYPES.map(([t, tl]) => `<div class="card ussd-card"><div class="card-h"><h3>${tl}</h3></div><div class="card-b">` +
    USSD_KEYS.map(([k, kl]) => {
      const list = ((S.ussd[t] || {})[k] || []);
      return `<div class="ussd-block"><div class="ussd-title">${kl}</div>` +
        list.map((v, i) => `<div class="ussd-row"><span class="ussd-n">${i + 1}</span><input data-t="${t}" data-k="${k}" data-i="${i}" value="${esc(v)}" placeholder="${i === 0 ? "*code#" : "answer"}" ${edit ? "" : "disabled"}/>${edit ? `<button class="icon-btn ussd-del" title="Remove step" data-t="${t}" data-k="${k}" data-i="${i}">&times;</button>` : ""}</div>`).join("") +
        (list.length ? "" : `<div class="muted small ussd-none">Not used</div>`) +
        (edit ? `<button class="link ussd-add" data-t="${t}" data-k="${k}">+ Add step</button>` : "") + `</div>`;
    }).join("") + `</div></div>`).join("");
  const cell = (e) => (((S.ussd[e.dataset.t] ||= {})[e.dataset.k] ||= []));
  $$("#ussdGrid input").forEach((e) => (e.oninput = () => { cell(e)[+e.dataset.i] = e.value; }));
  $$("#ussdGrid .ussd-add").forEach((b) => (b.onclick = () => { cell(b).push(""); renderUssd(); }));
  $$("#ussdGrid .ussd-del").forEach((b) => (b.onclick = async () => {
    if (!(await ask({ title: "Remove this step?", message: esc(cell(b)[+b.dataset.i] || "Empty step") + " — save to apply it on every phone.", ok: "Remove", danger: true }))) return;
    cell(b).splice(+b.dataset.i, 1); renderUssd();
  }));
  $("#ussdSave").classList.toggle("hidden", !edit);
}
$("#ussdSave").onclick = async () => {
  if (!(await ask({ title: "Save USSD steps?", message: "Every business phone will use these steps after its next sync.", ok: "Save" }))) return;
  try { const r = await api("/api/admin/ussd-steps", { method: "PUT", body: JSON.stringify({ steps: S.ussd }) }); S.ussd = r.steps; renderUssd(); notify("Saved", "Phones pick up the new steps at their next sync."); }
  catch (e) { notify("Not saved", e.message || String(e)); }
};
PAGE_PERM.config = CFG_ANY + "|" + PLAN_ANY;
// Hide any single action the user is not allowed to do (each action has its own Allow/Deny).
function gateActions() {
  const g = (sel, p) => $$(sel).forEach((e) => e.classList.toggle("perm-off", !can(p)));
  g("#bEdit", "businesses.edit"); g("#bReset", "businesses.reset_password"); g("#bDelete", "businesses.delete");
  g("[data-revoke]", "businesses.devices"); g("[data-assign]", "payments.assign"); g("[data-delpay]", "payments.delete");
  g("[data-plan]", "plans.edit"); g("#bToggle, #bApprove", "businesses.suspend"); g("#bPay", "payments.add"); g("#bPortal", "businesses.edit");
  g("#repCsvBiz, #repCsvSeries, #repCsvBundles, #repPrint, .sb-csv", "reports.export");
  [["#cfgRate", "config.rate"], ["#cfgMerchant", "config.merchant"], ["#cfgPrices", "config.prices"]].forEach(([f, p]) => {
    const form = $(f); if (!form) return; const off = !can(p);
    [...form.elements].forEach((e) => (e.disabled = off)); form.classList.toggle("ro-form", off);
  });
}
new MutationObserver(() => gateActions()).observe(document.querySelector("main"), { childList: true, subtree: true });

// Safety net: the Owner always sees everything, even if the server is an older version with other permission names.
{ const _c = can; can = (p) => S.me?.role === "owner" || _c(p); }

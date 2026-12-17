// T-Transfer Business portal — a business manages its customers, bundles and its own team.
const $ = (s) => document.querySelector(s);
const $$ = (s) => document.querySelectorAll(s);
const esc = (s) => String(s ?? "").replace(/[&<>"']/g, (c) => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;" }[c]));
const when = (iso) => (iso ? new Date(iso).toLocaleString() : "—");
const day = (iso) => (iso ? new Date(iso).toLocaleDateString() : "—");
const money = (n) => "$" + Number(n || 0).toLocaleString(undefined, { minimumFractionDigits: 2, maximumFractionDigits: 2 });
const initials = (n) => String(n || "?").replace(/[^\p{L}\s]/gu, "").trim().split(/\s+/).slice(0, 2).map((w) => w[0] || "").join("").toUpperCase() || "?";
const ago = (iso) => { if (!iso) return "never"; const m = Math.round((Date.now() - Date.parse(iso)) / 60000);
  return m < 1 ? "just now" : m < 60 ? `${m} min ago` : m < 1440 ? `${Math.round(m / 60)} h ago` : `${Math.round(m / 1440)} days ago`; };
const B = { me: null, perms: new Set(), page: "dash", data: {} };
const can = (p) => String(p).split("|").some((x) => B.perms.has(x));

async function api(path, opts = {}) {
  const res = await fetch("/api/biz" + path, { ...opts, credentials: "same-origin", headers: { "Content-Type": "application/json" } });
  if (res.status === 401) { showLogin(); throw new Error("Signed out"); }
  const body = await res.json().catch(() => ({}));
  if (!res.ok) throw new Error(body.error || res.statusText);
  return body;
}
const post = (p, b, m = "POST") => api(p, { method: m, body: JSON.stringify(b || {}) });

// ---------------- theme (same choice as the admin portal on this browser) ----------------
const TH = Object.assign({ accent: "indigo", mode: "light" }, JSON.parse(localStorage.getItem("hage_theme") || "{}"));
function applyTheme() {
  const dark = TH.mode === "dark" || (TH.mode === "system" && matchMedia("(prefers-color-scheme: dark)").matches);
  document.documentElement.dataset.accent = TH.accent; document.documentElement.dataset.mode = dark ? "dark" : "light";
  localStorage.setItem("hage_theme", JSON.stringify(TH)); $("#bMode span").textContent = dark ? "Light mode" : "Dark mode";
}
$("#bMode").onclick = () => { TH.mode = document.documentElement.dataset.mode === "dark" ? "light" : "dark"; applyTheme(); };
applyTheme();

// ---------------- dialogs ----------------
function modal(title, fields, onOk, okLabel = "Save") {
  $("#modalTitle").textContent = title; $("#modalError").textContent = ""; $("#modalOk").textContent = okLabel;
  $("#modalOk").classList.toggle("hidden", !onOk);
  $("#modalBody").innerHTML = fields.map((f) => {
    if (f.html) return f.html;
    const wide = f.wide ? ' class="wide"' : "";
    if (f.options) return `<label${wide}>${esc(f.label)}<select name="${f.name}">${f.options.map((o) => `<option value="${esc(o.value)}" ${o.value === f.value ? "selected" : ""}>${esc(o.label)}</option>`).join("")}</select></label>`;
    return `<label${wide}>${esc(f.label)}<input name="${f.name}" type="${f.type || "text"}" value="${esc(f.value ?? "")}" ${f.required ? "required" : ""} ${f.readonly ? "readonly" : ""} placeholder="${esc(f.placeholder || "")}"/></label>`;
  }).join("");
  $("#modal").classList.remove("hidden");
  $("#modalForm").onsubmit = async (e) => { e.preventDefault();
    try { await onOk(Object.fromEntries(new FormData($("#modalForm")))); } catch (err) { $("#modalError").textContent = err.message; } };
}
const closeModal = () => $("#modal").classList.add("hidden");
$("#modalCancel").onclick = closeModal;
function toast(msg) { let t = $("#toast"); if (!t) { t = document.createElement("div"); t.id = "toast"; document.body.appendChild(t); }
  t.textContent = msg; t.className = "show"; clearTimeout(t._h); t._h = setTimeout(() => (t.className = ""), 2800); }
const confirmBox = (title, message, ok = "Confirm") => new Promise((res) => modal(title, [{ html: `<p class="wide">${esc(message)}</p>` }], async () => { closeModal(); res(true); }, ok)
  || ($("#modalCancel").onclick = () => { closeModal(); res(false); $("#modalCancel").onclick = closeModal; }));

// ---------------- sign in / out ----------------
function showLogin() { clearInterval(B.timer); $("#bApp").classList.add("hidden"); $("#bLogin").classList.remove("hidden"); }
$("#bLoginForm").onsubmit = async (e) => {
  e.preventDefault(); $("#bLoginError").textContent = "";
  const res = await fetch("/api/biz/login", { method: "POST", credentials: "same-origin", headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ username: $("#bUser").value, password: $("#bPass").value }) });
  const r = await res.json().catch(() => ({}));
  if (!res.ok) { $("#bLoginError").textContent = r.error || "Wrong username or password"; return; }
  $("#bPass").value = ""; start(r);
};
const signOut = async () => { await fetch("/api/biz/logout", { method: "POST", credentials: "same-origin" }).catch(() => {}); showLogin(); };
$("#bLogout").onclick = signOut; $("#bOut").onclick = signOut;
$("#bPw").onclick = () => modal("Change my password", [
  { name: "current", label: "Current password", type: "password", required: true, wide: true },
  { name: "new", label: "New password (8+ characters, letters and numbers)", type: "password", required: true },
  { name: "again", label: "New password again", type: "password", required: true },
], async (d) => { if (d.new !== d.again) throw new Error("The two new passwords are not the same");
  await post("/password", { current: d.current, new: d.new }); closeModal(); toast("Password changed"); }, "Change password");
document.addEventListener("click", (e) => $$("details.menu[open]").forEach((d) => { if (!d.contains(e.target) || e.target.closest(".menu-list")) d.removeAttribute("open"); }));

function start(me) {
  B.me = me; B.perms = new Set(me.perms);
  $("#bLogin").classList.add("hidden"); $("#bApp").classList.remove("hidden");
  $("#bizName").textContent = me.business; $("#bCrumbBiz").textContent = me.business; document.title = me.business + " · T-Transfer Business";
  $("#bWho").textContent = me.name; $("#bRole").textContent = me.roleLabel; $("#bHello").textContent = `Hello, ${me.name.split(" ")[0]} 👋`; $("#bHelloRole").textContent = me.roleLabel;
  $("#bAvatar").textContent = $("#bAvatar2").textContent = initials(me.name);
  $$("[data-perm]").forEach((x) => x.classList.toggle("hidden", !can(x.dataset.perm)));
  const first = [...$$(".sidebar nav button[data-page]")].find((b) => !b.classList.contains("hidden"));
  show(can("dashboard.view") ? "dash" : first?.dataset.page || "dash");
  clearInterval(B.timer); B.timer = setInterval(() => { if ($("#modal").classList.contains("hidden") && !B.dirty) load(); }, 15000);
}
// Signed out after 30 minutes with no mouse or keyboard use (the server also ends idle sessions).
{ let last = Date.now();
  ["mousemove", "keydown", "click", "scroll", "touchstart"].forEach((ev) => addEventListener(ev, () => { last = Date.now(); }, { passive: true }));
  setInterval(() => { if (Date.now() - last > 30 * 60_000 && !$("#bApp").classList.contains("hidden")) { signOut(); last = Date.now(); } }, 30_000); }
fetch("/api/biz/me", { credentials: "same-origin" }).then((r) => (r.ok ? r.json() : Promise.reject())).then(start).catch(showLogin);

// ---------------- navigation ----------------
const TITLES = { dash: "Dashboard", customers: "Customers", orders: "Orders", requests: "Phone requests", packages: "Packages", team: "Users & Roles" };
function show(p) { B.page = p; B.dirty = false;
  $$(".sidebar nav button").forEach((b) => b.classList.toggle("active", b.dataset.page === p));
  $("#bTitle").textContent = $("#bCrumb").textContent = TITLES[p]; $("#bHead").innerHTML = ""; $("#bPage").innerHTML = '<div class="card card-b muted">Loading…</div>'; load(); }
$$(".sidebar nav button").forEach((b) => (b.onclick = () => show(b.dataset.page)));
$("#bSearch").addEventListener("keydown", (e) => { if (e.key === "Enter" && can("customers.view")) { B.q = e.target.value; show("customers"); } });
async function load() {
  try { await ({ dash: loadDash, customers: loadCustomers, orders: loadOrders, requests: loadRequests, packages: loadPackages, team: loadTeam }[B.page])(); }
  catch (e) { console.error(e); }
  api("/requests").then((r) => { const n = r.filter((x) => x.status === "queued" || x.status === "sent").length;
    $("#reqBadge").textContent = n; $("#reqBadge").classList.toggle("hidden", !n); }).catch(() => {});
}
const head = (html) => ($("#bHead").innerHTML = html);
const ST = (s) => { const k = String(s).toLowerCase();
  const cls = /success|deliver|done|active/.test(k) ? "st-active" : /fail|cancel|invalid|suspend/.test(k) ? "st-suspended" : "st-expiring";
  return `<span class="state ${cls}">${esc(s)}</span>`; };

// Small table helper: search box + rows + CSV
function tableCard(id, title, sub, cols, rows, opts = {}) {
  return `<div class="card"><div class="card-h"><div><h3>${title}</h3><small class="muted">${sub}</small></div>
      <div class="row-actions"><div class="search in-card"><svg viewBox="0 0 24 24"><circle cx="11" cy="11" r="7"/><path d="M20 20l-4-4"/></svg><input data-q="${id}" placeholder="Search…" value="${esc(opts.q || "")}"/></div>
      ${opts.filters || ""}${opts.csv ? `<button class="btn ghost sm" data-csv="${id}">⬇ CSV</button>` : ""}</div></div>
    <div class="table-wrap"><table id="${id}"><tr>${cols.map((c) => `<th${c.r ? ' class="ta-r"' : ""}>${c.t}</th>`).join("")}</tr>
    ${rows.length ? rows.join("") : `<tr><td colspan="${cols.length}" class="empty">${opts.empty || "Nothing here yet"}</td></tr>`}</table></div></div>`;
}
function wireTable(id) {
  const t = $("#" + id), q = $(`[data-q="${id}"]`);
  const apply = () => { const v = (q.value || "").toLowerCase(); [...t.rows].slice(1).forEach((r) => r.classList.toggle("hidden", !!v && !r.innerText.toLowerCase().includes(v))); };
  q.oninput = apply; apply();
  const c = $(`[data-csv="${id}"]`); if (c) c.onclick = () => {
    const lines = [...t.rows].filter((r) => !r.classList.contains("hidden")).map((r) => [...r.cells].filter((x) => !x.classList.contains("acts")).map((x) => `"${x.innerText.replace(/"/g, '""').trim()}"`).join(","));
    const a = document.createElement("a"); a.href = URL.createObjectURL(new Blob([lines.join("\n")], { type: "text/csv" })); a.download = id + ".csv"; a.click();
  };
}
const ib = (act, title, svg, cls = "") => `<button class="ib ${cls}" data-act="${act}" title="${title}"><svg viewBox="0 0 24 24">${svg}</svg></button>`;
const IC = { edit: '<path d="M4 20h4L19 9l-4-4L4 16z"/><path d="M14 6l4 4"/>', send: '<path d="M4 12l16-8-6 16-3-7z"/>', key: '<circle cx="8" cy="15" r="4"/><path d="M11 12l9-9M17 6l3 3"/>',
  shield: '<path d="M12 3l8 3v6c0 5-3.5 8-8 9-4.5-1-8-4-8-9V6z"/><path d="M9 12l2 2 4-4"/>', power: '<path d="M12 3v9M6.3 7.5a8 8 0 1 0 11.4 0"/>', trash: '<path d="M4 7h16M10 11v6M14 11v6M6 7l1 13h10l1-13M9 7V4h6v3"/>', x: '<path d="M6 6l12 12M18 6L6 18"/>' };

// ---------------- dashboard ----------------
async function loadDash() {
  const s = await api("/summary");
  const online = s.phoneLastSeen && Date.now() - Date.parse(s.phoneLastSeen) < 120000;
  $("#phonePill").innerHTML = `<i class="${online ? "on" : ""}"></i>Phone ${online ? "online" : "last seen " + ago(s.phoneLastSeen)}`;
  const tile = (label, value, sub, color, icon) => `<div class="kpi"><div class="top"><div class="ico" style="background:${color}1a;color:${color}"><svg viewBox="0 0 24 24">${icon}</svg></div><div class="label">${label}</div></div><div class="value">${value}</div><div class="sub">${sub}</div></div>`;
  $("#bPage").innerHTML = `<section class="hero biz-hero"><div class="hero-text"><div class="hero-eyebrow">${esc(s.status)} · renews ${day(s.expiresAt)}</div><h2>${esc(s.business)}</h2>
      <p class="hero-sub">Phone ${online ? "online and sending bundles" : "offline — requests wait until it is back"}</p></div>
      <div class="hero-actions">${can("customers.add") ? '<button class="ld-btn white" id="qAdd">+ Register customer</button>' : ""}${can("bundles.send") ? '<button class="ld-btn ghost-w" id="qSend">Send a bundle</button>' : ""}</div></section>
    <div class="kpis">${tile("Customers", s.customers.toLocaleString(), "registered", "#4F46E5", '<circle cx="9" cy="8" r="3.5"/><path d="M2 20c0-4 3-6 7-6s7 2 7 6"/>')}
      ${tile("Orders today", s.ordersToday, `${s.successToday} delivered · ${s.failedToday} failed`, "#0E9F94", '<path d="M4 12l16-8-6 16-3-7z"/>')}
      ${tile("Sales today", money(s.salesToday), "delivered bundles", "#16A34A", '<rect x="3" y="6" width="18" height="13" rx="2"/><path d="M3 10h18"/>')}
      ${tile("Waiting for the phone", s.pendingCommands, "requests not done yet", "#EA580C", '<circle cx="12" cy="12" r="9"/><path d="M12 7v5l3 2"/>')}</div>
    <div class="card card-b how"><h3>How it works</h3><ol class="flow"><li><b>Register or edit</b> a customer here — the request goes to your business phone.</li>
      <li><b>The phone</b> saves it, and for "send a bundle" dials the USSD itself, usually within 20 seconds while it is online.</li>
      <li><b>Follow it</b> in <i>Phone requests</i>: waiting → picked up → done (or the reason it failed).</li></ol></div>`;
  $("#qAdd")?.addEventListener("click", () => customerForm()); $("#qSend")?.addEventListener("click", () => sendForm());
}

// ---------------- customers ----------------
async function loadCustomers() {
  const list = await api("/customers"); B.data.customers = list;
  head(can("customers.add") ? '<button class="btn" id="addCust">+ Register customer</button>' : "");
  $("#addCust")?.addEventListener("click", () => customerForm());
  const rows = list.map((c) => `<tr data-p="${esc(c.phone)}"><td><div class="ucell"><div class="avatar">${esc(initials(c.name || c.phone))}</div><div><b>${esc(c.name || "—")}</b><small>${esc(c.phone)}</small></div></div></td>
    <td>${esc(c.recharge)}</td><td>${esc(c.category) || '<span class="muted">—</span>'}</td><td>${ST(c.status || "active")}</td><td>${c.orders}</td><td>${c.lastOrder ? ago(c.lastOrder) : '<span class="muted">never</span>'}</td><td>${day(c.createdAt)}</td>
    <td class="acts">${can("bundles.send") ? ib("send", "Send a bundle", IC.send, "ok") : ""}${can("customers.edit") ? ib("edit", "Edit customer", IC.edit) : ""}</td></tr>`);
  $("#bPage").innerHTML = tableCard("custTable", "Customers", `${list.length} registered · copied from your phone`, [{ t: "Customer" }, { t: "Recharge number" }, { t: "Category" }, { t: "Status" }, { t: "Orders" }, { t: "Last order" }, { t: "Registered" }, { t: "Actions", r: 1 }], rows,
    { q: B.q, csv: can("customers.export"), empty: "No customers yet" });
  B.q = ""; wireTable("custTable");
  $$("#custTable [data-act]").forEach((b) => (b.onclick = () => { const c = list.find((x) => x.phone === b.closest("tr").dataset.p);
    b.dataset.act === "send" ? sendForm(c) : customerForm(c); }));
}
async function customerForm(c) {
  const pk = can("packages.view|bundles.send") ? await api("/packages").catch(() => []) : [];
  const cats = [...new Set(pk.map((p) => p.service.split(/\s+/)[0]))];
  modal(c ? "Edit customer" : "Register a customer", [
    { name: "phone", label: "Phone number", required: true, value: c?.phone, readonly: !!c, placeholder: "63xxxxxxx" },
    { name: "name", label: "Name", value: c?.name, placeholder: "Customer name" },
    { name: "recharge", label: "Recharge number (where bundles go)", value: c?.recharge, placeholder: "Same as phone if blank" },
    { name: "category", label: "Preferred category", value: c?.category?.split(",")[0] || "", options: [{ value: "", label: "— none —" }].concat(cats.map((x) => ({ value: x, label: x }))) },
    { name: "notes", label: "Notes", value: c?.notes, wide: true },
    { html: '<p class="muted small wide">Saved on your business phone on its next sync (about 20 seconds while it is online).</p>' },
  ], async (d) => {
    await (c ? post("/customers/" + encodeURIComponent(c.phone), d, "PUT") : post("/customers", d));
    closeModal(); toast(c ? "Change sent to the phone" : "Customer sent to the phone"); load();
  }, c ? "Save" : "Register");
}
async function sendForm(c) {
  const pk = await api("/packages");
  if (!pk.length) return modal("No packages", [{ html: '<p class="wide">Your phone has no active packages yet. Add them in the app first.</p>' }], null);
  modal("Send a bundle", [
    { name: "phone", label: "Customer phone", required: true, value: c?.phone, placeholder: "63xxxxxxx" },
    { name: "recharge", label: "Recharge number", value: c?.recharge, placeholder: "Same as phone if blank" },
    { name: "packageId", label: "Package", wide: true, options: pk.map((p) => ({ value: p.id, label: `${p.service} · ${p.amount.toLocaleString()}${p.amount >= 100 ? " SLSH" : " $"}` })) },
    { name: "note", label: "Note (optional)", wide: true },
    { html: '<div class="callout wide">The phone dials the USSD for this bundle itself. Follow it in <b>Phone requests</b>.</div>' },
  ], async (d) => { await post("/bundles/send", d); closeModal(); toast("Request sent to the phone"); load(); }, "Send bundle");
}

// ---------------- orders / requests / packages ----------------
async function loadOrders() {
  const list = await api("/orders");
  const sts = [...new Set(list.map((o) => o.status))];
  $("#bPage").innerHTML = tableCard("ordTable", "Orders", "Latest 500 orders from your phone", [{ t: "Time" }, { t: "Customer" }, { t: "Recharge" }, { t: "Bundle" }, { t: "Amount" }, { t: "Status" }, { t: "Reason" }],
    list.map((o) => `<tr data-st="${esc(o.status)}"><td>${when(o.createdAt)}</td><td><b>${esc(o.sender)}</b></td><td>${esc(o.recharge)}</td><td>${esc(o.service)}</td><td>${o.price.toLocaleString()}</td><td>${ST(o.status)}</td><td class="muted">${esc(o.failure) || "—"}</td></tr>`),
    { csv: can("customers.export"), filters: `<select id="ordSt"><option value="">All statuses</option>${sts.map((s) => `<option>${esc(s)}</option>`).join("")}</select>` });
  wireTable("ordTable");
  $("#ordSt").onchange = (e) => $$("#ordTable tr[data-st]").forEach((r) => r.classList.toggle("hidden", !!e.target.value && r.dataset.st !== e.target.value));
}
async function loadRequests() {
  const list = await api("/requests");
  const label = { queued: "waiting", sent: "picked up", done: "done", failed: "failed", cancelled: "cancelled" };
  const what = (r) => r.type === "bundle.send" ? `Send <b>${esc(r.payload.service)}</b> to ${esc(r.payload.recharge)}` : `Save customer <b>${esc(r.payload.name || r.payload.phone)}</b> (${esc(r.payload.phone)})`;
  $("#bPage").innerHTML = tableCard("reqTable", "Phone requests", "What you asked the business phone to do, and what happened", [{ t: "Asked" }, { t: "Request" }, { t: "By" }, { t: "Status" }, { t: "Result" }, { t: "Updated" }, { t: "Actions", r: 1 }],
    list.map((r) => `<tr data-id="${r.id}"><td>${when(r.createdAt)}</td><td>${what(r)}</td><td>${esc(r.createdBy)}</td><td>${ST(label[r.status] || r.status)}</td><td class="muted">${esc(r.result) || "—"}</td><td>${ago(r.updatedAt)}</td>
      <td class="acts">${r.status === "queued" && can("requests.cancel") ? ib("cancel", "Cancel request", IC.x, "bad") : ""}</td></tr>`), { empty: "No requests yet" });
  wireTable("reqTable");
  $$("#reqTable [data-act=cancel]").forEach((b) => (b.onclick = async () => { try { await post(`/requests/${b.closest("tr").dataset.id}/cancel`); toast("Cancelled"); load(); } catch (e) { alert(e.message); } }));
}
async function loadPackages() {
  const list = await api("/packages");
  $("#bPage").innerHTML = tableCard("pkgTable", "Packages", "Active bundles on your phone", [{ t: "Bundle" }, { t: "Provider" }, { t: "Price" }, { t: "Data cost" }],
    list.map((p) => `<tr><td><b>${esc(p.service)}</b></td><td>${esc(p.provider)}</td><td>${p.amount.toLocaleString()}${p.amount >= 100 ? " SLSH" : " $"}</td><td>${p.dataCost}</td></tr>`), { empty: "No packages yet" });
  wireTable("pkgTable");
}

// ---------------- team: users, roles, per-user Allow / Deny ----------------
const TONE = { owner: "#7C3AED", manager: "#2563EB", cashier: "#0E9F94", viewer: "#64748B" };
const chip = (n, l) => `<span class="role-chip" style="--rc:${TONE[n] || "#475569"}">${esc(l || n)}</span>`;
async function loadTeam() {
  if (B.dirty) return;
  const [users, rd] = await Promise.all([api("/users"), api("/roles")]); B.users = users; B.roles = rd.roles; B.permDefs = rd.perms;
  B.tab = B.tab || "users";
  head(can("users.add") && B.tab === "users" ? '<button class="btn" id="addUser">+ Add user</button>' : "");
  $("#bPage").innerHTML = `<div class="tabbar"><button data-t="users" class="${B.tab === "users" ? "active" : ""}">Users</button><button data-t="roles" class="${B.tab === "roles" ? "active" : ""}">Roles &amp; permissions</button></div><div id="teamBody"></div>`;
  $$("[data-t]").forEach((b) => (b.onclick = () => { B.tab = b.dataset.t; B.dirty = false; loadTeam(); }));
  $("#addUser")?.addEventListener("click", addUser);
  B.tab === "users" ? drawUsers() : drawRoles();
}
const roleLabel = (n) => B.roles.find((r) => r.name === n)?.label || n;
function drawUsers() {
  const rows = B.users.map((u) => { const me = u.username === B.me.username;
    return `<tr data-id="${u.id}"><td><div class="ucell"><div class="avatar">${esc(initials(u.fullName || u.username))}</div><div><b>${esc(u.fullName || u.username)}</b>${me ? ' <span class="you">You</span>' : ""}<small>@${esc(u.username)}</small></div></div></td>
      <td>${chip(u.role, roleLabel(u.role))}</td><td>${u.active ? ST("active") : ST("blocked")}</td><td><b>${u.effective.length}</b>/${B.permDefs.length}${Object.keys(u.overrides).length ? ` <span class="muted small">· ${Object.keys(u.overrides).length} individual</span>` : ""}</td>
      <td>${u.owner ? '<span class="muted">phone app login</span>' : ago(u.lastLogin)}</td>
      <td class="acts">${u.owner ? "" : (can("users.edit") ? ib("edit", "Edit user", IC.edit) + ib("perms", "Permissions", IC.shield) : "") + (can("users.password") ? ib("pw", "Set password", IC.key) : "")
        + (me ? "" : (can("users.edit") ? ib("toggle", u.active ? "Block user" : "Unblock user", IC.power, u.active ? "bad" : "ok") : ""))}</td></tr>`; });
  $("#teamBody").innerHTML = tableCard("userTable", "Team users", "People who can sign in to this business portal", [{ t: "User" }, { t: "Role" }, { t: "Status" }, { t: "Permissions" }, { t: "Last sign-in" }, { t: "Actions", r: 1 }], rows);
  wireTable("userTable");
  $$("#userTable [data-act]").forEach((b) => (b.onclick = () => userAct(b.dataset.act, B.users.find((u) => u.id === b.closest("tr").dataset.id))));
}
const roleOpts = () => B.roles.filter((r) => r.name !== "owner").map((r) => ({ value: r.name, label: r.label }));
const saveUser = (u, patch) => post("/users/" + u.id, { username: u.username, fullName: u.fullName, role: u.role, active: u.active, overrides: u.overrides, ...patch }, "PUT");
function addUser() {
  modal("Add a team user", [
    { name: "fullName", label: "Full name", required: true }, { name: "username", label: "Username (to sign in)", required: true },
    { name: "role", label: "Role", options: roleOpts(), value: "cashier" }, { name: "password", label: "Password (8+ characters, letters and numbers)", type: "password", required: true },
  ], async (d) => { await post("/users", { ...d, active: true }); closeModal(); toast("User added — give them the username and password"); loadTeam(); }, "Add user");
}
async function userAct(a, u) {
  if (a === "edit") return modal("Edit " + (u.fullName || u.username), [{ name: "fullName", label: "Full name", value: u.fullName }, { name: "role", label: "Role", options: roleOpts(), value: u.role }],
    async (d) => { await saveUser(u, d); closeModal(); toast("Saved"); loadTeam(); });
  if (a === "pw") return modal("New password for @" + u.username, [{ name: "password", label: "New password", type: "password", required: true, wide: true }],
    async (d) => { await post(`/users/${u.id}/password`, d); closeModal(); toast("Password set"); });
  if (a === "toggle") {
    if (u.active && !confirm(`Block @${u.username}? They are signed out at once and cannot sign in until you unblock them. Their history is kept.`)) return;
    await saveUser(u, { active: !u.active }).then(() => toast(u.active ? "User blocked" : "User unblocked")).catch((e) => alert(e.message)); return loadTeam(); }
  if (a === "perms") return userPerms(u);
}
function userPerms(u) {
  B.dirty = true; head("");
  const role = B.roles.find((r) => r.name === u.role) || { perms: [], label: u.role };
  const draft = { ...u.overrides }; const groups = [...new Set(B.permDefs.map((p) => p.group))];
  const draw = () => {
    const eff = (k) => draft[k] === "grant" || (draft[k] !== "deny" && role.perms.includes(k));
    $("#teamBody").innerHTML = `<div class="perm-head"><div><button class="link" id="pBack">← Users</button><h2>Permissions — ${esc(u.fullName || u.username)}</h2>
        <p class="muted">“Role” follows the ${esc(role.label)} role. “Allow” gives this person the action anyway; “Deny” blocks it even if the role allows it.</p>
        <div class="perm-meta">${chip(u.role, role.label)} <span class="muted">${B.permDefs.filter((p) => eff(p.key)).length} allowed · ${Object.keys(draft).length} individual</span></div></div>
        <div class="row-actions"><button class="btn ghost" id="pReset">Reset</button><button class="btn" id="pSave">Save</button></div></div>
      ${groups.map((g) => `<div class="card perm-card"><div class="perm-g">${esc(g)}</div><div class="perm-grid">${B.permDefs.filter((p) => p.group === g).map((p) => {
        const v = draft[p.key] || "role";
        return `<div class="perm-row"><i class="dot ${eff(p.key) ? "on" : ""}"></i><div><b>${esc(p.label)}</b><small>Role: ${role.perms.includes(p.key) ? "allowed" : "not allowed"}</small></div>
          <div class="rgd" data-k="${p.key}">${[["role", "Role"], ["grant", "Allow"], ["deny", "Deny"]].map(([o, l]) => `<button type="button" data-v="${o}" class="${v === o ? "on " + o : ""}">${l}</button>`).join("")}</div></div>`; }).join("")}</div></div>`).join("")}`;
    $("#pBack").onclick = () => { B.dirty = false; loadTeam(); };
    $("#pReset").onclick = () => { Object.keys(draft).forEach((k) => delete draft[k]); draw(); };
    $("#pSave").onclick = async () => { try { await saveUser(u, { overrides: draft }); toast("Permissions saved"); B.dirty = false; loadTeam(); } catch (e) { alert(e.message); } };
    $$("#teamBody .rgd button").forEach((b) => (b.onclick = () => { const k = b.parentNode.dataset.k; b.dataset.v === "role" ? delete draft[k] : (draft[k] = b.dataset.v); draw(); }));
  };
  draw();
}
function drawRoles() {
  const roles = B.roles.map((r) => ({ ...r, perms: [...r.perms] })); const total = B.permDefs.length; const ro = !can("roles.manage");
  let sel = roles.find((r) => r.name === B.roleSel)?.name || "cashier";
  const groups = [...new Set(B.permDefs.map((p) => p.group))];
  $("#teamBody").innerHTML = `<div class="roles-layout"><aside class="card role-list"><div class="card-h"><div><h3>Roles</h3><small class="muted">Pick a role to see or change what it may do</small></div>${ro ? "" : '<button class="btn ghost small" id="newRole">+ New role</button>'}</div><div id="roleCards"></div></aside><div class="card role-edit" id="roleEdit"></div></div>`;
  const list = () => { $("#roleCards").innerHTML = roles.map((r) => { const n = r.name === "owner" ? total : r.perms.length;
      return `<button class="role-card ${r.name === sel ? "on" : ""}" data-r="${esc(r.name)}" style="--rc:${TONE[r.name] || "#475569"}"><span class="rc-dot">${esc(initials(r.label))}</span>
        <span class="rc-body"><b>${esc(r.label)}${r.name === "owner" ? ' <em class="lock">locked</em>' : r.builtIn ? "" : ' <em class="custom">custom</em>'}</b><small>${r.users} user${r.users === 1 ? "" : "s"} · ${n}/${total} permissions</small><span class="rc-bar"><i style="width:${n / total * 100}%"></i></span></span></button>`; }).join("");
    $$("#roleCards [data-r]").forEach((b) => (b.onclick = () => { sel = B.roleSel = b.dataset.r; list(); edit(); })); };
  const edit = () => {
    const r = roles.find((x) => x.name === sel); const fixed = r.name === "owner" || ro; const has = (k) => r.name === "owner" || r.perms.includes(k);
    const n = r.name === "owner" ? total : r.perms.length;
    $("#roleEdit").innerHTML = `<div class="re-head" style="--rc:${TONE[r.name] || "#475569"}"><span class="rc-dot lg">${esc(initials(r.label))}</span><div class="re-title"><h2>${esc(r.label)}</h2>
        <small class="muted">${r.name === "owner" ? "The owner can do everything." : `${r.users} user${r.users === 1 ? "" : "s"} have this role`}</small></div><div class="re-ring" style="--p:${n / total * 100}"><b>${n}</b><small>of ${total}</small></div></div>
      <div class="re-groups">${groups.map((g) => { const ps = B.permDefs.filter((p) => p.group === g);
        return `<div class="re-group"><div class="rg-h"><b>${esc(g)}</b><span class="rg-n">${ps.filter((p) => has(p.key)).length}/${ps.length}</span></div>
          ${ps.map((p) => `<label class="rg-row ${fixed ? "dis" : ""}"><span>${esc(p.label)}</span><span class="switch"><input type="checkbox" data-k="${p.key}" ${has(p.key) ? "checked" : ""} ${fixed ? "disabled" : ""}/><i></i></span></label>`).join("")}</div>`; }).join("")}</div>
      ${ro ? "" : `<div class="set-foot"><span class="muted small">${B.dirty ? "Unsaved changes" : ""}</span>${r.builtIn ? "" : '<button class="btn danger" id="delRole">Delete role</button>'}<button class="btn" id="saveRoles" ${B.dirty ? "" : "disabled"}>Save roles</button></div>`}`;
    $$("#roleEdit input[data-k]").forEach((c) => (c.onchange = () => { r.perms = c.checked ? [...r.perms, c.dataset.k] : r.perms.filter((x) => x !== c.dataset.k); B.dirty = true; list(); edit(); }));
    $("#delRole")?.addEventListener("click", () => { if (r.users) return alert("Move this role's users to another role first."); roles.splice(roles.indexOf(r), 1); sel = "cashier"; B.dirty = true; list(); edit(); });
    $("#saveRoles")?.addEventListener("click", async () => { try { await post("/roles", { roles: roles.filter((x) => x.name !== "owner") }); B.dirty = false; toast("Roles saved"); loadTeam(); } catch (e) { alert(e.message); } });
  };
  $("#newRole")?.addEventListener("click", () => modal("New role", [{ name: "label", label: "Role name", required: true, placeholder: "e.g. Night shift", wide: true }], async (d) => {
    const name = d.label.trim().toLowerCase().replace(/[^a-z0-9_-]+/g, "-").slice(0, 16);
    if (!name || roles.some((x) => x.name === name)) throw new Error("Choose another name");
    roles.push({ name, label: d.label.trim(), perms: ["dashboard.view", "customers.view"], builtIn: false, users: 0 }); sel = name; B.dirty = true; closeModal(); list(); edit();
  }, "Add role"));
  list(); edit();
}

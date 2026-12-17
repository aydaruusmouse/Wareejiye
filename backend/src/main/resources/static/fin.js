// ===== Company expenses + Accounting (double-entry books) =====
// Loaded after app.js and uses its helpers: $, $$, esc, api, post, money, day, when, modal, closeModal, toastOk, can, S, show, load.
(() => {
  const F = { acctTab: "overview", expTab: "expenses", expStatus: "pending", ledgerAcct: "1000", from: "", to: "", q: "", accounts: [] };
  const today = () => new Date().toISOString().slice(0, 10);
  const monthStart = () => today().slice(0, 8) + "01";
  const usd = (n) => money(n);
  const num = (n) => Number(n || 0).toLocaleString(undefined, { minimumFractionDigits: 2, maximumFractionDigits: 2 });
  const I = {
    wallet: '<rect x="3" y="6" width="18" height="13" rx="2"/><path d="M16 12h2M3 10h18"/>', book: '<path d="M4 5a2 2 0 0 1 2-2h13v16H6a2 2 0 0 0-2 2z"/><path d="M8 7h7"/>',
    list: '<path d="M8 6h13M8 12h13M8 18h13M3 6h.01M3 12h.01M3 18h.01"/>', scale: '<path d="M12 3v18M5 7h14M5 7l-3 6a3 3 0 0 0 6 0zM19 7l-3 6a3 3 0 0 0 6 0z"/>',
    trend: '<path d="M3 17l6-6 4 4 8-8M14 7h7v7"/>', bank: '<path d="M3 10l9-6 9 6M5 10v8M9 10v8M15 10v8M19 10v8M3 21h18"/>',
    tree: '<path d="M4 6h16M4 12h10M4 18h6"/>', target: '<circle cx="12" cy="12" r="8"/><circle cx="12" cy="12" r="3"/>', coins: '<circle cx="9" cy="9" r="6"/><path d="M15.5 9.5a6 6 0 1 1-6 6"/>',
    lock: '<rect x="5" y="11" width="14" height="10" rx="2"/><path d="M8 11V7a4 4 0 0 1 8 0v4"/>', check: '<circle cx="12" cy="12" r="9"/><path d="M8 12l3 3 5-6"/>',
    warn: '<path d="M12 3l10 18H2z"/><path d="M12 10v4M12 18h.01"/>', receipt: '<path d="M6 3h12v18l-3-2-3 2-3-2-3 2z"/><path d="M9 8h6M9 12h6"/>',
    repeat: '<path d="M17 2l4 4-4 4M3 11V9a3 3 0 0 1 3-3h15M7 22l-4-4 4-4M21 13v2a3 3 0 0 1-3 3H3"/>', swap: '<path d="M7 7h13l-4-4M17 17H4l4 4"/>',
  };
  const svg = (k) => `<svg viewBox="0 0 24 24">${I[k]}</svg>`;
  const tabs = (items, cur, attr) => `<div class="fin-tabs">${items.map(([k, l, ic]) => `<button data-${attr}="${k}" class="${k === cur ? "on" : ""}">${svg(ic)}${l}</button>`).join("")}</div>`;
  const opts = (list, val, blank) => (blank ? `<option value="">${blank}</option>` : "") + list.map((a) => `<option value="${a.code}" ${a.code === val ? "selected" : ""}>${esc(a.code)} · ${esc(a.name)}</option>`).join("");
  const acctsOf = (t) => F.accounts.filter((a) => a.active && (t === "money" ? a.money : a.type === t));
  async function accounts() { F.accounts = await api("/api/admin/acct/accounts"); return F.accounts; }
  const fail = (e) => { const m = e?.message || e; if (m !== "Cancelled") alert(m); };

  // ---------- pages, nav, titles, permissions ----------
  const nav = document.querySelector(".sidebar nav");
  const label = document.createElement("div"); label.className = "nav-label"; label.textContent = "Finance";
  const fnav = document.createElement("nav");
  fnav.innerHTML = `<button data-page="expenses"><svg viewBox="0 0 24 24"><circle cx="8" cy="8" r="5"/><path d="M13.5 10.5a5 5 0 1 1-3 3"/></svg>Company Expenses<span id="expBadge" class="count hidden"></span></button>
    <button data-page="accounting"><svg viewBox="0 0 24 24">${I.book}</svg>Accounting</button>`;
  nav.after(label); label.after(fnav);
  const main = $("#page-activity").parentNode;
  main.insertAdjacentHTML("beforeend", '<div id="page-expenses" class="page hidden"></div><div id="page-accounting" class="page hidden"></div>');
  Object.assign(TITLES, { expenses: "Company Expenses", accounting: "Accounting" });
  Object.assign(PAGE_PERM, { expenses: "expenses.view", accounting: "accounting.view" });
  fnav.querySelectorAll("button").forEach((b) => (b.onclick = () => show(b.dataset.page)));
  const applyNav = () => { fnav.querySelectorAll("button").forEach((b) => b.classList.toggle("hidden", !can(PAGE_PERM[b.dataset.page])));
    label.classList.toggle("hidden", [...fnav.children].every((c) => c.classList.contains("hidden"))); };
  const _loadMe = loadMe; loadMe = async function () { const r = await _loadMe(); applyNav(); badge(); return r; };
  async function badge() { if (!can("expenses.view")) return; const s = await api("/api/admin/expenses/summary").catch(() => null);
    if (s) { $("#expBadge").textContent = s.awaiting; $("#expBadge").classList.toggle("hidden", !s.awaiting); } }

  // Finance pages are drawn when opened (not on the 20-second auto refresh, so forms and filters stay put).
  let fresh = false;
  const _show2 = show; show = function (p) { fresh = true; _show2(p); };
  const _load2 = load; load = async function () {
    if (S.page === "expenses" || S.page === "accounting") { if (!fresh) return; fresh = false; return (S.page === "expenses" ? drawExpenses() : drawAccounting()).catch(fail); }
    return _load2();
  };

  // ======================================================== COMPANY EXPENSES
  async function drawExpenses() {
    const el = $("#page-expenses"); await accounts();
    const s = await api("/api/admin/expenses/summary");
    $("#expBadge").textContent = s.awaiting; $("#expBadge").classList.toggle("hidden", !s.awaiting);
    el.innerHTML = `<div class="fin-head"><p class="muted">The company's own running costs: salaries, office rent, utilities, fuel and petty cash. Each expense is approved by a second person, then posted to the books.</p>
        <div class="row-actions">${can("accounting.post") ? `<button class="btn ghost" id="xTransfer">${svg("swap")} Transfer</button>` : ""}${can("expenses.add") ? '<button class="btn" id="xNew">+ New expense</button>' : ""}</div></div>
      <div class="fin-kpis three">
        <div class="kpi"><div class="top"><div class="ico g">${svg("coins")}</div><div class="label">Spent this month</div></div><div class="value">${usd(s.spent_this_month ?? s.spentThisMonth)}</div><div class="sub">Approved expenses</div></div>
        <div class="kpi"><div class="top"><div class="ico o">${svg("check")}</div><div class="label">Awaiting approval</div></div><div class="value">${s.awaiting}</div><div class="sub">Including this month's monthly costs</div></div>
        <div class="kpi"><div class="label">Top categories this month</div>${s.top.length ? s.top.map((t) => `<div class="top-cat"><span>${esc(t.name)}</span><b>${usd(t.amount)}</b></div>`).join("") : '<p class="muted">No approved expenses yet this month.</p>'}</div>
      </div>
      ${tabs([["expenses", "Expenses", "receipt"], ["monthly", "Monthly costs", "repeat"], ["petty", "Petty cash & transfers", "wallet"]], F.expTab, "xt")}
      <div id="xBody"></div>`;
    el.querySelectorAll("[data-xt]").forEach((b) => (b.onclick = () => { F.expTab = b.dataset.xt; drawExpenses().catch(fail); }));
    $("#xNew")?.addEventListener("click", expenseForm); $("#xTransfer")?.addEventListener("click", transferForm);
    await ({ expenses: expList, monthly: monthly, petty: petty })[F.expTab]();
  }

  async function expList() {
    const list = await api("/api/admin/expenses?status=" + F.expStatus);
    const ST = { pending: "st-expiring", approved: "st-active", rejected: "st-suspended" };
    $("#xBody").innerHTML = `<div class="card"><div class="card-h fin-filter">
        <div class="search in-card grow"><svg viewBox="0 0 24 24"><circle cx="11" cy="11" r="7"/><path d="M20 20l-4-4"/></svg><input id="xQ" placeholder="Expense no., description, payee or receipt no."/></div>
        <select id="xSt">${[["pending", "Awaiting approval"], ["approved", "Approved"], ["rejected", "Rejected"], ["all", "All"]].map(([v, l]) => `<option value="${v}" ${v === F.expStatus ? "selected" : ""}>${l}</option>`).join("")}</select>
        <button class="btn ghost sm" id="xCsv">⬇ Excel</button><button class="btn ghost sm" id="xPrint">🖨 Print</button></div>
      <div class="table-wrap"><table id="xTable"><tr><th>No.</th><th>Date</th><th>Description</th><th>Category</th><th>Paid from</th><th class="num">Amount</th><th>Status</th><th>Entered / decided</th><th class="num"></th></tr>
      ${list.map((x) => `<tr data-id="${x.id}"><td>#${x.no}</td><td>${esc(x.date)}</td><td><b>${esc(x.description)}</b>${x.payee ? `<br><small class="muted">${esc(x.payee)}</small>` : ""}${x.reference ? `<br><small class="muted">ref ${esc(x.reference)}</small>` : ""}${x.recurring ? ' <span class="chip">monthly</span>' : ""}</td>
        <td>${esc(x.categoryName)}</td><td>${esc(x.paidFromName)}</td><td class="num"><b>${money(x.amount, x.currency)}</b>${x.currency !== "USD" ? `<br><small class="muted">${usd(x.amountUsd)}</small>` : ""}</td>
        <td><span class="state ${ST[x.status]}">${x.status === "pending" ? "awaiting approval" : x.status}</span>${x.reason ? `<br><small class="muted">${esc(x.reason)}</small>` : ""}</td>
        <td><small>${esc(x.createdBy)}${x.decidedBy ? ` → ${esc(x.decidedBy)}` : ""}</small></td>
        <td class="num acts">${x.hasReceipt ? `<a class="ib" title="Receipt" target="_blank" href="/api/admin/expenses/${x.id}/receipt">${svg("receipt")}</a>` : ""}
          ${x.status === "pending" && can("expenses.approve") && x.createdBy !== S.me?.username ? `<button class="btn sm" data-ok>Approve</button> <button class="btn ghost sm" data-no>Reject</button>` : ""}</td></tr>`).join("")
      || `<tr><td colspan="9" class="empty"><b>No expenses here</b><br><small>Enter one with “New expense”.</small></td></tr>`}</table></div></div>`;
    $("#xSt").onchange = (e) => { F.expStatus = e.target.value; expList().catch(fail); };
    $("#xQ").oninput = (e) => { const v = e.target.value.toLowerCase(); $$("#xTable tr[data-id]").forEach((r) => r.classList.toggle("hidden", !!v && !r.innerText.toLowerCase().includes(v))); };
    $("#xCsv").onclick = () => csvOf("#xTable", "company_expenses"); $("#xPrint").onclick = () => printOf("#xTable", "Company expenses");
    $$("#xTable [data-ok]").forEach((b) => (b.onclick = async () => { try { await post(`/api/admin/expenses/${b.closest("tr").dataset.id}/approve`); toastOk("Approved and posted to the books"); drawExpenses(); } catch (e) { fail(e); } }));
    $$("#xTable [data-no]").forEach((b) => (b.onclick = () => modal("Reject expense", [{ name: "reason", label: "Why is it rejected?", required: true }],
      async (d) => { await post(`/api/admin/expenses/${b.closest("tr").dataset.id}/reject`, d); closeModal(); drawExpenses(); }, "Reject")));
  }

  function expenseForm() {
    modal("New company expense", [
      { html: '<p class="muted wide">A running cost of the company: salaries, rent, fuel, internet… It is posted to the books once someone else approves it.</p>' },
      { html: `<label>Category *<select name="category" required>${opts(acctsOf("expense"), "", "Choose category…")}</select></label>` },
      { html: `<label>Paid from *<select name="paidFrom" required>${opts(acctsOf("money"), "1005")}</select></label>` },
      { html: '<label class="wide">Description *<input name="description" required placeholder="e.g. Fuel for site visits"/></label>' },
      { name: "amount", label: "Amount *", type: "number", step: "0.01", required: true },
      { name: "currency", label: "Currency", options: [{ value: "USD", label: "USD" }, { value: "SLSH", label: "SLSH" }], value: "USD" },
      { name: "date", label: "Date *", type: "date", value: today(), required: true },
      { name: "payee", label: "Paid to", placeholder: "Shop, person or company" },
      { name: "reference", label: "Receipt / reference no." },
      { html: '<label class="wide">Receipt photo or PDF (recommended)<input type="file" id="xFile" accept="image/jpeg,image/png,image/webp,application/pdf"/></label>' },
    ], async (d) => {
      const f = $("#xFile").files[0]; let receiptName = "", receiptData = "";
      if (f) { if (f.size > 5 * 1024 * 1024) throw new Error("Receipt is larger than 5 MB");
        receiptName = f.name; receiptData = await new Promise((ok, no) => { const r = new FileReader(); r.onload = () => ok(r.result); r.onerror = no; r.readAsDataURL(f); }); }
      await post("/api/admin/expenses", { ...d, amount: Number(d.amount), receiptName, receiptData });
      closeModal(); toastOk("Sent for approval"); F.expTab = "expenses"; F.expStatus = "pending"; drawExpenses();
    }, "Send for approval");
  }

  async function monthly() {
    const list = await api("/api/admin/expenses/recurring");
    $("#xBody").innerHTML = `<div class="card"><div class="card-h"><div><h3>Monthly costs</h3><small class="muted">Each month, on the chosen day, a draft expense is created for approval</small></div>
        ${can("expenses.add") ? '<button class="btn sm" id="mNew">+ New monthly cost</button>' : ""}</div>
      <div class="table-wrap"><table id="mTable"><tr><th>Name</th><th>Category</th><th>Paid from</th><th class="num">Amount</th><th>Day</th><th>Starting</th><th>Last created</th><th>Status</th><th class="num"></th></tr>
      ${list.map((m) => `<tr data-id="${m.id}"><td><b>${esc(m.name)}</b>${m.payee ? `<br><small class="muted">${esc(m.payee)}</small>` : ""}</td><td>${esc(m.categoryName)}</td><td>${esc(m.paidFromName)}</td>
        <td class="num"><b>${money(m.amount, m.currency)}</b></td><td>${m.day}</td><td>${esc(m.startMonth)}</td><td>${esc(m.lastMonth) || "—"}</td>
        <td><span class="state ${m.active ? "st-active" : "st-suspended"}">${m.active ? "on" : "paused"}</span></td>
        <td class="num">${can("expenses.add") ? `<button class="btn ghost sm" data-edit>Edit</button> <button class="btn ghost sm" data-tog>${m.active ? "Pause" : "Resume"}</button>` : ""}</td></tr>`).join("")
      || '<tr><td colspan="9" class="empty">No monthly costs yet — add office rent, internet, salaries…</td></tr>'}</table></div></div>`;
    $("#mNew")?.addEventListener("click", () => monthlyForm());
    $$("#mTable [data-edit]").forEach((b) => (b.onclick = () => monthlyForm(list.find((m) => m.id === b.closest("tr").dataset.id))));
    $$("#mTable [data-tog]").forEach((b) => (b.onclick = async () => { await post(`/api/admin/expenses/recurring/${b.closest("tr").dataset.id}/toggle`).catch(fail); monthly(); }));
  }
  function monthlyForm(m) {
    modal(m ? "Edit monthly cost" : "New monthly cost", [
      { html: '<p class="muted wide">Each month, on the chosen day, a draft expense is created for approval. Nothing is posted until someone approves it.</p>' },
      { html: `<label class="wide">Name *<input name="name" required value="${esc(m?.name || "")}" placeholder="e.g. Office rent, Internet, Guard salary"/></label>` },
      { html: `<label>Category *<select name="category" required>${opts(acctsOf("expense"), m?.category || "", "Choose category…")}</select></label>` },
      { html: `<label>Paid from *<select name="paidFrom" required>${opts(acctsOf("money"), m?.paidFrom || "", "Choose account…")}</select></label>` },
      { name: "amount", label: "Amount *", type: "number", step: "0.01", required: true, value: m?.amount },
      { name: "currency", label: "Currency", options: [{ value: "USD", label: "USD" }, { value: "SLSH", label: "SLSH" }], value: m?.currency || "USD" },
      { name: "day", label: "Day of month (1–28)", type: "number", value: m?.day || 1 },
      { name: "startMonth", label: "Starting", type: "month", value: m?.startMonth || today().slice(0, 7) },
      { html: `<label class="wide">Paid to<input name="payee" value="${esc(m?.payee || "")}"/></label>` },
    ], async (d) => {
      const body = { ...d, amount: Number(d.amount), day: Number(d.day || 1) };
      await (m ? api(`/api/admin/expenses/recurring/${m.id}`, { method: "PUT", body: JSON.stringify(body) }) : post("/api/admin/expenses/recurring", body));
      closeModal(); toastOk("Saved"); monthly();
    });
  }

  async function petty() {
    const [p, tr] = await Promise.all([api("/api/admin/acct/petty"), api("/api/admin/acct/transfers")]);
    const low = p.float > 0 && p.account.balance < p.float * 0.25;
    $("#xBody").innerHTML = `<div class="fin-grid2"><div class="card card-b petty">
        <div class="top"><div class="ico g">${svg("wallet")}</div><h3>Petty cash · USD</h3></div>
        <div class="value ${low ? "n-bad" : ""}">${usd(p.account.balance)}</div>
        <small class="muted">${p.float ? `Float ${usd(p.float)}` : "Float not set"} · spent this month ${usd(p.spentThisMonth)}${low ? " · running low, top it up" : ""}</small>
        <div class="row-actions">${can("accounting.post") ? '<button class="btn sm" id="pTop">+ Top up</button><button class="btn ghost sm" id="pFloat">Set float</button>' : ""}</div></div>
      <div class="card card-b"><h3>How petty cash works</h3><ol class="flow small"><li>Set a <b>float</b> — the amount kept in the box (e.g. $200).</li>
        <li>Small costs are entered as expenses <b>paid from Petty cash</b>.</li><li><b>Top up</b> moves money from the bank or cash back to the float.</li></ol></div></div>
      <div class="card"><div class="card-h"><div><h3>Transfers between accounts</h3><small class="muted">Moving money is not income or an expense</small></div>
        <div class="row-actions"><button class="btn ghost sm" id="tCsv">⬇ Excel</button><button class="btn ghost sm" id="tPrint">🖨 Print</button></div></div>
      <div class="table-wrap"><table id="tTable"><tr><th>No.</th><th>Date</th><th>From</th><th>To</th><th class="num">Amount</th><th>Note</th><th>By</th></tr>
      ${tr.map((t) => `<tr><td>#${t.no}</td><td>${esc(t.date)}</td><td>${esc(t.from)}</td><td>${esc(t.to)}</td><td class="num"><b>${usd(t.amount)}</b></td><td class="muted">${esc(t.memo)}</td><td>${esc(t.by)}</td></tr>`).join("")
      || '<tr><td colspan="7" class="empty">No transfers yet</td></tr>'}</table></div></div>`;
    $("#pTop")?.addEventListener("click", () => transferForm("1005", p.float ? Math.max(0, p.float - p.account.balance) : ""));
    $("#pFloat")?.addEventListener("click", () => modal("Petty cash float", [{ name: "float", label: "Amount kept in petty cash (USD)", type: "number", step: "0.01", value: p.float }],
      async (d) => { await post("/api/admin/acct/petty/float", { float: Number(d.float || 0) }); closeModal(); petty(); }));
    $("#tCsv").onclick = () => csvOf("#tTable", "transfers"); $("#tPrint").onclick = () => printOf("#tTable", "Transfers between accounts");
  }

  async function transferForm(to = "", amount = "") {
    if (!F.accounts.length) await accounts();
    const m = acctsOf("money");
    modal("Move money between accounts", [
      { html: '<p class="muted wide">For example: top up petty cash from the bank, or bank the cash collected. It is not income or an expense.</p>' },
      { html: `<label>From<select name="from" required>${m.filter((a) => a.code !== to).map((a) => `<option value="${a.code}">${esc(a.name)} · ${usd(a.balance)}</option>`).join("")}</select></label>` },
      { html: `<label>To<select name="to" required><option value="">Choose…</option>${m.map((a) => `<option value="${a.code}" ${a.code === to ? "selected" : ""}>${esc(a.name)} · ${usd(a.balance)}</option>`).join("")}</select></label>` },
      { name: "amount", label: "Amount", type: "number", step: "0.01", required: true, value: amount ? Number(amount).toFixed(2) : "" },
      { name: "currency", label: "Currency", options: [{ value: "USD", label: "USD" }, { value: "SLSH", label: "SLSH" }], value: "USD" },
      { name: "date", label: "Date", type: "date", value: today(), required: true },
      { name: "note", label: "Note" }, { name: "reference", label: "Reference" },
    ], async (d) => { await post("/api/admin/acct/transfer", { ...d, amount: Number(d.amount) }); closeModal(); toastOk("Transfer recorded");
      if (S.page === "expenses") drawExpenses(); else drawAccounting(); }, "Record transfer");
  }

  // ======================================================== ACCOUNTING
  async function drawAccounting() {
    const el = $("#page-accounting"); await accounts();
    el.innerHTML = `<div class="fin-head"><p class="muted">Double-entry books built automatically from business payments, subscription billing, referral rewards and approved expenses. Add other company costs as journal entries.</p>
        <div class="row-actions">${can("accounting.post") ? '<button class="btn" id="aEntry">+ Journal entry</button>' : ""}</div></div>
      ${tabs([["overview", "Overview", "wallet"], ["journal", "Journal", "book"], ["ledger", "Account ledger", "list"], ["trial", "Trial balance", "scale"], ["pl", "Profit & loss", "trend"],
        ["bs", "Balance sheet", "bank"], ["coa", "Chart of accounts", "tree"], ["recon", "Reconciliation", "target"], ["cashup", "Cash-up", "coins"], ["close", "Month-end close", "lock"]], F.acctTab, "at")}
      <div id="aBody"></div>`;
    el.querySelectorAll("[data-at]").forEach((b) => (b.onclick = () => { F.acctTab = b.dataset.at; drawAccounting().catch(fail); }));
    $("#aEntry")?.addEventListener("click", entryForm);
    await ({ overview: aOverview, journal: aJournal, ledger: aLedger, trial: aTrial, pl: aPl, bs: aBs, coa: aCoa, recon: () => aRecon("reconcile"), cashup: () => aRecon("cashup"), close: aClose })[F.acctTab]();
  }
  const period = (withFrom = true) => `<div class="fin-period">${withFrom ? `<label>From<input type="date" id="pFrom" value="${F.from}"/></label>` : ""}<label>${withFrom ? "To" : "As of"}<input type="date" id="pTo" value="${F.to}"/></label>
    ${withFrom ? '<button class="btn ghost sm" data-pr="month">This month</button><button class="btn ghost sm" data-pr="year">This year</button>' : ""}<button class="btn ghost sm" data-pr="all">All</button></div>`;
  const wirePeriod = (redraw) => {
    $("#pFrom")?.addEventListener("change", (e) => { F.from = e.target.value; redraw(); }); $("#pTo")?.addEventListener("change", (e) => { F.to = e.target.value; redraw(); });
    $$("[data-pr]").forEach((b) => (b.onclick = () => { const k = b.dataset.pr; F.from = k === "month" ? monthStart() : k === "year" ? today().slice(0, 4) + "-01-01" : ""; F.to = k === "all" ? "" : today(); redraw(); }));
  };
  const qs = () => `from=${F.from}&to=${F.to}`;

  async function aOverview() {
    const o = await api("/api/admin/acct/overview");
    $("#aBody").innerHTML = `<div class="fin-kpis">${o.money.map((a) => `<div class="kpi click" data-led="${a.code}"><div class="top"><div class="ico g">${svg("wallet")}</div><div class="label">${esc(a.name)}</div></div>
        <div class="value ${a.balance < 0 ? "n-bad" : ""}">${usd(a.balance)}</div><div class="sub">${a.code} · balance in the books</div></div>`).join("")}</div>
      <div class="card"><div class="card-h"><h3>Ledger checks</h3></div><div class="checks">${o.checks.map((c) => `<div class="check ${c.ok ? "ok" : "bad"}">${svg(c.ok ? "check" : "warn")}
        <div><b>${esc(c.name)}</b> <span class="muted">· USD</span><br><small class="muted">${esc(c.detail)}</small></div>
        <div class="num">${c.name.startsWith("Trial") ? (c.ok ? "Balanced" : `Debits ${usd(c.ledger)} · Credits ${usd(c.records)}`) : `Ledger ${usd(c.ledger)} · Records ${usd(c.records)}`}</div>
        <span class="state ${c.ok ? "st-active" : "st-suspended"}">${c.ok ? "Agrees" : "Differs"}</span></div>`).join("")}</div>
      <p class="muted small" style="padding:0 20px 16px">${o.entries} journal entries${o.closedThrough ? ` · books closed through ${esc(o.closedThrough)}` : ""}. Everything posts automatically when this page opens; nothing needs to be typed for payments, billing or referral rewards.</p></div>`;
    $$("[data-led]").forEach((k) => (k.onclick = () => { F.ledgerAcct = k.dataset.led; F.acctTab = "ledger"; drawAccounting(); }));
  }

  async function aJournal() {
    const list = await api(`/api/admin/acct/journal?${qs()}&q=${encodeURIComponent(F.q)}`);
    const KIND = { auto: "automatic", manual: "manual", expense: "expense", transfer: "transfer", adjust: "adjustment", reversal: "reversal" };
    $("#aBody").innerHTML = `<div class="card"><div class="card-h fin-filter">${period()}<div class="search in-card"><svg viewBox="0 0 24 24"><circle cx="11" cy="11" r="7"/><path d="M20 20l-4-4"/></svg><input id="jQ" placeholder="Search entries" value="${esc(F.q)}"/></div>
        <button class="btn ghost sm" id="jCsv">⬇ Excel</button><button class="btn ghost sm" id="jPrint">🖨 Print</button></div>
      <div class="table-wrap"><table id="jTable"><tr><th>No.</th><th>Date</th><th>Description</th><th>Account</th><th class="num">Debit</th><th class="num">Credit</th><th>Type</th><th class="num"></th></tr>
      ${list.map((e) => e.lines.map((l, i) => `<tr class="${i ? "jl" : "jh"}">${i ? '<td></td><td></td><td></td>' : `<td rowspan="1">#${e.no}</td><td>${esc(e.date)}</td><td><b>${esc(e.memo)}</b>${e.reversed ? ' <span class="chip">reversed</span>' : ""}<br><small class="muted">${esc(e.createdBy)}</small></td>`}
        <td>${esc(l.account)} · ${esc(l.accountName)}</td><td class="num">${l.debit ? num(l.debit) : ""}</td><td class="num">${l.credit ? num(l.credit) : ""}</td>
        <td>${i ? "" : `<span class="chip">${KIND[e.kind] || e.kind}</span>`}</td>
        <td class="num">${!i && can("accounting.post") && (e.kind === "manual" || e.kind === "transfer" || e.kind === "adjust") && !e.reversed ? `<button class="btn ghost sm" data-rev="${e.id}">Reverse</button>` : ""}</td></tr>`).join("")).join("")
      || '<tr><td colspan="8" class="empty">No entries in this period</td></tr>'}</table></div></div>`;
    wirePeriod(aJournal); let t; $("#jQ").oninput = (e) => { clearTimeout(t); t = setTimeout(() => { F.q = e.target.value; aJournal().then(() => { const i = $("#jQ"); i.focus(); i.setSelectionRange(99, 99); }); }, 350); };
    $("#jCsv").onclick = () => csvOf("#jTable", "journal"); $("#jPrint").onclick = () => printOf("#jTable", "Journal");
    $$("[data-rev]").forEach((b) => (b.onclick = async () => { if (!confirm("Post a reversing entry dated today?")) return; try { await post(`/api/admin/acct/journal/${b.dataset.rev}/reverse`); toastOk("Reversed"); aJournal(); } catch (e) { fail(e); } }));
  }

  async function aLedger() {
    const l = await api(`/api/admin/acct/ledger?account=${F.ledgerAcct}&${qs()}`);
    $("#aBody").innerHTML = `<div class="card"><div class="card-h fin-filter"><select id="lAcct">${opts(F.accounts, F.ledgerAcct)}</select>${period()}
        <button class="btn ghost sm" id="lCsv">⬇ Excel</button><button class="btn ghost sm" id="lPrint">🖨 Print</button></div>
      <div class="table-wrap"><table id="lTable"><tr><th>Date</th><th>No.</th><th>Description</th><th class="num">Debit</th><th class="num">Credit</th><th class="num">Balance</th></tr>
      <tr class="jh"><td colspan="5"><b>Opening balance</b></td><td class="num"><b>${num(l.opening)}</b></td></tr>
      ${l.rows.map((r) => `<tr><td>${esc(r.date)}</td><td>#${r.no}</td><td>${esc(r.memo)}</td><td class="num">${r.debit ? num(r.debit) : ""}</td><td class="num">${r.credit ? num(r.credit) : ""}</td><td class="num">${num(r.balance)}</td></tr>`).join("")}
      <tr class="jh"><td colspan="5"><b>Closing balance</b></td><td class="num"><b>${num(l.closing)}</b></td></tr></table></div></div>`;
    $("#lAcct").onchange = (e) => { F.ledgerAcct = e.target.value; aLedger(); }; wirePeriod(aLedger);
    $("#lCsv").onclick = () => csvOf("#lTable", "ledger_" + F.ledgerAcct); $("#lPrint").onclick = () => printOf("#lTable", "Account ledger · " + l.account.code + " " + l.account.name);
  }

  async function aTrial() {
    const t = await api(`/api/admin/acct/trial?to=${F.to}`);
    $("#aBody").innerHTML = `<div class="card"><div class="card-h fin-filter">${period(false)}<span class="state ${Math.abs(t.debit - t.credit) < 0.01 ? "st-active" : "st-suspended"}">${Math.abs(t.debit - t.credit) < 0.01 ? "Balanced" : "Out of balance"}</span>
        <button class="btn ghost sm" id="tbCsv">⬇ Excel</button><button class="btn ghost sm" id="tbPrint">🖨 Print</button></div>
      <div class="table-wrap"><table id="tbTable"><tr><th>Code</th><th>Account</th><th>Type</th><th class="num">Debit</th><th class="num">Credit</th></tr>
      ${t.rows.map((r) => `<tr class="click" data-led="${r.code}"><td>${r.code}</td><td>${esc(r.name)}</td><td class="muted">${r.type}</td><td class="num">${r.debit ? num(r.debit) : ""}</td><td class="num">${r.credit ? num(r.credit) : ""}</td></tr>`).join("")}
      <tr class="jh"><td colspan="3"><b>Total</b></td><td class="num"><b>${num(t.debit)}</b></td><td class="num"><b>${num(t.credit)}</b></td></tr></table></div></div>`;
    wirePeriod(aTrial); $("#tbCsv").onclick = () => csvOf("#tbTable", "trial_balance"); $("#tbPrint").onclick = () => printOf("#tbTable", "Trial balance");
    $$("#tbTable [data-led]").forEach((r) => (r.onclick = () => { F.ledgerAcct = r.dataset.led; F.acctTab = "ledger"; drawAccounting(); }));
  }

  const stmt = (title, rows, total) => `<tr class="jh"><td colspan="2"><b>${title}</b></td></tr>${rows.map((r) => `<tr><td>${r.code ? r.code + " · " : ""}${esc(r.name)}</td><td class="num">${num(r.amount)}</td></tr>`).join("") || '<tr><td colspan="2" class="muted">—</td></tr>'}
    <tr><td><b>Total ${title.toLowerCase()}</b></td><td class="num"><b>${num(total)}</b></td></tr>`;
  async function aPl() {
    const p = await api(`/api/admin/acct/pl?${qs()}`);
    $("#aBody").innerHTML = `<div class="card"><div class="card-h fin-filter">${period()}<button class="btn ghost sm" id="plPrint">🖨 Print</button></div>
      <div class="table-wrap"><table id="plTable" class="stmt">${stmt("Income", p.income, p.totalIncome)}${stmt("Expenses", p.expenses, p.totalExpenses)}
      <tr class="total ${p.profit < 0 ? "n-bad" : ""}"><td><b>${p.profit < 0 ? "Loss" : "Profit"}</b></td><td class="num"><b>${usd(p.profit)}</b></td></tr></table></div></div>`;
    wirePeriod(aPl); $("#plPrint").onclick = () => printOf("#plTable", `Profit & loss ${F.from || "start"} – ${F.to || "today"}`);
  }
  async function aBs() {
    const b = await api(`/api/admin/acct/bs?to=${F.to}`);
    const ok = Math.abs(b.totalAssets - b.totalLiabilities - b.totalEquity) < 0.01;
    $("#aBody").innerHTML = `<div class="card"><div class="card-h fin-filter">${period(false)}<span class="state ${ok ? "st-active" : "st-suspended"}">${ok ? "Assets = liabilities + equity" : "Does not balance"}</span><button class="btn ghost sm" id="bsPrint">🖨 Print</button></div>
      <div class="table-wrap"><table id="bsTable" class="stmt">${stmt("Assets", b.assets, b.totalAssets)}${stmt("Liabilities", b.liabilities, b.totalLiabilities)}${stmt("Equity", b.equity, b.totalEquity)}
      <tr class="total"><td><b>Liabilities + equity</b></td><td class="num"><b>${usd(b.totalLiabilities + b.totalEquity)}</b></td></tr></table></div></div>`;
    wirePeriod(aBs); $("#bsPrint").onclick = () => printOf("#bsTable", `Balance sheet as of ${F.to || "today"}`);
  }

  async function aCoa() {
    const T = { asset: "Assets", liability: "Liabilities", equity: "Equity", income: "Income", expense: "Expenses" };
    $("#aBody").innerHTML = `<div class="card"><div class="card-h"><div><h3>Chart of accounts</h3><small class="muted">Codes: 1xxx assets · 2xxx liabilities · 3xxx equity · 4xxx income · 5xxx expenses</small></div>
        ${can("accounting.post") ? '<button class="btn sm" id="cNew">+ New account</button>' : ""}</div>
      <div class="table-wrap"><table id="cTable"><tr><th>Code</th><th>Name</th><th>Type</th><th class="num">Balance</th><th></th><th class="num"></th></tr>
      ${Object.keys(T).map((t) => `<tr class="jh"><td colspan="6"><b>${T[t]}</b></td></tr>` + F.accounts.filter((a) => a.type === t).map((a) => `<tr data-c="${a.code}" class="${a.active ? "" : "muted"}">
        <td>${a.code}</td><td>${esc(a.name)}${a.money ? ' <span class="chip">money</span>' : ""}${a.system ? ' <span class="chip">built-in</span>' : ""}${a.active ? "" : ' <span class="chip">off</span>'}</td><td class="muted">${a.type}</td>
        <td class="num">${num(a.balance)}</td><td><button class="link" data-led="${a.code}">Ledger</button></td><td class="num">${can("accounting.post") ? '<button class="btn ghost sm" data-ed>Edit</button>' : ""}</td></tr>`).join("")).join("")}</table></div></div>`;
    const form = (a) => modal(a ? "Edit account" : "New account", [
      { name: "code", label: "Code (4 digits)", value: a?.code, required: true, placeholder: "e.g. 5100" }, { name: "name", label: "Name", value: a?.name, required: true },
      { name: "money", label: "Cash / bank / mobile account? (assets only)", options: [{ value: "no", label: "No" }, { value: "yes", label: "Yes — money can be paid from it" }], value: a?.money ? "yes" : "no" },
      ...(a && !a.system ? [{ name: "active", label: "Status", options: [{ value: "yes", label: "Active" }, { value: "no", label: "Switched off" }], value: a.active ? "yes" : "no" }] : []),
    ], async (d) => { F.accounts = await post("/api/admin/acct/accounts", { code: d.code, name: d.name, type: "", system: false, money: d.money === "yes", active: d.active !== "no" }); closeModal(); aCoa(); });
    $("#cNew")?.addEventListener("click", () => form());
    $$("#cTable [data-ed]").forEach((b) => (b.onclick = () => form(F.accounts.find((a) => a.code === b.closest("tr").dataset.c))));
    $$("#cTable [data-led]").forEach((b) => (b.onclick = () => { F.ledgerAcct = b.dataset.led; F.acctTab = "ledger"; drawAccounting(); }));
  }

  async function aRecon(kind) {
    const list = (await api("/api/admin/acct/recons")).filter((r) => r.kind === kind);
    const cash = kind === "cashup";
    const choices = acctsOf("money").filter((a) => cash ? ["1000", "1005"].includes(a.code) || /cash/i.test(a.name) : !["1000", "1005"].includes(a.code));
    $("#aBody").innerHTML = `<div class="fin-grid2"><form class="card card-b" id="rForm"><h3>${cash ? "Count the cash" : "Match a bank or mobile-money statement"}</h3>
        <p class="muted small">${cash ? "Count the notes in the cash box or petty cash and enter the total. Any difference can be posted to “Cash over / short”." : "Enter the balance shown on the bank or ZAAD / eDahab statement for that date. Any difference can be posted to “Cash over / short”."}</p>
        <label>Account<select name="account">${choices.map((a) => `<option value="${a.code}">${esc(a.name)} · books ${usd(a.balance)}</option>`).join("")}</select></label>
        <label>Date<input type="date" name="date" value="${today()}"/></label>
        <label>${cash ? "Counted amount (USD)" : "Statement balance (USD)"}<input type="number" step="0.01" name="counted" required/></label>
        <label>Note (needed if the amounts differ)<input name="note" placeholder="${cash ? "e.g. counted by Ahmed at closing" : "e.g. bank fee not yet entered"}"/></label>
        <label class="inline"><input type="checkbox" name="post" checked/> Post any difference to the books</label>
        ${can("accounting.post") ? `<button class="btn">${cash ? "Save cash-up" : "Save reconciliation"}</button>` : ""}<p class="n-bad small" id="rErr"></p></form>
      <div class="card"><div class="card-h"><h3>${cash ? "Past cash-ups" : "Past reconciliations"}</h3></div><div class="table-wrap"><table><tr><th>Date</th><th>Account</th><th class="num">Counted</th><th class="num">Books</th><th class="num">Difference</th><th>By</th></tr>
        ${list.map((r) => `<tr><td>${esc(r.date)}</td><td>${esc(r.accountName)}</td><td class="num">${num(r.counted)}</td><td class="num">${num(r.book)}</td>
          <td class="num ${Math.abs(r.difference) >= 0.01 ? "n-bad" : ""}"><b>${num(r.difference)}</b>${r.posted ? '<br><small class="muted">posted</small>' : ""}</td><td><small>${esc(r.by)}</small>${r.note ? `<br><small class="muted">${esc(r.note)}</small>` : ""}</td></tr>`).join("")
        || '<tr><td colspan="6" class="empty">None yet</td></tr>'}</table></div></div></div>`;
    $("#rForm").onsubmit = async (e) => { e.preventDefault(); const d = Object.fromEntries(new FormData(e.target));
      try { await post("/api/admin/acct/recons", { kind, account: d.account, date: d.date, counted: Number(d.counted), note: d.note, post: !!d.post }); toastOk("Saved"); await accounts(); aRecon(kind); }
      catch (err) { $("#rErr").textContent = err.message; } };
  }

  async function aClose() {
    const o = await api("/api/admin/acct/overview");
    const lastMonthEnd = (() => { const d = new Date(); d.setDate(0); return d.toISOString().slice(0, 10); })();
    $("#aBody").innerHTML = `<div class="fin-grid2"><div class="card card-b"><h3>Month-end close</h3>
        <p class="muted">Closing locks the books up to a date: no entry, expense or transfer can be dated on or before it. New automatic postings for old records go to the first open day.</p>
        <p>Books closed through: <b>${o.closedThrough || "not closed yet"}</b></p>
        <ol class="flow small"><li>Approve or reject every expense of the month.</li><li>Do the <b>Cash-up</b> and <b>Reconciliation</b> for each account.</li><li>Check the <b>Trial balance</b> balances and print the <b>Profit & loss</b>.</li><li>Close the month.</li></ol>
        ${can("accounting.close") ? `<label>Close through<input type="date" id="cThrough" value="${lastMonthEnd}"/></label><button class="btn" id="cGo">${svg("lock")} Close the books</button>` : '<p class="muted">You do not have permission to close the books.</p>'}</div>
      <div class="card card-b"><h3>Checks</h3>${o.checks.map((c) => `<div class="check ${c.ok ? "ok" : "bad"} slim">${svg(c.ok ? "check" : "warn")}<div><b>${esc(c.name)}</b></div><span class="state ${c.ok ? "st-active" : "st-suspended"}">${c.ok ? "Agrees" : "Differs"}</span></div>`).join("")}</div></div>`;
    $("#cGo")?.addEventListener("click", async () => { const t = $("#cThrough").value; if (!confirm(`Close the books through ${t}? This cannot be undone here.`)) return;
      try { await post("/api/admin/acct/close", { through: t }); toastOk("Books closed through " + t); aClose(); } catch (e) { fail(e); } });
  }

  function entryForm() {
    const row = () => `<div class="je-row"><select class="je-a">${opts(F.accounts.filter((a) => a.active), "", "Account…")}</select><input class="je-d" type="number" step="0.01" placeholder="Debit"/><input class="je-c" type="number" step="0.01" placeholder="Credit"/><input class="je-n" placeholder="Line note"/></div>`;
    modal("Journal entry", [
      { html: '<p class="muted wide">For company costs and corrections that have no other screen. Debits must equal credits. Example — salary paid from the bank: debit 5000 Salaries, credit 1010 Bank account.</p>' },
      { name: "date", label: "Date", type: "date", value: today(), required: true }, { name: "memo", label: "Description", required: true },
      { html: `<div class="wide je"><div class="je-head"><span>Account</span><span>Debit</span><span>Credit</span><span>Note</span></div><div id="jeRows">${row()}${row()}</div>
        <div class="je-foot"><button type="button" class="link" id="jeAdd">+ Add line</button><span id="jeSum" class="muted"></span></div></div>` },
    ], async (d) => {
      const lines = [...$$("#jeRows .je-row")].map((r) => ({ account: r.querySelector(".je-a").value, debit: Number(r.querySelector(".je-d").value || 0), credit: Number(r.querySelector(".je-c").value || 0), note: r.querySelector(".je-n").value }))
        .filter((l) => l.account && (l.debit || l.credit));
      await post("/api/admin/acct/journal", { date: d.date, memo: d.memo, lines }); closeModal(); toastOk("Entry posted"); F.acctTab = "journal"; drawAccounting();
    }, "Post entry");
    const sum = () => { let dr = 0, cr = 0; $$("#jeRows .je-row").forEach((r) => { dr += Number(r.querySelector(".je-d").value || 0); cr += Number(r.querySelector(".je-c").value || 0); });
      $("#jeSum").innerHTML = `Debits ${num(dr)} · Credits ${num(cr)} ${Math.abs(dr - cr) < 0.005 && dr > 0 ? '<b style="color:#16A34A">✓ balanced</b>' : '<b class="n-bad">not balanced</b>'}`; };
    $("#jeRows").oninput = sum; $("#jeAdd").onclick = () => { $("#jeRows").insertAdjacentHTML("beforeend", row()); }; sum();
  }

  // ---------- export helpers ----------
  function csvOf(sel, name) {
    const rows = [...$(sel).rows].filter((r) => !r.classList.contains("hidden")).map((r) => [...r.cells].map((c) => `"${c.innerText.replace(/\s+/g, " ").trim().replace(/"/g, '""')}"`).join(","));
    const a = document.createElement("a"); a.href = URL.createObjectURL(new Blob(["﻿" + rows.join("\n")], { type: "text/csv" })); a.download = `${name}_${today()}.csv`; a.click();
  }
  function printOf(sel, title) {
    const w = window.open("", "_blank"); if (!w) return alert("Allow pop-ups to print");
    w.document.write(`<html><head><title>${esc(title)}</title><style>body{font:13px system-ui;padding:24px}table{border-collapse:collapse;width:100%}td,th{border-bottom:1px solid #ddd;padding:6px 8px;text-align:left}.num{text-align:right}button,.acts{display:none}</style></head>
      <body><h2>T-Transfer · ${esc(title)}</h2><p>Printed ${new Date().toLocaleString()}</p>${$(sel).outerHTML}</body></html>`);
    w.document.close(); w.print();
  }
})();

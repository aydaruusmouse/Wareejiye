// Dire shows at most 5,000 transactions per list, so this exports one Service filter at a time
// (choose service → Search → "show 100" → Load more until done), then merges everything with
// exports/dire_transactions.csv and rebuilds exports/dire_customers.csv. Read-only.
//
//   adb -s <SERIAL> forward tcp:9222 localabstract:chrome_devtools_remote
//   node tools/export_dire_by_service.mjs
import { readFileSync, writeFileSync, existsSync } from "node:fs";

const DIR = "exports";
const pages = await (await fetch("http://localhost:9222/json")).json();
const page = pages.find((p) => p.type === "page" && /dire\.so\/transactions/.test(p.url));
if (!page) { console.error("Open Dire System > Transactions on the phone first."); process.exit(1); }
const ws = new WebSocket(page.webSocketDebuggerUrl);
await new Promise((r, j) => { ws.onopen = r; ws.onerror = j; });
let seq = 0; const waiting = new Map();
ws.onmessage = (m) => { const d = JSON.parse(m.data); waiting.get(d.id)?.(d); waiting.delete(d.id); };
const SVC_DEF = `window.SVC = () => [...document.querySelectorAll("select")].find((s) => s.name === "txtServiceName" ||
  [...s.options].some((o) => /-(SOMTEL|TELESOM)_SL$|-SOLTELCO$/.test(o.text)));`;
const run = (expression) => new Promise((resolve) => { expression = SVC_DEF + expression;
  const id = ++seq; waiting.set(id, (d) => resolve(d.result?.result?.value));
  ws.send(JSON.stringify({ id, method: "Runtime.evaluate", params: { expression, returnByValue: true, awaitPromise: true } }));
});
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
const counter = async () => {
  const t = await run(`(document.body.innerText.match(/(\\d[\\d,]*)\\s*\\/\\s*(\\d[\\d,]*)\\s*\\n/) || []).slice(1).join("/")`);
  const [shown, total] = (t || "").split("/").map((v) => Number(String(v).replace(/,/g, "")));
  return { shown: shown || 0, total: total || 0 };
};
const openFilters = () => run(`(async () => {
  if (!SVC()) {
    // Toggle is ".stbl-bar__btn--filter" (label flips Filter / Hide Filters); the panel loads on demand.
    for (let i = 0; i < 4 && !SVC(); i++) {
      const f = document.querySelector(".stbl-bar__btn--filter");
      if (f) f.click(); await new Promise((r) => setTimeout(r, 2500));
    }
  } return !!SVC(); })()`);
const services = async () => run(`[...SVC().options].slice(1).map((o) => o.text)`);
const applyService = (name) => run(`(async () => {
  const s = SVC();
  const o = [...s.options].find((x) => x.text === ${JSON.stringify(name)}); if (!o) return false;
  s.value = o.value; s.dispatchEvent(new Event("change", { bubbles: true })); if (window.jQuery) jQuery(s).trigger("change");
  const b = [...document.querySelectorAll("button")].find((x) => /^\\s*Search\\s*$/i.test(x.innerText || ""));
  if (b) b.click(); await new Promise((r) => setTimeout(r, 4000));
  const l = document.querySelector("[name=Readtable_length]");
  if (l) { l.value = "100"; l.dispatchEvent(new Event("change", { bubbles: true })); if (window.jQuery) jQuery(l).trigger("change"); }
  await new Promise((r) => setTimeout(r, 4000)); return true; })()`);
const clickLoadMore = () => run(`(() => {
  const b = [...document.querySelectorAll("button, a, div, span")].find((e) => e.childElementCount <= 2 && /^\\s*load more\\s*$/i.test(e.innerText || ""));
  if (!b) return false; b.click(); return true; })()`);
const readTxs = async (filter) => {
  const lines = (await run("document.body.innerText")).split("\n").map((s) => s.trim()).filter(Boolean);
  const out = [];
  for (let i = 0; i < lines.length; i++) {
    if (lines[i] !== "SENDER") continue;
    const get = (label) => { const k = lines.indexOf(label, i); return k > 0 && k < i + 9 ? lines[k + 1] : ""; };
    out.push({ status: lines[i - 1], sender: lines[i + 1], recharge: get("RECHARGE"), price: get("PRICE").replace(/[$,]/g, ""), service: get("SERVICE"), filter });
  }
  return out;
};

const all = [];
if (existsSync(`${DIR}/dire_transactions.csv`)) {
  const [head, ...rows] = readFileSync(`${DIR}/dire_transactions.csv`, "utf8").replace(/^﻿/, "").split(/\r?\n/).filter(Boolean);
  const h = head.split(",");
  for (const r of rows) { const v = r.split(","); const o = {}; h.forEach((k, i) => (o[k] = v[i])); o.filter ||= "newest"; all.push(o); }
}
if (!(await openFilters())) { console.error("Could not open the Filter panel."); process.exit(1); }
const list = await services();
console.log(`Services: ${list.join(", ")}`);
const report = [];
for (const svc of list) {
  await openFilters();
  await applyService(svc);
  let { shown, total } = await counter(); let last = -1, stuck = 0;
  while (total && shown < total) {
    process.stdout.write(`\r${svc}: ${shown} of ${total}      `);
    if (!(await clickLoadMore())) break;
    for (let i = 0; i < 100; i++) { await sleep(300); if ((await counter()).shown !== shown) break; }
    ({ shown, total } = await counter());
    stuck = shown === last ? stuck + 1 : 0; last = shown;
    if (stuck >= 4) break;
  }
  const txs = total ? await readTxs(svc) : [];
  all.push(...txs);
  report.push(`${svc}: ${txs.length}${total ? " of " + total : ""}`);
  console.log(`\r${svc}: read ${txs.length}${total ? " of " + total : ""}                `);
}

// Merge. Same transaction can appear in "newest" and in its service list; the page has no transaction id or time,
// so exact duplicates are kept only once per filter group and the customer list is built from all rows.
const cell = (v) => (/[",\n]/.test(String(v ?? "")) ? `"${String(v).replace(/"/g, '""')}"` : String(v ?? ""));
const csv = (head, rows) => "﻿" + [head.join(","), ...rows.map((r) => head.map((h) => cell(r[h])).join(","))].join("\r\n");
const byService = all.filter((t) => t.filter !== "newest");
writeFileSync(`${DIR}/dire_transactions_by_service.csv`, csv(["filter", "status", "sender", "recharge", "price", "service"], byService));

const bySender = new Map();
for (const t of [...all.filter((t) => t.filter === "newest"), ...byService]) {   // newest first, so their recharge/package win
  if (!/^\d{6,}$/.test(t.sender || "")) continue;
  const c = bySender.get(t.sender) || { sender: t.sender, recharge: "", package: "", price: "", _ok: false };
  const ok = /success/i.test(t.status || "");
  const usable = t.service && t.service !== "OTHERS" && t.recharge && t.recharge !== "0";
  if (usable && (!c.package || (ok && !c._ok))) { c.recharge = t.recharge; c.package = t.service; c.price = t.price; c._ok = ok; }
  if (!c.recharge && t.recharge && t.recharge !== "0") c.recharge = t.recharge;
  bySender.set(t.sender, c);
}
const customers = [...bySender.values()].map(({ _ok, ...c }) => c);
writeFileSync(`${DIR}/dire_customers.csv`, csv(["sender", "recharge", "package", "price"], customers));
console.log(`\n${report.join("\n")}\nCustomers: ${customers.length} unique senders → ${DIR}/dire_customers.csv`);
ws.close(); process.exit(0);

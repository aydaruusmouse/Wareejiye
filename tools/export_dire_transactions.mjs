// Exports Dire System transactions (Chrome web app on the phone) and builds the customer list from them.
// Reads only what the page shows: sets "show 100" and presses "Load more" until every transaction is listed.
//
//   adb -s <SERIAL> forward tcp:9222 localabstract:chrome_devtools_remote
//   node tools/export_dire_transactions.mjs [outDir]
// Writes  <outDir>/dire_transactions.csv  (every transaction)  and  <outDir>/dire_customers.csv  (one row per sender).
import { writeFileSync, mkdirSync } from "node:fs";

const dir = process.argv[2] || "exports";
mkdirSync(dir, { recursive: true });
const pages = await (await fetch("http://localhost:9222/json")).json();
const page = pages.find((p) => p.type === "page" && /dire\.so\/transactions/.test(p.url));
if (!page) { console.error("Open Dire System > Transactions on the phone first."); process.exit(1); }

const ws = new WebSocket(page.webSocketDebuggerUrl);
await new Promise((r, j) => { ws.onopen = r; ws.onerror = j; });
let seq = 0; const waiting = new Map();
ws.onmessage = (m) => { const d = JSON.parse(m.data); waiting.get(d.id)?.(d); waiting.delete(d.id); };
const run = (expression) => new Promise((resolve) => {
  const id = ++seq; waiting.set(id, (d) => resolve(d.result?.result?.value));
  ws.send(JSON.stringify({ id, method: "Runtime.evaluate", params: { expression, returnByValue: true, awaitPromise: true } }));
});
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
const counter = async () => {
  const t = await run(`(document.body.innerText.match(/(\\d[\\d,]*)\\s*\\/\\s*(\\d[\\d,]*)\\s*\\n/) || []).slice(1).join("/")`);
  const [shown, total] = (t || "").split("/").map((v) => Number(String(v).replace(/,/g, "")));
  return { shown, total };
};

// 100 per load (the page's own "show" setting).
await run(`(() => { const s = document.querySelector("[name=Readtable_length]"); if (s) { s.value = "100";
  s.dispatchEvent(new Event("change", { bubbles: true })); if (window.jQuery) jQuery(s).trigger("change"); } return 1; })()`);
await sleep(4000);

const clickLoadMore = () => run(`(() => {
  const b = [...document.querySelectorAll("button, a, div, span")].find((e) => e.childElementCount <= 2 && /^\\s*load more\\s*$/i.test(e.innerText || ""));
  if (!b) return false; b.click(); return true; })()`);

let last = -1, stuck = 0;
const t0 = Date.now();
for (;;) {
  const { shown, total } = await counter();
  process.stdout.write(`\rLoaded ${shown || "?"} of ${total || "?"}  (${Math.round((Date.now() - t0) / 1000)}s)   `);
  if (total && shown >= total) break;
  if (!(await clickLoadMore())) { await sleep(2000); if (!(await clickLoadMore())) break; }
  for (let i = 0; i < 100; i++) { await sleep(300); if ((await counter()).shown !== shown) break; }
  const now = (await counter()).shown;
  stuck = now === last ? stuck + 1 : 0; last = now;
  if (stuck >= 5) { console.log("\nList stopped growing."); break; }
}

// Card text: <business> <status> SENDER <n> RECHARGE <n> PRICE <$x> SERVICE <name>
const lines = (await run("document.body.innerText")).split("\n").map((s) => s.trim()).filter(Boolean);
const txs = [];
for (let i = 0; i < lines.length; i++) {
  if (lines[i] !== "SENDER") continue;
  const get = (label) => { const k = lines.indexOf(label, i); return k > 0 && k < i + 9 ? lines[k + 1] : ""; };
  txs.push({
    status: lines[i - 1], sender: lines[i + 1], recharge: get("RECHARGE"),
    price: get("PRICE").replace(/[$,]/g, ""), service: get("SERVICE"),
  });
}

const cell = (v) => (/[",\n]/.test(String(v ?? "")) ? `"${String(v).replace(/"/g, '""')}"` : String(v ?? ""));
const csv = (head, rows) => "﻿" + [head.join(","), ...rows.map((r) => head.map((h) => cell(r[h])).join(","))].join("\r\n");
writeFileSync(`${dir}/dire_transactions.csv`, csv(["status", "sender", "recharge", "price", "service"], txs));

// One row per sender, from the newest successful order (the list is newest first); others fill in if none succeeded.
const bySender = new Map();
for (const t of txs) {
  if (!/^\d{6,}$/.test(t.sender)) continue;
  const c = bySender.get(t.sender) || { sender: t.sender, recharge: "", package: "", price: "", orders: 0, successful: 0 };
  c.orders++;
  const ok = /success/i.test(t.status);
  if (ok) c.successful++;
  const usable = t.service && t.service !== "OTHERS" && t.recharge && t.recharge !== "0";
  if (usable && (!c.package || (ok && !c._fromOk))) { c.recharge = t.recharge; c.package = t.service; c.price = t.price; c._fromOk = ok; }
  if (!c.recharge && t.recharge && t.recharge !== "0") c.recharge = t.recharge;
  bySender.set(t.sender, c);
}
const customers = [...bySender.values()].map(({ _fromOk, ...c }) => c);
writeFileSync(`${dir}/dire_customers.csv`, csv(["sender", "recharge", "package", "price", "orders", "successful"], customers));
const { total } = await counter();
console.log(`\nSaved ${txs.length} transactions` + (total ? ` (page says ${total})` : "") + ` and ${customers.length} customers to ${dir}/`);
ws.close(); process.exit(0);

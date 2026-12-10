// Exports every customer from the Dire System "Mobile Customers" page (Chrome web app on the phone) to CSV.
// Reads only what the page shows and presses "Load more" until the whole list is shown. Changes nothing.
//
//   adb -s <SERIAL> forward tcp:9222 localabstract:chrome_devtools_remote
//   node tools/export_dire_customers.mjs [out.csv]
import { writeFileSync } from "node:fs";

const out = process.argv[2] || "dire_customers.csv";
const pages = await (await fetch("http://localhost:9222/json")).json();
const page = pages.find((p) => p.type === "page" && /dire\.so\/customers/.test(p.url));
if (!page) { console.error("Open Dire System > Customers > Mobile Customers on the phone first."); process.exit(1); }

const ws = new WebSocket(page.webSocketDebuggerUrl);
await new Promise((r, j) => { ws.onopen = r; ws.onerror = j; });
let seq = 0; const waiting = new Map();
ws.onmessage = (m) => { const d = JSON.parse(m.data); waiting.get(d.id)?.(d); waiting.delete(d.id); };
const run = (expression) => new Promise((resolve) => {
  const id = ++seq; waiting.set(id, (d) => resolve(d.result?.result?.value));
  ws.send(JSON.stringify({ id, method: "Runtime.evaluate", params: { expression, returnByValue: true, awaitPromise: true } }));
});
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

// "10 / 429" counter shown above the Load more button.
const counter = async () => {
  const t = await run(`(document.body.innerText.match(/(\\d+)\\s*\\/\\s*(\\d+)/) || []).slice(1).join("/")`);
  const [shown, total] = (t || "").split("/").map(Number);
  return { shown, total };
};
const clickLoadMore = () => run(`(() => {
  const b = [...document.querySelectorAll("button, a, div, span")].find((e) => e.childElementCount <= 2 && /^\\s*load more\\s*$/i.test(e.innerText || ""));
  if (!b) return false; b.scrollIntoView({ block: "center" }); b.click(); return true; })()`);

let last = -1, stuck = 0;
for (;;) {
  const { shown, total } = await counter();
  process.stdout.write(`\rShown ${shown || "?"} of ${total || "?"}   `);
  if (total && shown >= total) break;
  if (!(await clickLoadMore())) { await sleep(1500); if (!(await clickLoadMore())) break; }
  for (let i = 0; i < 40; i++) { await sleep(300); const c = await counter(); if (c.shown !== shown) break; }
  const now = (await counter()).shown;
  stuck = now === last ? stuck + 1 : 0; last = now;
  if (stuck >= 5) { console.log("\nList stopped growing."); break; }
}

// Parse the card text: <package> <badge> SENDER <n> RECHARGE <n> STATUS <s> NOTES <notes>
const text = await run("document.body.innerText");
const lines = text.split("\n").map((s) => s.trim()).filter(Boolean);
const rows = [], seen = new Set();
for (let i = 0; i < lines.length; i++) {
  if (lines[i] !== "SENDER") continue;
  const pkg = lines[i - 2] && ["Active", "Inactive", "Blocked"].includes(lines[i - 1]) ? lines[i - 2] : lines[i - 1];
  const get = (label) => { const k = lines.indexOf(label, i); return k > 0 && k < i + 9 ? lines[k + 1] : ""; };
  const r = { package: pkg, sender: lines[i + 1], recharge: get("RECHARGE"), status: get("STATUS"), notes: get("NOTES") };
  if (r.notes === "SENDER" || ["Active", "Inactive", "Blocked"].includes(r.notes) && lines[lines.indexOf("NOTES", i) + 2] === "SENDER") r.notes = "";
  const key = r.sender + "|" + r.recharge;
  if (/^\d{6,}$/.test(r.sender) && !seen.has(key)) { seen.add(key); rows.push(r); }
}
const cell = (v) => (/[",\n]/.test(v || "") ? `"${v.replace(/"/g, '""')}"` : v || "");
const csv = ["package,sender,recharge,status,notes", ...rows.map((r) => [r.package, r.sender, r.recharge, r.status, r.notes].map(cell).join(","))].join("\r\n");
writeFileSync(out, "﻿" + csv);
const { total } = await counter();
console.log(`\nSaved ${rows.length} customers to ${out}` + (total ? ` (the page says ${total})` : ""));
ws.close(); process.exit(0);

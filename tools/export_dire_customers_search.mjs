// Exports every Dire customer from the Customers page by searching number prefixes (Load more on that page repeats
// the first 10, so each search is narrowed until it shows 10 or fewer, which fit on one page).
// Types into the search box with real key presses over adb (like a person) and reads the page over DevTools. Read-only.
//
//   adb -s <SERIAL> forward tcp:9222 localabstract:chrome_devtools_remote
//   node tools/export_dire_customers_search.mjs <SERIAL> [exports/dire_customers_all.csv]
import { execFileSync } from "node:child_process";
import { writeFileSync, existsSync, readFileSync } from "node:fs";

const SERIAL = process.argv[2];
const OUT = process.argv[3] || "exports/dire_customers_all.csv";
if (!SERIAL) { console.error("usage: node export_dire_customers_search.mjs <adb serial> [out.csv]"); process.exit(1); }
const adb = (...a) => execFileSync("adb", ["-s", SERIAL, "shell", ...a], { stdio: "pipe" }).toString();
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

const pages = await (await fetch("http://localhost:9222/json")).json();
const page = pages.find((p) => p.type === "page" && /dire\.so\/customers/.test(p.url));
if (!page) { console.error("Open Dire System > Customers on the phone first."); process.exit(1); }
const ws = new WebSocket(page.webSocketDebuggerUrl);
await new Promise((r, j) => { ws.onopen = r; ws.onerror = j; });
let seq = 0; const waiting = new Map();
ws.onmessage = (m) => { const d = JSON.parse(m.data); waiting.get(d.id)?.(d.result?.result?.value); waiting.delete(d.id); };
const run = (expression) => new Promise((resolve) => {
  const id = ++seq; waiting.set(id, resolve);
  ws.send(JSON.stringify({ id, method: "Runtime.evaluate", params: { expression, returnByValue: true } }));
});

// Screen position of an element: CSS px × devicePixelRatio, plus the offset of the page on screen (status bar + app bar).
const pos = (selector) => run(`(() => { const e = ${selector}; if (!e || !e.offsetParent) return null;
  const b = e.getBoundingClientRect(); return [b.x + b.width / 2, b.y + b.height / 2, devicePixelRatio, innerHeight]; })()`);
// The page starts 100 px below the top of the screen on this phone (status bar + app title bar);
// the keyboard only shrinks the page from the bottom, so the top offset stays the same.
const TOP = 100;
const tap = (p) => { const [x, y, dpr] = p; adb("input", "tap", String(Math.round(x * dpr)), String(Math.round(TOP + y * dpr))); };

const BOX = `[...document.querySelectorAll("input")].find((e) => e.offsetParent && (e.name === "search_data" || e.placeholder === "Search..."))`;
async function openFilters() {
  for (let i = 0; i < 3; i++) {
    if (await pos(BOX)) return true;
    const f = await pos(`document.querySelector(".stbl-bar__btn--filter")`);
    if (f) { tap(f); await sleep(2500); }
  }
  return !!(await pos(BOX));
}
const state = () => run(`(() => {
  const l = document.body.innerText.split("\\n").map((s) => s.trim()).filter(Boolean);
  const m = document.body.innerText.match(/(\\d[\\d,]*)\\s*\\/\\s*(\\d[\\d,]*)/);
  const cards = [];
  l.forEach((x, i) => { if (x !== "SENDER") return;
    const get = (lab) => { const k = l.indexOf(lab, i); return k > 0 && k < i + 9 ? l[k + 1] : ""; };
    const pkg = ["Active", "Inactive", "Blocked"].includes(l[i - 1]) ? l[i - 2] : l[i - 1];
    cards.push({ package: pkg, sender: l[i + 1], recharge: get("RECHARGE"), status: get("STATUS"), notes: get("NOTES") }); });
  return { total: m ? Number(m[2].replace(/,/g, "")) : (cards.length ? cards.length : 0), cards, value: (${BOX} || {}).value };
})()`);

async function search(q) {
  if (!(await openFilters())) throw new Error("Search box not found");
  const box = await pos(BOX);
  tap(box); await sleep(400);
  adb("input", "keyevent", "KEYCODE_MOVE_END");
  adb("input", "keyevent", ...Array(14).fill("KEYCODE_DEL"));
  if (q) adb("input", "text", q);
  adb("input", "keyevent", "KEYCODE_ENTER");
  // wait for the results to change
  for (let i = 0; i < 30; i++) { await sleep(500); const s = await state(); if (s && s.value === q && i >= 3) return s; }
  return state();
}

const found = new Map();
if (existsSync(OUT)) for (const line of readFileSync(OUT, "utf8").replace(/^﻿/, "").split(/\r?\n/).slice(1).filter(Boolean)) {
  const [pk, s, r, st, ...n] = line.split(","); found.set(s + "|" + r, { package: pk, sender: s, recharge: r, status: st, notes: n.join(",") });
}
const cell = (v) => (/[",\n]/.test(String(v ?? "")) ? `"${String(v).replace(/"/g, '""')}"` : String(v ?? ""));
const save = () => writeFileSync(OUT, "﻿" + ["package,sender,recharge,status,notes",
  ...[...found.values()].map((c) => [c.package, c.sender, c.recharge, c.status, c.notes].map(cell).join(","))].join("\r\n"));

let searches = 0;
const queue = ["6"];
const all = await search("");
console.log(`Customers page says ${all.total} in total`);
while (queue.length) {
  const q = queue.shift();
  const s = await search(q); searches++;
  if (s.total > 10 && q.length < 9) { for (let d = 0; d <= 9; d++) queue.unshift(q + String(9 - d)); }
  else { for (const c of s.cards) if (/^\d{6,}$/.test(c.sender)) found.set(c.sender + "|" + c.recharge, c); save(); }
  process.stdout.write(`\r"${q}" → ${s.total}   | ${found.size} customers found | ${searches} searches | queue ${queue.length}     `);
}
save();
await search("");
console.log(`\nDone: ${found.size} customers saved to ${OUT} (page total ${all.total})`);
ws.close(); process.exit(0);

"""
Reads every customer from the other app's "Mobile Customers" page over USB (adb) and saves them to a CSV.

How to use
  1. Plug the phone in (USB debugging on), open the other app on Customers > Mobile Customers, scrolled to the top.
  2. Run:  python tools/export_dire_customers.py            (or add  --serial RRCXA024FLH  if several phones are plugged in)
  3. Don't touch the phone while it runs. It taps "Load more" and scrolls by itself until every customer is read.
  4. Result: dire_customers.csv  (package, sender, recharge, status, notes). Saved as it goes, so it can be re-run to resume.

It only reads the screen and taps "Load more" / scrolls. It changes nothing in the other app.
"""
import argparse, csv, os, re, subprocess, sys, time
import xml.etree.ElementTree as ET

LABELS = {"SENDER", "RECHARGE", "STATUS", "NOTES"}
STATUSES = {"Active", "Inactive", "Blocked", "Disabled"}
NUM = re.compile(r"^\+?\d{6,15}$")


def adb(args, serial, binary=False):
    cmd = ["adb"] + (["-s", serial] if serial else []) + args
    out = subprocess.run(cmd, capture_output=True, timeout=60)
    return out.stdout if binary else out.stdout.decode("utf-8", "replace")


def screen_nodes(serial):
    """Text nodes on screen, top-to-bottom, as (text, x_center, y_center)."""
    adb(["shell", "uiautomator", "dump", "/sdcard/dire_ui.xml"], serial)
    xml = adb(["shell", "cat", "/sdcard/dire_ui.xml"], serial)
    xml = xml[xml.find("<?xml"):] if "<?xml" in xml else xml
    try:
        root = ET.fromstring(xml)
    except ET.ParseError:
        return []
    nodes = []
    for n in root.iter("node"):
        t = (n.get("text") or n.get("content-desc") or "").strip()
        b = re.findall(r"\d+", n.get("bounds", ""))
        if not t or len(b) != 4:
            continue
        x1, y1, x2, y2 = map(int, b)
        nodes.append((t, (x1 + x2) // 2, (y1 + y2) // 2))
    nodes.sort(key=lambda v: (v[2], v[1]))
    return nodes


def parse_cards(nodes):
    """Turns the text sequence into customer cards. Cards cut off at the screen edge are skipped (seen again after scrolling)."""
    texts = [t for t, _, _ in nodes]
    cards = []
    for i, t in enumerate(texts):
        if t.upper() != "SENDER":
            continue
        # Package name = the nearest text above "SENDER" that is not a label or a status badge.
        title = next((texts[j] for j in range(i - 1, max(i - 4, -1), -1)
                      if texts[j].upper() not in LABELS and texts[j] not in STATUSES and not NUM.match(texts[j])), None)
        def after(label, start):
            for k in range(start, min(start + 8, len(texts))):
                if texts[k].upper() == label:
                    return texts[k + 1] if k + 1 < len(texts) and texts[k + 1].upper() not in LABELS else "", k
            return None, start
        # Two columns: SENDER RECHARGE / sender recharge / STATUS NOTES / status notes (order on screen is row by row).
        window = texts[i:i + 10]
        nums = [w for w in window if NUM.match(w)]
        if title is None or len(nums) < 2:
            continue
        status, notes = "", ""
        if "STATUS" in [w.upper() for w in window]:
            s = [w.upper() for w in window].index("STATUS")
            rest = [w for w in window[s + 1:] if w.upper() not in LABELS]
            status = rest[0] if rest else ""
            notes = rest[1] if len(rest) > 1 else ""
            if notes.upper() == "SENDER" or NUM.match(notes):
                notes = ""
        else:
            continue  # bottom of the card is off-screen
        cards.append({"package": title, "sender": nums[0], "recharge": nums[1], "status": status, "notes": notes})
    return cards


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--serial", default=None)
    ap.add_argument("--out", default="dire_customers.csv")
    args = ap.parse_args()

    size = re.findall(r"(\d+)x(\d+)", adb(["shell", "wm", "size"], args.serial))
    if not size:
        sys.exit("Phone not found — check the USB cable and USB debugging.")
    w, h = map(int, size[-1])

    seen, rows = set(), []
    if os.path.exists(args.out):
        with open(args.out, encoding="utf-8-sig") as f:
            for r in csv.DictReader(f):
                seen.add((r["sender"], r["recharge"])); rows.append(r)
        print(f"Resuming: {len(rows)} already saved")

    def save():
        with open(args.out, "w", newline="", encoding="utf-8-sig") as f:  # utf-8-sig opens cleanly in Excel
            wr = csv.DictWriter(f, fieldnames=["package", "sender", "recharge", "status", "notes"])
            wr.writeheader(); wr.writerows(rows)

    total, idle = None, 0
    while True:
        nodes = screen_nodes(args.serial)
        new = 0
        for c in parse_cards(nodes):
            key = (c["sender"], c["recharge"])
            if key not in seen:
                seen.add(key); rows.append(c); new += 1
        for t, _, _ in nodes:
            m = re.match(r"^(\d+)\s*/\s*(\d+)$", t)
            if m:
                total = int(m.group(2))
        if new:
            save()
        print(f"\r{len(rows)} customers read" + (f" of {total}" if total else "") + "   ", end="", flush=True)
        if total and len(rows) >= total:
            break

        load = next(((x, y) for t, x, y in nodes if t.lower() == "load more"), None)
        if load:
            adb(["shell", "input", "tap", str(load[0]), str(load[1])], args.serial)
            time.sleep(2.5)  # wait for the next page to load
            idle = 0
            continue
        idle = idle + 1 if new == 0 else 0
        if idle >= 6:  # nothing new after several scrolls and no "Load more" → end of the list
            break
        # Scroll about half a screen so every card is fully visible at least once.
        adb(["shell", "input", "swipe", str(w // 2), str(int(h * 0.72)), str(w // 2), str(int(h * 0.38)), "450"], args.serial)
        time.sleep(0.8)

    save()
    print(f"\nDone: {len(rows)} customers saved to {os.path.abspath(args.out)}"
          + (f" (the app says {total})" if total else ""))


if __name__ == "__main__":
    main()

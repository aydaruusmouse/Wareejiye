"""
Reads the eDahab (DahabPlus) "Exchangers" list from the phone over adb and saves name + number to Excel.

Use: open DahabPlus on the phone at the Exchangers page (top of the list), plug the phone in by USB, then run
    python tools/edahab_exchangers.py               -> edahab_exchangers.xlsx
    python tools/edahab_exchangers.py out.xlsx
It reads the screen, scrolls down, and repeats until no new exchanger appears.
"""
import os, re, subprocess, sys, time
import xml.etree.ElementTree as ET

ADB = os.environ.get("ADB") or os.path.expandvars(r"%LOCALAPPDATA%\Android\Sdk\platform-tools\adb.exe")
if not os.path.exists(ADB):
    ADB = "adb"
NUMBER = re.compile(r"^\+?\d[\d\s]{6,14}$")
SKIP = {"Exchangers", "Favorited Exchanger", "Search...", "DahabPlus", "Source of funds", "Exchanger Number"}


def adb(*args):
    try:
        return subprocess.run([ADB, *args], capture_output=True, timeout=25).stdout
    except subprocess.TimeoutExpired:
        print("  (screen read timed out, retrying)", flush=True)
        return b""


def screen_texts():
    """Texts on screen, top to bottom, from the accessibility dump."""
    adb("shell", "uiautomator", "dump", "/sdcard/edahab_dump.xml")
    xml = adb("exec-out", "cat", "/sdcard/edahab_dump.xml").decode("utf-8", "ignore")
    xml = xml[xml.find("<?xml"):] if "<?xml" in xml else xml
    out = []
    try:
        root = ET.fromstring(xml)
    except ET.ParseError:
        return []
    for n in root.iter("node"):
        t = (n.get("text") or n.get("content-desc") or "").strip()
        b = re.findall(r"\d+", n.get("bounds", ""))
        if t and len(b) == 4:
            # DahabPlus (Flutter) puts "NAME\nNUMBER" in one field: split it into lines.
            for k, line in enumerate(t.splitlines()):
                if line.strip():
                    out.append((int(b[1]), int(b[0]), k, line.strip()))
    out.sort()
    return [t for *_, t in out]


def pairs(texts):
    """A name followed by its number. Favorites show the number as the name — kept too."""
    found = []
    for i, t in enumerate(texts):
        if NUMBER.match(t) and i > 0:
            name = texts[i - 1]
            if name in SKIP:
                continue
            found.append((name, re.sub(r"\D", "", t)))
    return found


def screen_size():
    m = re.search(rb"(\d+)x(\d+)", adb("shell", "wm", "size"))
    return (int(m.group(1)), int(m.group(2))) if m else (1080, 2340)


def main():
    out = sys.argv[1] if len(sys.argv) > 1 else "edahab_exchangers.xlsx"
    w, h = screen_size()
    seen, rows, still = set(), [], 0
    while still < 3:
        new = 0
        for name, num in pairs(screen_texts()):
            if num not in seen:
                seen.add(num); rows.append((name, num)); new += 1
                print(f"{len(rows):4}  {name}  {num}", flush=True)
        still = still + 1 if new == 0 else 0
        adb("shell", "input", "swipe", str(w // 2), str(int(h * 0.80)), str(w // 2), str(int(h * 0.35)), "600")
        time.sleep(1.2)

    try:
        from openpyxl import Workbook
        from openpyxl.styles import Font
        wb = Workbook(); ws = wb.active; ws.title = "Exchangers"
        ws.append(["#", "Name", "Number"])
        for c in ws[1]: c.font = Font(bold=True)
        for i, (name, num) in enumerate(rows, 1):
            ws.append([i, name, num])
            ws.cell(row=i + 1, column=3).number_format = "@"   # keep as text
        ws.column_dimensions["B"].width = 38; ws.column_dimensions["C"].width = 16
        wb.save(out)
    except ImportError:
        import csv
        out = os.path.splitext(out)[0] + ".csv"
        with open(out, "w", newline="", encoding="utf-8-sig") as f:
            csv.writer(f).writerows([("Name", "Number"), *rows])
    print(f"\nSaved {len(rows)} exchangers to {os.path.abspath(out)}")


if __name__ == "__main__":
    main()

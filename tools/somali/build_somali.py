"""
Somali (Somaliland) app text: one Excel to edit, one file the app reads.

  python tools/somali/build_somali.py excel   en.json so.txt  -> tools/somali/Wareejiye-Somali.xlsx  (first build)
  python tools/somali/build_somali.py app                       -> android/app/src/main/assets/somali.tsv (from the Excel)

Edit only the "Somali (Somaliland)" column in the Excel, then run the "app" step and rebuild the APK.
A blank Somali cell keeps the English text on screen.
"""
import sys, os, json
from openpyxl import Workbook, load_workbook
from openpyxl.styles import Font, PatternFill, Alignment
from openpyxl.worksheet.table import Table, TableStyleInfo

HERE = os.path.dirname(os.path.abspath(__file__))
XLSX = os.path.join(HERE, "Wareejiye-Somali.xlsx")
TSV = os.path.join(HERE, "..", "..", "android", "app", "src", "main", "assets", "somali.tsv")
PAGE_NAMES = {  # file name -> page as the operator knows it
    "login": "Sign in", "Login": "Sign in", "change_password": "Change password", "ChangePassword": "Change password",
    "main": "Main screen", "Main": "Main screen", "onboarding": "Welcome", "Onboarding": "Welcome", "Permissions": "Permissions",
    "renew": "Renew subscription", "Renew": "Renew subscription", "dashboard": "Home", "Dashboard": "Home",
    "transactions": "Orders", "Transactions": "Orders", "transaction": "Orders", "filter_sheet": "Orders (filter)",
    "transaction_detail": "Order details", "TransactionDetail": "Order details", "bottom_sheet_transaction": "Order details",
    "NewOrder": "New order", "customer": "Customers", "Customer": "Customers", "Customers": "Customers", "CustomersHub": "Customers",
    "CustomerHistory": "Customer history", "CustomerLookup": "Customer lookup", "BlockedCustomers": "Blocked customers",
    "DialogForms": "Forms (add / edit)", "FormDialog": "Forms (add / edit)", "FormDialogUi": "Forms (add / edit)", "form": "Forms (add / edit)", "form_sheet": "Forms (add / edit)",
    "ExchangeRates": "Exchange rates", "more": "Settings", "Settings": "Settings", "profile": "Profile", "Profile": "Profile",
    "support": "Support", "Support": "Support", "MessagingFragments": "SMS / Messages", "Reports": "Reports",
    "devices": "SIMs & devices", "Devices": "SIMs & devices", "DevicesHub": "SIMs & devices", "device": "SIMs & devices", "manage_device": "SIMs & devices",
    "sim_route": "SIMs & devices", "SimRoutes": "SIMs & devices", "register_sims": "SIMs & devices", "RegisterSims": "SIMs & devices", "DeviceCard": "SIMs & devices",
    "Providers": "Providers", "invoices": "Invoices", "Invoices": "Invoices", "bottom_nav_menu": "Menu", "drawer_menu": "Menu", "header": "Menu",
    "strings": "Shared / system", "ussd_running": "Sending screen", "StatusColors": "Order status", "ListHeader": "Lists",
}

def norm(t): return t.replace("&amp;", "&")

def excel(en_json, so_txt):
    rows = json.load(open(en_json, encoding="utf-8"))
    so = {}
    for line in open(so_txt, encoding="utf-8"):
        if "\t" in line:
            i, t = line.rstrip("\n").split("\t", 1); so[int(i)] = t
    wb = Workbook(); ws = wb.active; ws.title = "Words"
    ws.append(["#", "Page", "English (on screen now)", "Somali (Somaliland)", "Note"])
    for i, (pages, en) in enumerate(rows):
        names = []
        for p in pages.split(" / "):
            n = PAGE_NAMES.get(p, p)
            if n not in names: names.append(n)
        t = so.get(i)
        note = ""
        if t is None: t, note = "", "Technical setting — kept in English"
        elif t == "=": t, note = "", "Name / format — kept as is"
        ws.append([i + 1, ", ".join(names), norm(en), norm(t), note])
    for c in ws[1]: c.font = Font(bold=True, color="FFFFFF"); c.fill = PatternFill("solid", fgColor="0F766E")
    for col, w in zip("ABCDE", (6, 26, 60, 60, 30)): ws.column_dimensions[col].width = w
    for r in ws.iter_rows(min_row=2):
        for c in r: c.alignment = Alignment(wrap_text=True, vertical="top")
        r[3].fill = PatternFill("solid", fgColor="ECFDF5")
    ws.freeze_panes = "C2"
    tab = Table(displayName="Words", ref=f"A1:E{ws.max_row}")
    tab.tableStyleInfo = TableStyleInfo(name="TableStyleLight9", showRowStripes=False)
    ws.add_table(tab)
    h = wb.create_sheet("How to use")
    for line in ["How to change the app's Somali text",
                 "1. Edit only column D (Somali). Leave column C (English) exactly as it is: the app finds each text by it.",
                 "2. A blank Somali cell keeps the English on screen.",
                 "3. Filter column B to work page by page.",
                 "4. Save, send the file back, and the app is rebuilt with your words.",
                 "Texts that include a live value (a number, a name, an amount) are not in this list yet."]:
        h.append([line])
    h["A1"].font = Font(bold=True, size=14); h.column_dimensions["A"].width = 110
    wb.save(XLSX); print("Excel:", XLSX, ws.max_row - 1, "rows")

def app():
    ws = load_workbook(XLSX)["Words"]
    out, n = [], 0
    for r in ws.iter_rows(min_row=2, values_only=True):
        en, so = (r[2] or "").strip(), (r[3] or "").strip()
        if en and so and so != en:
            out.append(en.replace("\t", " ").replace("\n", " ") + "\t" + so.replace("\t", " ").replace("\n", " ")); n += 1
    os.makedirs(os.path.dirname(TSV), exist_ok=True)
    open(TSV, "w", encoding="utf-8", newline="\n").write("\n".join(out) + "\n")
    print("App file:", os.path.normpath(TSV), n, "translations")

if __name__ == "__main__":
    excel(sys.argv[2], sys.argv[3]) if sys.argv[1] == "excel" else app()

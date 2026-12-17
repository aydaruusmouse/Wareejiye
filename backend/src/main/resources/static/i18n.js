// English / Somali switch for the admin and business portals.
// The pages are written in English; when Somali is chosen every visible text, placeholder and tooltip that has a
// Somali version is swapped in place (also text drawn later, watched with a MutationObserver).
(() => {
  const LANG_KEY = "tt_lang";
  const lang = () => localStorage.getItem(LANG_KEY) || "en";

  const SO = {
    // ---- menu, pages, general
    "Menu": "Menu", "Settings": "Habaynta", "Finance": "Maaliyadda", "Administration": "Maamulka",
    "Dashboard": "Guudmar", "Businesses": "Ganacsiyada", "Business": "Ganacsi", "Business details": "Faahfaahinta ganacsiga",
    "Payments": "Lacag-bixinnada", "Reports": "Warbixinnada", "Referrals": "Martiqaadyada", "Configuration": "Habaynta",
    "Plans": "Qorshayaasha", "Activity log": "Diiwaanka dhaqdhaqaaqa", "Users & Roles": "Isticmaalayaasha & Doorarka",
    "Company Expenses": "Kharashaadka Shirkadda", "Accounting": "Xisaabaadka", "Customers": "Macaamiisha", "Orders": "Dalabaadka",
    "Packages": "Xirmooyinka", "Phone requests": "Codsiyada taleefanka", "Team": "Kooxda", "Notifications": "Ogeysiisyada",
    "Dark mode": "Habka mugdiga", "Light mode": "Habka iftiinka", "Dark": "Mugdi", "Light": "Iftiin", "System": "Nidaamka", "Theme": "Muuqaalka",
    "Workspace theme": "Muuqaalka goobta", "Change my password": "Beddel furahayga", "Two-step login": "Galitaan laba-tallaabo",
    "Sign out": "Ka bax", "Sign out everywhere": "Ka bax meel walba", "Sign out everywhere?": "Ka bax meel walba?", "Sign in": "Gal",
    "Signed in": "Waa la galay", "Signed out": "Waa laga baxay", "Hello": "Haye", "Welcome back": "Ku soo dhawoow",
    "Loading…": "Waa la soo rarayaa…", "Saving…": "Waa la kaydinayaa…", "Search…": "Raadi…", "Refresh": "Cusboonaysii",
    "Features": "Adeegyada", "Services": "Adeegyada", "How it works": "Sida ay u shaqeyso", "See the features": "Eeg adeegyada",

    // ---- buttons & actions
    "Save": "Kaydi", "Cancel": "Jooji", "Close": "Xir", "Confirm": "Xaqiiji", "Delete": "Tirtir", "Edit": "Wax ka beddel",
    "Approve": "Ansixi", "Reject": "Diid", "Reset": "Dib u celi", "Send": "Dir", "Show": "Muuji", "Clear": "Nadiifi", "Done": "Dhammaad",
    "Assign": "U qoondee", "Suspend": "Hakad geli", "Reverse": "Dib u rogo", "Withdraw": "La bax", "Install": "Ku shub", "Share": "La wadaag",
    "Export CSV": "Soo saar CSV", "⬇ CSV": "⬇ CSV", "⬇ Excel": "⬇ Excel", "🖨 Print": "🖨 Daabac", "Print / PDF": "Daabac / PDF",
    "+ Add business": "+ Ku dar ganacsi", "+ Record payment": "+ Diiwaangeli lacag", "+ Add plan": "+ Ku dar qorshe", "+ Add user": "+ Ku dar isticmaale",
    "+ New role": "+ Door cusub", "+ New expense": "+ Kharash cusub", "+ New monthly cost": "+ Kharash bille ah oo cusub", "+ Journal entry": "+ Qoraal xisaabeed",
    "+ New account": "+ Akoon cusub", "+ Add line": "+ Ku dar sadar", "+ Top up": "+ Ku shub", "+ Register customer": "+ Diiwaangeli macmiil",
    "Save rate": "Kaydi sicirka", "Save roles": "Kaydi doorarka", "Save settings": "Kaydi habaynta", "Save payment numbers": "Kaydi lambarrada lacag-bixinta",
    "Save periods & reminders": "Kaydi mudooyinka & xasuusinta", "Send for approval": "U dir ansixin", "Record transfer": "Diiwaangeli wareejin",
    "Post entry": "Dhig qoraalka", "Bill renewal": "Biil cusboonaysiin", "Bill": "Biil", "Allow portal": "Oggolow bogga",
    "Allow business portal": "Oggolow bogga ganacsiga", "Turn off business portal": "Dami bogga ganacsiga", "Reset app password": "Dib u deji furaha app-ka",
    "Reset password": "Dib u deji furaha", "Delete business": "Tirtir ganacsiga", "Delete payment": "Tirtir lacag-bixinta", "Delete role": "Tirtir doorka",
    "Activate business": "Hawlgeli ganacsiga", "Suspend business": "Hakad geli ganacsiga", "Set float": "Deji lacagta sanduuqa", "Top up": "Ku shub",
    "Transfer": "Wareeji", "View all": "Eeg dhammaan", "Open full report →": "Fur warbixinta oo dhan →", "More ▾": "Wax badan ▾",
    "Send a bundle": "Dir xirmo", "Register a customer": "Diiwaangeli macmiil", "Register": "Diiwaangeli", "Add user": "Ku dar isticmaale",
    "Add role": "Ku dar door", "Change password": "Beddel furaha", "Block user": "Xannib isticmaalaha", "Unblock user": "Ka qaad xannibaadda",

    // ---- table headings & fields
    "Name": "Magaca", "Full name": "Magaca oo buuxa", "Phone": "Taleefanka", "Contact phone": "Taleefanka xiriirka", "Email (can sign in with it)": "Iimayl (waa lagu geli karaa)",
    "Plan": "Qorshaha", "Status": "Xaaladda", "State": "Xaaladda", "Expires": "Wuxuu dhacayaa", "App user": "Isticmaalaha app-ka", "Phone app": "App-ka taleefanka",
    "Balance": "Haraaga", "Amount": "Lacagta", "Amount *": "Lacagta *", "Currency": "Lacag-nooca", "Method": "Habka", "Date": "Taariikhda", "Date *": "Taariikhda *",
    "Time": "Waqtiga", "When": "Goorma", "Who": "Yaa", "Action": "Ficil", "Actions": "Ficillo", "Detail": "Faahfaahin", "Note": "Qoraal", "Notes": "Qoraallo",
    "Reference": "Tixraac", "Ref": "Tixraac", "Reference / receipt no.": "Tixraac / lambarka rasiidka", "Receipt / reference no.": "Rasiidka / lambarka tixraaca",
    "Description": "Sharraxaad", "Description *": "Sharraxaad *", "Category": "Qaybta", "Category *": "Qaybta *", "Paid from": "Laga bixiyay", "Paid from *": "Laga bixiyay *",
    "Paid to": "Loo bixiyay", "Sender": "Diraha", "Recharge": "Ku-shubid", "Recharge number": "Lambarka ku-shubidda", "Service": "Adeegga", "Bundle": "Xirmo", "Bundles": "Xirmooyin",
    "Package": "Xirmo", "Package category": "Qaybta xirmada", "Preferred category": "Qaybta la doorbiday", "Price": "Qiimaha", "Total": "Wadarta", "Type": "Nooca",
    "Code": "Koodh", "Account": "Akoon", "Debit": "Deyn (Dr)", "Credit": "Amaah (Cr)", "Line note": "Qoraal sadar", "User": "Isticmaale", "Users": "Isticmaalayaal",
    "Role": "Doorka", "Roles": "Doorarka", "Permissions": "Oggolaanshaha", "Username": "Magaca isticmaalaha", "Password": "Furaha", "Current password": "Furaha hadda",
    "New password": "Furaha cusub", "New password again": "Furaha cusub mar kale", "Last sign-in": "Galitaankii ugu dambeeyay", "Last sync": "Isku-dhafkii ugu dambeeyay",
    "Customer": "Macmiil", "Customer phone": "Taleefanka macmiilka", "Customer name": "Magaca macmiilka", "Phones": "Taleefannada", "Phone number": "Lambarka taleefanka",
    "Transactions": "Dhaqdhaqaaqyada", "Summary": "Kooban", "Subscriptions": "Rukummada", "Wallet": "Boorsada", "Receipt": "Rasiid", "Reason": "Sababta",
    "Yearly price": "Qiimaha sanadka", "Yearly price (USD)": "Qiimaha sanadka (USD)", "Phones allowed": "Taleefannada la oggol yahay", "Plan name": "Magaca qorshaha",
    "Free trial days": "Maalmaha tijaabada bilaashka ah", "App username (blank = from name)": "Magaca app-ka (bannaan = magaca)", "Days to add (blank = from yearly price)": "Maalmo lagu daro (bannaan = qiimaha sanadka)",
    "Expiry date and time (sending stops then)": "Taariikhda iyo saacadda dhicitaanka (diristu way joogsanaysaa)", "Referral code": "Koodhka martiqaadka", "Referred by": "Waxaa keenay",

    // ---- statuses
    "Active": "Firfircoon", "Inactive": "Aan firfircoonayn", "Pending": "Sugaya", "Paid": "La bixiyay", "Paid up": "Wax lagu leeyahay ma jiro", "Failed": "Fashilmay",
    "Success": "Guul", "Successful": "Guulaystay", "Unsuccessful": "Aan guulaysan", "Delivered": "La gaarsiiyay", "Processing": "Socda", "Scheduled": "La qorsheeyay",
    "Waiting": "Sugaya", "Cancelled": "La joojiyay", "Invalid": "Khaldan", "Expired": "Dhacay", "Expiring": "Dhacaya dhawaan", "Suspended": "Hakad", "Blocked": "Xannibay",
    "Approved": "La ansixiyay", "Rejected": "La diiday", "Awaiting approval": "Sugaya ansixin", "Requested": "La codsaday", "Marked paid": "Lagu calaamadeeyay la bixiyay",
    "Unassigned": "Aan la qoondayn", "Sent": "La diray", "Paused": "Hakad", "Switched off": "Dami", "Reversed": "Dib loo rogay", "Off": "Dami", "On": "Shid",
    "All": "Dhammaan", "All statuses": "Xaalad walba", "All states": "Xaalad walba", "All businesses": "Ganacsi walba", "All payments": "Lacag-bixin walba", "None yet": "Weli ma jiro",

    // ---- periods
    "Today": "Maanta", "7 days": "7 maalmood", "30 days": "30 maalmood", "90 days": "90 maalmood", "This week": "Toddobaadkan", "This month": "Bishan",
    "Last month": "Bishii hore", "This year": "Sannadkan", "Custom": "Gaar ah", "Day": "Maalin", "Month": "Bil", "Year": "Sannad", "From": "Laga bilaabo", "To": "Ilaa",

    // ---- dashboard & reports
    "Business performance": "Waxqabadka ganacsiga", "Subscription income": "Dakhliga rukummada", "Bundle sales": "Iibka xirmooyinka", "Transfers": "Wareejinno",
    "Success rate": "Heerka guusha", "Customers served": "Macaamiisha loo adeegay", "New businesses": "Ganacsiyo cusub", "Active businesses": "Ganacsiyada firfircoon",
    "Referral rewards": "Abaalmarinta martiqaadka", "Income": "Dakhli", "Sales": "Iib", "Total sales": "Iibka guud", "Sales by day": "Iibka maalinlaha ah",
    "Transfers by status": "Wareejinnada xaaladdooda", "Top bundles": "Xirmooyinka ugu sarreeya", "Top packages": "Xirmooyinka ugu iibka badan",
    "Recent payments": "Lacag-bixinnadii ugu dambeeyay", "Nothing expiring soon": "Wax dhacaya dhawaan ma jiro", "Pending, expiring & expired": "Sugaya, dhacaya & dhacay",
    "Business leaderboard": "Kala horreynta ganacsiyada", "Reseller balance": "Haraaga iibiyaha", "Income by method": "Dakhliga habka", "Trend": "Isbeddel",
    "Unassigned payments": "Lacag-bixinno aan la qoondayn", "Phones online": "Taleefannada khadka ku jira", "Phone online": "Taleefanku waa khadka", "Phone offline": "Taleefanku khadka kama jiro",

    // ---- configuration
    "Dollar rate": "Sicirka doollarka", "Payment collector": "Qabtaha lacagta", "Renewal payment numbers": "Lambarrada lacag-bixinta cusboonaysiinta",
    "Renewal periods & reminders": "Mudooyinka cusboonaysiinta & xasuusinta", "ZAAD merchant number": "Lambarka ganacsadaha ZAAD", "eDahab merchant number": "Lambarka ganacsadaha eDahab",
    "ZAAD pay code": "Koodhka lacag-bixinta ZAAD", "eDahab pay code": "Koodhka lacag-bixinta eDahab", "1 month price": "Qiimaha 1 bil", "6 months price": "Qiimaha 6 bilood",
    "Grace days after expiry": "Maalmaha fursadda kadib dhicitaanka", "Reminder starts": "Xasuusintu way bilaabataa", "Reminder time": "Waqtiga xasuusinta",
    "General": "Guud", "Subscription plans": "Qorshayaasha rukunka", "still sending": "wali way diraysaa", "days before expiry": "maalmood ka hor dhicitaanka",

    // ---- referrals
    "Withdrawals": "La-baxyada", "Referral codes": "Koodhadhka martiqaadka", "Program settings": "Habaynta barnaamijka", "Program": "Barnaamijka", "Reward": "Abaalmarin",
    "Rules": "Xeerarka", "Fixed amount": "Lacag go'an", "% of first payment": "% lacag-bixinta koowaad", "Reward per business": "Abaalmarinta ganacsi kasta",
    "Reward percentage": "Boqolleyda abaalmarinta", "New business must pay at least": "Ganacsiga cusub waa inuu bixiyaa ugu yaraan",
    "Max rewards per business per month": "Abaalmarinta ugu badan ee ganacsi bishii", "Welcome days for the new business": "Maalmaha soo dhawaynta ganacsiga cusub",
    "Smallest withdrawal": "La-baxa ugu yar", "0 = any payment counts": "0 = lacag kasta waa la xisaabiyaa", "0 = no limit": "0 = xad ma leh",
    "Referral rewards (when off, codes still work but no reward is given)": "Abaalmarinta martiqaadka", "When off, codes still work but no reward is given": "Marka la damiyo, koodhadhku way shaqeeyaan laakiin abaalmarin lama bixiyo",
    "Unsaved changes": "Isbeddello aan la kaydin",

    // ---- users & roles, security
    "Portal users": "Isticmaalayaasha bogga", "Roles & permissions": "Doorarka & oggolaanshaha", "Pick a role to edit what it may do": "Dooro door si aad u beddesho waxa uu samayn karo",
    "Pick a role to see or change what it may do": "Dooro door si aad u aragto ama u beddesho waxa uu samayn karo", "Role name": "Magaca doorka",
    "Roles saved": "Doorarka waa la kaydiyay", "Roles saved — they apply right away": "Doorarka waa la kaydiyay — isla markiiba way dhaqan galaan",
    "Permissions saved": "Oggolaanshaha waa la kaydiyay", "Password changed": "Furaha waa la beddelay", "Password set": "Furaha waa la dejiyay", "User added": "Isticmaale waa lagu daray",
    "Confirm it's you": "Xaqiiji inaad adigu tahay", "Your password": "Furahaaga", "No alerts": "Digniino ma jiraan",
    "Every browser where you are signed in — including this one — is signed out.": "Biraawsar kasta oo aad ku jirto — kan ku jira — waa laga saarayaa.",

    // ---- finance
    "Spent this month": "Lagu kharash gareeyay bishan", "Approved expenses": "Kharashaadka la ansixiyay", "Top categories this month": "Qaybaha ugu sarreeya bishan",
    "Including this month's monthly costs": "Oo ay ku jiraan kharashaadka bisha", "No approved expenses yet this month.": "Bishan weli kharash la ansixiyay ma jiro.",
    "Expenses": "Kharashaadka", "Monthly costs": "Kharashaadka bilaha", "Petty cash & transfers": "Lacagta yar & wareejinnada", "No expenses here": "Halkan kharash ma jiro",
    "Enter one with “New expense”.": "Ku dar mid adigoo isticmaalaya “Kharash cusub”.", "Entered / decided": "Gelisay / go'aamisay",
    "New company expense": "Kharash cusub oo shirkadda", "Move money between accounts": "U wareeji lacag akoonnada dhexdooda", "New monthly cost": "Kharash bille ah oo cusub",
    "Edit monthly cost": "Wax ka beddel kharashka bisha", "Receipt photo or PDF (recommended)": "Sawirka rasiidka ama PDF (waa lagu talinayaa)",
    "Shop, person or company": "Dukaan, qof ama shirkad", "e.g. Fuel for site visits": "tus. Shidaal booqashooyinka", "Choose category…": "Dooro qaybta…",
    "Choose account…": "Dooro akoonka…", "Choose…": "Dooro…", "Day of month (1–28)": "Maalinta bisha (1–28)", "Starting": "Laga bilaabo", "Last created": "Mid ugu dambeeyay",
    "Transfers between accounts": "Wareejinnada akoonnada", "Moving money is not income or an expense": "Wareejinta lacagtu ma aha dakhli ama kharash",
    "How petty cash works": "Sida lacagta yari u shaqeyso", "Petty cash · USD": "Lacagta yar · USD", "No transfers yet": "Weli wareejin ma jirto",
    "Overview": "Guudmar", "Journal": "Buugga maalinlaha", "Account ledger": "Buugga akoonka", "Trial balance": "Isu-dheellitirka tijaabada", "Profit & loss": "Faa'iido & khasaare",
    "Balance sheet": "Xaashida haraaga", "Chart of accounts": "Liiska akoonnada", "Reconciliation": "Isu-waafajin", "Cash-up": "Tirinta lacagta", "Month-end close": "Xiritaanka dhammaadka bisha",
    "Ledger checks": "Hubinta buugga", "Agrees": "Waa is le'eg yihiin", "Differs": "Way kala duwan yihiin", "Balanced": "Isu dheellitiran", "Out of balance": "Isu dheellitirnayn",
    "Opening balance": "Haraaga furitaanka", "Closing balance": "Haraaga xiritaanka", "Journal entry": "Qoraal xisaabeed", "Search entries": "Raadi qoraallada",
    "No entries in this period": "Mudadan qoraal ma jiro", "not balanced": "isu dheellitirnayn", "✓ balanced": "✓ isu dheellitiran", "Entry posted": "Qoraalka waa la dhigay",
    "Count the cash": "Tiri lacagta", "Past cash-ups": "Tirintii hore", "Past reconciliations": "Isu-waafajintii hore", "Counted": "La tiriyay", "Books": "Buugaagta",
    "Difference": "Farqiga", "Checks": "Hubinno", "Close the books": "Xir buugaagta", "Close through": "Xir ilaa", "Books closed through:": "Buugaagta waa la xiray ilaa:",
    "Transfer recorded": "Wareejinta waa la diiwaangeliyay", "Sent for approval": "Waxaa loo diray ansixin", "Approved and posted to the books": "Waa la ansixiyay oo buugaagta lagu dhigay",
    "Why is it rejected?": "Maxaa loo diiday?", "Reject expense": "Diid kharashka", "Petty cash float": "Lacagta sanduuqa yar", "Saved": "Waa la kaydiyay",
    "New account": "Akoon cusub", "Edit account": "Wax ka beddel akoonka", "Code (4 digits)": "Koodh (4 god)", "Ledger": "Buugga",

    // ---- roles, placeholders, misc
    "Owner": "Milkiile", "Administrator": "Maamule", "Staff": "Shaqaale", "Finance": "Maaliyadda", "Viewer (read only)": "Daawade (akhris kaliya)",
    "Manager": "Maareeye", "Cashier": "Khasnaji", "Viewer": "Daawade", "Menu": "Liiska", "rows": "safaf", "never": "weligeed", "never synced": "weligeed lama isku dhafin",
    "Search businesses, owners, phone numbers…": "Raadi ganacsiyo, milkiilayaal, lambarro…", "Search business, owner or phone": "Raadi ganacsi, milkiile ama taleefan",
    "Expense no., description, payee or receipt no.": "Lambarka kharashka, sharraxaad, loo bixiyay ama rasiid", "Find a customer by phone or name…": "Ka raadi macmiil taleefan ama magac…",
    "Search amount, method, payer or reference": "Raadi lacag, hab, bixiye ama tixraac", "Search who, action or detail": "Raadi qofka, ficilka ama faahfaahinta",
    "Search sender, recharge or bundle": "Raadi diraha, ku-shubidda ama xirmada", "Search… (tip: status:failed, who:khalid)": "Raadi… (tusaale: status:failed, who:khalid)",
    "The company's own running costs: salaries, office rent, utilities, fuel and petty cash. Each expense is approved by a second person, then posted to the books.":
      "Kharashaadka joogtada ah ee shirkadda: mushaharka, kirada xafiiska, korontada, shidaalka iyo lacagta yar. Kharash kasta waxaa ansixiya qof labaad, kadibna buugaagta ayaa lagu dhigaa.",
    "A running cost of the company: salaries, rent, fuel, internet… It is posted to the books once someone else approves it.":
      "Kharash joogto ah oo shirkadda: mushahar, kiro, shidaal, internet… Buugaagta waxaa lagu dhigaa marka qof kale ansixiyo.",
    "Double-entry books built automatically from business payments, subscription billing, referral rewards and approved expenses. Add other company costs as journal entries.":
      "Buugaag laba-geli ah oo si toos ah looga dhisay lacag-bixinnada ganacsiyada, biilasha rukunka, abaalmarinta martiqaadka iyo kharashaadka la ansixiyay. Kharashaadka kale ku dar qoraal xisaabeed.",
    "For example: top up petty cash from the bank, or bank the cash collected. It is not income or an expense.":
      "Tusaale: ka buuxi lacagta yar bangiga, ama bangiga dhig lacagta la ururiyay. Ma aha dakhli ama kharash.",
    "USD": "USD", "SLSH": "SLSH", "Cash": "Lacag caddaan ah", "Bank": "Bangi",
    // ---- business portal
    "Phone requests": "Codsiyada taleefanka", "Asked": "La weydiiyay", "Request": "Codsi", "By": "Qofka", "Result": "Natiijo", "Updated": "La cusboonaysiiyay",
    "Registered": "La diiwaangeliyay", "Last order": "Dalabkii ugu dambeeyay", "Orders today": "Dalabaadka maanta", "Sales today": "Iibka maanta",
    "Waiting for the phone": "Sugaya taleefanka", "Team users": "Isticmaalayaasha kooxda", "Add a team user": "Ku dar isticmaale kooxda",
    "Request sent to the phone": "Codsiga waxaa loo diray taleefanka", "User blocked": "Isticmaalaha waa la xannibay", "User unblocked": "Xannibaadda waa laga qaaday",
    "Nothing here yet": "Weli halkan waxba ma jiraan", "No customers yet": "Weli macaamiil ma jiraan", "No requests yet": "Weli codsi ma jiro", "No packages yet": "Weli xirmo ma jirto",
    "Active bundles on your phone": "Xirmooyinka firfircoon ee taleefankaaga", "Latest 500 orders from your phone": "500-ka dalab ee ugu dambeeyay taleefankaaga",
    "People who can sign in to this business portal": "Dadka geli kara bogga ganacsigan", "Users": "Isticmaalayaal",
    "Recharge number (where bundles go)": "Lambarka ku-shubidda (halka xirmadu aaddo)", "Same as phone if blank": "Taleefanka oo kale haddii uu bannaan yahay",
    "Note (optional)": "Qoraal (ikhtiyaari)", "phone app login": "galitaanka app-ka taleefanka", "You": "Adiga",
  };

  // i18n/somali.csv (English,Somali — edit it in Excel) overrides the words above. Blank Somali cells are skipped.
  function loadSheet() {
    if (lang() !== "so") return;
    try {
      const me = document.currentScript && document.currentScript.src;
      const x = new XMLHttpRequest(); x.open("GET", new URL("i18n/somali.csv", me || location.href), false); x.send();
      if (x.status !== 200) return;
      const text = x.responseText.replace(/^\uFEFF/, "");
      const sep = /^[^\r\n]*;/.test(text) && !/^[^\r\n]*,/.test(text) ? ";" : ",";
      const rows = []; let row = [], f = "", q = false;
      for (let i = 0; i < text.length; i++) {
        const c = text[i];
        if (q) { if (c === '"') { if (text[i + 1] === '"') { f += '"'; i++; } else q = false; } else f += c; }
        else if (c === '"') q = true;
        else if (c === sep) { row.push(f); f = ""; }
        else if (c === "\n" || c === "\r") { if (c === "\r" && text[i + 1] === "\n") i++; row.push(f); rows.push(row); row = []; f = ""; }
        else f += c;
      }
      if (f || row.length) { row.push(f); rows.push(row); }
      rows.slice(1).forEach(([en, so]) => { en = (en || "").trim(); so = (so || "").trim(); if (en && so) SO[en] = so; });
    } catch (e) { /* keep the built-in words */ }
  }
  loadSheet();

  const LOW = Object.fromEntries(Object.entries(SO).map(([k, v]) => [k.toLowerCase(), v]));
  Object.assign(LOW, { "awaiting approval": "sugaya ansixin", "pending": "sugaya", "active": "firfircoon", "expired": "dhacay", "expiring": "dhacaya", "grace": "fursad",
    "suspended": "hakad", "approved": "la ansixiyay", "rejected": "la diiday", "on": "shid", "paused": "hakad", "blocked": "xannibay", "off": "dami" });
  // Text that starts with a known English phrase followed by details ("Hello, Khalid 👋", "Owes $120.00 due").
  const PREFIX = [
    [/^Hello, /, "Haye, "], [/^Hello /, "Haye "], [/ due$/, " lagu leeyahay"], [/ advance$/, " horay loo bixiyay"],
    [/^Search /, "Raadi "], [/ left$/, " ka harsan"], [/^expired (.*) ago$/, "dhacay $1 kahor"], [/(\d+) days? /, "$1 maalmood "],
    [/^Phone last seen /, "Taleefanka waxaa ugu dambeysay "], [/^Outstanding: /, "Lagu leeyahay: "],
  ];

  const tr = (s) => {
    const t = s.trim(); if (!t) return null;
    if (SO[t]) return s.replace(t, SO[t]);
    const low = LOW[t.toLowerCase()]; if (low) return s.replace(t, low);
    let out = t, hit = false;
    for (const [re, rep] of PREFIX) if (re.test(out)) { out = out.replace(re, rep); hit = true; }
    return hit ? s.replace(t, out) : null;
  };
  const ATTRS = ["placeholder", "title", "aria-label"];
  function apply(root) {
    if (lang() !== "so" || !root) return;
    const w = document.createTreeWalker(root, NodeFilter.SHOW_TEXT, { acceptNode: (n) => n.parentNode && !/^(SCRIPT|STYLE|TEXTAREA)$/.test(n.parentNode.nodeName) ? 1 : 2 });
    const nodes = []; while (w.nextNode()) nodes.push(w.currentNode);
    if (root.nodeType === 3) nodes.push(root);
    nodes.forEach((n) => { if (n._so === n.nodeValue) return; const v = tr(n.nodeValue); if (v != null && v !== n.nodeValue) { n.nodeValue = v; } n._so = n.nodeValue; });
    if (root.querySelectorAll) [root, ...root.querySelectorAll("[placeholder],[title],[aria-label],option,input[type=button],input[type=submit]")].forEach((el) => {
      ATTRS.forEach((a) => { const v = el.getAttribute?.(a); if (v) { const t = tr(v); if (t != null && t !== v) el.setAttribute(a, t); } });
    });
  }
  // Translates later changes too (tables, dialogs, toasts drawn by the scripts).
  let queued = false; const pending = new Set();
  new MutationObserver((ms) => {
    if (lang() !== "so") return;
    ms.forEach((m) => { if (m.type === "characterData") pending.add(m.target); m.addedNodes.forEach((n) => pending.add(n)); if (m.type === "attributes") pending.add(m.target); });
    if (!queued) { queued = true; requestAnimationFrame(() => { queued = false; const list = [...pending]; pending.clear(); list.forEach(apply); }); }
  }).observe(document.documentElement, { subtree: true, childList: true, characterData: true, attributes: true, attributeFilter: ["placeholder", "title"] });

  // Switch in the top bar: "EN" ⇄ "SO". Going back to English reloads the page (the scripts draw English).
  function addSwitch() {
    const host = document.querySelector(".topbar .top-actions, .topbar-right, .topbar") || document.body;
    if (document.getElementById("langBtn")) return;
    const b = document.createElement("button"); b.id = "langBtn"; b.className = "icon-btn lang-btn"; b.type = "button";
    b.title = "Language / Luqadda"; b.textContent = lang() === "so" ? "SO" : "EN";
    b.onclick = () => { localStorage.setItem(LANG_KEY, lang() === "so" ? "en" : "so"); location.reload(); };
    const mode = host.querySelector("#modeBtn, #bMode"); mode ? mode.before(b) : host.appendChild(b);
    // Also on the sign-in screens.
    document.querySelectorAll(".ld-nav, .biz-login").forEach((nav) => { if (nav.querySelector(".lang-btn")) return;
      const c = b.cloneNode(true); c.id = ""; c.onclick = b.onclick; if (nav.classList.contains("biz-login")) c.classList.add("lang-float"); nav.appendChild(c); });
  }
  document.documentElement.lang = lang() === "so" ? "so" : "en";
  const start = () => { addSwitch(); apply(document.body); };
  document.readyState === "loading" ? document.addEventListener("DOMContentLoaded", start) : start();
  window.ttLang = { lang, tr };
})();

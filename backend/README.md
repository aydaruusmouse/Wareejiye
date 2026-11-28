# Hage System — Admin Portal (backend)

Kotlin (Ktor) server for **you, the Hage owner**. It manages the businesses that use the Hage app:
their app logins, yearly subscriptions and payments, and a summary of each business's activity.
Businesses never log into this portal — they only sign into the Hage phone app.

## How it fits together

```
 Admin portal (you, browser) ── manage businesses, plans, payments
        │
 Hage backend + database ◄── each business phone: sign in, sync every 20 s (works offline)
        ▲
 Your collector phone ── forwards ZAAD/EVC "received money" SMS → payment recorded automatically
```

- **Subscriptions**: yearly plans. Paying the full yearly price adds 365 days; smaller amounts add
  proportional days. A suspended or expired business's phone keeps receiving payments but holds
  bundle sends until renewed — even offline (it uses the last known expiry date).
- **Automatic payments**: the collector phone forwards the SMS; the payer number is matched to a
  business's "pays from" numbers. Unknown payers land in **Payments → Unassigned** for you to assign
  (the number is then remembered). Same SMS is never counted twice (carrier reference).
- **Manual payments**: cash/bank/other — record them on the business page or in Payments.
- SIM PINs never leave the phones.

## Run (on this PC)

```powershell
cd backend
$env:HAGE_PORT = "8090"
.\gradlew run
```

- Portal: <http://localhost:8090> — owner `khalid`, password in `backend/data/admin.password`
- Collector key: shown on the portal Overview page (also `backend/data/collector.key`)
- Data: `backend/data/hage.mv.db`. **Back up the `data` folder** (it is git-ignored — keep it private).

## Setting up

1. **Plans** → edit the default plan (name, yearly price in USD, phones allowed).
2. **Businesses → + Add business** → fill in name, contact, the numbers they pay from, plan and
   trial days. The portal shows the **app username and password once** — give them to the business.
3. On the business's phone: open Hage → enter the server address, username and password → Sign in.
4. On **your** phone that receives ZAAD/EVC money: open Hage → sign-in screen →
   "Admin: set up this phone as payment collector" → server address + collector key.

## Settings (environment variables)

| Variable | Default |
|---|---|
| `HAGE_PORT` | 8080 |
| `HAGE_DB_URL` | `jdbc:h2:file:./data/hage` — PostgreSQL: `jdbc:postgresql://host:5432/hage` |
| `HAGE_DB_USER` / `HAGE_DB_PASSWORD` | `sa` / empty |
| `HAGE_ADMIN_USER` | `khalid` (owner account, created on first start) |
| `HAGE_ADMIN_PASSWORD` | generated → `data/admin.password` |
| `HAGE_COLLECTOR_KEY` | generated → `data/collector.key` |
| `HAGE_JWT_SECRET` | generated → `data/jwt.secret` |

SLSH payments are converted to USD at 8,500 SLSH per $1 (`Portal.SLSH_PER_USD`).

## Going online (required for businesses outside your Wi-Fi)

Run the same app on a small VPS with PostgreSQL (`HAGE_DB_URL`), behind HTTPS (Caddy or Nginx),
and give businesses the `https://` address as their server.

## API summary

| Who | Method & path |
|---|---|
| Phone | `POST /api/app/login`, `POST /api/app/sync` (Bearer device token) |
| Collector phone | `POST /api/collector/sms` (`X-Collector-Key`) |
| Portal | `POST /api/admin/login`; `GET /api/admin/overview`; `GET/POST /api/admin/plans`; `GET/POST /api/admin/businesses`; `GET/PUT/DELETE /api/admin/businesses/{id}`; `POST …/{id}/suspend`, `…/activate`, `…/reset-password`; `GET …/{id}/summary`, `…/transactions`, `…/customers`, `…/payments`, `…/devices`, `…/audit`; `GET/POST /api/admin/payments`; `POST /api/admin/payments/{id}/assign`; `DELETE /api/admin/payments/{id}`; `GET /api/admin/audit` |

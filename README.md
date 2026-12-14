# Wareejiye — Native Android App

Unified cross-provider mobile-money bundle bridge. **One native Android app** with three internal modules sharing a Room SQLite database.

| Module | Role | Implementation |
|--------|------|----------------|
| **A** | SMS & Payment Reader | `SmsReceiver` + `SmsPaymentReader` |
| **B** | Bundle Transfer | `HageMonitorService` + `BundleTransferEngine` + USSD (SARIF stack) |
| **C** | Operator Dashboard | Native Kotlin UI — `MainActivity` + fragments |

No React. No WebView. All features run in the Android app.

## Architecture

```
Customer payment SMS → Module A → Room DB ← Module B (USSD dispatch) → Customer bundle
                                      ↑
                              Module C (native Dashboard UI)
```

## Build

```bash
cd android
./gradlew assembleDebug
```

APK: `android/app/build/outputs/apk/debug/app-debug.apk`

## First run

1. Grant **Phone**, **SMS**, and **Notifications**
2. Enable **USSD Accessibility** (required for PIN entry in carrier dialogs — same as SARIF_XALIYE)
3. Open **More** tab to configure bundle USSD steps and service PIN
4. Use **Simulate Payment** to test Module A, or send a real eMoney SMS

## Default bundle USSD template

Configure in **More → Bundle USSD Steps**:

```
*800#
{PIN}
3
{SERVICE_CODE}
{RECHARGE}
1
```

## Project structure

```
android/app/src/main/java/com/wareejiye/system/
├── moduleA/          # SMS payment reader
├── moduleB/          # USSD bundle dispatch
├── ussd/             # USSD engine (from SARIF_XALIYE)
├── data/             # Room DB + HageRepository
├── ui/               # Native operator console
│   ├── dashboard/
│   ├── transactions/
│   ├── customers/
│   ├── devices/
│   └── more/
├── MainActivity.kt
└── HageMonitorService.kt
```

The `src/` folder at repo root is legacy web prototype — the production app is **`android/`** only.

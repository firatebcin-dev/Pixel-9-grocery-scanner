# Milestone M1 — Project and link: status

Approved by Firat 2026-12-07 ("Looks good" on the native scope).
Work done 2026-12-07.

## Deliverable

Android Kotlin project at `~/workspace/pixel-9-grocery-scanner-native/`,
installable on the Pixel 9, connected to the shared backend design
(Supabase layer present, credentials placeholder only). Existing stock
and rules visible in the app via a simple main screen listing real
stock by location with expiry and ESTIMATED badge.

## Migrated (verbatim from browser artifact `pixel-9-grocery-scanner`,
`getdashboard`, today 2026-12-07)

- Stock items: **5 total — 4 active, 1 finished** (id 3, milk, quantity 0)
- Location / shelf-life rules: **7**
- Receipts: **0**
- Usage events: **11**
- Export: `data/migration/stock-and-rules.json`
  (bundled copy also at `app/src/main/assets/stock-and-rules.json`)

Active stock: Oreo Enrobed (Pantry, 2027-08-31), Organic Whole British
milk (Fridge, 2026-12-13), Super Soft Wholemeal medium sliced (Pantry,
2026-12-07, Marks & Spencers), Virgin avocado oil (Counter, 2027-12-07,
expiryEstimated=true — v9 365-day oils default).

Nothing reseeded or reset. One anomaly preserved, not fixed: usage event
id 10 (Sweet Chilli Sauce, added 2026-12-07T14:45:53Z) has no matching
stock row in the export.

## What was created

- Gradle project: `settings.gradle.kts`, `build.gradle.kts`,
  `gradle.properties`, `app/build.gradle.kts` (Kotlin 2.0.20, Compose,
  Supabase postgrest/storage/realtime 3.0.0, OkHttp for Open Food Facts,
  CameraX 1.3.4 + ML Kit barcode 17.3.0 / text 16.0.1 declared for M2/M3)
- `model/Models.kt` — Product, StockItem (incl. expiryEstimated),
  LocationRule, StockEvent, Receipt
- `data/SupabaseClient.kt` — Supabase layer, placeholder credentials only
- `data/StockRepository.kt` — Supabase when configured, else migration file
- `data/ExpiryEstimator.kt` — v9 rule-first, then category defaults
  (oils 365, bread 4, dairy 10, fresh produce 7, frozen 90, staples 180,
  otherwise 30)
- `ui/StockScreen.kt` + `MainActivity.kt` — stock by location, amber
  ESTIMATED badge
- `AndroidManifest.xml` (camera/mic declared for M2, not used in M1),
  `config/supabase.properties.example`, `README.md`

## NOT done in M1 (by design)

- No M2 live camera, no M3 expiry reading, no M4 voice polish.
- No APK built: the Muse VM has no Android SDK / Java / Gradle.
- No Supabase project created; no real credentials exist.
- **Not installed or tested on Firat's Pixel 9.** Do not claim otherwise.

## Still needed from Firat / Muse before M1 can be verified on his Pixel

1. A machine with Android Studio (or Android SDK + Gradle) to run
   `./gradlew assembleDebug` and produce `app-debug.apk`.
2. Install the APK directly on the Pixel 9 (README.md, "Install directly").
3. Open the app and check the four active items above appear, with the
   oil showing ESTIMATED. That is the M1 exit check.
4. Optional for M1, required for live sync: create the Supabase project
   and fill in `local.properties` (README.md, "Connect the live Supabase
   backend"). Without it the app shows the 2026-12-07 snapshot, which is
   real data but will go stale if the browser version gains new scans.

## App icon
Chosen: cheeky milk carton (barcode, small smile, warm teal) — file: app/src/main/res/drawable/app_icon.webp

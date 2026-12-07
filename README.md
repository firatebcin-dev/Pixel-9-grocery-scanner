# Pixel 9 Grocery Scanner — Native Android App

Milestone M1 — Project and link. Approved by Firat on 2026-12-07
("Looks good" on the native scope).

Based on:
- `workspace/your_files/pixel-9-grocery-scanner-design/pixel-9-grocery-scanner-design.pdf`
  (System Design, December 2026)
- `workspace/your_files/pixel-9-grocery-scanner-native-scope/pixel-9-grocery-scanner-native-scope.pdf`
  (Native App Scope, December 2026)
- Browser prototype v1–v9 (`pixel-9-grocery-scanner` web artifact)

## What M1 is — and is not

**M1 deliverable:** Android project set up, installable on the Pixel 9,
connected to the shared backend. Existing stock and rules visible in the app.
**Exit check:** the app opens to your real stock.

**M1 is NOT:** live camera (M2), expiry reading (M3), or voice polish (M4).
CameraX and ML Kit dependencies are declared in `app/build.gradle.kts`
for M2/M3, but no camera code runs in M1. Camera and microphone stay off.

## Project layout

```
settings.gradle.kts / build.gradle.kts / gradle.properties
app/
  build.gradle.kts            # Kotlin, Compose, Supabase, CameraX + ML Kit (M2/M3)
  src/main/AndroidManifest.xml
  src/main/java/com/firat/groceryscanner/
    MainActivity.kt           # Opens to real stock
    model/Models.kt           # Product, StockItem, LocationRule, StockEvent, Receipt
    data/SupabaseClient.kt    # Supabase backend layer (placeholder credentials)
    data/StockRepository.kt   # Supabase when configured, else bundled migration
    data/ExpiryEstimator.kt   # v9 auto-estimate: rule first, then category defaults
    ui/StockScreen.kt         # Stock grouped by location, ESTIMATED badge
  src/main/assets/stock-and-rules.json   # Bundled copy of the migration export
config/supabase.properties.example       # Where credentials go (placeholder only)
data/migration/stock-and-rules.json      # Real stock + rules, exported 2026-12-07
MILESTONE-1.md                # M1 status, counts, and what is still needed
```

## Migrated data (2026-12-07, from `getdashboard`)

- **Stock items: 5 total — 4 active, 1 finished**
  - Active: Oreo Enrobed (Pantry, expires 2027-08-31), Organic Whole
    British milk (Fridge, expires 2026-12-13), Super Soft Wholemeal
    medium sliced (Pantry, expires 2026-12-07, brand corrected to
    Marks & Spencers), Virgin avocado oil (Counter, expires 2027-12-07,
    **ESTIMATED** — v9 365-day oils default)
  - Finished (preserved as history, quantity 0): Organic Whole British
    milk, id 3
- **Location / shelf-life rules: 7** (milk/dairy → Fridge, frozen →
  Freezer, tinned/pasta/rice → Pantry, bread → Counter 4 days,
  fruit/veg → Fridge 7 days, meat/fish → Fridge, drinks → Fridge)
- **Receipts: 0**
- **Usage events: 11** (including the Sweet Chilli Sauce add on
  2026-12-07, which has no matching stock row — preserved in the export)

Nothing was reseeded or reset. The export is verbatim from the browser
artifact; the only addition is a `counts` / `notes` header in the JSON.

## v9 auto-estimate (in `ExpiryEstimator.kt`)

1. Matching shelf-life rule first (product rule wins, then category rule).
2. Then category defaults: oils 365 days, bread 4, dairy 10,
   fresh produce 7, frozen 90, staples 180, otherwise 30.
3. The result is always flagged `expiryEstimated = true` and shown with
   an amber **ESTIMATED** badge. Adding a real date later clears the flag.

## Build the APK

> This project was created in the Muse VM, which has **no Android SDK,
> Java, or Gradle installed — so no APK was built here, and nothing has
> been installed or tested on Firat's Pixel 9.** Build on a machine with
> Android Studio (or the Android SDK + Gradle).

1. Open this folder in **Android Studio** (Hedgehog or later) — it will
   generate the Gradle wrapper (`gradlew`) on first import — or, from a
   machine with Gradle installed:
   ```bash
   cd pixel-9-grocery-scanner-native
   gradle wrapper   # only needed once; creates ./gradlew
   ./gradlew assembleDebug
   ```
   (First run downloads the Gradle wrapper / SDK components; needs internet.)
2. The APK is at `app/build/outputs/apk/debug/app-debug.apk`.

## Cloud build (GitHub Actions — no computer needed)

A workflow is included at `.github/workflows/build-apk.yml`. It builds
the debug APK on GitHub's servers, free within the GitHub Free allowance
(2,000 Linux minutes a month; this build is about 5–10 minutes).

1. Create a GitHub repo (public is free and unlimited for this; private
   also fits in the free allowance) and push this folder to it.
2. On GitHub, go to Actions → Build APK → Run workflow (or push to `main`).
3. When it finishes, download the `app-debug` artifact from that run.
   It contains `app-debug.apk`.

## Install directly on Firat's own Pixel 9 (prototype — no Play Store)

1. On the Pixel 9: Settings → Security → allow **Install unknown apps**
   for the app you will use to open the APK (e.g. Files / Chrome).
2. Copy `app-debug.apk` to the Pixel 9 (USB, Drive, or email it to yourself).
3. Tap the APK on the phone and install. Grant no permissions at install —
   M1 needs none; camera/mic are requested in M2.
4. Open **Pixel 9 Grocery Scanner**.

## Verify the M1 exit check

App opens to real stock. You should see, grouped by location:

- **Pantry (2):** Oreo Enrobed — expires 2027-08-31; Super Soft
  Wholemeal medium sliced — expires 2026-12-07
- **Fridge (1):** Organic Whole British milk — expires 2026-12-13
- **Counter (1):** Virgin avocado oil — expires 2027-12-07, **ESTIMATED**

If any of those four are missing, or the oil does not show ESTIMATED,
M1 has not passed — tell Muse, do not move to M2.

## Connect the live Supabase backend (still needed)

No Supabase project exists yet and no real credentials were invented.
Until this is done, the app reads the bundled migration snapshot above
(real data, but a snapshot — new scans in the browser version will not
appear in the native app until the backend is live).

1. Create a Supabase project (free tier is fine for the prototype).
2. Create tables `products`, `stock_items`, `location_rules`,
   `stock_events`, `receipts` with columns matching `model/Models.kt`.
3. Import `data/migration/stock-and-rules.json` into `stock_items`
   and `location_rules`.
4. Copy `config/supabase.properties.example` to `local.properties`
   in the project root and fill in `SUPABASE_URL` / `SUPABASE_ANON_KEY`.
5. Rebuild and reinstall. The app then reads live from Supabase.

`local.properties` is git-ignored. Never commit real keys.

## Next milestones (not started)

- **M2** — Live hands-free camera: CameraX auto-capture, 10 barcodes, zero taps.
- **M3** — Expiry reading: date capture with confidence, coaching, auto-estimate.
- **M4** — Voice and flow polish: natural voice, wake/sleep, session summary.
- **M5** — The 20-item test on a real shop.

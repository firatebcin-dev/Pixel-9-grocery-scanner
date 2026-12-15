# Receipts v1 — read and store only

Added 2026-12-15. Firat's decision: "Just read and store receipts
for now." Version 0.6.0 / versionCode 8, on top of the voice-input
removal (0.5.0). Spoken prompts stay; there is no voice input.

## What it does

- **Receipts button** on the Stock screen opens the Receipts screen.
- **Scan receipt** → live camera preview → tap **Capture receipt**
  (a tap is fine for receipts — they are long and need framing,
  unlike barcodes, which stay hands-free auto-capture).
- ML Kit text recognition reads the photo **on-device** (same
  dependency as expiry-date OCR; no new dependency, works offline
  once the model is on the phone).
- `ReceiptParser` pulls out, where confidently found: shop name
  (known UK shops first), date (numeric or named-month, validated),
  total (last TOTAL / amount-due line), and item lines with prices.
  Payment/admin lines (card, cash, change, VAT, points…) are left
  out. Anything not confidently found is left blank.
- **Review screen before saving**: edit shop / date / total, edit
  any line's text or price, delete lines, add lines, then **Save
  receipt** or **Discard**. Nothing is stored silently.
- Saved receipts are stored **on-device** (`ReceiptStore`, JSON in
  SharedPreferences, same pattern as `LocalScanStore`), including
  the raw OCR text for later use. The list shows date, shop, total
  and line count; tap a receipt to view it, delete from the detail
  screen. "Receipt saved" is spoken via `VoicePrompter`.

## What it deliberately does not do (yet)

- No matching receipt lines to scanned stock items.
- No spend analytics or dashboard.
- No cloud sync (Supabase still not connected; M5 remains parked).
- One photo per receipt — for a long receipt, photograph the part
  with the items and total.

Matching and analytics were in Firat's original 2026-12-07 design
and remain the later step; they will read from `ReceiptStore`.

## Risks / notes

- Receipt OCR is messy: faded print, crumpled paper and multi-line
  items (name on one line, price on the next) will misread. The
  review screen is the safety net.
- First ML Kit text read may be slower while the model downloads,
  as with expiry OCR in M3.
- Cannot be compiled in the Muse VM (no Android SDK) — the GitHub
  Actions build is the real check, as before. Uninstall the old
  version before installing 0.6.0 (each debug build is signed with
  a different temporary key).

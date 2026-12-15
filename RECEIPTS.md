# Receipts v1 — read and store only

Added 2026-12-15. Firat's decision: "Just read and store receipts
for now." Version 0.6.0 / versionCode 8, on top of the voice-input
removal (0.5.0). Spoken prompts stay; there is no voice input.

## v1.1 fix — 0.6.1 / versionCode 9 (2026-12-15)

Firat's first real test was an M&S receipt: the date read well,
but every OCR line landed in the item list (shop name, total,
header and footer included) and the shop/total fields stayed
blank. He also could not get back to Stock from Receipts, and
asked to go back and forth between the pages.

- **Shop**: detected in the first ~6 lines against known UK
  shops with OCR-tolerant matching ("M&S" alone on a line,
  "TESC0", "SAINSBURY5" all match; canonical name stored, so
  M&S stays "M&S"). Fallback is a plausible first name line.
  The shop line never also appears as an item.
- **Total**: detected from BALANCE TO PAY / BALANCE DUE /
  AMOUNT DUE / TOTAL TO PAY / TO PAY / GRAND TOTAL, then plain
  TOTAL (OCR "T0TAL" included), then CARD PAYMENT / AMOUNT
  PAID. Amount may be on the same line ("Items: 9  Balance to
  Pay  £24.30") or the next line. Subtotal, total savings,
  change and tendered lines are never the total, and the total
  line never appears as an item.
- **Items**: only priced lines, with leading item codes
  stripped ("00872607 SCOT SPARK 2L £0.95" -> "SCOT SPARK 2L",
  £0.95). Price-only lines pair with the item name before them
  (column-split OCR). Header/address/postcode/phone/VAT,
  date/time, payment, loyalty/promo and footer lines are
  excluded, as is everything after the total. Clearly-priced
  discount lines are kept as negative items so items can add
  up to the total. No priced lines -> empty item list (add by
  hand on the review screen), never a dump of every OCR line.
- **Date**: unchanged — it worked, including the M&S date at
  the very bottom ("14/12/26 15:52" -> 2026-12-14).
- **Navigation**: persistent bottom bar (Stock / Scan /
  Receipts) on every main screen, clear Back buttons on the
  Receipts list, capture, review and detail screens, and
  system back goes sub-screen -> list -> Stock (scanner ->
  Stock). Saved receipts and stock survive page switches;
  an unsaved receipt review is restored when you come back.
- Sanity-checked by mirroring the parser logic in Python
  against synthetic Tesco, Sainsbury's and Aldi receipts plus
  the exact M&S shape above: shop "M&S", total £24.30, date
  2026-12-14, exactly 9 items, header/cash/promo/footer out.

## v1.2 fix — 0.6.2 / versionCode 10 (2026-12-15)

Firat retested the same M&S receipt on 0.6.1: date correct,
but shop "Unknown shop", no total, and items misaligned —
header fragments ("SWedon", the VAT line, "Items: 9",
"4 Queens Road") paired with item prices, names paired with
prices shifted by several rows, total/cash amounts (£24.30,
£25.00, £0.70) appearing as item prices, last items missing.

Cause: ML Kit's plain text is column-ordered on receipts
(codes, then names with header/footer mixed in, then
prices), and the parser assumed reading-order lines. The
synthetic tests passed because they were already in reading
order.

- **Row reconstruction** (`OcrRowReconstructor`): the capture
  screen now takes every ML Kit element with its bounding
  box, groups fragments into visual rows by vertical
  centre/overlap (tolerance relative to line height, so a
  slight tilt still groups), sorts rows top-to-bottom and
  fragments left-to-right, and parses those rows. Both the
  reconstructed rows and ML Kit's original text are stored
  as the receipt's raw text. Plain-text parsing remains the
  fallback if no bounding boxes are available.
- **Parser hardening** for garbled real output: diacritics
  stripped before matching ("VÂT" -> "VAT", which previously
  slipped past admin checks); header/address fragments can
  never become items; a price-only row pairs only with a
  name on the immediately preceding row or two (the old
  waiting-name queue is what gave header fragments prices);
  shop evidence also comes from website/loyalty lines
  (marksandspencer.com or Sparks -> M&S, Clubcard -> Tesco,
  Nectar -> Sainsbury's) when the header logo is unreadable;
  the total amount may sit on an adjacent row to its
  "Balance to Pay" label; cash tendered/due amounts are
  excluded; and when several total candidates exist, the
  one the items actually add up to wins (suspect items are
  only dropped when dropping them reconciles exactly).
- Sanity-checked by mirroring row reconstruction **and** the
  parser in Python against a simulated column-order OCR
  fixture of the exact M&S receipt (all codes, then names,
  then prices, with bounding boxes and a slight tilt, logo
  garbled): shop M&S, date 2026-12-14, total £24.30, exactly
  9 items summing to £24.30. Split-label total and the
  Tesco/Sainsbury's/Aldi synthetic cases still pass.

## v1.3 fix — 0.6.3 / versionCode 11 (2026-12-15)

Firat retested the same M&S receipt on 0.6.2: shop, date,
total and navigation all right ("Nearly there!"), but only 8
of 9 items showed ("WHOLEMEAL 400 £0.65" missing) and
"PE TR RST NT" was priced £26.30 instead of £6.30 — the £
sign OCR'd as a leading 2, so one item cost more than the
whole receipt. Minor name garbling too ("ScOT SPARK 2L £O",
"WHITE GRAPE L", "bec. PE TR RST NT", "Cs C GARLIC MAYÓ").

- **Price reconciliation**: implausible prices generate
  correction candidates (£-as-digit 26.30 -> 6.30, extra
  leading digit, decimal shifts). A correction is applied
  only when it makes the items add up to the total exactly,
  or when the price exceeds the total (certainly wrong) and
  one candidate clearly improves the sum — always with a
  note on the review screen, never silently. Ambiguous
  cases are left alone and flagged instead.
- **Item-count validation**: "Items: 9" (and variants) is
  parsed as the expected count. The review screen warns
  live — "Receipt says 9 items, found 8 — check for a
  missed line" and/or "Items add up to £23.65, total is
  £24.30" — recomputed as lines are edited, and never
  blocks saving.
- **Missing-line recovery**: price forms £O.65 / O.65 /
  0.6S / .65 / 65p / £065 (dropped decimal) are recognised;
  pack-size numbers (400, 2L) are not mistaken for prices;
  and a visual row containing two priced items (merged
  neighbours) now yields both items instead of only the
  last price on the row.
- **Name cleanup**: stray leading OCR fragments ("bec. ",
  "Cs C "), trailing £-column artefacts ("£O", "WHITE
  GRAPE L") and diacritics ("MAYÓ" -> "MAYO") are stripped,
  mostly-capitalised names normalise ("ScOT" -> "SCOT"),
  and real abbreviated names ("BERRY BLISS B",
  "4PT ORG ENG W") are left alone.
- **Adaptive icon**: the old icon was a teal rounded square
  on white, so it looked square next to other apps'
  circular icons. It is now a proper adaptive icon —
  teal background (`#52B2A6`, sampled from the original),
  cheeky milk carton extracted onto transparency and
  scaled into the safe zone as the foreground, with
  `ic_launcher` / `ic_launcher_round` in
  `mipmap-anydpi-v26`. minSdk is 29, so every supported
  device takes the adaptive icon; circular and squircle
  masks crop cleanly with no clipped carton.
- Sanity-checked by mirroring the parser in Python: the
  exact screenshot errors injected (26.30 price, garbled
  names, "Items: 9") with the wholemeal row in eight
  garbled price forms and merged into its neighbour's row
  all yield 9 items summing to £24.30 with a correction
  note; with the wholemeal truly absent, 8 items at
  £23.65 plus count and sum warnings. Tesco, Sainsbury's,
  Aldi and column-order M&S cases still pass.

## What it does

- **Receipts** in the bottom navigation bar (or the Receipts
  button on Stock) opens the Receipts screen.
- **Scan receipt** → live camera preview → tap **Capture receipt**
  (a tap is fine for receipts — they are long and need framing,
  unlike barcodes, which stay hands-free auto-capture).
- ML Kit text recognition reads the photo **on-device** (same
  dependency as expiry-date OCR; no new dependency, works offline
  once the model is on the phone).
- `ReceiptParser` pulls out shop, date, total and priced item
  lines as described in the v1.1 fix above. Anything not
  confidently found is left blank for the review screen.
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
  version before installing a new build (each debug build is signed with
  a different temporary key).

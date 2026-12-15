# Voice input removed — 2026-12-15

Firat's decision on 2026-12-15: voice control was too ambitious, so
voice **input** is removed completely. Spoken prompts stay — the
phone still tells him what to show next and confirms what it saved.

## What changed (version 0.5.0, versionCode 7)

- No voice start/stop: "Start scanning" and "Done scanning" are taps.
- No use-up by voice: using things up is tap-to-edit on Stock
  (quantity, mark used up, delete), as before.
- No saying the expiry date and no "estimate it": barcode capture
  and expiry-date OCR stay hands-free auto-capture with spoken
  coaching prompts. If OCR cannot read a date within the existing
  12-second window, the expiry is auto-estimated straight away and
  flagged ESTIMATED — no listening phase, no 30-second silence wait.
- `VoiceListener.kt` and `VoiceCommandParser.kt` are deleted, and
  the `RECORD_AUDIO` permission is removed from the manifest. The
  app no longer uses the microphone at all. `VoicePrompter` (TTS)
  is unchanged.
- Everything else from M4 and its paused fixes stays: immediate
  stock-edit refresh, session summary after "Done scanning",
  correction memory per barcode, and the 180-day drinks/staples
  estimate.
- Typed date entry in the stock edit dialog still works;
  `ExpiryDateParser.parseSpoken` was renamed `parseTyped` since
  nothing is spoken any more.

This supersedes the voice parts of MILESTONE-3.md and
MILESTONE-4.md. M5 / Supabase is not started by this change.

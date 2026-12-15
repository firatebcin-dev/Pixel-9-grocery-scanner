# Supabase live sync (0.7.0, cleaned pull-back 0.7.1, server deletions 0.7.2)

Schema: `supabase/schema.sql` (already created in the project).
RLS is authenticated-only on every table.

## Build config (no keys in repo)
GitHub Actions secrets `SUPABASE_URL` and `SUPABASE_ANON_KEY`
(the publishable/anon key) are passed to Gradle as environment
variables and baked into `BuildConfig`. Without them the app
runs fully offline exactly as before.

## App behaviour
- Stock screen shows a Supabase sync card: email/password
  sign-in, sign out, Sync now, and a status line. The session
  (access + refresh token) persists across restarts.
- Sync runs on app start, on Sync now, after sign-in, and after
  local changes (scan save, stock edit/use-up/delete/correction,
  receipt save/delete). Failures never block local use.
- Push: stock_items, location_rules, barcode_corrections,
  stock_events and receipts upsert by `client_id` (local id as
  string; corrections by barcode). Receipt lines are replaced
  only when raw text/prices differ from the server copy, so
  `cleaned_*` fields written by Muse survive syncs. Deleted
  stock/receipts push `deleted_at`; used-up stock pushes
  `status='finished'`.
- Pull: server rows missing locally are added (reinstall
  restores data; locally deleted ids are tombstoned and not
  resurrected). Existing rows are overwritten only when the
  server `updated_at` is newer than the last successful sync.
  First sync never overwrites existing local rows.
- Server deletions flow back (0.7.2): sync pulls before it
  pushes. A stock item or receipt soft-deleted on the server
  (`deleted_at` set, `updated_at` newer than the last sync)
  is removed from the local store on pull and its id recorded
  in the local deleted set. Push then re-sends it only as a
  tombstone. Pull hands every server-deleted id it saw to
  push, which never pushes such an id as a live row
  (`deleted_at=null`) even if the timing guard kept the local
  copy this round (e.g. first sync); the tombstone push bumps
  `updated_at`, so the next pull removes the local copy.
- Cleaned receipt lines flow back (0.7.1): `cleaned_name`,
  `cleaned_brand`, `cleaned_category`, `pack_size` and
  `confidence` merge into existing local receipts by `line_no`
  on every pull, applied only where the server `raw_text`
  still matches the local raw text, so local raw edits are
  never overwritten or mislabelled. The app shows the cleaned
  name as primary with brand/pack size and the raw text as a
  smaller subtitle; raw text stays editable on review.
- Transport is Auth + PostgREST REST over OkHttp; no
  supabase-kt dependency.

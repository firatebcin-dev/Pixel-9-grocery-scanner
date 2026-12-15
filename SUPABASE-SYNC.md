# Supabase live sync (0.7.0)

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
- Transport is Auth + PostgREST REST over OkHttp; no
  supabase-kt dependency.

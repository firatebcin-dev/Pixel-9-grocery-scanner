-- Pixel 9 Grocery Scanner — Supabase schema v1 (2026-12-15)
-- App syncs stock + receipts here; Muse reads/cleans via Management API.
-- Raw receipt text is never overwritten; cleaned fields sit alongside it.

create extension if not exists pgcrypto;

create table if not exists public.products (
  id uuid primary key default gen_random_uuid(),
  barcode text unique,
  name text not null,
  brand text,
  category text,
  pack_size text,
  home_location text,
  minimum_level numeric,
  default_shelf_life_days int,
  created_at timestamptz not null default now(),
  updated_at timestamptz not null default now()
);

create table if not exists public.stock_items (
  id uuid primary key default gen_random_uuid(),
  client_id text unique not null,
  product_id uuid references public.products(id) on delete set null,
  name text not null,
  brand text,
  barcode text,
  category text,
  quantity numeric not null default 1,
  expiry_date date,
  expiry_estimated boolean not null default false,
  location text not null,
  date_added timestamptz not null,
  price_pence int,
  status text not null default 'active' check (status in ('active','finished')),
  updated_at timestamptz not null default now(),
  deleted_at timestamptz
);

create table if not exists public.location_rules (
  id uuid primary key default gen_random_uuid(),
  client_id text unique,
  match_type text not null check (match_type in ('product','category')),
  match_value text not null,
  location text not null,
  shelf_position text,
  shelf_life_days int,
  priority int not null default 0,
  updated_at timestamptz not null default now()
);

create table if not exists public.stock_events (
  id uuid primary key default gen_random_uuid(),
  client_id text unique,
  kind text not null,
  item_name text not null,
  detail text,
  created_at timestamptz not null default now()
);

create table if not exists public.receipts (
  id uuid primary key default gen_random_uuid(),
  client_id text unique not null,
  store text,
  receipt_date date,
  total_pence int,
  raw_text text,
  saved_at timestamptz,
  updated_at timestamptz not null default now(),
  deleted_at timestamptz
);

create table if not exists public.receipt_lines (
  id uuid primary key default gen_random_uuid(),
  receipt_id uuid not null references public.receipts(id) on delete cascade,
  line_no int not null,
  raw_text text not null,
  price_pence int,
  cleaned_name text,
  cleaned_brand text,
  cleaned_category text,
  pack_size text,
  confidence numeric check (confidence is null or (confidence >= 0 and confidence <= 1)),
  matched_product_id uuid references public.products(id) on delete set null,
  matched_stock_item_id uuid references public.stock_items(id) on delete set null,
  notes text,
  updated_at timestamptz not null default now(),
  unique (receipt_id, line_no)
);

create table if not exists public.barcode_corrections (
  barcode text primary key,
  name text not null,
  brand text,
  updated_at timestamptz not null default now()
);

alter table public.products enable row level security;
alter table public.stock_items enable row level security;
alter table public.location_rules enable row level security;
alter table public.stock_events enable row level security;
alter table public.receipts enable row level security;
alter table public.receipt_lines enable row level security;
alter table public.barcode_corrections enable row level security;

-- Single-household app: signed-in user has full access; anon has none.
do $$
declare t text;
begin
  foreach t in array array['products','stock_items','location_rules','stock_events','receipts','receipt_lines','barcode_corrections']
  loop
    execute format('drop policy if exists authenticated_all on public.%I', t);
    execute format('create policy authenticated_all on public.%I for all to authenticated using (true) with check (true)', t);
  end loop;
end $$;

create index if not exists stock_items_status_expiry_idx on public.stock_items(status, expiry_date);
create index if not exists stock_items_barcode_idx on public.stock_items(barcode);
create index if not exists receipts_date_idx on public.receipts(receipt_date desc);
create index if not exists receipt_lines_receipt_idx on public.receipt_lines(receipt_id, line_no);

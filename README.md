# lego-database-deployer

Liquibase deployer for the LCMS MySQL schemas: the environment schemas (`lego_sandbox`, `lego_dev` and
`lego_prod`) and the shared `marketplace_pricing` schema. It is the authoritative history of schema
changes. `lego-data-model` (Workbench) and the `lego-data` H2 test
schema follow it.

## Changelog

- `db/changelog/files/2.0.0-baseline.yaml` is the starting schema: the whole Workbench model,
  forward-engineered on 2026-11-05 (52 tables). It replaced changesets 1.0.0–1.2.0, which no longer
  matched the databases (HOMELAB-46).
  - It has no DROP statements.
  - It halts on any schema that already has `item_inventory`.
- Every later change is a **new file** in `db/changelog/files/`, picked up by `includeAll`. Name it
  `<version>-<slug>.yaml`, qualify objects with `${environment-schema}`, and give it preconditions and a
  rollback.
- Files apply in **version order**: `2.10.0` follows `2.9.0`. Liquibase's own order is alphabetical, which
  would put `2.10.0` between `2.1.0` and `2.2.0`, so both master changelogs name `ChangelogFileOrder` as
  their `resourceComparator` (HOMELAB-161).
- **Never edit a changeset that has already run anywhere.** Liquibase stores each changeset's checksum and
  refuses a changed file. Write a new changeset instead.
- `2.1.0-reference-data` loads the lookup tables every environment needs.
- `2.3.0-pricing-decision-guard` adds the Reprice guard outcome to `pricing_decision`
  (`guard_status_code`, `guard_reason_code`, both nullable; HOMELAB-65).
- `2.10.0-wooden-toys-catalog` adds LEGO's wooden toys catalog as a second catalog source (HOMELAB-161):
  - `lego_wooden_toy_catalog_item`: the fields LEGO publishes for a wooden toy, one row per
    `external_catalog_item` of the `LEGO` service with item type `W`;
  - `lego_wooden_toy_catalog_item_image`: an entry's pictures, bytes included (`LONGBLOB`, since some are
    over 16 MB);
  - a second changeset, `2.10.0-lego-catalog-capability`, gives the `LEGO` service the `CATALOG` capability.
- `2.11.0-one-primary-catalog-link` makes the database keep one primary catalog link per item (HOMELAB-167):
  - `item_inventory_external_catalog_item.primary_item_inventory_id` is a computed (`VIRTUAL`) column: the
    item id on a primary link, `NULL` on every other link;
  - its unique index `uq_iieci_one_primary_per_item` therefore allows one primary link per item and any
    number of secondary ones. MySQL has no unique index over only some rows, which is why the column exists;
  - the `ALTER` fails, changing nothing, if an item already has two primary links. The file's header has the
    query that finds them.
- `2.12.0-svendborg-auction-platform` adds a sixth transaction platform, the auction house
  Svendborg Auktionerne ApS (HOMELAB-184). A new platform is a new changeset with its own CSV, and its row
  carries its id: the database does not generate one.
- `2.13.0-payment-seller-amount` adds `payment.seller_amount`: what a payment settled in the other party's
  currency (HOMELAB-185). Nullable; rows written before it keep `NULL` and are read as `amount` x
  `exchange_rate`.
- `2.14.0-catalog-item-type-identity` makes a catalog item unique by service, item type and item number
  (HOMELAB-186). BrickLink numbers each item type on its own, so a set and a gear item can share a number;
  with the old key the catalog load kept one row and the last one loaded overwrote the other. No row is
  rewritten. Rows already overwritten come back with the next catalog load. The rollback fails once two
  item types share a number.
- `2.15.0-catalog-last-seen` records what BrickLink no longer lists (HOMELAB-188). The catalog load never
  removes a row, and BrickLink renumbers and removes items. `external_catalog_item.last_seen_at` holds the
  load that last carried a row; the new table `external_catalog_load` holds the newest completed load per
  service and item type. A row not seen in that load is no longer listed. Nothing is deleted or rewritten;
  rows count as listed until the first load of their type after this changeset.
- `2.16.0-wooden-toy-bricklink-pairs` adds `lego_wooden_toy_bricklink_pair`: the pairs the owner has
  confirmed between a wooden toys catalog entry and a BrickLink catalog item (HOMELAB-190). BrickLink names
  most early wooden trains with invented keys, so only a person can pair them. Many to many. A pair links
  no owned item; an item's own links stay in `item_inventory_external_catalog_item`.
- `2.17.0-item-inventory-box-index-internal-notes` adds two nullable columns to `item_inventory`
  (HOMELAB-216). `box_index` is the item's place in its storage box: with `box_number` it is the key of the
  item's row in `inventory_index`. It has no foreign key, because the legacy data has items whose place has
  no row in the box index, and several items can share one place. `internal_notes` holds the owner's own
  notes and is never shown to a buyer; text for buyers is built from `description`. No row is rewritten.
- `2.18.0-item-inventory-legacy-reference` adds `item_inventory_legacy_reference`: one row per item that
  the legacy migration loaded, naming the legacy lot row or transaction line it was made from, the unit
  number, the legacy uuid and the legacy BrickLink lot id (HOMELAB-217). BrickLink lots and Flickr albums
  still carry the legacy uuid, so this table is how they are matched to an item. The lot id is a plain
  reference, not a listing. Only the migration writes here.
- `2.19.0-moc-decal-accessory-reference-data` adds lookup rows for custom models (MOCs), decals and
  accessories (HOMELAB-213): four inventory states (`UNCONFIRMED`, `NOT_BUILT`, `NOT_RECEIVED`, `APPLIED`),
  none of which can be listed; five services of the type `THIRDPARTY` (ids 11 to 15), one per maker or shop
  and `COMMISSIONED_DESIGN` for models made to order; and nine transaction platforms (ids 7 to 15):
  `Unknown`, `Retail Store`, `LEGO` and one per shop. Every row carries its id.
- `2.20.0-cost-type-codes` makes `cost_type_code` longer, `VARCHAR(10)` to `VARCHAR(30)`, in `cost_type`,
  `transaction_cost` and `transaction_item_cost`, and adds five cost types: `PAYMENT_FEE`,
  `MARKETPLACE_FEE`, `TAX_REFUND`, `MATERIALS` and `OTHER` (HOMELAB-209). The foreign keys stay in place. One
  `ALTER` per changeset, because MySQL commits each DDL statement by itself. No row is rewritten.
- `2.21.0-transactions-notes-width` makes `transactions.notes` a `VARCHAR(2048)`; it was a `TINYTEXT` of 255
  bytes (HOMELAB-211). Nullable as before, same character set and collation. Existing notes are kept.
- `2.22.0-price-status` adds the price status, which says how good a price is (HOMELAB-215): the lookup
  table `price_status` with six rows, and the mandatory column `price_status_code` on `transaction_item` and
  on `item_inventory`, each with a foreign key. Both columns have a default (`TRANSACTION_PRICE` on a line,
  `UNKNOWN` on an item), so a program that does not know the column yet can still insert a row. The only
  rows rewritten are items: one that was acquired by a transaction line gets the status of that line,
  `TRANSACTION_PRICE`, and so does one that has a purchase price of its own. `purchase_price` is not changed.
- `2.23.0-migration-loaded-row` adds `migration_loaded_row`, the ledger of the legacy migration
  (HOMELAB-218): one row for each row the tool loads into a table the services also write (orders, payments,
  shipments), with the table name, the row's id and the id of the load. The tool removes its own rows by it
  before a repeated load and refuses to run when such a table holds a row the ledger does not name. No
  foreign key; only the migration tool reads or writes it. Additive only.
- `2.24.0-ebay-payment-platform` adds payment platform 3, `eBay` (HOMELAB-219), for the payouts of sales on
  eBay. One lookup row; existing rows are unchanged.
- `2.25.0-postage-cost-types` adds the cost types `POSTAGE` and `POSTAGE_INSURANCE` (HOMELAB-225): what the
  sender paid a carrier for a label and for its insurance. `SHIPPING` and `INSURANCE` stay what an order
  charges (on a sale: what the buyer was charged), and their descriptions now say so. Two lookup rows and two
  descriptions; no cost row changes.
- `2.26.0-ha-bricks-brickstickershop-reference-data` adds two shops of the owner's purchase history
  (HOMELAB-227): the services `HA_BRICKS` and `BRICKSTICKERSHOP` of the type `THIRDPARTY` (ids 16 and 17), and
  the transaction platforms `HA Bricks` and `BrickStickerShop` (ids 16 and 17). Every row carries its id. Four
  lookup rows; existing rows are unchanged.
- `2.27.0-private-designer-reference-data` adds the service `PRIVATE_DESIGNER`, "Private Designer" (id 18,
  type `THIRDPARTY`, no web address; HOMELAB-230). It holds the catalog entries of models bought from private
  designers and builders, so that no person is named in reference data: who built a model is the seller of its
  purchase. One lookup row; existing rows are unchanged.

## The shared pricing changelog

`db/marketplace-pricing/` is a second, separate changelog for the `marketplace_pricing` schema
(HOMELAB-31). It holds the market data every environment reads: the lots each marketplace is offering for
an item, crawled once for all environments.

- It follows the same rules: a new file per change in `db/marketplace-pricing/files/`, objects qualified
  with `${marketplace-pricing-schema}`, never edit a changeset that has run.
- `1.0.0-baseline` creates eight tables: `marketplace`, `canonical_item`, `marketplace_item`,
  `want_list_item`, `crawl_target`, `crawl_attempt`, `market_snapshot` and `market_listing`. It halts on a
  schema that already has `market_snapshot`.
- `1.1.0-reference-data` loads the `marketplace` rows (BrickLink crawled, eBay disabled).
- `1.2.0-market-listing-extended-description` adds `market_listing.extended_description` (MEDIUMTEXT, the
  seller's Extended Description of a lot) and `extended_description_fetched_at` (when it was read, UTC), and
  the index `idx_market_listing_external_listing` on `external_listing_id`, which finds a lot's earlier rows
  (HOMELAB-229). Additive: both columns are NULL on every existing row.
- Environment schemas reference a snapshot by `market_snapshot_id` with no foreign key, because it is in
  another schema (`2.2.0-market-snapshot-reference`).

## Running it

Run `LegoDatabaseDeployerApplication` (IntelliJ or `mvn spring-boot:run`) with:

- **Profile:** `sandbox` (schema `lego_sandbox`), `dev` (schema `lego_dev`) or `prod` (schema
  `lego_prod`, see [PROD](#prod)) for the environment changelog; `marketplace-pricing` (schema `marketplace_pricing`) or `marketplace-pricing-scratch`
  (schema `marketplace_pricing_scratch`, for trial builds) for the shared pricing changelog. The database
  connection comes from `/dev/config/database-configuration.yml` (`database-key-name`). Every profile
  connects with a deployer account, never with the account the services use (HOMELAB-126):

  | Profile | Key | Account |
  |---|---|---|
  | `sandbox` | `rasppi5-01-lego-sandbox-deployer` | `lcms_sandbox_deployer` |
  | `dev` | `rasppi5-01-lego-dev-deployer` | `lcms_dev_deployer` |
  | `prod` | `rasppi5-01-lego-prod-deployer` | `lcms_prod_deployer` |
  | `prod-rehearsal` | `rasppi5-01-lego-prod-rehearsal-deployer` | `lcms_rehearsal_deployer` |
  | `marketplace-pricing` | `rasppi5-01-marketplace-pricing` | `lcms_pricing_deployer` |
  | `marketplace-pricing-scratch` | `rasppi5-01-marketplace-pricing-scratch` | `lcms_pricing_deployer` |

  Each key's JDBC URL has that profile's schema as its default schema. Each account has ALL on its own
  schema (the pricing one on both pricing schemas) and nothing anywhere else. The accounts are created by
  `lego-server-configuration/mysql/accounts/setup-mysql-accounts.sh` (PROD: `setup-lego-prod.sh`).
- **`deployer.changelog`:** `ENVIRONMENT` (default) or `MARKETPLACE_PRICING`. The pricing profiles set it.
- **`deployer.mode`:**
  - `UPDATE` (default): apply pending changesets.
  - `STATUS`: validate checksums and log pending changesets; applies nothing. Run it before every
    `UPDATE`.
  - `CHANGELOG_SYNC`: record pending changesets as applied **without running them**. Use it only to bring
    an existing, already-correct schema under Liquibase.

The run is refused unless the connection's schema (`SELECT DATABASE()`) equals the profile's schema
parameter. The environment changelog refuses any `marketplace_pricing*` schema and the pricing changelog
refuses every other schema. Every run is refused for `lego_prod_legacy`.

## PROD

`lego_prod` is the next-generation PROD database (HOMELAB-56). It is not `lego_prod_legacy`, which this
deployer refuses to touch.

- The `prod` profile connects with its own key, `rasppi5-01-lego-prod-deployer`: the account
  `lcms_prod_deployer`, which has ALL on `lego_prod` and nothing anywhere else. The key exists only in the
  owner's `/dev/config/database-configuration.yml`.
- The PROD services use a different account (`lcms_prod_app`, key `rasppi5-01-lego-prod`) that has no DDL.
  The deployer cannot run with it, by design.
- The empty schema and both accounts are created first by
  `00-workspace/ops/lego-prod/setup-lego-prod.sh` in the workspace repository; its README gives the order.
- `prod-rehearsal` builds `lego_prod_rehearsal`, the database the legacy PROD migration is tried in before it
  goes into `lego_prod` (HOMELAB-212). It uses the environment changelog, so it gets the same schema. Its
  account is created by `00-workspace/ops/lego-prod-rehearsal/setup-lego-prod-rehearsal.sh` in the workspace
  repository; its README gives the order. Apply a changeset to `sandbox` and `dev`, then here, then to `prod`.
- A PROD run changes the live PROD schema. Run `STATUS` first and read what is pending. Apply a changeset
  to `sandbox` and `dev` before `prod`.

## Making a schema change

1. Add a new changeset file here.
2. Make the same change in `lego-data-model` (Workbench) and in the `lego-data` H2 schema and mappings.
3. Run `STATUS`, then `UPDATE`, against `sandbox`. Then do the same for `dev`, and last for `prod`.

## Current schema notes

- `marketplace_listing.unit_price` is nullable. A local non-fixed `DRAFT` may enter Pricing Plane
  onboarding without a price; the Pricing Plane applies a positive initial price before a BrickLink
  `LISTING_CREATE`.
- `bricklink_marketplace_listing.stock_room_id` is nullable. PROD lots are public only when they are not in
  a stockroom. SANDBOX and DEV are kept in their own stockrooms by application checks, not by a `NOT NULL`
  constraint.
- `item_inventory_seed_source` records where lower-environment seeded items came from (HOMELAB-40). PROD
  never holds rows.

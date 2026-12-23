package net.lego.database.deployer.config;

import liquibase.Liquibase;
import liquibase.change.Change;
import liquibase.change.core.RawSQLChange;
import liquibase.changelog.ChangeSet;
import liquibase.changelog.DatabaseChangeLog;
import liquibase.database.Database;
import liquibase.database.DatabaseFactory;
import liquibase.database.jvm.JdbcConnection;
import liquibase.resource.ClassLoaderResourceAccessor;
import liquibase.util.StringUtil;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.DefaultResourceLoader;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Checks the real changelog: the starting changeset, its guard, and how Liquibase splits its SQL;
 * then the reference data (HOMELAB-57). The SQL itself is MySQL-only and is proven by building lego_dev (HOMELAB-46).
 */
class BaselineChangelogTest {

    private static final String MASTER = "db/changelog/db.changelog-master.yaml";

    @Test
    void changelogHoldsTheBaselineThenTheReferenceDataThenTheMarketSnapshotReferenceThenTheGuardThenTheDropsThenTheAdditions() throws Exception {
        assertThat(changeSets()).extracting(ChangeSet::getId)
                .containsExactly("2.0.0-baseline", "2.1.0-reference-data", "2.2.0-market-snapshot-reference",
                        "2.3.0-pricing-decision-guard", "2.4.0-drop-pricing-apply-readiness",
                        "2.4.0-drop-legacy-pricing-crawl", "2.5.0-photo-keywords", "2.6.0-lot-image-sync",
                        "2.7.0-extended-description-sync", "2.8.0-photo-upload-tokens", "2.9.0-photo-upload-batches",
                        "2.10.0-wooden-toys-catalog", "2.10.0-lego-catalog-capability",
                        "2.11.0-one-primary-catalog-link", "2.12.0-svendborg-auction-platform",
                        "2.13.0-payment-seller-amount", "2.14.0-catalog-item-type-identity",
                        "2.15.0-external-catalog-item-last-seen-at", "2.15.0-external-catalog-load",
                        "2.16.0-wooden-toy-bricklink-pairs", "2.17.0-item-inventory-box-index",
                        "2.17.0-item-inventory-internal-notes", "2.18.0-item-inventory-legacy-reference",
                        "2.19.0-moc-decal-accessory-reference-data",
                        "2.20.0-cost-type-code-width", "2.20.0-transaction-cost-cost-type-code-width",
                        "2.20.0-transaction-item-cost-cost-type-code-width",
                        "2.20.0-cost-types-fees-refund-materials-other", "2.21.0-transactions-notes-width",
                        "2.22.0-price-status", "2.22.0-price-status-rows", "2.22.0-transaction-item-price-status",
                        "2.22.0-item-inventory-price-status", "2.22.0-item-inventory-price-status-backfill",
                        "2.23.0-migration-loaded-row", "2.24.0-ebay-payment-platform",
                        "2.25.0-postage-cost-types", "2.26.0-ha-bricks-brickstickershop-reference-data",
                        "2.27.0-private-designer-reference-data");
    }

    @Test
    void theMigrationLedgerAddsOneTableWithoutAForeignKeyAndChangesNothingElse() throws Exception {
        // HOMELAB-218: one row per loaded row, found by table and id; the rows of one load are found by an index.
        ChangeSet ledger = changeSets().get(34);
        String sql = ((RawSQLChange) ledger.getChanges().get(0)).getSql();

        assertThat(ledger.getId()).isEqualTo("2.23.0-migration-loaded-row");
        assertThat(sql).doesNotContain("lego_dev", "lego_sandbox", "lego_prod", "DROP ", "UPDATE `", "DELETE FROM",
                "ALTER ", "FOREIGN KEY");
        assertThat(sql).contains("CREATE TABLE `lego_test`.`migration_loaded_row`",
                "`table_name` VARCHAR(64) NOT NULL",
                "`row_id` BIGINT NOT NULL",
                "`run_id` CHAR(36) NOT NULL",
                "PRIMARY KEY (`table_name`, `row_id`)",
                "INDEX `idx_migration_loaded_row_run` (`run_id` ASC)");
        assertThat(ledger.getRollback().getChanges()).hasSize(1);
    }

    @Test
    void costTypeCodesGetLongerInAllThreeTablesAndKeepTheirForeignKeys() throws Exception {
        // HOMELAB-209: PAYMENT_FEE and MARKETPLACE_FEE do not fit in VARCHAR(10). One ALTER per changeset.
        List<String> tables = List.of("cost_type", "transaction_cost", "transaction_item_cost");
        for (int i = 0; i < tables.size(); i++) {
            ChangeSet width = changeSets().get(24 + i);
            String sql = ((RawSQLChange) width.getChanges().get(0)).getSql();

            assertThat(width.getChanges()).hasSize(1);
            assertThat(sql).doesNotContain("lego_dev", "lego_sandbox", "lego_prod", "DROP ", "UPDATE `", "DELETE FROM",
                    "CREATE ", "FOREIGN KEY", "FOREIGN_KEY_CHECKS");
            assertThat(sql).contains("ALTER TABLE `lego_test`.`" + tables.get(i) + "`",
                    "MODIFY COLUMN `cost_type_code` VARCHAR(30) NOT NULL");
            assertThat(width.getRollback().getChanges()).hasSize(1);
        }
        assertThat(changeSets().get(24).getId()).isEqualTo("2.20.0-cost-type-code-width");
        assertThat(changeSets().get(25).getId()).isEqualTo("2.20.0-transaction-cost-cost-type-code-width");
        assertThat(changeSets().get(26).getId()).isEqualTo("2.20.0-transaction-item-cost-cost-type-code-width");
        // The rows come after the columns are wide enough for them.
        assertThat(changeSets().get(27).getId()).isEqualTo("2.20.0-cost-types-fees-refund-materials-other");
    }

    @Test
    void transactionNotesGetLongerAndKeepTheirCharacterSet() throws Exception {
        // HOMELAB-211: TINYTEXT held 255 bytes. The column stays nullable, in utf8mb3_unicode_ci.
        ChangeSet notes = changeSets().get(28);
        String sql = ((RawSQLChange) notes.getChanges().get(0)).getSql();

        assertThat(notes.getId()).isEqualTo("2.21.0-transactions-notes-width");
        assertThat(notes.getChanges()).hasSize(1);
        assertThat(sql).doesNotContain("lego_dev", "lego_sandbox", "lego_prod", "DROP ", "UPDATE `", "DELETE FROM",
                "CREATE ", "NOT NULL");
        assertThat(sql).contains("ALTER TABLE `lego_test`.`transactions`",
                "MODIFY COLUMN `notes` VARCHAR(2048) CHARACTER SET 'utf8mb3' COLLATE 'utf8mb3_unicode_ci' NULL DEFAULT NULL");
        assertThat(notes.getRollback().getChanges()).hasSize(1);
    }

    @Test
    void priceStatusAddsOneLookupTableAndOneMandatoryColumnWithADefaultInTwoTables() throws Exception {
        // HOMELAB-215: parent before children, and a default so that a program that does not know the column
        // yet can still insert a row.
        ChangeSet table = changeSets().get(29);
        ChangeSet rows = changeSets().get(30);
        ChangeSet line = changeSets().get(31);
        ChangeSet item = changeSets().get(32);
        ChangeSet backfill = changeSets().get(33);
        String tableSql = ((RawSQLChange) table.getChanges().get(0)).getSql();
        String lineSql = ((RawSQLChange) line.getChanges().get(0)).getSql();
        String itemSql = ((RawSQLChange) item.getChanges().get(0)).getSql();
        String backfillSql = ((RawSQLChange) backfill.getChanges().get(0)).getSql();

        assertThat(List.of(table.getId(), rows.getId(), line.getId(), item.getId(), backfill.getId()))
                .containsExactly("2.22.0-price-status", "2.22.0-price-status-rows", "2.22.0-transaction-item-price-status",
                        "2.22.0-item-inventory-price-status", "2.22.0-item-inventory-price-status-backfill");
        assertThat(tableSql + lineSql + itemSql + backfillSql).doesNotContain("lego_dev", "lego_sandbox", "lego_prod",
                "DROP ", "DELETE FROM");
        assertThat(tableSql).contains("CREATE TABLE `lego_test`.`price_status`",
                "`price_status_code` VARCHAR(30) NOT NULL",
                "PRIMARY KEY (`price_status_code`)");
        assertThat(lineSql).contains("ALTER TABLE `lego_test`.`transaction_item`",
                "ADD COLUMN `price_status_code` VARCHAR(30) NOT NULL DEFAULT 'TRANSACTION_PRICE'",
                "AFTER `transaction_type_code`",
                "REFERENCES `lego_test`.`price_status` (`price_status_code`)");
        assertThat(itemSql).contains("ALTER TABLE `lego_test`.`item_inventory`",
                "ADD COLUMN `price_status_code` VARCHAR(30) NOT NULL DEFAULT 'UNKNOWN'",
                "AFTER `purchase_price`",
                "REFERENCES `lego_test`.`price_status` (`price_status_code`)");
        // The only UPDATE of the round. An item acquired by a line has the status of that line; an item
        // without one says where its own purchase price is from. Nothing else is rewritten.
        assertThat(backfillSql).contains("UPDATE `lego_test`.`item_inventory` ii",
                "SET ii.`price_status_code` = 'TRANSACTION_PRICE'",
                "WHERE ii.`price_status_code` = 'UNKNOWN'",
                "ii.`purchase_price` IS NOT NULL",
                "OR EXISTS (",
                "FROM `lego_test`.`transaction_item` ti",
                "JOIN `lego_test`.`transaction_type` tt",
                "tt.`conversion_factor` > 0");
        assertThat(backfillSql).doesNotContain("purchase_price` =");
        assertThat(lineSql + itemSql + tableSql).doesNotContain("UPDATE `");
        for (ChangeSet changeSet : List.of(table, rows, line, item, backfill)) {
            assertThat(changeSet.getRollback().getChanges()).hasSize(1);
        }
    }

    @Test
    void legacyReferenceAddsOneTableAndChangesNothingElse() throws Exception {
        // HOMELAB-217: one row per migrated item; a lookup by legacy uuid and unit, and one by lot id, use an index.
        ChangeSet reference = changeSets().get(22);
        String sql = ((RawSQLChange) reference.getChanges().get(0)).getSql();

        assertThat(reference.getId()).isEqualTo("2.18.0-item-inventory-legacy-reference");
        assertThat(sql).doesNotContain("lego_dev", "lego_sandbox", "lego_prod", "DROP ", "UPDATE `", "DELETE FROM",
                "ALTER ", "marketplace_listing");
        assertThat(sql).contains("CREATE TABLE `lego_test`.`item_inventory_legacy_reference`",
                "PRIMARY KEY (`item_inventory_id`)",
                "UNIQUE INDEX `uq_item_inventory_legacy_reference_lot_row_unit` (`legacy_bl_inventory_id` ASC, `unit_number` ASC)",
                "UNIQUE INDEX `uq_item_inventory_legacy_reference_line_unit` (`legacy_item_transaction_id` ASC, `unit_number` ASC)",
                "INDEX `idx_item_inventory_legacy_reference_uuid` (`legacy_uuid` ASC, `unit_number` ASC)",
                "INDEX `idx_item_inventory_legacy_reference_bricklink_lot` (`legacy_bricklink_lot_id` ASC)",
                "`legacy_uuid` CHAR(32) NULL",
                "REFERENCES `lego_test`.`item_inventory` (`item_inventory_id`)");
        assertThat(reference.getRollback().getChanges()).hasSize(1);
    }

    @Test
    void boxIndexAndInternalNotesAddTwoNullableColumnsAndRewriteNoRow() throws Exception {
        // HOMELAB-216: both columns are NULL on every existing row, and box_index has no foreign key.
        ChangeSet boxIndex = changeSets().get(20);
        ChangeSet internalNotes = changeSets().get(21);
        String boxIndexSql = ((RawSQLChange) boxIndex.getChanges().get(0)).getSql();
        String internalNotesSql = ((RawSQLChange) internalNotes.getChanges().get(0)).getSql();

        assertThat(boxIndex.getId()).isEqualTo("2.17.0-item-inventory-box-index");
        assertThat(internalNotes.getId()).isEqualTo("2.17.0-item-inventory-internal-notes");
        assertThat(boxIndexSql + internalNotesSql).doesNotContain("lego_dev", "lego_sandbox", "lego_prod", "DROP ",
                "UPDATE `", "DELETE FROM", "CREATE ", "FOREIGN KEY", "NOT NULL");
        assertThat(boxIndexSql).contains("ALTER TABLE `lego_test`.`item_inventory`",
                "ADD COLUMN `box_index` INT NULL",
                "AFTER `box_number`",
                "ADD INDEX `idx_item_inventory_box_place` (`box_number` ASC, `box_index` ASC)");
        assertThat(internalNotesSql).contains("ALTER TABLE `lego_test`.`item_inventory`",
                "ADD COLUMN `internal_notes` VARCHAR(2048) NULL",
                "AFTER `description`");
        assertThat(boxIndex.getRollback().getChanges()).hasSize(1);
        assertThat(internalNotes.getRollback().getChanges()).hasSize(1);
    }

    @Test
    void woodenToyBricklinkPairsAddOneTableAndChangeNothingElse() throws Exception {
        // HOMELAB-190: a pair is a statement about two catalogs, many to many, and links no owned item.
        ChangeSet pairs = changeSets().get(19);
        String sql = ((RawSQLChange) pairs.getChanges().get(0)).getSql();

        assertThat(pairs.getId()).isEqualTo("2.16.0-wooden-toy-bricklink-pairs");
        assertThat(sql).doesNotContain("lego_dev", "lego_sandbox", "lego_prod", "DROP ", "UPDATE `", "DELETE FROM",
                "ALTER ");
        assertThat(sql).contains("CREATE TABLE `lego_test`.`lego_wooden_toy_bricklink_pair`",
                "UNIQUE INDEX `uq_lego_wooden_toy_bricklink_pair` (`wooden_toy_catalog_item_id`, `bricklink_catalog_item_id`)",
                "REFERENCES `lego_test`.`lego_wooden_toy_catalog_item` (`external_catalog_item_id`)",
                "REFERENCES `lego_test`.`external_catalog_item` (`external_catalog_item_id`)");
    }

    @Test
    void catalogLastSeenAddsOneColumnAndOneTableAndRewritesNoRow() throws Exception {
        // HOMELAB-188: a row BrickLink no longer lists is marked by what it lacks, never deleted.
        ChangeSet column = changeSets().get(17);
        ChangeSet table = changeSets().get(18);
        String columnSql = ((RawSQLChange) column.getChanges().get(0)).getSql();
        String tableSql = ((RawSQLChange) table.getChanges().get(0)).getSql();

        assertThat(column.getId()).isEqualTo("2.15.0-external-catalog-item-last-seen-at");
        assertThat(table.getId()).isEqualTo("2.15.0-external-catalog-load");
        assertThat(columnSql + tableSql).doesNotContain("lego_dev", "lego_sandbox", "lego_prod", "DROP ", "UPDATE `",
                "DELETE FROM");
        assertThat(columnSql).contains("ALTER TABLE `lego_test`.`external_catalog_item`",
                "ADD COLUMN `last_seen_at` DATETIME NULL");
        assertThat(tableSql).contains("CREATE TABLE `lego_test`.`external_catalog_load`",
                "PRIMARY KEY (`external_service_id`, `item_type_code`)",
                "REFERENCES `lego_test`.`external_service` (`external_service_id`)");
    }

    @Test
    void catalogItemIdentityWidensTheUniqueKeyAndRewritesNoRow() throws Exception {
        // HOMELAB-186: the unique key gains item_type_code. One ALTER; no row is rewritten or removed.
        ChangeSet identity = changeSets().get(16);
        String sql = ((RawSQLChange) identity.getChanges().get(0)).getSql();

        assertThat(identity.getId()).isEqualTo("2.14.0-catalog-item-type-identity");
        assertThat(sql).doesNotContain("lego_dev", "lego_sandbox", "lego_prod", "DROP TABLE", "DROP COLUMN", "CREATE ",
                "UPDATE ", "DELETE ");
        assertThat(sql).contains("ALTER TABLE `lego_test`.`external_catalog_item`",
                "DROP INDEX `uq_external_catalog_item_service_key`",
                "ADD UNIQUE INDEX `uq_external_catalog_item_service_type_key` "
                        + "(`external_service_id` ASC, `item_type_code` ASC, `external_item_key` ASC)");
        assertThat(identity.getRollback().getChanges()).hasSize(1);
    }

    @Test
    void paymentSellerAmountIsOneNullableColumn() throws Exception {
        // HOMELAB-185: additive, one ALTER. Rows written before it keep NULL and are not rewritten.
        ChangeSet sellerAmount = changeSets().get(15);
        String sql = ((RawSQLChange) sellerAmount.getChanges().get(0)).getSql();

        assertThat(sellerAmount.getId()).isEqualTo("2.13.0-payment-seller-amount");
        assertThat(sql).doesNotContain("lego_dev", "lego_sandbox", "lego_prod", "DROP ", "CREATE ", "UPDATE ", "NOT NULL");
        assertThat(sql).contains("ALTER TABLE `lego_test`.`payment`",
                "ADD COLUMN `seller_amount` DECIMAL(12,5) NULL", "AFTER `amount`");
    }

    @Test
    void onePrimaryCatalogLinkPerItemIsAComputedColumnWithAUniqueIndex() throws Exception {
        // HOMELAB-167: additive, one ALTER. The column is the item id on a primary link and NULL
        // otherwise, so its unique index allows one primary link per item and any number of others.
        ChangeSet onePrimary = changeSets().get(13);
        String sql = ((RawSQLChange) onePrimary.getChanges().get(0)).getSql();

        assertThat(onePrimary.getId()).isEqualTo("2.11.0-one-primary-catalog-link");
        assertThat(sql).doesNotContain("lego_dev", "lego_sandbox", "lego_prod", "DROP ", "CREATE ");
        assertThat(sql).contains("ALTER TABLE `lego_test`.`item_inventory_external_catalog_item`",
                "`primary_item_inventory_id` INT GENERATED ALWAYS AS (IF(`is_primary`, `item_inventory_id`, NULL)) VIRTUAL",
                "ADD UNIQUE INDEX `uq_iieci_one_primary_per_item` (`primary_item_inventory_id` ASC)");
        assertThat(sql).doesNotContain(" STORED");
        for (String statement : StringUtil.processMultiLineSQL(sql, false, true, null)) {
            assertThat(parenthesisDepth(statement)).as(firstLine(statement)).isZero();
        }
        String rollback = ((RawSQLChange) onePrimary.getRollback().getChanges().get(0)).getSql();
        assertThat(rollback).contains("DROP INDEX `uq_iieci_one_primary_per_item`", "DROP COLUMN `primary_item_inventory_id`");
    }

    @Test
    void theWoodenToysCatalogTablesAreNewAndHangOffTheCatalogEntry() throws Exception {
        // HOMELAB-161: two new tables, nothing existing changes. The picture column must hold LEGO's largest
        // pictures (43 MB), which MEDIUMBLOB (16 MB) cannot.
        ChangeSet catalog = changeSets().get(11);
        String sql = ((RawSQLChange) catalog.getChanges().get(0)).getSql();

        assertThat(catalog.getId()).isEqualTo("2.10.0-wooden-toys-catalog");
        assertThat(sql).doesNotContain("lego_dev", "lego_sandbox", "lego_prod", "DROP ", "ALTER ");
        assertThat(dropped(sql, "CREATE\\s+TABLE\\s+`lego_test`\\.`([a-z_]+)`"))
                .containsExactly("lego_wooden_toy_catalog_item", "lego_wooden_toy_catalog_item_image");
        assertThat(sql).contains("REFERENCES `lego_test`.`external_catalog_item` (`external_catalog_item_id`)",
                "REFERENCES `lego_test`.`lego_wooden_toy_catalog_item` (`external_catalog_item_id`)",
                "`image` LONGBLOB NOT NULL",
                "UNIQUE INDEX `uq_lego_wooden_toy_catalog_item_image_sha256` (`external_catalog_item_id`, `sha256`)");
        assertThat(sql).doesNotContain("MEDIUMBLOB NOT NULL");
        for (String statement : StringUtil.processMultiLineSQL(sql, false, true, null)) {
            assertThat(parenthesisDepth(statement)).as(firstLine(statement)).isZero();
        }
        assertThat(catalog.getRollback().getChanges()).hasSize(2);
    }

    @Test
    void sqlSplitsIntoWholeStatementsWithNoDropsAndNoHardCodedSchema() throws Exception {
        RawSQLChange change = (RawSQLChange) baselineChanges().get(0);
        String sql = change.getSql();

        assertThat(sql).doesNotContain("lego_dev", "lego_sandbox", "lego_prod");
        assertThat(sql).doesNotContainPattern("(?i)\\bDROP\\s+(TABLE|SCHEMA|DATABASE)\\b");
        assertThat(change.isSplitStatements()).isTrue();

        List<String> statements = Arrays.asList(StringUtil.processMultiLineSQL(sql, false, true, null));
        List<String> creates = statements.stream().filter(s -> s.contains("CREATE TABLE IF NOT EXISTS")).toList();
        assertThat(creates).hasSize(52);
        // A semicolon inside a quoted COMMENT must not split a statement: each CREATE TABLE's
        // parentheses balance once quoted strings are ignored.
        for (String create : creates) {
            assertThat(parenthesisDepth(create)).as(firstLine(create)).isZero();
        }
        assertThat(String.join("\n", creates))
                .contains("for a LEGO item; this describes what an external system says the item is");
    }

    @Test
    void everyDefaultIsALiteralMySqlAccepts() throws Exception {
        // Workbench writes a string default exactly as typed, so DEFAULT AVAILABLE (no quotes) reaches
        // MySQL as an identifier and the CREATE TABLE fails (found building lego_dev, HOMELAB-46).
        String sql = ((RawSQLChange) baselineChanges().get(0)).getSql();
        Matcher matcher = Pattern.compile("\\bDEFAULT\\s+([^\\s,)]+)").matcher(sql);
        List<String> bad = new java.util.ArrayList<>();
        while (matcher.find()) {
            String value = matcher.group(1);
            boolean literal = value.startsWith("'") || value.startsWith("(") || value.matches("-?[0-9.]+")
                    || value.matches("(?i)NULL|TRUE|FALSE|CURRENT_TIMESTAMP(\\(\\d*\\))?|CHARACTER");
            if (!literal) {
                bad.add(value);
            }
        }
        assertThat(bad).as("unquoted DEFAULT values").isEmpty();
    }

    @Test
    void createsTheTablesTheModelHas() throws Exception {
        String sql = ((RawSQLChange) baselineChanges().get(0)).getSql();
        // getSql() returns the SQL with ${environment-schema} already replaced (lego_test here).
        Matcher matcher = Pattern.compile("CREATE TABLE IF NOT EXISTS `lego_test`\\.`([a-z_0-9]+)`").matcher(sql);
        List<String> tables = new java.util.ArrayList<>();
        while (matcher.find()) {
            tables.add(matcher.group(1));
        }
        assertThat(tables).hasSize(52).doesNotHaveDuplicates()
                .contains("item_inventory", "item_inventory_seed_source", "marketplace_listing_sync_request",
                        "pricing_snapshot", "party_external_identity", "transaction_item_revenue");
    }

    @Test
    void marketSnapshotReferenceOnlyAddsNullableColumnsAndCanRollBack() throws Exception {
        ChangeSet changeSet = changeSets().get(2);
        String sql = ((RawSQLChange) changeSet.getChanges().get(0)).getSql();

        assertThat(sql).doesNotContain("lego_dev", "lego_sandbox", "lego_prod");
        assertThat(sql).doesNotContainPattern("(?i)\\bDROP\\b");
        assertThat(sql).contains("`lego_test`.`pricing_decision`", "`lego_test`.`pricing_apply_readiness`");
        assertThat(Pattern.compile("ADD COLUMN `market_snapshot_(id|captured_at)` [A-Z]+ NULL DEFAULT NULL").matcher(sql).results())
                .hasSize(4);
        assertThat(changeSet.getRollback().getChanges()).hasSize(1);
    }

    @Test
    void pricingDecisionGuardOnlyAddsNullableColumnsAndCanRollBack() throws Exception {
        ChangeSet changeSet = changeSets().get(3);
        String sql = ((RawSQLChange) changeSet.getChanges().get(0)).getSql();

        assertThat(sql).doesNotContain("lego_dev", "lego_sandbox", "lego_prod");
        assertThat(sql).doesNotContainPattern("(?i)\\bDROP\\b");
        assertThat(sql).contains("`lego_test`.`pricing_decision`");
        assertThat(sql).contains("ADD COLUMN `guard_status_code` VARCHAR(32) NULL DEFAULT NULL",
                "ADD COLUMN `guard_reason_code` VARCHAR(64) NULL DEFAULT NULL");
        assertThat(changeSet.getRollback().getChanges()).hasSize(1);
    }

    @Test
    void theDropsRemoveExactlyTheOldPricingTablesAndLinksAndCanRollBack() throws Exception {
        // HOMELAB-66 phase B and HOMELAB-67: nothing else may be dropped.
        ChangeSet readiness = changeSets().get(4);
        ChangeSet crawl = changeSets().get(5);
        String readinessSql = ((RawSQLChange) readiness.getChanges().get(0)).getSql();
        String crawlSql = ((RawSQLChange) crawl.getChanges().get(0)).getSql();
        String both = readinessSql + "\n" + crawlSql;

        assertThat(both).doesNotContain("lego_dev", "lego_sandbox", "lego_prod", "marketplace_pricing");
        assertThat(dropped(both, "DROP\\s+TABLE\\s+`lego_test`\\.`([a-z_]+)`"))
                .containsExactly("pricing_apply_readiness", "pricing_snapshot_listing", "pricing_snapshot", "pricing_crawl_work_item");
        assertThat(dropped(both, "DROP\\s+COLUMN\\s+`([a-z_]+)`"))
                .containsExactly("pricing_apply_readiness_id", "pricing_snapshot_id");
        assertThat(dropped(both, "DROP\\s+FOREIGN\\s+KEY\\s+`([a-z_0-9]+)`"))
                .containsExactly("fk_marketplace_listing_sync_request_apply_readiness1", "fk_pricing_decision_snapshot1");
        // The readiness table goes first: it references pricing_snapshot.
        assertThat(readinessSql).contains("DROP TABLE `lego_test`.`pricing_apply_readiness`");
        assertThat(readiness.getRollback().getChanges()).hasSize(1);
        assertThat(crawl.getRollback().getChanges()).hasSize(1);
    }

    private static List<String> dropped(String sql, String regex) {
        Matcher matcher = Pattern.compile(regex).matcher(sql);
        List<String> names = new java.util.ArrayList<>();
        while (matcher.find()) {
            names.add(matcher.group(1));
        }
        return names;
    }

    @Test
    void thePhotoKeywordColumnsAreNullableAndOnlyAdded() throws Exception {
        // HOMELAB-96: NULL means "the photo has no such keyword", so none of the three may have a default value.
        ChangeSet photoKeywords = changeSets().get(6);
        String sql = ((RawSQLChange) photoKeywords.getChanges().get(0)).getSql();

        assertThat(sql).doesNotContain("lego_dev", "lego_sandbox", "lego_prod", "DROP ", "NOT NULL");
        assertThat(sql).contains("`lego_test`.`item_inventory_photo`");
        assertThat(dropped(sql, "ADD\\s+COLUMN\\s+`([a-z_]+)`\\s+\\w+\\s+NULL\\s+DEFAULT\\s+NULL"))
                .containsExactly("sealed_keyword", "built_once_keyword", "keywords");
        assertThat(photoKeywords.getRollback().getChanges()).hasSize(1);
    }

    @Test
    void theLotImageColumnsAreNullableAndOnlyAdded() throws Exception {
        // HOMELAB-92: NULL means "LegoHunter has stored no image on the lot", which is true for every existing listing.
        ChangeSet lotImage = changeSets().get(7);
        String sql = ((RawSQLChange) lotImage.getChanges().get(0)).getSql();

        assertThat(sql).doesNotContain("lego_dev", "lego_sandbox", "lego_prod", "DROP ", "NOT NULL");
        assertThat(sql).contains("`lego_test`.`bricklink_marketplace_listing`");
        assertThat(dropped(sql, "ADD\\s+COLUMN\\s+`([a-z0-9_]+)`\\s+[\\w()]+\\s+NULL\\s+DEFAULT\\s+NULL"))
                .containsExactly("lot_image_md5", "lot_image_synced_at");
        assertThat(lotImage.getRollback().getChanges()).hasSize(1);
    }

    @Test
    void theExtendedDescriptionColumnsAreNullableAndOnlyAdded() throws Exception {
        // HOMELAB-82: NULL means "LegoHunter has stored no Extended Description on the lot", true for every existing listing.
        ChangeSet extendedDescription = changeSets().get(8);
        String sql = ((RawSQLChange) extendedDescription.getChanges().get(0)).getSql();

        assertThat(sql).doesNotContain("lego_dev", "lego_sandbox", "lego_prod", "DROP ", "NOT NULL");
        assertThat(sql).contains("`lego_test`.`bricklink_marketplace_listing`");
        assertThat(dropped(sql, "ADD\\s+COLUMN\\s+`([a-z0-9_]+)`\\s+[\\w()]+\\s+NULL\\s+DEFAULT\\s+NULL"))
                .containsExactly("extended_description_hash", "extended_description_synced_at");
        assertThat(extendedDescription.getRollback().getChanges()).hasSize(1);
    }

    @Test
    void realChangelogRefusesUpdateOnABuiltSchemaButSyncs() throws Exception {
        JdbcDataSource dataSource = new JdbcDataSource();
        dataSource.setURL("jdbc:h2:mem:baseline" + System.nanoTime() + ";DB_CLOSE_DELAY=-1");
        try (Connection connection = dataSource.getConnection(); Statement statement = connection.createStatement()) {
            statement.execute("CREATE TABLE item_inventory (item_inventory_id INT)");
        }

        assertThatThrownBy(() -> run(dataSource, DeployerMode.UPDATE)).hasStackTraceContaining("CHANGELOG_SYNC");

        run(dataSource, DeployerMode.CHANGELOG_SYNC);
        try (Connection connection = dataSource.getConnection();
             Statement statement = connection.createStatement();
             ResultSet resultSet = statement.executeQuery("SELECT ID, EXECTYPE FROM DATABASECHANGELOG")) {
            // CHANGELOG_SYNC records every changeset without running it, the reference data included.
            assertThat(resultSet.next()).isTrue();
            assertThat(resultSet.getString(1) + ":" + resultSet.getString(2)).isEqualTo("2.0.0-baseline:EXECUTED");
            assertThat(resultSet.next()).isTrue();
            assertThat(resultSet.getString(1) + ":" + resultSet.getString(2)).isEqualTo("2.1.0-reference-data:EXECUTED");
            assertThat(resultSet.next()).isTrue();
            assertThat(resultSet.getString(1) + ":" + resultSet.getString(2)).isEqualTo("2.2.0-market-snapshot-reference:EXECUTED");
            assertThat(resultSet.next()).isTrue();
            assertThat(resultSet.getString(1) + ":" + resultSet.getString(2)).isEqualTo("2.3.0-pricing-decision-guard:EXECUTED");
            assertThat(resultSet.next()).isTrue();
            assertThat(resultSet.getString(1) + ":" + resultSet.getString(2)).isEqualTo("2.4.0-drop-pricing-apply-readiness:EXECUTED");
            assertThat(resultSet.next()).isTrue();
            assertThat(resultSet.getString(1) + ":" + resultSet.getString(2)).isEqualTo("2.4.0-drop-legacy-pricing-crawl:EXECUTED");
            assertThat(resultSet.next()).isTrue();
            assertThat(resultSet.getString(1) + ":" + resultSet.getString(2)).isEqualTo("2.5.0-photo-keywords:EXECUTED");
            assertThat(resultSet.next()).isTrue();
            assertThat(resultSet.getString(1) + ":" + resultSet.getString(2)).isEqualTo("2.6.0-lot-image-sync:EXECUTED");
            assertThat(resultSet.next()).isTrue();
            assertThat(resultSet.getString(1) + ":" + resultSet.getString(2)).isEqualTo("2.7.0-extended-description-sync:EXECUTED");
            assertThat(resultSet.next()).isTrue();
            assertThat(resultSet.getString(1) + ":" + resultSet.getString(2)).isEqualTo("2.8.0-photo-upload-tokens:EXECUTED");
            assertThat(resultSet.next()).isTrue();
            assertThat(resultSet.getString(1) + ":" + resultSet.getString(2)).isEqualTo("2.9.0-photo-upload-batches:EXECUTED");
            assertThat(resultSet.next()).isTrue();
            assertThat(resultSet.getString(1) + ":" + resultSet.getString(2)).isEqualTo("2.10.0-wooden-toys-catalog:EXECUTED");
            assertThat(resultSet.next()).isTrue();
            assertThat(resultSet.getString(1) + ":" + resultSet.getString(2)).isEqualTo("2.10.0-lego-catalog-capability:EXECUTED");
            assertThat(resultSet.next()).isTrue();
            assertThat(resultSet.getString(1) + ":" + resultSet.getString(2)).isEqualTo("2.11.0-one-primary-catalog-link:EXECUTED");
            assertThat(resultSet.next()).isTrue();
            assertThat(resultSet.getString(1) + ":" + resultSet.getString(2)).isEqualTo("2.12.0-svendborg-auction-platform:EXECUTED");
            assertThat(resultSet.next()).isTrue();
            assertThat(resultSet.getString(1) + ":" + resultSet.getString(2)).isEqualTo("2.13.0-payment-seller-amount:EXECUTED");
            assertThat(resultSet.next()).isTrue();
            assertThat(resultSet.getString(1) + ":" + resultSet.getString(2)).isEqualTo("2.14.0-catalog-item-type-identity:EXECUTED");
            assertThat(resultSet.next()).isTrue();
            assertThat(resultSet.getString(1) + ":" + resultSet.getString(2)).isEqualTo("2.15.0-external-catalog-item-last-seen-at:EXECUTED");
            assertThat(resultSet.next()).isTrue();
            assertThat(resultSet.getString(1) + ":" + resultSet.getString(2)).isEqualTo("2.15.0-external-catalog-load:EXECUTED");
            assertThat(resultSet.next()).isTrue();
            assertThat(resultSet.getString(1) + ":" + resultSet.getString(2)).isEqualTo("2.16.0-wooden-toy-bricklink-pairs:EXECUTED");
            assertThat(resultSet.next()).isTrue();
            assertThat(resultSet.getString(1) + ":" + resultSet.getString(2)).isEqualTo("2.17.0-item-inventory-box-index:EXECUTED");
            assertThat(resultSet.next()).isTrue();
            assertThat(resultSet.getString(1) + ":" + resultSet.getString(2)).isEqualTo("2.17.0-item-inventory-internal-notes:EXECUTED");
            assertThat(resultSet.next()).isTrue();
            assertThat(resultSet.getString(1) + ":" + resultSet.getString(2)).isEqualTo("2.18.0-item-inventory-legacy-reference:EXECUTED");
            assertThat(resultSet.next()).isTrue();
            assertThat(resultSet.getString(1) + ":" + resultSet.getString(2)).isEqualTo("2.19.0-moc-decal-accessory-reference-data:EXECUTED");
            assertThat(resultSet.next()).isTrue();
            assertThat(resultSet.getString(1) + ":" + resultSet.getString(2)).isEqualTo("2.20.0-cost-type-code-width:EXECUTED");
            assertThat(resultSet.next()).isTrue();
            assertThat(resultSet.getString(1) + ":" + resultSet.getString(2)).isEqualTo("2.20.0-transaction-cost-cost-type-code-width:EXECUTED");
            assertThat(resultSet.next()).isTrue();
            assertThat(resultSet.getString(1) + ":" + resultSet.getString(2)).isEqualTo("2.20.0-transaction-item-cost-cost-type-code-width:EXECUTED");
            assertThat(resultSet.next()).isTrue();
            assertThat(resultSet.getString(1) + ":" + resultSet.getString(2)).isEqualTo("2.20.0-cost-types-fees-refund-materials-other:EXECUTED");
            assertThat(resultSet.next()).isTrue();
            assertThat(resultSet.getString(1) + ":" + resultSet.getString(2)).isEqualTo("2.21.0-transactions-notes-width:EXECUTED");
            assertThat(resultSet.next()).isTrue();
            assertThat(resultSet.getString(1) + ":" + resultSet.getString(2)).isEqualTo("2.22.0-price-status:EXECUTED");
            assertThat(resultSet.next()).isTrue();
            assertThat(resultSet.getString(1) + ":" + resultSet.getString(2)).isEqualTo("2.22.0-price-status-rows:EXECUTED");
            assertThat(resultSet.next()).isTrue();
            assertThat(resultSet.getString(1) + ":" + resultSet.getString(2)).isEqualTo("2.22.0-transaction-item-price-status:EXECUTED");
            assertThat(resultSet.next()).isTrue();
            assertThat(resultSet.getString(1) + ":" + resultSet.getString(2)).isEqualTo("2.22.0-item-inventory-price-status:EXECUTED");
            assertThat(resultSet.next()).isTrue();
            assertThat(resultSet.getString(1) + ":" + resultSet.getString(2)).isEqualTo("2.22.0-item-inventory-price-status-backfill:EXECUTED");
            assertThat(resultSet.next()).isTrue();
            assertThat(resultSet.getString(1) + ":" + resultSet.getString(2)).isEqualTo("2.23.0-migration-loaded-row:EXECUTED");
            assertThat(resultSet.next()).isTrue();
            assertThat(resultSet.getString(1) + ":" + resultSet.getString(2)).isEqualTo("2.24.0-ebay-payment-platform:EXECUTED");
            assertThat(resultSet.next()).isTrue();
            assertThat(resultSet.getString(1) + ":" + resultSet.getString(2)).isEqualTo("2.25.0-postage-cost-types:EXECUTED");
            assertThat(resultSet.next()).isTrue();
            assertThat(resultSet.getString(1) + ":" + resultSet.getString(2)).isEqualTo("2.26.0-ha-bricks-brickstickershop-reference-data:EXECUTED");
            assertThat(resultSet.next()).isTrue();
            assertThat(resultSet.getString(1) + ":" + resultSet.getString(2)).isEqualTo("2.27.0-private-designer-reference-data:EXECUTED");
            assertThat(resultSet.next()).isFalse();
        }
    }

    private static void run(JdbcDataSource dataSource, DeployerMode mode) throws Exception {
        DeployerLiquibase liquibase = new DeployerLiquibase(mode);
        liquibase.setDataSource(dataSource);
        liquibase.setChangeLog("classpath:/" + MASTER);
        liquibase.setChangeLogParameters(java.util.Map.of("environment-schema", "PUBLIC"));
        liquibase.setResourceLoader(new DefaultResourceLoader());
        liquibase.afterPropertiesSet();
    }

    private static List<ChangeSet> changeSets() throws Exception {
        JdbcDataSource dataSource = new JdbcDataSource();
        dataSource.setURL("jdbc:h2:mem:parse" + System.nanoTime());
        try (Connection connection = dataSource.getConnection()) {
            Database database = DatabaseFactory.getInstance()
                    .findCorrectDatabaseImplementation(new JdbcConnection(connection));
            Liquibase liquibase = new Liquibase(MASTER, new ClassLoaderResourceAccessor(), database);
            liquibase.getChangeLogParameters().set("environment-schema", "lego_test");
            DatabaseChangeLog changeLog = liquibase.getDatabaseChangeLog();
            return changeLog.getChangeSets();
        }
    }

    private static List<Change> baselineChanges() throws Exception {
        return changeSets().get(0).getChanges();
    }

    static int parenthesisDepth(String statement) {
        int depth = 0;
        Character quote = null;
        for (char c : statement.toCharArray()) {
            if (quote != null) {
                if (c == quote) {
                    quote = null;
                }
            } else if (c == '\'' || c == '`' || c == '"') {
                quote = c;
            } else if (c == '(') {
                depth++;
            } else if (c == ')') {
                depth--;
            }
        }
        return depth;
    }

    static String firstLine(String statement) {
        return statement.strip().lines().filter(line -> line.contains("CREATE TABLE")).findFirst().orElse(statement);
    }
}

package net.lego.database.deployer.config;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.DefaultResourceLoader;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Runs the real changelog's 2.1.0-reference-data changeset on H2 (HOMELAB-57). The baseline SQL is
 * MySQL-only, so H2 records it without running it; the lookup tables are created here with the
 * columns the baseline gives them. Checks that an empty database gets every row, that a re-run
 * changes nothing, and that a database already holding the rows (lego_sandbox) is left as it is.
 */
class ReferenceDataChangelogTest {

    private static final String MASTER = "db/changelog/db.changelog-master.yaml";

    /** Rows per table, as exported from lego_sandbox on 2026-11-08. */
    private static final Map<String, Integer> EXPECTED_ROWS = new LinkedHashMap<>();

    static {
        EXPECTED_ROWS.put("external_service_type", 5);
        // 10 from 2.1.0-reference-data, plus five makers and shops from 2.19.0 (HOMELAB-213),
        // plus HA Bricks and BrickStickerShop from 2.26.0 (HOMELAB-227),
        // plus Private Designer from 2.27.0 (HOMELAB-230).
        EXPECTED_ROWS.put("external_service", 18);
        // 8 from 2.1.0-reference-data, plus (1, CATALOG) from 2.10.0-lego-catalog-capability (HOMELAB-161).
        EXPECTED_ROWS.put("external_service_capability", 9);
        EXPECTED_ROWS.put("condition", 11);
        // 6 from 2.1.0-reference-data, plus two fees, the tax refund, materials and other from 2.20.0 (HOMELAB-209),
        // plus postage and postage insurance from 2.25.0 (HOMELAB-225).
        EXPECTED_ROWS.put("cost_type", 13);
        EXPECTED_ROWS.put("transaction_type", 10);
        // 5 from 2.1.0-reference-data, plus Svendborg Auktionerne ApS from 2.12.0 (HOMELAB-184),
        // plus Unknown, Retail Store, LEGO and six shops from 2.19.0 (HOMELAB-213),
        // plus HA Bricks and BrickStickerShop from 2.26.0 (HOMELAB-227).
        EXPECTED_ROWS.put("transaction_platform", 17);
        // 2 from 2.1.0-reference-data, plus eBay from 2.24.0 (HOMELAB-219).
        EXPECTED_ROWS.put("payment_platform", 3);
        EXPECTED_ROWS.put("carrier", 4);
        EXPECTED_ROWS.put("item_inventory_sale_intent", 3);
        // 5 from 2.1.0-reference-data, plus UNCONFIRMED, NOT_BUILT, NOT_RECEIVED and APPLIED from 2.19.0 (HOMELAB-213).
        EXPECTED_ROWS.put("item_inventory_state", 9);
        // New table of 2.22.0 (HOMELAB-215).
        EXPECTED_ROWS.put("price_status", 6);
    }

    private JdbcDataSource dataSource;

    @BeforeEach
    void setUp() throws SQLException {
        dataSource = new JdbcDataSource();
        dataSource.setURL("jdbc:h2:mem:reference" + System.nanoTime() + ";DB_CLOSE_DELAY=-1");
        execute("""
                CREATE TABLE external_service_type (external_service_type_id INT PRIMARY KEY,
                  external_service_type_name VARCHAR(45), external_service_type_description VARCHAR(255));
                CREATE TABLE external_service (external_service_id INT PRIMARY KEY, service_code VARCHAR(64),
                  display_name VARCHAR(128), service_url VARCHAR(255), external_service_type_id INT);
                CREATE TABLE external_service_capability (external_service_id INT, capability_code VARCHAR(64),
                  PRIMARY KEY (external_service_id, capability_code));
                CREATE TABLE condition (condition_id INT PRIMARY KEY, condition_code VARCHAR(4),
                  condition_description VARCHAR(45), condition_text VARCHAR(255));
                CREATE TABLE cost_type (cost_type_code VARCHAR(30) PRIMARY KEY, cost_type_name VARCHAR(45),
                  cost_type_description VARCHAR(255));
                CREATE TABLE transaction_type (transaction_type_code VARCHAR(2) PRIMARY KEY,
                  transaction_type_description VARCHAR(45), conversion_factor INT);
                CREATE TABLE transaction_platform (transaction_platform_id INT PRIMARY KEY,
                  transaction_platform_name VARCHAR(45));
                CREATE TABLE payment_platform (payment_platform_id INT PRIMARY KEY,
                  payment_platform_name VARCHAR(45), payment_platform_url VARCHAR(255));
                CREATE TABLE carrier (carrier_code VARCHAR(32) PRIMARY KEY, carrier_name VARCHAR(64),
                  tracking_url_pattern VARCHAR(255));
                CREATE TABLE item_inventory_sale_intent (sale_intent_code VARCHAR(32) PRIMARY KEY,
                  sale_intent_name VARCHAR(64), sale_intent_description VARCHAR(255), active BOOLEAN, sort_order INT);
                CREATE TABLE item_inventory_state (inventory_state_code VARCHAR(32) PRIMARY KEY,
                  inventory_state_name VARCHAR(64), inventory_state_description VARCHAR(255), active BOOLEAN, sort_order INT);
                CREATE TABLE price_status (price_status_code VARCHAR(30) PRIMARY KEY,
                  price_status_name VARCHAR(100), price_status_description VARCHAR(500));
                """);
    }

    @Test
    void anEmptyDatabaseGetsEveryLookupRowAndARerunChangesNothing() throws Exception {
        update();
        assertRowCounts();
        assertThat(value("SELECT service_code FROM external_service WHERE external_service_id = 2")).isEqualTo("BRICKLINK");
        assertThat(value("SELECT condition_code FROM condition WHERE condition_id = 11")).isEqualTo("SL");
        assertThat(value("SELECT condition_text FROM condition WHERE condition_id = 1")).isNull();
        assertThat(value("SELECT conversion_factor FROM transaction_type WHERE transaction_type_code = 'S'")).isEqualTo("-1");
        assertThat(value("SELECT ID FROM DATABASECHANGELOG WHERE ID = '2.1.0-reference-data'")).isEqualTo("2.1.0-reference-data");
        assertThat(value("SELECT COUNT(*) FROM external_service_capability WHERE external_service_id = 1 AND capability_code = 'CATALOG'"))
                .as("the LEGO service provides a catalog (HOMELAB-161)").isEqualTo("1");
        assertThat(value("SELECT transaction_platform_name FROM transaction_platform WHERE transaction_platform_id = 6"))
                .as("the sixth transaction platform (HOMELAB-184)").isEqualTo("Svendborg Auktionerne ApS");
        assertThat(value("SELECT payment_platform_name || ' ' || payment_platform_url FROM payment_platform"
                + " WHERE payment_platform_id = 3"))
                .as("the third payment platform (HOMELAB-219)").isEqualTo("eBay https://www.ebay.com/");
        assertThat(value("SELECT payment_platform_name FROM payment_platform WHERE payment_platform_id = 1"))
                .isEqualTo("PayPal");

        update();
        assertRowCounts();
    }

    @Test
    void theRowsForMocsDecalsAndAccessoriesCarryTheirIds() throws Exception {
        // HOMELAB-213: no id is generated, so every environment gets the same ones.
        update();

        assertThat(value("SELECT GROUP_CONCAT(inventory_state_code ORDER BY sort_order SEPARATOR ',') FROM item_inventory_state WHERE sort_order > 50"))
                .isEqualTo("UNCONFIRMED,NOT_BUILT,NOT_RECEIVED,APPLIED");
        assertThat(value("SELECT COUNT(*) FROM item_inventory_state WHERE active = TRUE")).isEqualTo("9");
        assertThat(value("SELECT GROUP_CONCAT(service_code ORDER BY external_service_id SEPARATOR ',') FROM external_service WHERE external_service_id BETWEEN 11 AND 15"))
                .isEqualTo("OKBRICKWORKS,FX_BRICKS,BRICK_TRAIN_DEPOT,BULLETBRICKS_TRAINS,COMMISSIONED_DESIGN");
        assertThat(value("SELECT COUNT(*) FROM external_service WHERE external_service_id BETWEEN 11 AND 15 AND external_service_type_id = 4"))
                .as("all five are third-party producers").isEqualTo("5");
        assertThat(value("SELECT service_url FROM external_service WHERE service_code = 'COMMISSIONED_DESIGN'"))
                .as("not a shop, so no web address").isNull();
        assertThat(value("SELECT GROUP_CONCAT(transaction_platform_name ORDER BY transaction_platform_id SEPARATOR ',') FROM transaction_platform WHERE transaction_platform_id BETWEEN 7 AND 15"))
                .isEqualTo("Unknown,Retail Store,LEGO,Brick Model Railroader,Brick Train Depot,Fx Bricks,OKBrickWorks,Rebrickable,Etsy");
    }

    @Test
    void modelsOfPrivateDesignersHaveOneServiceWithoutAWebAddressAndNoPlatform() throws Exception {
        // HOMELAB-230: one general row, so that no person is named in reference data.
        update();

        assertThat(value("SELECT CONCAT(external_service_id, ':', service_code, ':', display_name, ':', external_service_type_id, ':', COALESCE(service_url, 'none')) FROM external_service WHERE external_service_id > 17"))
                .isEqualTo("18:PRIVATE_DESIGNER:Private Designer:4:none");
        assertThat(value("SELECT MAX(transaction_platform_id) FROM transaction_platform")).isEqualTo("17");
    }

    @Test
    void theTwoLaterShopsHaveAServiceAndAPlatformWithTheSameId() throws Exception {
        // HOMELAB-227: HA Bricks and BrickStickerShop follow the rows of 2.19.0, each with its id.
        update();

        assertThat(value("SELECT GROUP_CONCAT(CONCAT(external_service_id, ':', service_code, ':', display_name) ORDER BY external_service_id SEPARATOR ',') FROM external_service WHERE external_service_id IN (16, 17)"))
                .isEqualTo("16:HA_BRICKS:HA Bricks,17:BRICKSTICKERSHOP:BrickStickerShop");
        assertThat(value("SELECT COUNT(*) FROM external_service WHERE external_service_id IN (16, 17) AND external_service_type_id = 4 AND service_url LIKE 'https://%'"))
                .as("both are third-party producers with a web address").isEqualTo("2");
        assertThat(value("SELECT GROUP_CONCAT(CONCAT(transaction_platform_id, ':', transaction_platform_name) ORDER BY transaction_platform_id SEPARATOR ',') FROM transaction_platform WHERE transaction_platform_id > 15"))
                .isEqualTo("16:HA Bricks,17:BrickStickerShop");
        assertThat(value("SELECT MAX(transaction_platform_id) FROM transaction_platform")).isEqualTo("17");
        assertThat(value("SELECT COUNT(*) FROM external_service s JOIN transaction_platform p ON p.transaction_platform_id = s.external_service_id AND p.transaction_platform_name = s.display_name WHERE s.external_service_id > 15"))
                .as("the platform of a shop has the name of its service").isEqualTo("2");
    }

    @Test
    void theNewCostTypesAndThePriceStatusesAreLoaded() throws Exception {
        update();

        // HOMELAB-209: the two fee codes are the ones that did not fit in ten characters.
        assertThat(value("SELECT GROUP_CONCAT(cost_type_code ORDER BY cost_type_code SEPARATOR ',') FROM cost_type"))
                .isEqualTo("DISCOUNT,FEE,INSURANCE,MARKETPLACE_FEE,MATERIALS,OTHER,PAYMENT_FEE,POSTAGE,POSTAGE_INSURANCE,"
                        + "PRICE,SHIPPING,TAX,TAX_REFUND");
        // HOMELAB-225: what a label costs has its own types, and the two older types say what they are.
        assertThat(value("SELECT cost_type_name FROM cost_type WHERE cost_type_code = 'POSTAGE_INSURANCE'"))
                .isEqualTo("Postage Insurance");
        assertThat(value("SELECT cost_type_description FROM cost_type WHERE cost_type_code = 'SHIPPING'"))
                .as("2.25.0 gives the older row its new text, and leaves one row").startsWith("The shipping charge of an order.");
        assertThat(value("SELECT cost_type_description FROM cost_type WHERE cost_type_code = 'INSURANCE'"))
                .startsWith("The insurance charge of an order.");
        assertThat(value("SELECT MAX(LENGTH(cost_type_description)) <= 255 FROM cost_type")).isEqualToIgnoringCase("true");
        assertThat(value("SELECT COUNT(*) FROM cost_type WHERE cost_type_name IS NULL OR cost_type_description IS NULL"))
                .as("every cost type has a name and a description").isEqualTo("0");
        assertThat(value("SELECT cost_type_name FROM cost_type WHERE cost_type_code = 'MARKETPLACE_FEE'")).isEqualTo("Marketplace Fee");
        // HOMELAB-215
        assertThat(value("SELECT GROUP_CONCAT(price_status_code ORDER BY price_status_code SEPARATOR ',') FROM price_status"))
                .isEqualTo("ALLOCATED,CATALOG_PRICE,ESTIMATED,TRANSACTION_PRICE,UNKNOWN,UNSPLIT");
        assertThat(value("SELECT COUNT(*) FROM price_status WHERE price_status_name IS NULL OR price_status_description IS NULL"))
                .as("every price status has a name and a description").isEqualTo("0");
        assertThat(value("SELECT price_status_name FROM price_status WHERE price_status_code = 'TRANSACTION_PRICE'"))
                .isEqualTo("Transaction Price");
    }

    @Test
    void aDatabaseThatAlreadyHoldsTheRowsIsLeftAsItIs() throws Exception {
        // lego_sandbox: identical rows already present, plus one row the changeset does not know.
        execute("""
                INSERT INTO external_service_type VALUES (2, 'MARKETPLACE', 'Marketplace');
                INSERT INTO external_service VALUES (2, 'BRICKLINK', 'BrickLink', 'https://www.bricklink.com', 2);
                INSERT INTO carrier VALUES ('local_courier', 'Local courier', NULL);
                """);

        update();

        assertThat(count("external_service")).isEqualTo(18);
        assertThat(count("external_service_type")).isEqualTo(5);
        assertThat(count("carrier")).isEqualTo(5);
        assertThat(value("SELECT carrier_name FROM carrier WHERE carrier_code = 'local_courier'")).isEqualTo("Local courier");
    }

    private void assertRowCounts() throws SQLException {
        for (Map.Entry<String, Integer> expected : EXPECTED_ROWS.entrySet()) {
            assertThat(count(expected.getKey())).as(expected.getKey()).isEqualTo(expected.getValue());
        }
    }

    private void update() throws Exception {
        DeployerLiquibase liquibase = new DeployerLiquibase(DeployerMode.UPDATE);
        liquibase.setDataSource(dataSource);
        liquibase.setChangeLog("classpath:/" + MASTER);
        liquibase.setChangeLogParameters(Map.of("environment-schema", "PUBLIC"));
        liquibase.setResourceLoader(new DefaultResourceLoader());
        liquibase.afterPropertiesSet();
    }

    private int count(String table) throws SQLException {
        return Integer.parseInt(value("SELECT COUNT(*) FROM " + table));
    }

    private String value(String sql) throws SQLException {
        try (Connection connection = dataSource.getConnection();
             Statement statement = connection.createStatement();
             ResultSet resultSet = statement.executeQuery(sql)) {
            return resultSet.next() ? resultSet.getString(1) : null;
        }
    }

    private void execute(String sql) throws SQLException {
        try (Connection connection = dataSource.getConnection(); Statement statement = connection.createStatement()) {
            for (String part : sql.split(";")) {
                if (!part.isBlank()) {
                    statement.execute(part);
                }
            }
        }
    }
}

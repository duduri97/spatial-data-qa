package io.github.duduri97.qa;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationVersion;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import static org.assertj.core.api.Assertions.assertThat;

/** Upgrades a database that already has a version, in a schema of its own. */
@EnabledIfEnvironmentVariable(named = "QA_TEST_DB_URL", matches = ".+")
class ReceiptMigrationTest {
    @Test
    void givesExistingVersionsAReceipt() {
        JdbcClient jdbc = JdbcClient.create(new DriverManagerDataSource(System.getenv("QA_TEST_DB_URL"),
                System.getenv().getOrDefault("QA_TEST_DB_USER", "spatial_qa"),
                System.getenv().getOrDefault("QA_TEST_DB_PASSWORD", "")));
        jdbc.sql("DROP SCHEMA IF EXISTS receipt_upgrade CASCADE").update();

        migrate("4");
        jdbc.sql("""
                INSERT INTO receipt_upgrade.layer_version (id, layer_code, status, feature_count, geojson, created_at)
                VALUES (gen_random_uuid(), 'equipment-points', 'PASSED', 7, '{"type":"FeatureCollection","features":[]}',
                        '2026-12-01T00:00:00Z')""").update();
        migrate("5");

        assertThat(jdbc.sql("""
                SELECT count(*) FROM receipt_upgrade.dataset_receipt r
                JOIN receipt_upgrade.layer_version v ON v.id = r.version_id AND v.created_at = r.finished_at
                WHERE r.layer_code = 'equipment-points' AND r.source = 'UPLOAD' AND r.status = 'STORED' AND r.row_count = 7
                """).query(Integer.class).single()).isEqualTo(1);
        jdbc.sql("DROP SCHEMA receipt_upgrade CASCADE").update();
    }

    private static void migrate(String version) {
        Flyway.configure()
                .dataSource(System.getenv("QA_TEST_DB_URL"), System.getenv().getOrDefault("QA_TEST_DB_USER", "spatial_qa"),
                        System.getenv().getOrDefault("QA_TEST_DB_PASSWORD", ""))
                .schemas("receipt_upgrade").target(MigrationVersion.fromVersion(version)).load().migrate();
    }
}

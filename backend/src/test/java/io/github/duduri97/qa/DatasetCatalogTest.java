package io.github.duduri97.qa;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@EnabledIfEnvironmentVariable(named = "QA_TEST_DB_URL", matches = ".+")
class DatasetCatalogTest {
    private static final String POINTS = "equipment-points";
    private static final String PIPES = "underground-pipe-lines";

    @Autowired
    private LayerService layers;
    @Autowired
    private DatasetRepository datasets;
    @Autowired
    private JdbcClient jdbc;

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> System.getenv("QA_TEST_DB_URL"));
        registry.add("spring.datasource.username", () -> System.getenv().getOrDefault("QA_TEST_DB_USER", "spatial_qa"));
        registry.add("spring.datasource.password", () -> System.getenv().getOrDefault("QA_TEST_DB_PASSWORD", ""));
    }

    @Test
    void listsClassifiedDatasetsWithTheChecksThatApplyToThem() {
        QaTypes.Dataset pipes = datasets.datasets().stream()
                .filter(dataset -> dataset.code().equals("underground-pipes")).findFirst().orElseThrow();
        assertThat(pipes.topic()).isEqualTo(new QaTypes.Topic("관로", "시설"));
        assertThat(pipes.role()).isEqualTo(QaTypes.Role.SUPPORTING);
        assertThat(pipes.classified()).isTrue();
        assertThat(pipes.layers()).singleElement().satisfies(layer -> {
            assertThat(layer.geometryKind()).isEqualTo(QaTypes.GeometryKind.LINE);
            assertThat(layer.rules()).containsExactly(
                    new QaTypes.CheckRule("ZERO_LENGTH_LINE", 10), new QaTypes.CheckRule("REQUIRED_NAME", 20));
        });
    }

    @Test
    void sameProblemsBlockReferenceDataButOnlyWarnForSupportingData() throws IOException {
        QaTypes.VersionDetails equipment = layers.upload(POINTS, sample("equipment-review"));
        assertThat(equipment.status()).isEqualTo(QaTypes.Status.FAILED);
        assertThat(equipment.issues()).extracting(QaTypes.Issue::code)
                .containsExactly("REQUIRED_NAME", "DUPLICATE_LOCATION");
        assertThat(equipment.warningCount()).isZero();

        QaTypes.VersionDetails pipes = layers.upload(PIPES, sample("pipes-v1"));
        assertThat(pipes.status()).isEqualTo(QaTypes.Status.PASSED);
        assertThat(pipes.issues()).extracting(QaTypes.Issue::code).containsExactly("REQUIRED_NAME", "ZERO_LENGTH_LINE");
        assertThat(pipes.issues()).extracting(QaTypes.Issue::severity).containsOnly(QaTypes.Severity.WARN);
        assertThat(pipes.issues().get(1).location()).containsExactly(126.9816, 37.5624);
        assertThat(pipes.warningCount()).isEqualTo(2);

        QaTypes.Active before = layers.active(PIPES);
        QaTypes.Active after = layers.publish(PIPES,
                new QaTypes.PublicationRequest(pipes.versionId(), before.revision(), QaTypes.Action.PUBLISH));
        assertThat(after.versionId()).isEqualTo(pipes.versionId());
        assertThat(layers.syncStatuses(PIPES).get(0).status()).isEqualTo(QaTypes.SyncState.SKIPPED_STANDALONE);
    }

    @Test
    void rejectsPointsSentToAPolygonLayerWithoutMakingAVersion() {
        int before = layers.versions(QaTypes.DEMO_LAYER).size();
        assertRejected(() -> layers.upload(QaTypes.DEMO_LAYER, sample("equipment-v1")), "면 데이터를 받습니다");
        assertThat(layers.versions(QaTypes.DEMO_LAYER)).hasSize(before);
    }

    @Test
    void checksUnclassifiedDataStrictlyAndDoesNotPublishIt() throws IOException {
        layer("unclassified", null, "LINE");
        QaTypes.VersionDetails warned = layers.upload("unclassified-layer", sample("pipes-v1"));
        assertThat(warned.status()).isEqualTo(QaTypes.Status.FAILED);

        QaTypes.VersionDetails clean = layers.upload("unclassified-layer", geoJson("""
                {"type":"Feature","id":"a","properties":{"name":"A"},
                 "geometry":{"type":"LineString","coordinates":[[126.97,37.56],[126.98,37.56]]}}"""));
        assertThat(clean.status()).isEqualTo(QaTypes.Status.PASSED);
        assertRejected(() -> layers.publish("unclassified-layer",
                new QaTypes.PublicationRequest(clean.versionId(), 0L, QaTypes.Action.PUBLISH)), "분류가 정해지지 않은");
        assertThat(jdbc.sql("SELECT revision FROM layer WHERE code = 'unclassified-layer'").query(Long.class).single())
                .isZero();
    }

    @Test
    void doesNotRepairDerivedOrNonPolygonData() throws IOException {
        layer("derived", "DERIVED", "POLYGON");
        QaTypes.VersionDetails bowTie = layers.upload("derived-layer", geoJson("""
                {"type":"Feature","id":"a","properties":{"name":"A"},"geometry":{"type":"Polygon","coordinates":
                 [[[126.975,37.565],[126.981,37.569],[126.981,37.565],[126.975,37.569],[126.975,37.565]]]}}"""));
        assertThat(bowTie.status()).isEqualTo(QaTypes.Status.FAILED);
        assertRejected(() -> layers.promoteRepaired("derived-layer", bowTie.versionId()), "원본을 고친 뒤");

        QaTypes.Active pipes = layers.active(PIPES);
        assertRejected(() -> layers.repairPreview(PIPES, pipes.versionId()), "면 데이터만");
    }

    private void layer(String code, String role, String kind) {
        jdbc.sql("""
                INSERT INTO dataset (code, name, topic_code, change_mode, cadence, role)
                VALUES (:code, :code, 'pipe', 'FULL', 'MONTHLY', :role) ON CONFLICT DO NOTHING
                """).param("code", code).param("role", role).update();
        jdbc.sql("""
                INSERT INTO layer (code, name, dataset_code, geometry_kind)
                VALUES (:layer, :layer, :code, :kind) ON CONFLICT DO NOTHING
                """).param("layer", code + "-layer").param("code", code).param("kind", kind).update();
    }

    private static void assertRejected(org.assertj.core.api.ThrowableAssert.ThrowingCallable call, String message) {
        assertThatThrownBy(call).isInstanceOfSatisfying(QaException.class,
                ex -> assertThat(ex.status()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY)).hasMessageContaining(message);
    }

    private static InputStream sample(String name) throws IOException {
        return new ClassPathResource("samples/" + name + ".geojson").getInputStream();
    }

    private static InputStream geoJson(String... features) {
        String body = "{\"type\":\"FeatureCollection\",\"features\":[" + String.join(",", List.of(features)) + "]}";
        return new ByteArrayInputStream(body.getBytes(StandardCharsets.UTF_8));
    }
}

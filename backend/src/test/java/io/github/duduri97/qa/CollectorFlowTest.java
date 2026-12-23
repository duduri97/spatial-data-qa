package io.github.duduri97.qa;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import com.zaxxer.hikari.HikariDataSource;
import io.github.duduri97.qa.FakePublicApi.Fault;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import javax.sql.DataSource;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Timeout(60)
@ExtendWith(OutputCaptureExtension.class)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@EnabledIfEnvironmentVariable(named = "QA_TEST_DB_URL", matches = ".+")
class CollectorFlowTest {
    private static final String LAYER = CollectSettings.LAYER;
    private static FakePublicApi api;
    private static int day = 1;

    @Autowired
    private CollectSettings settings;
    @Autowired
    private CollectorService collector;
    @Autowired
    private EquipmentApiClient client;
    @Autowired
    private GatewaySyncService gatewaySync;
    @Autowired
    private TaskScheduler scheduler;
    @Autowired
    private LayerService layers;
    @Autowired
    private DatasetRepository datasets;
    @Autowired
    private ReceiptRepository receipts;
    @Autowired
    private JdbcClient jdbc;
    @Autowired
    private DataSource dataSource;
    @Autowired
    private ObjectMapper json;
    @LocalServerPort
    private int port;

    @BeforeAll
    static void startApi() throws IOException {
        if (api == null) {
            api = new FakePublicApi("127.0.0.1", 0);
        }
    }

    @AfterAll
    static void stopApi() {
        api.close();
    }

    @DynamicPropertySource
    static void settings(DynamicPropertyRegistry registry) throws IOException {
        startApi();
        registry.add("spring.datasource.url", () -> System.getenv("QA_TEST_DB_URL"));
        registry.add("spring.datasource.username", () -> System.getenv().getOrDefault("QA_TEST_DB_USER", "spatial_qa"));
        registry.add("spring.datasource.password", () -> System.getenv().getOrDefault("QA_TEST_DB_PASSWORD", ""));
        registry.add("qa.collect.url", api::url);
        registry.add("qa.collect.api-key", () -> FakePublicApi.KEY);
        registry.add("qa.collect.page-timeout", () -> "1s");
        registry.add("qa.collect.retry-wait", () -> "20ms");
        registry.add("qa.collect.time-limit", () -> "20s");
        registry.add("qa.collect.check-every", () -> "PT1H");
    }

    @BeforeEach
    void newContent() {
        api.reset();
        api.day(++day);
        jdbc.sql("DELETE FROM dataset_receipt WHERE source = 'COLLECT'").update();
    }

    @Test
    void makesAVersionForPeopleToPublishAndNoSecondOneForTheSameContent() throws Exception {
        List<QaTypes.Version> before = layers.versions(LAYER);
        QaTypes.Active active = layers.active(LAYER);

        QaTypes.Receipt stored = collect();
        assertThat(stored.status()).isEqualTo(QaTypes.ReceiptStatus.STORED);
        assertThat(stored.rowCount()).isEqualTo(500);
        assertThat(layers.versions(LAYER)).hasSize(before.size() + 1);
        QaTypes.VersionDetails version = layers.details(LAYER, stored.versionId());
        assertThat(version.status()).isEqualTo(QaTypes.Status.PASSED);
        assertThat(version.featureCount()).isEqualTo(500);
        assertThat(layers.active(LAYER)).isEqualTo(active);

        QaTypes.Receipt same = collect();
        assertThat(same.status()).isEqualTo(QaTypes.ReceiptStatus.UNCHANGED);
        assertThat(same.versionId()).isNull();
        assertThat(layers.versions(LAYER)).hasSize(before.size() + 1);

        api.day(++day);
        assertThat(collect().status()).isEqualTo(QaTypes.ReceiptStatus.STORED);

        QaTypes.LayerSummary summary = datasets.datasets().stream().flatMap(dataset -> dataset.layers().stream())
                .filter(layer -> layer.code().equals(LAYER)).findFirst().orElseThrow();
        assertThat(summary.freshness()).isEqualTo(QaTypes.Freshness.ON_TIME);
        assertThat(summary.collectable()).isTrue();
    }

    @Test
    void storesNothingWhenOnePageCameWithoutData() throws Exception {
        List<QaTypes.Version> before = layers.versions(LAYER);
        api.fail(5, Fault.NO_BODY, 1);

        QaTypes.Receipt failed = collect();
        assertThat(failed.status()).isEqualTo(QaTypes.ReceiptStatus.FAILED);
        assertThat(failed.failure()).isEqualTo(QaTypes.Failure.BAD_DATA);
        assertThat(failed.message()).startsWith("5쪽");
        assertThat(layers.versions(LAYER)).isEqualTo(before);
    }

    @Test
    void recordsHowManyRetriesItTook() throws Exception {
        api.fail(5, Fault.UNAVAILABLE, 2);
        QaTypes.Receipt stored = collect();
        assertThat(stored.status()).isEqualTo(QaTypes.ReceiptStatus.STORED);
        assertThat(stored.retries()).isEqualTo(2);
    }

    @Test
    void leavesBrokenRowsToTheChecks() throws Exception {
        api.fail(2, Fault.ROW_WITHOUT_LOCATION, 1);
        QaTypes.Receipt stored = collect();
        assertThat(stored.status()).isEqualTo(QaTypes.ReceiptStatus.STORED);
        QaTypes.VersionDetails version = layers.details(LAYER, stored.versionId());
        assertThat(version.status()).isEqualTo(QaTypes.Status.FAILED);
        assertThat(version.issues()).singleElement().satisfies(issue -> {
            assertThat(issue.code()).isEqualTo("INVALID_COORDINATES");
            assertThat(issue.featureId()).isEqualTo("EQ-0051");
        });
    }

    @Test
    void neitherBlocksItsCallerNorHoldsAConnectionWhileTheApiIsSlow() throws Exception {
        api.delay(200);
        long start = System.nanoTime();
        collector.collectIfDue();
        assertThat(System.nanoTime() - start).as("nanoseconds until the scheduled job returned").isLessThan(1_000_000_000L);

        var pool = dataSource.unwrap(HikariDataSource.class).getHikariPoolMXBean();
        List<Integer> connections = new ArrayList<>();
        while (api.calls() < 10) {
            if (api.calls() > 0) {
                connections.add(pool.getActiveConnections());
            }
            Thread.sleep(5);
        }
        assertThat(connections).as("connections in use while pages were being read").hasSizeGreaterThan(50).containsOnly(0);
        assertThat(awaitEnd().status()).isEqualTo(QaTypes.ReceiptStatus.STORED);
    }

    /** Runs the collecting job on the one thread that also sends the notices, as the real schedule does. */
    @Test
    void doesNotDelayTheNoticeOfAPublication() throws Exception {
        CountDownLatch notified = new CountDownLatch(1);
        HttpServer gateway = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        gateway.createContext("/", exchange -> {
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
            notified.countDown();
        });
        gateway.start();
        try {
            gatewaySync.setGatewayBaseUrl("http://127.0.0.1:" + gateway.getAddress().getPort());
            QaTypes.Active active = layers.active(QaTypes.DEMO_LAYER);
            UUID version = layers.upload(QaTypes.DEMO_LAYER,
                    new ClassPathResource("samples/valid-v2.geojson").getInputStream()).versionId();

            api.delay(800); // eight seconds for ten pages
            scheduler.schedule(collector::collectIfDue, Instant.now());
            while (api.calls() == 0) {
                Thread.sleep(5);
            }
            layers.publish(QaTypes.DEMO_LAYER,
                    new QaTypes.PublicationRequest(version, active.revision(), QaTypes.Action.PUBLISH));
            assertThat(notified.await(4, TimeUnit.SECONDS)).as("the gateway heard of the publication").isTrue();
            assertThat(api.calls()).as("pages asked for so far").isLessThan(10);
        } finally {
            gatewaySync.setGatewayBaseUrl("");
            gateway.stop(0);
        }
        assertThat(awaitEnd().status()).isEqualTo(QaTypes.ReceiptStatus.STORED);
    }

    @Test
    void letsOnlyOneOfManySimultaneousRunsStart() throws Exception {
        api.delay(50);
        CountDownLatch gate = new CountDownLatch(1);
        List<Future<Boolean>> attempts = new ArrayList<>();
        try (var threads = Executors.newFixedThreadPool(8)) {
            Callable<Boolean> attempt = () -> {
                gate.await();
                try {
                    collector.start(LAYER);
                    return true;
                } catch (QaException ex) {
                    assertThat(ex.status()).isEqualTo(HttpStatus.CONFLICT);
                    return false;
                }
            };
            for (int i = 0; i < 8; i++) {
                attempts.add(threads.submit(attempt));
            }
            gate.countDown();
        }
        int started = 0;
        for (Future<Boolean> attempt : attempts) {
            started += attempt.get() ? 1 : 0;
        }
        assertThat(started).isEqualTo(1);
        assertThat(awaitEnd().status()).isEqualTo(QaTypes.ReceiptStatus.STORED);
        assertThat(api.calls()).isEqualTo(10);
    }

    @Test
    void closesARunWhoseServerDiedAndRefusesItsDataAfterwards() throws Exception {
        UUID dead = receipts.claim(LAYER, null).orElseThrow();
        assertThat(receipts.claim(LAYER, null)).isEmpty();
        jdbc.sql("UPDATE dataset_receipt SET started_at = now() - interval '3 minutes' WHERE id = :id").param("id", dead).update();
        EquipmentApiClient.Result late = client.readAll();
        api.day(++day);

        assertThat(collect().status()).isEqualTo(QaTypes.ReceiptStatus.STORED);
        QaTypes.Receipt closed = receipts.find(dead);
        assertThat(closed.status()).isEqualTo(QaTypes.ReceiptStatus.FAILED);
        assertThat(closed.failure()).isEqualTo(QaTypes.Failure.INTERRUPTED);

        int versions = layers.versions(LAYER).size();
        assertThatThrownBy(() -> layers.storeCollected(LAYER, dead, late)).isInstanceOf(IllegalStateException.class);
        assertThat(layers.versions(LAYER)).hasSize(versions);
    }

    @Test
    void saysSoWhenTheServerStopsWhileCollecting() throws Exception {
        api.delay(500);
        CollectorService stopping = new CollectorService(settings, client, receipts, layers);
        UUID run = stopping.start(LAYER).id();
        while (api.calls() < 2) {
            Thread.sleep(5);
        }
        stopping.stop();

        QaTypes.Receipt stopped = receipts.find(run);
        assertThat(stopped.status()).isEqualTo(QaTypes.ReceiptStatus.FAILED);
        assertThat(stopped.failure()).isEqualTo(QaTypes.Failure.INTERRUPTED);
        api.delay(0);
        assertThat(collect().status()).as("another run right after the restart").isEqualTo(QaTypes.ReceiptStatus.STORED);
    }

    @Test
    void neverLogsTheKeyOrTheAddress(CapturedOutput output) throws Exception {
        for (Fault fault : List.of(Fault.UNAVAILABLE, Fault.HANG_IN_BODY, Fault.NOT_JSON, Fault.REDIRECT, Fault.ODD_CODE)) {
            api.fail(1, fault, 3);
            assertThat(collect().status()).isEqualTo(QaTypes.ReceiptStatus.FAILED);
            api.reset();
        }
        assertThat(collect().status()).isEqualTo(QaTypes.ReceiptStatus.STORED);
        assertThat(output).doesNotContain(FakePublicApi.KEY).doesNotContain(api.url())
                .doesNotContain(URLEncoder.encode(FakePublicApi.KEY, StandardCharsets.UTF_8));
    }

    @Test
    void collectsOnceADayAndStopsForTheDayAtTheDailyLimit() throws Exception {
        api.fail(3, Fault.DAILY_LIMIT, 99);
        collector.collectIfDue();
        assertThat(awaitEnd().failure()).isEqualTo(QaTypes.Failure.DAILY_LIMIT);
        collector.collectIfDue();
        assertThat(receipts.latest(LAYER)).filteredOn(run -> run.source() == QaTypes.ReceiptSource.COLLECT).hasSize(1);
        assertThat(api.calls()).isEqualTo(3);

        newContent();
        collector.collectIfDue();
        assertThat(awaitEnd().status()).isEqualTo(QaTypes.ReceiptStatus.STORED);
        collector.collectIfDue();
        assertThat(api.calls()).isEqualTo(10);
        assertThat(receipts.claim(LAYER, CollectSchedule.dayStart(java.time.OffsetDateTime.now())))
                .as("another server that decided to collect a moment earlier").isEmpty();
    }

    @Test
    void answersOverHttp() throws Exception {
        assertThat(post(LAYER, false).statusCode()).isEqualTo(403);
        assertThat(post("underground-pipe-lines", true).statusCode()).isEqualTo(422);
        assertThat(post("nowhere", true).statusCode()).isEqualTo(404);

        api.delay(50);
        HttpResponse<String> accepted = post(LAYER, true);
        assertThat(accepted.statusCode()).isEqualTo(202);
        JsonNode receipt = json.readTree(accepted.body());
        assertThat(receipt.path("status").asText()).isEqualTo("RUNNING");
        assertThat(post(LAYER, true).statusCode()).isEqualTo(409);
        awaitEnd();

        HttpResponse<String> history = HttpClient.newHttpClient().send(HttpRequest.newBuilder(uri(LAYER, "/receipts")).build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(json.readTree(history.body()).get(0).path("id")).isEqualTo(receipt.path("id"));
        assertThat(history.body()).doesNotContain("contentHash").doesNotContain("serviceKey");
    }

    private QaTypes.Receipt collect() throws InterruptedException {
        collector.start(LAYER);
        return awaitEnd();
    }

    private QaTypes.Receipt awaitEnd() throws InterruptedException {
        for (int i = 0; i < 300; i++) {
            QaTypes.Receipt newest = receipts.latest(LAYER).get(0);
            if (newest.status() != QaTypes.ReceiptStatus.RUNNING) {
                return newest;
            }
            Thread.sleep(50);
        }
        throw new AssertionError("The run did not end");
    }

    private HttpResponse<String> post(String layer, boolean dashboard) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(uri(layer, "/collections")).POST(HttpRequest.BodyPublishers.noBody());
        if (dashboard) {
            request.header("X-QA-Client", "dashboard");
        }
        return HttpClient.newHttpClient().send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private URI uri(String layer, String path) {
        return URI.create("http://127.0.0.1:" + port + "/api/v1/layers/" + layer + path);
    }
}

package io.github.duduri97.qa;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.core.io.ClassPathResource;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@EnabledIfEnvironmentVariable(named = "QA_TEST_DB_URL", matches = ".+")
class LayerFlowTest {
    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    private static final String BASE = "/api/v1/layers/equipment-safety-zones";

    @LocalServerPort
    private int port;
    @Autowired
    private ObjectMapper json;
    @Autowired
    private GatewaySyncService gatewaySync;

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> System.getenv("QA_TEST_DB_URL"));
        registry.add("spring.datasource.username", () -> System.getenv().getOrDefault("QA_TEST_DB_USER", "spatial_qa"));
        registry.add("spring.datasource.password", () -> System.getenv().getOrDefault("QA_TEST_DB_PASSWORD", ""));
    }

    @Test
    void rejectsErrorsAndPublishesOneConcurrentVersionThenRollsBack() throws Exception {
        JsonNode original = get("/active");
        int startEvents = get("/publications").size();
        JsonNode invalid = upload(sample("invalid")).expect(201);
        assertThat(invalid.path("status").asText()).isEqualTo("FAILED");

        List<String> codes = invalid.path("issues").findValuesAsText("code");
        assertThat(codes).containsExactly("DUPLICATE_ID", "REQUIRED_NAME", "INVALID_GEOMETRY");
        JsonNode location = invalid.path("issues").get(2).path("location");
        assertThat(location.isArray()).isTrue();
        assertThat(location.get(0).asDouble()).isBetween(126.980, 126.983);
        assertThat(location.get(1).asDouble()).isBetween(37.565, 37.568);
        assertThat(get("/versions/" + invalid.path("versionId").asText())).isEqualTo(invalid);
        publish(invalid.path("versionId").asText(), original.path("revision").asLong(), "PUBLISH").expect(422);
        assertThat(get("/active")).isEqualTo(original);
        assertThat(get("/publications").size()).isEqualTo(startEvents);

        JsonNode a = upload(sample("valid-v2")).expect(201);
        JsonNode b = upload(sample("valid-v1")).expect(201);
        assertThat(a.path("status").asText()).isEqualTo("PASSED");
        assertThat(b.path("status").asText()).isEqualTo("PASSED");
        assertThat(get("/active")).isEqualTo(original);
        publish(a.path("versionId").asText(), original.path("revision").asLong(), "ROLLBACK").expect(422);

        long revision = original.path("revision").asLong();
        try (var pool = Executors.newFixedThreadPool(2)) {
            CountDownLatch gate = new CountDownLatch(2);
            var left = pool.submit(() -> concurrentPublish(gate, a, revision));
            var right = pool.submit(() -> concurrentPublish(gate, b, revision));
            Reply first = left.get(10, TimeUnit.SECONDS);
            Reply second = right.get(10, TimeUnit.SECONDS);
            assertThat(List.of(first.status(), second.status())).containsExactlyInAnyOrder(200, 409);
            Reply winner = first.status() == 200 ? first : second;
            JsonNode active = get("/active");
            assertThat(active).isEqualTo(winner.body());
            assertThat(active.path("revision").asLong()).isEqualTo(revision + 1);
            assertThat(get("/publications").size()).isEqualTo(startEvents + 1);
            assertThat(get("/publications").get(0).path("versionId").asText())
                    .isEqualTo(active.path("versionId").asText());

            assertThat(publish(active.path("versionId").asText(), revision + 1, "PUBLISH").expect(200))
                    .isEqualTo(active);
            assertThat(get("/publications").size()).isEqualTo(startEvents + 1);
        }

        JsonNode rollback = publish(original.path("versionId").asText(), revision + 1, "ROLLBACK").expect(200);
        assertThat(rollback.path("versionId")).isEqualTo(original.path("versionId"));
        assertThat(rollback.path("geojson")).isEqualTo(original.path("geojson"));
        assertThat(rollback.path("revision").asLong()).isEqualTo(revision + 2);
        assertThat(get("/publications").size()).isEqualTo(startEvents + 2);
        assertThat(get("/publications").get(0).path("action").asText()).isEqualTo("ROLLBACK");
    }

    @Test
    void enforcesMultipartLimitsAndBadJson() throws Exception {
        upload("{not-json".getBytes(StandardCharsets.UTF_8)).expect(400);
        upload(("{\"type\":\"FeatureCollection\",\"features\":[]} extra").getBytes(StandardCharsets.UTF_8)).expect(400);
        upload(new byte[2 * 1024 * 1024 + 1]).expect(413);
    }

    @Test
    void requiresDashboardHeaderForWriteRequests() throws Exception {
        upload(sample("valid-v2"), false).expect(403);
        JsonNode current = get("/active");
        var data = Map.of("versionId", current.path("versionId").asText(),
                "expectedRevision", current.path("revision").asLong(), "action", "PUBLISH");
        send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + BASE + "/publications"))
                .timeout(Duration.ofSeconds(10)).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofByteArray(json.writeValueAsBytes(data)))).expect(403);
        assertThat(get("/active")).isEqualTo(current);
    }

    @Test
    void reportsTextThatCannotBeStoredAsJsonb() throws Exception {
        String json = new String(sample("valid-v1"), StandardCharsets.UTF_8)
                .replace("zone-01", "zone-01" + '\\' + "u0000")
                .replace("North safety zone", "North safety zone" + '\\' + "u0000");
        JsonNode version = upload(json.getBytes(StandardCharsets.UTF_8)).expect(201);
        assertThat(version.path("status").asText()).isEqualTo("FAILED");
        assertThat(version.path("issues").findValuesAsText("code"))
                .containsExactly("REQUIRED_ID", "REQUIRED_NAME");
    }

    @Test
    void reportsStructuralIssuesEvenWhenGeometryCannotBeShown() throws Exception {
        byte[] broken = """
                {"type":"FeatureCollection","features":[
                  {"type":"Feature","geometry":{"type":"Polygon","coordinates":[[[181,37],[126,37],[127,38],[181,37]]]}}
                ]}
                """.getBytes(StandardCharsets.UTF_8);
        JsonNode version = upload(broken).expect(201);
        assertThat(version.path("issues").findValuesAsText("code"))
                .containsExactly("REQUIRED_ID", "REQUIRED_NAME", "INVALID_COORDINATES");
        assertThat(version.path("issues").get(0).path("location").isNull()).isTrue();
        assertThat(version.path("geojson").path("features").size()).isZero();
    }

    @Test
    void previewsStMakeValidEpsg5186AreaDistortionDetectsPolygonOverlapAndCompensatesGatewayFailure() throws Exception {
        // 1. Repair preview on self-intersecting bow-tie fixture (invalid.geojson) via ST_MakeValid + EPSG:5186 vs 3857
        JsonNode invalid = upload(sample("invalid")).expect(201);
        String invalidId = invalid.path("versionId").asText();
        JsonNode repair = get("/versions/" + invalidId + "/repair-preview");
        assertThat(repair.path("repairedCount").asInt()).isEqualTo(1);
        assertThat(repair.path("totalArea5186Sqm").asDouble()).isGreaterThan(50_000.0);
        assertThat(repair.path("webMercatorDistortionPercent").asDouble()).isBetween(55.0, 63.0);

        // 1b. Round Delta between invalid draft and repaired valid-v2 upload
        JsonNode cleanV2 = upload(sample("valid-v2")).expect(201);
        JsonNode delta = get("/versions/" + cleanV2.path("versionId").asText() + "/delta?baseVersionId=" + invalidId);
        assertThat(delta.path("resolvedCount").asInt()).isEqualTo(3);
        assertThat(delta.path("newIssueCount").asInt()).isZero();
        assertThat(delta.path("persistentCount").asInt()).isZero();

        // 1c. One-click ST_MakeValid promotion on a pure self-intersecting bow-tie polygon -> creates PASSED version
        byte[] bowTieOnly = """
                {"type":"FeatureCollection","features":[
                  {"type":"Feature","id":"bowtie-zone","properties":{"name":"Bowtie Repair Zone"},
                   "geometry":{"type":"Polygon","coordinates":[[[126.975,37.565],[126.981,37.569],[126.981,37.565],[126.975,37.569],[126.975,37.565]]]}}
                ]}
                """.getBytes(StandardCharsets.UTF_8);
        JsonNode bowTieFailed = upload(bowTieOnly).expect(201);
        assertThat(bowTieFailed.path("status").asText()).isEqualTo("FAILED");
        JsonNode promoted = send(request("/versions/" + bowTieFailed.path("versionId").asText() + "/promote-repaired")
                .POST(HttpRequest.BodyPublishers.noBody())).expect(201);
        assertThat(promoted.path("status").asText()).isEqualTo("PASSED");
        assertThat(promoted.path("issues").size()).isZero();

        // 2. Detect overlapping valid polygons via ST_Overlaps
        byte[] overlapping = """
                {"type":"FeatureCollection","features":[
                  {"type":"Feature","id":"ov-1","properties":{"name":"Zone A"},
                   "geometry":{"type":"Polygon","coordinates":[[[126.975,37.566],[126.978,37.566],[126.978,37.569],[126.975,37.569],[126.975,37.566]]]}},
                  {"type":"Feature","id":"ov-2","properties":{"name":"Zone B"},
                   "geometry":{"type":"Polygon","coordinates":[[[126.9765,37.567],[126.9795,37.567],[126.9795,37.570],[126.9765,37.570],[126.9765,37.567]]]}}
                ]}
                """.getBytes(StandardCharsets.UTF_8);
        JsonNode ovRes = upload(overlapping).expect(201);
        assertThat(ovRes.path("status").asText()).isEqualTo("FAILED");
        assertThat(ovRes.path("issues").findValuesAsText("code")).contains("POLYGON_OVERLAP");

        // 3. Outbox compensation when downstream gateway returns 503, then recovery to SYNCED on /sync-retry
        java.util.concurrent.atomic.AtomicInteger mockStatus = new java.util.concurrent.atomic.AtomicInteger(503);
        com.sun.net.httpserver.HttpServer mockGw = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        mockGw.createContext("/api/v1/layers/equipment-safety-zones/invalidate", exchange -> {
            int code = mockStatus.get();
            byte[] resp = "{\"ok\":true}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(code, resp.length);
            exchange.getResponseBody().write(resp);
            exchange.close();
        });
        mockGw.start();
        try {
            gatewaySync.setGatewayBaseUrl("http://127.0.0.1:" + mockGw.getAddress().getPort());
            JsonNode current = get("/active");
            JsonNode candidate = upload(sample("valid-v2")).expect(201);
            publish(candidate.path("versionId").asText(), current.path("revision").asLong(), "PUBLISH").expect(200);

            JsonNode statuses = get("/sync-status");
            assertThat(statuses.get(0).path("status").asText()).isEqualTo("COMPENSATED_PENDING_RETRY");

            mockStatus.set(200);
            JsonNode retried = send(request("/sync-retry").POST(HttpRequest.BodyPublishers.noBody())).expect(200);
            assertThat(retried.path("status").asText()).isEqualTo("SYNCED");
            assertThat(retried.path("attempts").asInt()).isGreaterThanOrEqualTo(2);
        } finally {
            gatewaySync.setGatewayBaseUrl("");
            mockGw.stop(0);
        }
    }

    private Reply concurrentPublish(CountDownLatch gate, JsonNode version, long revision) throws Exception {
        gate.countDown();
        if (!gate.await(5, TimeUnit.SECONDS)) {
            throw new IllegalStateException("Publishing threads did not synchronize");
        }
        return publish(version.path("versionId").asText(), revision, "PUBLISH");
    }

    private JsonNode get(String path) throws Exception {
        return send(request(path).GET()).expect(200);
    }

    private Reply publish(String id, long revision, String action) throws Exception {
        byte[] body = json.writeValueAsBytes(Map.of("versionId", id, "expectedRevision", revision, "action", action));
        return send(request("/publications").header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofByteArray(body)));
    }

    private Reply upload(byte[] payload) throws Exception {
        return upload(payload, true);
    }

    private Reply upload(byte[] payload, boolean dashboardClient) throws Exception {
        String boundary = UUID.randomUUID().toString();
        String prefix = "--" + boundary + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\"sample.geojson\""
                + "\r\nContent-Type: application/geo+json\r\n\r\n";
        String suffix = "\r\n--" + boundary + "--\r\n";
        HttpRequest.Builder request = request("/versions", dashboardClient);
        return send(request.header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .POST(HttpRequest.BodyPublishers.ofByteArrays(List.of(prefix.getBytes(StandardCharsets.UTF_8),
                        payload, suffix.getBytes(StandardCharsets.UTF_8)))));
    }

    private HttpRequest.Builder request(String path) {
        return request(path, true);
    }

    private HttpRequest.Builder request(String path, boolean dashboardClient) {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + BASE + path))
                .timeout(Duration.ofSeconds(10));
        return dashboardClient ? builder.header("X-QA-Client", "dashboard") : builder;
    }

    private Reply send(HttpRequest.Builder request) throws Exception {
        var response = HTTP.send(request.build(), HttpResponse.BodyHandlers.ofString());
        return new Reply(response.statusCode(), json.readTree(response.body()));
    }

    private static byte[] sample(String name) throws IOException {
        try (var stream = new ClassPathResource("samples/" + name + ".geojson").getInputStream()) {
            return stream.readAllBytes();
        }
    }

    private record Reply(int status, JsonNode body) {
        JsonNode expect(int expected) {
            assertThat(status).as("response body %s", body).isEqualTo(expected);
            return body;
        }
    }
}

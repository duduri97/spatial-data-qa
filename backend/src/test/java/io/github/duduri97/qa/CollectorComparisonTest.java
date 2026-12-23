package io.github.duduri97.qa;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zaxxer.hikari.HikariDataSource;
import com.zaxxer.hikari.HikariPoolMXBean;
import io.github.duduri97.qa.FakePublicApi.Fault;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Runs the collector next to a simple first version of one: a single transaction around every call, an unreadable page
 * taken for an empty one, and the old rows deleted before the new ones are saved. That version exists only here.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@EnabledIfEnvironmentVariable(named = "QA_TEST_DB_URL", matches = ".+")
class CollectorComparisonTest {
    private static final int PAGE_DELAY_MILLIS = 200;
    private static final int ROUNDS = 3;
    private static FakePublicApi api;

    @Autowired
    private CollectorService collector;
    @Autowired
    private ReceiptRepository receipts;
    @Autowired
    private LayerService layers;
    @Autowired
    private JdbcClient jdbc;
    @Autowired
    private TransactionTemplate transaction;
    @Autowired
    private DataSource dataSource;
    @Autowired
    private ObjectMapper json;

    @DynamicPropertySource
    static void settings(DynamicPropertyRegistry registry) throws IOException {
        api = new FakePublicApi("127.0.0.1", 0);
        registry.add("spring.datasource.url", () -> System.getenv("QA_TEST_DB_URL"));
        registry.add("spring.datasource.username", () -> System.getenv().getOrDefault("QA_TEST_DB_USER", "spatial_qa"));
        registry.add("spring.datasource.password", () -> System.getenv().getOrDefault("QA_TEST_DB_PASSWORD", ""));
        registry.add("qa.collect.url", api::url);
        registry.add("qa.collect.api-key", () -> FakePublicApi.KEY);
        registry.add("qa.collect.check-every", () -> "PT1H");
    }

    @AfterAll
    static void stopApi() {
        api.close();
    }

    @Test
    void comparesWhatIsLeftAfterABadPageAndHowLongAConnectionIsHeld() throws Exception {
        jdbc.sql("DROP TABLE IF EXISTS old_style_equipment").update();
        jdbc.sql("CREATE TABLE old_style_equipment (id text PRIMARY KEY, name text, lon float8, lat float8)").update();
        jdbc.sql("DELETE FROM dataset_receipt WHERE source = 'COLLECT'").update();
        HikariPoolMXBean pool = dataSource.unwrap(HikariDataSource.class).getHikariPoolMXBean();
        StringBuilder report = new StringBuilder();

        api.delay(PAGE_DELAY_MILLIS);
        List<Long> oldHeld = new ArrayList<>();
        List<Long> newHeld = new ArrayList<>();
        for (int round = 1; round <= ROUNDS; round++) {
            api.day(50 + round);
            oldHeld.add(millisHeld(pool, this::oldStyleRun));
            newHeld.add(millisHeld(pool, this::newRun));
        }
        report.append("connection held, 10 pages x ").append(PAGE_DELAY_MILLIS).append(" ms, ms per round: old ")
                .append(oldHeld).append(" new ").append(newHeld).append('\n');

        api.delay(0);
        api.day(60);
        assertThat(oldStyleRun()).isEqualTo("성공 (500건)");
        QaTypes.Version before = newRun();
        assertThat(before.featureCount()).isEqualTo(500);

        api.day(61);
        api.fail(5, Fault.NO_BODY, 1);
        String oldMessage = oldStyleRun();
        int oldLeft = jdbc.sql("SELECT count(*) FROM old_style_equipment").query(Integer.class).single();
        api.fail(5, Fault.NO_BODY, 1);
        QaTypes.Version after = newRun();
        QaTypes.Receipt receipt = receipts.latest(CollectSettings.LAYER).get(0);
        report.append("page 5 without data: old ").append(oldLeft).append(" rows left, recorded as ").append(oldMessage)
                .append("; new ").append(after.featureCount()).append(" rows in the newest version, recorded as ")
                .append(receipt.status()).append(' ').append(receipt.message()).append('\n');

        Files.writeString(Path.of("target", "collector-comparison.txt"), report);
        System.out.print(report);

        assertThat(oldLeft).isEqualTo(450);
        assertThat(oldMessage).isEqualTo("성공 (450건)");
        assertThat(after).isEqualTo(before);
        assertThat(receipt.status()).isEqualTo(QaTypes.ReceiptStatus.FAILED);
        assertThat(oldHeld).allMatch(held -> held >= 10 * PAGE_DELAY_MILLIS);
        assertThat(newHeld).allMatch(held -> held < 5 * PAGE_DELAY_MILLIS);
    }

    /** @return the newest version after the run */
    private QaTypes.Version newRun() {
        UUID run = receipts.claim(CollectSettings.LAYER, null).orElseThrow();
        collector.collect(run);
        return layers.versions(CollectSettings.LAYER).get(0);
    }

    private String oldStyleRun() {
        return transaction.execute(status -> {
            jdbc.sql("SELECT 1").query(Integer.class).single(); // it marked its status row first
            List<JsonNode> rows = new ArrayList<>();
            JsonNode first = oldStylePage(1);
            first.path("items").path("item").forEach(rows::add);
            for (int page = 2; page <= Math.ceilDiv(first.path("totalCount").asInt(), 50); page++) {
                oldStylePage(page).path("items").path("item").forEach(rows::add);
            }
            jdbc.sql("DELETE FROM old_style_equipment").update();
            for (JsonNode row : rows) {
                jdbc.sql("INSERT INTO old_style_equipment VALUES (:id, :name, :lon, :lat)")
                        .param("id", row.path("equip_id").asText()).param("name", row.path("equip_nm").asText())
                        .param("lon", row.path("lon").asDouble()).param("lat", row.path("lat").asDouble()).update();
            }
            return "성공 (" + rows.size() + "건)";
        });
    }

    private JsonNode oldStylePage(int page) {
        String key = URLEncoder.encode(FakePublicApi.KEY, StandardCharsets.UTF_8);
        try (InputStream in = URI.create(api.url() + "?serviceKey=" + key + "&pageNo=" + page + "&numOfRows=50")
                .toURL().openStream()) {
            return json.readTree(in).path("response").path("body");
        } catch (IOException ex) {
            throw new IllegalStateException(ex);
        }
    }

    /** Looks at the pool every two milliseconds. Nothing else uses it during this test. */
    private static long millisHeld(HikariPoolMXBean pool, Runnable work) throws InterruptedException {
        AtomicBoolean done = new AtomicBoolean();
        long[] held = new long[1];
        Thread watcher = Thread.ofPlatform().start(() -> {
            long last = System.nanoTime();
            while (!done.get()) {
                boolean busy = pool.getActiveConnections() > 0;
                java.util.concurrent.locks.LockSupport.parkNanos(2_000_000);
                long now = System.nanoTime();
                held[0] += busy ? now - last : 0;
                last = now;
            }
        });
        work.run();
        done.set(true);
        watcher.join();
        return held[0] / 1_000_000;
    }
}

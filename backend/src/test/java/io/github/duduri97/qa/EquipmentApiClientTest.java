package io.github.duduri97.qa;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.duduri97.qa.FakePublicApi.Fault;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.io.IOException;
import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

@Timeout(20)
class EquipmentApiClientTest {
    private final ObjectMapper json = new ObjectMapper();
    private FakePublicApi api;

    @BeforeEach
    void start() throws IOException {
        api = new FakePublicApi("127.0.0.1", 0);
    }

    @AfterEach
    void stop() {
        api.close();
    }

    @Test
    void readsAllPagesOnce() throws IOException {
        EquipmentApiClient.Result result = client(FakePublicApi.KEY).readAll();

        JsonNode features = json.readTree(result.geojson()).path("features");
        assertThat(features).hasSize(500);
        assertThat(features.get(0).path("id").asText()).isEqualTo("EQ-0001");
        assertThat(features.get(0).path("geometry").path("coordinates").get(0).isNumber()).isTrue();
        assertThat(result.rowCount()).isEqualTo(500);
        assertThat(result.retries()).isZero();
        assertThat(api.calls()).isEqualTo(10);
    }

    @Test
    void givesTheSameHashUntilTheContentChanges() {
        String first = client(FakePublicApi.KEY).readAll().contentHash();
        assertThat(client(FakePublicApi.KEY).readAll().contentHash()).isEqualTo(first);
        api.day(2);
        assertThat(client(FakePublicApi.KEY).readAll().contentHash()).isNotEqualTo(first);
    }

    @ParameterizedTest
    @EnumSource(value = Fault.class, names = {"UNAVAILABLE", "HANG", "HANG_IN_BODY"})
    void retriesOnlyTheFailedPage(Fault fault) {
        api.fail(5, fault, 2);
        EquipmentApiClient.Result result = client(FakePublicApi.KEY).readAll();
        assertThat(result.rowCount()).isEqualTo(500);
        assertThat(result.retries()).isEqualTo(2);
        assertThat(api.calls()).isEqualTo(12);
    }

    @Test
    void givesUpAfterThreeTries() {
        api.fail(5, Fault.UNAVAILABLE, 99);
        CollectException ex = failure(client(FakePublicApi.KEY));
        assertThat(ex.failure()).isEqualTo(QaTypes.Failure.TEMPORARY);
        assertThat(ex.retries()).isEqualTo(2);
        assertThat(ex).hasMessage("5쪽: HTTP 503 오류가 왔습니다.");
        assertThat(api.calls()).isEqualTo(7);
    }

    @ParameterizedTest
    @EnumSource(value = Fault.class, names = {"NO_BODY", "NOT_JSON", "COUNT_CHANGED"})
    void refusesAnIncompleteAnswerWithoutRetrying(Fault fault) {
        api.fail(5, fault, 1);
        CollectException ex = failure(client(FakePublicApi.KEY));
        assertThat(ex.failure()).isEqualTo(QaTypes.Failure.BAD_DATA);
        assertThat(api.calls()).isEqualTo(5);
    }

    @Test
    void refusesTheResultWhenRowsAreMissing() {
        api.fail(5, Fault.ROW_MISSING, 1);
        CollectException ex = failure(client(FakePublicApi.KEY));
        assertThat(ex.failure()).isEqualTo(QaTypes.Failure.BAD_DATA);
        assertThat(ex).hasMessage("전체 500건 중 499건만 왔습니다.");
    }

    @Test
    void refusesAPageThatOnlyRepeatsEarlierRows() {
        for (int page = 2; page <= 10; page++) {
            api.fail(page, Fault.FIRST_PAGE_AGAIN, 1);
        }
        CollectException ex = failure(client(FakePublicApi.KEY));
        assertThat(ex.failure()).isEqualTo(QaTypes.Failure.BAD_DATA);
        assertThat(ex).hasMessage("2쪽: 앞에서 받은 데이터가 그대로 다시 왔습니다.");
    }

    @Test
    void leavesAMissingNameEmptySoThatTheChecksSeeIt() throws IOException {
        api.fail(1, Fault.ROW_WITHOUT_NAME, 1);
        JsonNode first = json.readTree(client(FakePublicApi.KEY).readAll().geojson()).path("features").get(0);
        assertThat(first.path("id").asText()).isEmpty();
        assertThat(first.path("properties").path("name").asText()).isEmpty();
    }

    @Test
    void keepsOddCharactersOutOfTheMessage() {
        api.fail(1, Fault.ODD_CODE, 1);
        assertThat(failure(client(FakePublicApi.KEY))).hasMessage("1쪽: API가 오류로 답했습니다(코드 99).");
    }

    @Test
    void stopsAtTheDailyLimit() {
        api.fail(3, Fault.DAILY_LIMIT, 99);
        assertThat(failure(client(FakePublicApi.KEY)).failure()).isEqualTo(QaTypes.Failure.DAILY_LIMIT);
        assertThat(api.calls()).isEqualTo(3);
    }

    @Test
    void doesNotFollowRedirectsBecauseTheAddressHoldsTheKey() {
        api.fail(1, Fault.REDIRECT, 1);
        assertThat(failure(client(FakePublicApi.KEY)).failure()).isEqualTo(QaTypes.Failure.NEEDS_FIX);
        assertThat(api.calls()).isEqualTo(1);
    }

    @Test
    void readsXmlErrorsAndNeverShowsTheKey() {
        CollectException ex = failure(client("secret-key"));
        assertThat(ex.failure()).isEqualTo(QaTypes.Failure.NEEDS_FIX);
        assertThat(ex).hasMessageContaining("코드 30").hasNoCause();
        assertThat(ex.getMessage()).doesNotContain("secret-key").doesNotContain("127.0.0.1");
        assertThat(settings("secret-key", Duration.ofSeconds(5)).toString()).doesNotContain("secret-key");
        assertThat(api.calls()).isEqualTo(1);
    }

    @Test
    void hidesTheAddressWhenNothingListens() {
        CollectSettings closed = settings("secret-key", Duration.ofSeconds(5));
        api.close();
        CollectException ex = failure(new EquipmentApiClient(closed, json));
        assertThat(ex.failure()).isEqualTo(QaTypes.Failure.TEMPORARY);
        assertThat(ex).hasMessage("1쪽: 연결하지 못했습니다.").hasNoCause();
    }

    @Test
    void removesRepeatedRowsAndCountsThem() {
        api.fail(4, Fault.ROW_REPEATED, 1);
        EquipmentApiClient.Result result = client(FakePublicApi.KEY).readAll();
        assertThat(result.rowCount()).isEqualTo(499);
        assertThat(result.duplicateRows()).isEqualTo(1);
    }

    @Test
    void acceptsALastPageWithOnlyOneRepeatedRow() {
        api.fail(2, Fault.ROW_REPEATED, 1);
        EquipmentApiClient.Result result = new EquipmentApiClient(new CollectSettings(api.url(), FakePublicApi.KEY, 499,
                Duration.ofMillis(500), Duration.ofSeconds(15), Duration.ofMillis(20)), json).readAll();
        assertThat(result.rowCount()).isEqualTo(499);
        assertThat(result.duplicateRows()).isEqualTo(1);
    }

    @Test
    void stopsWhenTheWholeRunTakesTooLong() {
        api.delay(150);
        CollectException ex = failure(new EquipmentApiClient(
                settings(FakePublicApi.KEY, Duration.ofMillis(700)), json));
        assertThat(ex.failure()).isEqualTo(QaTypes.Failure.TEMPORARY);
        assertThat(api.calls()).isLessThan(10);
    }

    private EquipmentApiClient client(String key) {
        return new EquipmentApiClient(settings(key, Duration.ofSeconds(15)), json);
    }

    private CollectSettings settings(String key, Duration limit) {
        return new CollectSettings(api.url(), key, 50, Duration.ofMillis(500), limit, Duration.ofMillis(20));
    }

    private static CollectException failure(EquipmentApiClient client) {
        CollectException ex = catchThrowableOfType(CollectException.class, client::readAll);
        assertThat(ex).as("reading should have failed").isNotNull();
        return ex;
    }
}

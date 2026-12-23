package io.github.duduri97.qa;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

class CollectScheduleTest {
    private static final OffsetDateTime NOON = OffsetDateTime.parse("2026-12-23T12:00:00+09:00");

    @ParameterizedTest
    @CsvSource({
            "2026-12-23T04:00:00+09:00, 2026-12-23T04:00:00+09:00",
            "2026-12-23T03:59:59+09:00, 2026-12-22T04:00:00+09:00",
            "2026-12-22T19:30:00Z,      2026-12-23T04:00:00+09:00"
    })
    void aDayStartsAtFourInKorea(OffsetDateTime now, OffsetDateTime start) {
        assertThat(CollectSchedule.dayStart(now)).isEqualTo(start);
    }

    @Test
    void collectsOnceADay() {
        assertThat(CollectSchedule.due(NOON, List.of())).isTrue();
        assertThat(CollectSchedule.due(NOON, List.of(run(QaTypes.ReceiptStatus.STORED, null, 300)))).isFalse();
        assertThat(CollectSchedule.due(NOON, List.of(run(QaTypes.ReceiptStatus.UNCHANGED, null, 300)))).isFalse();
        assertThat(CollectSchedule.due(NOON, List.of(run(QaTypes.ReceiptStatus.RUNNING, null, 0)))).isFalse();
        // Somebody pressed the button after today's run and it failed. Today's data is already here.
        assertThat(CollectSchedule.due(NOON, List.of(failed(QaTypes.Failure.TEMPORARY, 200),
                run(QaTypes.ReceiptStatus.STORED, null, 300)))).isFalse();
    }

    @ParameterizedTest
    @CsvSource({"1, 9, false", "1, 10, true", "2, 19, false", "2, 20, true", "5, 119, false", "5, 120, true", "80, 120, true"})
    void waitsLongerAfterEveryFailureUpToTwoHours(int failures, int minutesAgo, boolean due) {
        List<QaTypes.Receipt> today = Stream.generate(() -> failed(QaTypes.Failure.BAD_DATA, minutesAgo)).limit(failures).toList();
        assertThat(CollectSchedule.due(NOON, today)).isEqualTo(due);
    }

    @Test
    void leavesTheRestOfTheDayAloneWhenTryingAgainCannotHelp() {
        assertThat(CollectSchedule.due(NOON, List.of(failed(QaTypes.Failure.DAILY_LIMIT, 400)))).isFalse();
        assertThat(CollectSchedule.due(NOON, List.of(failed(QaTypes.Failure.NEEDS_FIX, 400)))).isFalse();
    }

    @ParameterizedTest
    @CsvSource({
            "DAILY,     2026-12-22T06:00:00+09:00, ON_TIME",
            "DAILY,     2026-12-22T05:59:59+09:00, LATE",
            "WEEKLY,    2026-12-15T12:00:00+09:00, ON_TIME",
            "WEEKLY,    2026-12-15T11:59:59+09:00, LATE",
            "MONTHLY,   2026-11-20T12:00:00+09:00, ON_TIME",
            "MONTHLY,   2026-11-20T11:59:59+09:00, LATE",
            "MONTHLY,   ,                          NEVER",
            "ON_DEMAND, 2020-01-01T00:00:00+09:00, NOT_TRACKED",
            ",          ,                          NOT_TRACKED"
    })
    void dataIsLateOnceItsCadenceAndSomeSlackHavePassed(String cadence, OffsetDateTime received, QaTypes.Freshness expected) {
        assertThat(CollectSchedule.freshness(cadence, received, NOON)).isEqualTo(expected);
    }

    /** The database driver answers in UTC, where this is still February. */
    @Test
    void monthsAreCountedInKorea() {
        OffsetDateTime received = OffsetDateTime.parse("2026-02-28T23:00:00Z");
        assertThat(CollectSchedule.freshness("MONTHLY", received, OffsetDateTime.parse("2026-04-04T08:00:00+09:00")))
                .isEqualTo(QaTypes.Freshness.ON_TIME);
        assertThat(CollectSchedule.freshness("MONTHLY", received, OffsetDateTime.parse("2026-04-04T08:00:01+09:00")))
                .isEqualTo(QaTypes.Freshness.LATE);
    }

    private static QaTypes.Receipt failed(QaTypes.Failure failure, int minutesAgo) {
        return run(QaTypes.ReceiptStatus.FAILED, failure, minutesAgo);
    }

    private static QaTypes.Receipt run(QaTypes.ReceiptStatus status, QaTypes.Failure failure, int minutesAgo) {
        OffsetDateTime at = NOON.minusMinutes(minutesAgo);
        return new QaTypes.Receipt(UUID.randomUUID(), QaTypes.ReceiptSource.COLLECT, status, at,
                status == QaTypes.ReceiptStatus.RUNNING ? null : at, null, 0, 0, failure, null, null);
    }
}

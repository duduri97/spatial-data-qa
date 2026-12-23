package io.github.duduri97.qa;

import java.time.Duration;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;

/** The time rules: when to collect again, and when data counts as late. */
final class CollectSchedule {
    private static final ZoneId KOREA = ZoneId.of("Asia/Seoul");
    private static final LocalTime STARTS_AT = LocalTime.of(4, 0);
    private static final Duration FIRST_WAIT = Duration.ofMinutes(10);
    private static final Duration LONGEST_WAIT = Duration.ofHours(2);

    private CollectSchedule() {
    }

    /** The last 4 a.m. in Korea. A server that was off at that time still collects when it comes back. */
    static OffsetDateTime dayStart(OffsetDateTime now) {
        ZonedDateTime local = now.atZoneSameInstant(KOREA);
        ZonedDateTime start = local.with(STARTS_AT);
        return (start.isAfter(local) ? start.minusDays(1) : start).toOffsetDateTime();
    }

    /** @param today collecting runs since {@link #dayStart}, newest first */
    static boolean due(OffsetDateTime now, List<QaTypes.Receipt> today) {
        if (today.isEmpty()) {
            return true;
        }
        QaTypes.Receipt last = today.get(0);
        if (today.stream().anyMatch(run -> run.status() != QaTypes.ReceiptStatus.FAILED)
                || last.failure() == QaTypes.Failure.DAILY_LIMIT || last.failure() == QaTypes.Failure.NEEDS_FIX) {
            return false;
        }
        Duration wait = FIRST_WAIT.multipliedBy(1L << Math.min(today.size() - 1, 10));
        return !now.isBefore(last.finishedAt().plus(wait.compareTo(LONGEST_WAIT) > 0 ? LONGEST_WAIT : wait));
    }

    /** Arriving on time and passing the checks are different questions, so a version that failed its checks counts. */
    static QaTypes.Freshness freshness(String cadence, OffsetDateTime lastReceivedAt, OffsetDateTime now) {
        if (cadence == null || cadence.equals("ON_DEMAND")) {
            return QaTypes.Freshness.NOT_TRACKED;
        }
        if (lastReceivedAt == null) {
            return QaTypes.Freshness.NEVER;
        }
        ZonedDateTime received = lastReceivedAt.atZoneSameInstant(KOREA); // in UTC a month could start a day later
        ZonedDateTime lateAfter = switch (cadence) {
            case "DAILY" -> received.plusDays(1).plusHours(6);
            case "WEEKLY" -> received.plusWeeks(1).plusDays(1);
            case "MONTHLY" -> received.plusMonths(1).plusDays(3);
            default -> throw new IllegalArgumentException("Unknown cadence: " + cadence);
        };
        return now.isAfter(lateAfter.toOffsetDateTime()) ? QaTypes.Freshness.LATE : QaTypes.Freshness.ON_TIME;
    }
}

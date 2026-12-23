package io.github.duduri97.qa;

/** The message is shown to people and saved, so it must never contain the address or the response. */
final class CollectException extends RuntimeException {
    private final QaTypes.Failure failure;
    private final int retries;

    CollectException(QaTypes.Failure failure, String message) {
        this(failure, message, 0);
    }

    private CollectException(QaTypes.Failure failure, String message, int retries) {
        super(message);
        this.failure = failure;
        this.retries = retries;
    }

    CollectException after(int retriesSoFar) {
        return new CollectException(failure, getMessage(), retriesSoFar);
    }

    QaTypes.Failure failure() {
        return failure;
    }

    int retries() {
        return retries;
    }
}

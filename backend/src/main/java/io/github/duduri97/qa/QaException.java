package io.github.duduri97.qa;

import org.springframework.http.HttpStatus;

final class QaException extends RuntimeException {
    private final HttpStatus status;

    QaException(HttpStatus status, String message) {
        super(message);
        this.status = status;
    }

    HttpStatus status() {
        return status;
    }

    static QaException badRequest(String message) {
        return new QaException(HttpStatus.BAD_REQUEST, message);
    }

    static QaException notFound(String message) {
        return new QaException(HttpStatus.NOT_FOUND, message);
    }
}

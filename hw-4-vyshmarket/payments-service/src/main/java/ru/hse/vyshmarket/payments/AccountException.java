package ru.hse.vyshmarket.payments;

import org.springframework.http.HttpStatus;

final class AccountException extends RuntimeException {
    private final HttpStatus status;
    private final String code;

    AccountException(HttpStatus status, String code, String message) {
        super(message);
        this.status = status;
        this.code = code;
    }

    HttpStatus status() { return status; }
    String code() { return code; }
}

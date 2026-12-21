package ru.hse.vyshmarket.gateway;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientException;
import ru.hse.vyshmarket.contract.ApiError;

import java.net.SocketTimeoutException;
import java.time.Instant;

@RestControllerAdvice
public class GatewayErrors {
    @ExceptionHandler(ResourceAccessException.class)
    ResponseEntity<ApiError> unavailable(ResourceAccessException error) {
        boolean timedOut = false;
        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            if (cause instanceof SocketTimeoutException) timedOut = true;
        }
        return ResponseEntity.status(timedOut ? 504 : 503).body(new ApiError(
                timedOut ? "SERVICE_TIMEOUT" : "SERVICE_UNAVAILABLE",
                timedOut ? "Сервис не ответил за отведённое время." : "Сервис временно недоступен.", Instant.now()));
    }

    @ExceptionHandler(RestClientException.class)
    ResponseEntity<ApiError> invalidResponse(RestClientException error) {
        return ResponseEntity.status(502).body(new ApiError("BAD_GATEWAY", "Не удалось получить ответ сервиса.", Instant.now()));
    }
}

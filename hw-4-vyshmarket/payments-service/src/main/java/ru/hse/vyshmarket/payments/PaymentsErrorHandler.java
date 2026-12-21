package ru.hse.vyshmarket.payments;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.transaction.TransactionSystemException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import ru.hse.vyshmarket.contract.ApiError;

import java.time.Instant;

@RestControllerAdvice
final class PaymentsErrorHandler {
    private static final Logger LOG = LoggerFactory.getLogger(PaymentsErrorHandler.class);

    @ExceptionHandler(AccountException.class)
    ResponseEntity<ApiError> account(AccountException exception) {
        return ResponseEntity.status(exception.status()).body(new ApiError(exception.code(), exception.getMessage(), Instant.now()));
    }

    @ExceptionHandler({HttpMessageNotReadableException.class, MissingRequestHeaderException.class,
            MethodArgumentTypeMismatchException.class})
    ResponseEntity<ApiError> invalidRequest(Exception exception) {
        return ResponseEntity.badRequest().body(new ApiError("INVALID_REQUEST",
                "Укажите X-User-Id в формате UUID и корректное тело запроса.", Instant.now()));
    }

    @ExceptionHandler({DataAccessException.class, CannotCreateTransactionException.class, TransactionSystemException.class})
    ResponseEntity<ApiError> unavailable(Exception exception) {
        LOG.error("Payments database request failed", exception);
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(new ApiError("DATABASE_UNAVAILABLE",
                "Хранилище платежей временно недоступно.", Instant.now()));
    }

    @ExceptionHandler(Exception.class)
    ResponseEntity<ApiError> unexpected(Exception exception) {
        LOG.error("Unexpected payments request failure", exception);
        return ResponseEntity.internalServerError().body(new ApiError("INTERNAL_ERROR",
                "Не удалось обработать запрос.", Instant.now()));
    }
}

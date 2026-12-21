package ru.hse.vyshmarket.orders;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.transaction.TransactionSystemException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.servlet.resource.NoResourceFoundException;
import ru.hse.vyshmarket.contract.ApiError;

import java.time.Clock;

@RestControllerAdvice
public final class OrderExceptionHandler {
    private static final Logger LOG = LoggerFactory.getLogger(OrderExceptionHandler.class);
    private final Clock clock;

    public OrderExceptionHandler(Clock clock) {
        this.clock = clock;
    }

    @ExceptionHandler(OrderNotFound.class)
    ResponseEntity<ApiError> missing(OrderNotFound exception) {
        return error(HttpStatus.NOT_FOUND, "ORDER_NOT_FOUND", exception.getMessage());
    }

    @ExceptionHandler({IllegalArgumentException.class, MissingRequestHeaderException.class,
            HttpMessageNotReadableException.class})
    ResponseEntity<ApiError> invalid(Exception exception) {
        String message = exception instanceof IllegalArgumentException ? exception.getMessage()
                : "Требуются заголовок X-User-Id с UUID и корректное JSON-тело запроса.";
        return error(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", message);
    }

    @ExceptionHandler({CannotCreateTransactionException.class, TransactionSystemException.class})
    ResponseEntity<ApiError> unavailableTransaction(Exception exception) {
        LOG.error("Не удалось завершить транзакцию Orders Service", exception);
        return error(HttpStatus.SERVICE_UNAVAILABLE, "DATABASE_UNAVAILABLE", "База заказов временно недоступна.");
    }

    @ExceptionHandler(DataAccessException.class)
    ResponseEntity<ApiError> database(DataAccessException exception) {
        LOG.error("Ошибка базы заказов", exception);
        if (exception instanceof DataAccessResourceFailureException || exception instanceof TransientDataAccessException) {
            return error(HttpStatus.SERVICE_UNAVAILABLE, "DATABASE_UNAVAILABLE", "База заказов временно недоступна.");
        }
        return error(HttpStatus.INTERNAL_SERVER_ERROR, "DATABASE_ERROR", "Не удалось сохранить или прочитать заказ.");
    }

    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    ResponseEntity<ApiError> unsupportedMedia(HttpMediaTypeNotSupportedException exception) {
        return error(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "UNSUPPORTED_MEDIA_TYPE", "Ожидается application/json.");
    }

    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    ResponseEntity<ApiError> unsupportedMethod(HttpRequestMethodNotSupportedException exception) {
        return error(HttpStatus.METHOD_NOT_ALLOWED, "METHOD_NOT_ALLOWED", "HTTP-метод не поддерживается.");
    }

    @ExceptionHandler(NoResourceFoundException.class)
    ResponseEntity<ApiError> missingResource(NoResourceFoundException exception) {
        return error(HttpStatus.NOT_FOUND, "NOT_FOUND", "Ресурс не найден.");
    }

    @ExceptionHandler(Exception.class)
    ResponseEntity<ApiError> unexpected(Exception exception) {
        LOG.error("Непредвиденная ошибка Orders Service", exception);
        return error(HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL_ERROR", "Внутренняя ошибка сервиса заказов.");
    }

    private ResponseEntity<ApiError> error(HttpStatus status, String code, String message) {
        return ResponseEntity.status(status).body(new ApiError(code, message, clock.instant()));
    }
}

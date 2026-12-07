package dev.commoncents.common;

import dev.commoncents.payment.InvalidTransitionException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.ErrorResponse;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import java.util.Map;

/** Turns exceptions into consistent JSON error responses. */
@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    @ExceptionHandler(ApiException.class)
    public ResponseEntity<Map<String, Object>> handleApi(ApiException e) {
        return ResponseEntity.status(e.status()).body(ErrorBody.of(e.code(), e.getMessage()));
    }

    @ExceptionHandler(InvalidTransitionException.class)
    public ResponseEntity<Map<String, Object>> handleTransition(InvalidTransitionException e) {
        return ResponseEntity.status(409).body(ErrorBody.of("invalid_state_transition", e.getMessage()));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<Map<String, Object>> handleUnreadable(HttpMessageNotReadableException e) {
        return ResponseEntity.status(400).body(ErrorBody.of("invalid_json", "Request body is not valid JSON for this endpoint"));
    }

    @ExceptionHandler(MissingRequestHeaderException.class)
    public ResponseEntity<Map<String, Object>> handleMissingHeader(MissingRequestHeaderException e) {
        return ResponseEntity.status(400).body(ErrorBody.of("missing_header", e.getMessage()));
    }

    @ExceptionHandler(NoResourceFoundException.class)
    public ResponseEntity<Map<String, Object>> handleNoRoute(NoResourceFoundException e) {
        return ResponseEntity.status(404).body(ErrorBody.of("not_found", "Unknown path"));
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<Map<String, Object>> handleTypeMismatch(MethodArgumentTypeMismatchException e) {
        return ResponseEntity.status(400).body(ErrorBody.of("parameter_invalid", "Invalid value for " + e.getName()));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<Map<String, Object>> handleUnexpected(Exception e) {
        if (e instanceof ErrorResponse springError && springError.getStatusCode().value() < 500) {
            // Spring's own client errors, e.g. 405 Method Not Allowed or 415 Unsupported Media Type.
            int status = springError.getStatusCode().value();
            return ResponseEntity.status(status).body(ErrorBody.of("invalid_request", e.getMessage()));
        }
        // Log the details for us, but never leak internals (SQL, stack traces) to clients.
        log.error("Unhandled error", e);
        return ResponseEntity.status(500).body(ErrorBody.of("internal_error", "Something went wrong on our side"));
    }
}

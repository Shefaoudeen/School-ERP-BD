package com.schoolerp.backend.error;

import jakarta.validation.ConstraintViolationException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.ConcurrencyFailureException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.jdbc.UncategorizedSQLException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.ErrorResponse;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;

import java.sql.SQLException;
import java.util.Map;
import java.util.stream.Collectors;

/** Every failure is returned as {"error":{"code","message"}}. */
@RestControllerAdvice
public class ApiExceptionHandler {
    private static final Logger log = LoggerFactory.getLogger(ApiExceptionHandler.class);

    private ResponseEntity<Map<String, Object>> body(HttpStatus s, String code, String msg) {
        return ResponseEntity.status(s).body(Map.of("error", Map.of("code", code, "message", msg)));
    }

    @ExceptionHandler(ApiException.class)
    ResponseEntity<Map<String, Object>> api(ApiException e) { return body(e.status(), e.code(), e.getMessage()); }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    ResponseEntity<Map<String, Object>> invalid(MethodArgumentNotValidException e) {
        String msg = e.getBindingResult().getFieldErrors().stream()
            .map(f -> f.getField() + " " + f.getDefaultMessage()).collect(Collectors.joining("; "));
        return body(HttpStatus.UNPROCESSABLE_ENTITY, "VALIDATION", msg);
    }

    @ExceptionHandler({ConstraintViolationException.class, HttpMessageNotReadableException.class,
        MethodArgumentTypeMismatchException.class, IllegalArgumentException.class})
    ResponseEntity<Map<String, Object>> badInput(Exception e) { return body(HttpStatus.BAD_REQUEST, "BAD_REQUEST", "Invalid request"); }

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    ResponseEntity<Map<String, Object>> tooLarge(MaxUploadSizeExceededException e) { return body(HttpStatus.CONTENT_TOO_LARGE, "TOO_LARGE", "The file is larger than 20 MB"); }

    @ExceptionHandler(AccessDeniedException.class)
    ResponseEntity<Map<String, Object>> denied(AccessDeniedException e) { return body(HttpStatus.FORBIDDEN, "FORBIDDEN", "You do not have access to this resource"); }

    @ExceptionHandler(DuplicateKeyException.class)
    ResponseEntity<Map<String, Object>> duplicate(DuplicateKeyException e) { return body(HttpStatus.CONFLICT, "DUPLICATE", "This record already exists"); }

    @ExceptionHandler(ConcurrencyFailureException.class)
    ResponseEntity<Map<String, Object>> busy(ConcurrencyFailureException e) { return body(HttpStatus.CONFLICT, "BUSY", "Someone else is changing this record. Try again"); }

    @ExceptionHandler(DataIntegrityViolationException.class)
    ResponseEntity<Map<String, Object>> integrity(DataIntegrityViolationException e) {
        String state = e.getMostSpecificCause() instanceof SQLException s ? s.getSQLState() : null;
        if ("23513".equals(state)) return checkFailed(); // H2 check constraint
        return body(HttpStatus.CONFLICT, "IN_USE", "This record is used by other records, or a value is not allowed");
    }

    @ExceptionHandler(UncategorizedSQLException.class)
    ResponseEntity<Map<String, Object>> sql(UncategorizedSQLException e) {
        return e.getSQLException().getErrorCode() == 3819 ? checkFailed() : other(e); // MySQL check constraint
    }

    private ResponseEntity<Map<String, Object>> checkFailed() {
        return body(HttpStatus.UNPROCESSABLE_ENTITY, "VALIDATION", "A date, amount or count is out of range");
    }

    @ExceptionHandler(Exception.class)
    ResponseEntity<Map<String, Object>> other(Exception e) {
        if (e instanceof ErrorResponse r) { // framework errors such as unknown URL or wrong HTTP method
            HttpStatus s = HttpStatus.valueOf(r.getStatusCode().value());
            return body(s, s.name(), s.getReasonPhrase());
        }
        log.error("Unhandled error", e);
        return body(HttpStatus.INTERNAL_SERVER_ERROR, "SERVER_ERROR", "Unexpected server error");
    }
}

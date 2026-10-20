package com.EDI.ZDT_HS.error;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;

import com.EDI.ZDT_HS.inference.ModelRetiredException;

@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    @ExceptionHandler(ModelRetiredException.class)
    public ResponseEntity<Map<String, Object>> handleModelRetired(ModelRetiredException e) {
        Map<String, Object> body = envelope(
                "model_version_retired",
                HttpStatus.SERVICE_UNAVAILABLE,
                e.getMessage());
        body.put("retired_version", e.getRetiredVersion());
        body.put("current_version", e.getCurrentVersion());
        body.put("retry_safe", true);
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .header("Retry-After", "0")
                .body(body);
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String, Object>> handleBadRequest(IllegalArgumentException e) {
        log.warn("Bad request: {}", e.getMessage());
        return ResponseEntity.badRequest()
                .body(envelope("bad_request", HttpStatus.BAD_REQUEST, e.getMessage()));
    }

    @ExceptionHandler(IllegalStateException.class)
    public ResponseEntity<Map<String, Object>> handleConflict(IllegalStateException e) {
        log.warn("Conflict: {}", e.getMessage());
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(envelope("conflict", HttpStatus.CONFLICT, e.getMessage()));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<Map<String, Object>> handleGeneric(Exception e, WebRequest request) {
        String correlationId = MDC.get("correlationId");
        log.error("Unhandled exception [correlationId={}] path={}",
                correlationId, request.getDescription(false), e);
        Map<String, Object> body = envelope("internal_error",
                HttpStatus.INTERNAL_SERVER_ERROR,
                "An internal error occurred. Reference: " + correlationId);
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(body);
    }

    private Map<String, Object> envelope(String error, HttpStatus status, String message) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("error", error);
        m.put("status", status.value());
        m.put("message", message);
        m.put("timestamp", Instant.now().toString());
        String corr = MDC.get("correlationId");
        if (corr != null) m.put("correlation_id", corr);
        return m;
    }
}
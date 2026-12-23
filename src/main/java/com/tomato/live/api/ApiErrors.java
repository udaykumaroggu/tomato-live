package com.tomato.live.api;

import jakarta.validation.ConstraintViolationException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.http.ResponseEntity;
import org.springframework.http.MediaType;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import java.util.Map;

@RestControllerAdvice
public class ApiErrors {
    private static final Logger log=LoggerFactory.getLogger(ApiErrors.class);
    @ExceptionHandler(ApiException.class)
    ResponseEntity<?> api(ApiException ex) { return ResponseEntity.status(ex.status()).contentType(MediaType.APPLICATION_JSON).body(ex.body()); }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    ResponseEntity<?> validation(MethodArgumentNotValidException ex) {
        var details=ex.getBindingResult().getFieldErrors().stream()
                .map(e->Map.of("field", e.getField(), "message", e.getDefaultMessage()==null?"Invalid input":e.getDefaultMessage())).toList();
        return api(new ApiException(422,"VALIDATION_ERROR","Request validation failed",details));
    }

    @ExceptionHandler({HttpMessageNotReadableException.class,ConstraintViolationException.class})
    ResponseEntity<?> invalid(Exception ex) { return api(ApiException.validation("Invalid request body or parameters")); }

    @ExceptionHandler(MissingRequestHeaderException.class)
    ResponseEntity<?> missing(MissingRequestHeaderException ex) { return api(ApiException.bad("HEADER_REQUIRED",ex.getHeaderName()+" is required")); }

    @ExceptionHandler(NoResourceFoundException.class)
    ResponseEntity<?> notFound() { return api(ApiException.notFound("NOT_FOUND","Resource not found")); }

    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    ResponseEntity<?> method() { return api(new ApiException(405,"METHOD_NOT_ALLOWED","Method not allowed")); }

    @ExceptionHandler(DataAccessException.class)
    ResponseEntity<?> database(DataAccessException ex) {
        log.error("Database operation failed", ex);
        return api(new ApiException(503,"DATABASE_UNAVAILABLE","Database temporarily unavailable; retry the request"));
    }

    // A browser switching roles or orders may close its SSE connection. There is no response left to write.
    @ExceptionHandler(org.springframework.web.context.request.async.AsyncRequestNotUsableException.class)
    void disconnected() { }

    @ExceptionHandler(Exception.class)
    ResponseEntity<?> unexpected(Exception ex) {
        log.error("Unexpected request failure",ex);
        return api(new ApiException(500,"INTERNAL_ERROR","An unexpected error occurred"));
    }
}

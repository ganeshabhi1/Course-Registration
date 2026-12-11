package com.course.waitinglist.web;

import com.course.waitinglist.service.RegistrationException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

import java.util.Map;

/**
 * Every error leaves the API as {"code": ..., "message": ...}: business errors, framework errors
 * (malformed JSON, wrong method, wrong media type, ...) and unexpected failures.
 */
@RestControllerAdvice
public class ApiExceptionHandler extends ResponseEntityExceptionHandler {

    @ExceptionHandler(RegistrationException.class)
    public ResponseEntity<Map<String, String>> handle(RegistrationException e) {
        return ResponseEntity.status(e.type().status)
                .body(Map.of("code", e.type().name(), "message", e.getMessage()));
    }

    /** Catch-all so unexpected failures return a generic body and never leak stack traces or internals. */
    @ExceptionHandler(Exception.class)
    public ResponseEntity<Object> unexpected(Exception e, WebRequest request) {
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(Map.of("code", "INTERNAL_ERROR", "message", "Unexpected server error"));
    }

    /** Re-shapes the framework's ProblemDetail bodies into the same {code, message} format. */
    @Override
    protected ResponseEntity<Object> handleExceptionInternal(Exception ex, Object body, HttpHeaders headers,
                                                             HttpStatusCode status, WebRequest request) {
        String code = status.value() == 400 ? "INVALID_REQUEST"
                : status instanceof HttpStatus hs ? hs.name() : "ERROR";
        String message = body instanceof ProblemDetail pd && pd.getDetail() != null
                ? pd.getDetail()
                : (status instanceof HttpStatus hs ? hs.getReasonPhrase() : "Request failed");
        if (status.value() == 400 && ex instanceof org.springframework.http.converter.HttpMessageNotReadableException) {
            message = "Malformed request body"; // do not echo parser internals
        }
        return ResponseEntity.status(status).headers(headers).body(Map.of("code", code, "message", message));
    }
}

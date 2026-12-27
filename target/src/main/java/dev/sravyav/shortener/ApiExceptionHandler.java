package dev.sravyav.shortener;

import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice
public class ApiExceptionHandler {
    @ExceptionHandler(InvalidUrlException.class)
    public ResponseEntity<Map<String, String>> invalidUrl(InvalidUrlException e) {
        return badRequest(e.getMessage());
    }

    @ExceptionHandler(InvalidExpiryException.class)
    public ResponseEntity<Map<String, String>> invalidExpiry(InvalidExpiryException e) {
        return badRequest(e.getMessage());
    }

    @ExceptionHandler(InvalidAliasException.class)
    public ResponseEntity<Map<String, String>> invalidAlias(InvalidAliasException e) {
        return badRequest(e.getMessage());
    }

    /** PATCH takes only an expiry, so the message about a url string would be misleading there. */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<Map<String, String>> unreadableBody(
            HttpMessageNotReadableException e, HttpServletRequest request) {
        if ("PATCH".equals(request.getMethod())) {
            return badRequest("request body must be a JSON object with expiresInDays");
        }
        return badRequest("request body must be valid JSON with a url string");
    }

    private static ResponseEntity<Map<String, String>> badRequest(String message) {
        return ResponseEntity.badRequest()
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("error", message));
    }
}

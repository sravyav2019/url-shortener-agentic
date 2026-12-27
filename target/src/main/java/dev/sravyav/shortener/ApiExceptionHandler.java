package dev.sravyav.shortener;

import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import software.amazon.awssdk.core.exception.SdkException;

@RestControllerAdvice
public class ApiExceptionHandler {
    private static final Logger log = LoggerFactory.getLogger(ApiExceptionHandler.class);
    private static final String USERS_PATH = "/api/users";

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

    @ExceptionHandler(InvalidUserException.class)
    public ResponseEntity<Map<String, String>> invalidUser(InvalidUserException e) {
        return badRequest(e.getMessage());
    }

    /**
     * Each path has its own message. PATCH takes only an expiry, and the user paths take name and email,
     * so the message about a url string would be misleading there.
     */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<Map<String, String>> unreadableBody(
            HttpMessageNotReadableException e, HttpServletRequest request) {
        if (request.getRequestURI().startsWith(USERS_PATH)) {
            return badRequest(UserValidator.BODY_MESSAGE);
        }
        if ("PATCH".equals(request.getMethod())) {
            return badRequest("request body must be a JSON object with expiresInDays");
        }
        return badRequest("request body must be valid JSON with a url string");
    }

    /** The failure is logged with its stack trace, but the response carries only a generic message. */
    @ExceptionHandler(SdkException.class)
    public ResponseEntity<Map<String, String>> dynamoFailure(SdkException e) {
        log.error("DynamoDB request failed", e);
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("error", "internal error"));
    }

    private static ResponseEntity<Map<String, String>> badRequest(String message) {
        return ResponseEntity.badRequest()
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("error", message));
    }
}

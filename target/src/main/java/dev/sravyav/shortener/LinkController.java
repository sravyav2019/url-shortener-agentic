package dev.sravyav.shortener;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.net.URI;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

@RestController
public class LinkController {
    private static final Logger log = LoggerFactory.getLogger(LinkController.class);

    private static final String ALPHABET = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz";
    private static final int CODE_LENGTH = 7;
    private static final int MAX_ATTEMPTS = 5;
    private static final int MAX_EXPIRY_DAYS = 365;
    private static final String INVALID_EXPIRY_MESSAGE =
            "expiresInDays must be a whole number from 1 to " + MAX_EXPIRY_DAYS;
    private static final Pattern CODE = Pattern.compile("[0-9A-Za-z]{7}");

    private final SecureRandom random = new SecureRandom();
    private final LinkRepository repository;
    private final UrlValidator validator;
    private final String baseUrl;

    public LinkController(LinkRepository repository, UrlValidator validator,
            @Value("${app.base-url}") String baseUrl) {
        this.repository = repository;
        this.validator = validator;
        this.baseUrl = stripTrailingSlashes(baseUrl);
    }

    /** expiresInDays is a raw node so that its JSON type can be checked before any coercion. */
    public record CreateLinkRequest(String url, JsonNode expiresInDays) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record CreateLinkResponse(String code, String shortUrl, String expiresAt) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record AnalyticsResponse(String code, long clicks, String expiresAt) {}

    public record ExpiryResponse(String code, String expiresAt) {}

    @PostMapping("/api/links")
    public ResponseEntity<CreateLinkResponse> create(@RequestBody(required = false) CreateLinkRequest request) {
        String url = request == null ? null : request.url();
        validator.validate(url);
        Instant expiresAt = expiryFrom(request.expiresInDays());
        for (int attempt = 0; attempt < MAX_ATTEMPTS; attempt++) {
            String code = newCode();
            if (repository.insert(code, url, expiresAt)) {
                return ResponseEntity.status(HttpStatus.CREATED)
                        .body(new CreateLinkResponse(code, baseUrl + "/r/" + code, format(expiresAt)));
            }
        }
        throw new IllegalStateException("Could not generate a unique code in " + MAX_ATTEMPTS + " attempts");
    }

    /**
     * Sets or replaces the expiry of an existing link, expired or not. The body is a raw node so that a
     * body that is not a JSON object can be told apart from an object with an invalid field.
     */
    @PatchMapping("/api/links/{code}")
    public ResponseEntity<?> updateExpiry(@PathVariable("code") String code,
            @RequestBody(required = false) JsonNode body) {
        if (body == null || !body.isObject()) {
            throw new InvalidExpiryException("request body must be a JSON object with expiresInDays");
        }
        JsonNode days = body.get("expiresInDays");
        // expiryFrom takes a missing field to mean no expiry, which is right only when creating a link.
        if (days == null) {
            throw new InvalidExpiryException(INVALID_EXPIRY_MESSAGE);
        }
        Instant expiresAt = expiryFrom(days);
        if (!CODE.matcher(code).matches() || !repository.updateExpiry(code, expiresAt)) {
            return notFound();
        }
        return ResponseEntity.ok(new ExpiryResponse(code, format(expiresAt)));
    }

    /**
     * Permanently deletes a link, expired or not, and its click count. There is no ownership check: anyone
     * who knows the code can delete the link. Any request body is ignored.
     */
    @DeleteMapping("/api/links/{code}")
    public ResponseEntity<?> delete(@PathVariable("code") String code) {
        if (!CODE.matcher(code).matches() || !repository.delete(code)) {
            return notFound();
        }
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/r/{code}")
    public ResponseEntity<?> redirect(@PathVariable("code") String code) {
        Optional<LinkRepository.Link> link = findLink(code);
        if (link.isEmpty()) {
            return notFound();
        }
        if (link.get().isExpiredAt(Instant.now())) {
            return expired();
        }
        try {
            repository.countClick(code);
        } catch (RuntimeException e) {
            log.warn("Could not count click for code {}", code, e);
        }
        return ResponseEntity.status(HttpStatus.FOUND)
                .location(URI.create(link.get().url()))
                .cacheControl(CacheControl.noStore())
                .build();
    }

    @GetMapping("/api/links/{code}/analytics")
    public ResponseEntity<?> analytics(@PathVariable("code") String code) {
        Optional<LinkRepository.Link> link = findLink(code);
        if (link.isEmpty()) {
            return notFound();
        }
        return ResponseEntity.ok(
                new AnalyticsResponse(code, link.get().clicks(), format(link.get().expiresAt())));
    }

    private Optional<LinkRepository.Link> findLink(String code) {
        return CODE.matcher(code).matches() ? repository.find(code) : Optional.empty();
    }

    /** Returns null, meaning no expiry, only if the field was omitted. An explicit JSON null is a NullNode. */
    private static Instant expiryFrom(JsonNode days) {
        if (days == null) {
            return null;
        }
        if (!days.isIntegralNumber() || !days.canConvertToInt()
                || days.intValue() < 1 || days.intValue() > MAX_EXPIRY_DAYS) {
            throw new InvalidExpiryException(INVALID_EXPIRY_MESSAGE);
        }
        // Stored as epoch seconds, so truncate here to keep every response identical.
        return Instant.now().truncatedTo(ChronoUnit.SECONDS).plus(Duration.ofDays(days.intValue()));
    }

    private static String format(Instant expiresAt) {
        return expiresAt == null ? null : expiresAt.toString();
    }

    private String newCode() {
        StringBuilder code = new StringBuilder(CODE_LENGTH);
        for (int i = 0; i < CODE_LENGTH; i++) {
            code.append(ALPHABET.charAt(random.nextInt(ALPHABET.length())));
        }
        return code.toString();
    }

    private static ResponseEntity<Map<String, String>> notFound() {
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("error", "link not found"));
    }

    private static ResponseEntity<Map<String, String>> expired() {
        return ResponseEntity.status(HttpStatus.GONE)
                .contentType(MediaType.APPLICATION_JSON)
                .cacheControl(CacheControl.noStore())
                .body(Map.of("error", "link has expired"));
    }

    private static String stripTrailingSlashes(String value) {
        int end = value.length();
        while (end > 0 && value.charAt(end - 1) == '/') {
            end--;
        }
        return value.substring(0, end);
    }
}

package dev.sravyav.shortener;

import java.net.URI;
import java.security.SecureRandom;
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
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class LinkController {
    private static final Logger log = LoggerFactory.getLogger(LinkController.class);

    private static final String ALPHABET = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz";
    private static final int CODE_LENGTH = 7;
    private static final int MAX_ATTEMPTS = 5;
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

    public record CreateLinkRequest(String url) {}

    public record CreateLinkResponse(String code, String shortUrl) {}

    public record AnalyticsResponse(String code, long clicks) {}

    @PostMapping("/api/links")
    public ResponseEntity<CreateLinkResponse> create(@RequestBody(required = false) CreateLinkRequest request) {
        String url = request == null ? null : request.url();
        validator.validate(url);
        for (int attempt = 0; attempt < MAX_ATTEMPTS; attempt++) {
            String code = newCode();
            if (repository.insert(code, url)) {
                return ResponseEntity.status(HttpStatus.CREATED)
                        .body(new CreateLinkResponse(code, baseUrl + "/r/" + code));
            }
        }
        throw new IllegalStateException("Could not generate a unique code in " + MAX_ATTEMPTS + " attempts");
    }

    @GetMapping("/r/{code}")
    public ResponseEntity<?> redirect(@PathVariable("code") String code) {
        Optional<LinkRepository.Link> link = findLink(code);
        if (link.isEmpty()) {
            return notFound();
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
        return ResponseEntity.ok(new AnalyticsResponse(code, link.get().clicks()));
    }

    private Optional<LinkRepository.Link> findLink(String code) {
        return CODE.matcher(code).matches() ? repository.find(code) : Optional.empty();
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

    private static String stripTrailingSlashes(String value) {
        int end = value.length();
        while (end > 0 && value.charAt(end - 1) == '/') {
            end--;
        }
        return value.substring(0, end);
    }
}

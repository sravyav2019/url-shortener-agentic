package dev.sravyav.shortener;

import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.ObjectMapper;

@RestController
public class LinkController {
    private static final Pattern CODE = Pattern.compile("[A-Za-z0-9]{7}");
    private static final String RATE_LIMITED = "rate limit exceeded: at most 60 link creations per 60 seconds";
    private static final String NOT_FOUND_MESSAGE = "link not found";

    public record CreateResponse(String code, String shortUrl) {}

    public record AnalyticsResponse(String code, long clicks) {}

    public record ErrorResponse(String error) {}

    private final LinkService linkService;
    private final RateLimiter rateLimiter;
    private final UrlValidator urlValidator;
    private final ObjectMapper objectMapper;
    private final String baseUrl;

    public LinkController(LinkService linkService, RateLimiter rateLimiter, UrlValidator urlValidator,
                          ObjectMapper objectMapper, @Value("${app.base-url}") String baseUrl) {
        this.linkService = linkService;
        this.rateLimiter = rateLimiter;
        this.urlValidator = urlValidator;
        this.objectMapper = objectMapper;
        this.baseUrl = baseUrl;
    }

    @PostMapping("/api/links")
    public ResponseEntity<?> create(HttpServletRequest request, @RequestBody(required = false) String body) {
        if (!rateLimiter.tryAcquire(request.getRemoteAddr())) {
            return jsonError(HttpStatus.TOO_MANY_REQUESTS, RATE_LIMITED);
        }
        if (body == null || body.isBlank()) {
            return jsonError(HttpStatus.BAD_REQUEST, "request body is required");
        }
        Map<?, ?> root;
        try {
            root = objectMapper.readValue(body, Map.class);
        } catch (RuntimeException e) {
            return jsonError(HttpStatus.BAD_REQUEST, "request body must be a JSON object");
        }
        if (root == null) {
            return jsonError(HttpStatus.BAD_REQUEST, "request body must be a JSON object");
        }
        Object url = root.get("url");
        String problem = urlValidator.validate(url);
        if (problem != null) {
            return jsonError(HttpStatus.BAD_REQUEST, problem);
        }
        try {
            String code = linkService.createLink((String) url);
            return ResponseEntity.status(HttpStatus.CREATED)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(new CreateResponse(code, baseUrl + "/r/" + code));
        } catch (IllegalStateException e) {
            return jsonError(HttpStatus.INTERNAL_SERVER_ERROR, "could not create a unique link code");
        }
    }

    @GetMapping("/r/{code}")
    public ResponseEntity<?> redirect(@PathVariable("code") String code) {
        if (!CODE.matcher(code).matches()) {
            return jsonError(HttpStatus.NOT_FOUND, NOT_FOUND_MESSAGE);
        }
        Optional<String> url = linkService.recordClick(code);
        if (url.isEmpty()) {
            return jsonError(HttpStatus.NOT_FOUND, NOT_FOUND_MESSAGE);
        }
        return ResponseEntity.status(HttpStatus.FOUND)
                .header(HttpHeaders.LOCATION, url.get())
                .build();
    }

    @GetMapping("/api/links/{code}/analytics")
    public ResponseEntity<?> analytics(@PathVariable("code") String code) {
        if (!CODE.matcher(code).matches()) {
            return jsonError(HttpStatus.NOT_FOUND, NOT_FOUND_MESSAGE);
        }
        Optional<Long> clicks = linkService.findClicks(code);
        if (clicks.isEmpty()) {
            return jsonError(HttpStatus.NOT_FOUND, NOT_FOUND_MESSAGE);
        }
        return ResponseEntity.ok()
                .contentType(MediaType.APPLICATION_JSON)
                .body(new AnalyticsResponse(code, clicks.get()));
    }

    private static ResponseEntity<ErrorResponse> jsonError(HttpStatus status, String message) {
        return ResponseEntity.status(status)
                .contentType(MediaType.APPLICATION_JSON)
                .body(new ErrorResponse(message));
    }
}

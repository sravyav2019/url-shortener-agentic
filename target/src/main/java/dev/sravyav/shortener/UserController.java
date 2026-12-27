package dev.sravyav.shortener;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

@RestController
public class UserController {
    /** A random UUID collision is practically impossible, but the conditional insert is still retried. */
    private static final int MAX_ATTEMPTS = 5;

    private final UserRepository repository;
    private final UserValidator validator;

    public UserController(UserRepository repository, UserValidator validator) {
        this.repository = repository;
        this.validator = validator;
    }

    @PostMapping("/api/users")
    public ResponseEntity<?> create(@RequestBody(required = false) JsonNode body) {
        UserValidator.UserInput input = validator.parse(body);
        String createdAt = Instant.now().truncatedTo(ChronoUnit.SECONDS).toString();
        for (int attempt = 0; attempt < MAX_ATTEMPTS; attempt++) {
            User user = user(UUID.randomUUID().toString(), input);
            user.setCreatedAt(createdAt);
            if (repository.insert(user)) {
                return ResponseEntity.status(HttpStatus.CREATED).body(user);
            }
        }
        return internalError();
    }

    @GetMapping("/api/users/{userId}")
    public ResponseEntity<?> get(@PathVariable("userId") String userId) {
        Optional<User> user = repository.find(userId);
        if (user.isEmpty()) {
            return notFound();
        }
        return ResponseEntity.ok(user.get());
    }

    @PutMapping("/api/users/{userId}")
    public ResponseEntity<?> replace(@PathVariable("userId") String userId,
            @RequestBody(required = false) JsonNode body) {
        // Validation runs first, so an invalid request changes nothing.
        UserValidator.UserInput input = validator.parse(body);
        Optional<User> updated = repository.update(user(userId, input));
        if (updated.isEmpty()) {
            return notFound();
        }
        return ResponseEntity.ok(updated.get());
    }

    @DeleteMapping("/api/users/{userId}")
    public ResponseEntity<?> delete(@PathVariable("userId") String userId) {
        if (!repository.delete(userId)) {
            return notFound();
        }
        return ResponseEntity.noContent().build();
    }

    private static User user(String userId, UserValidator.UserInput input) {
        User user = new User();
        user.setUserId(userId);
        user.setName(input.name());
        user.setEmail(input.email());
        return user;
    }

    private static ResponseEntity<Map<String, String>> notFound() {
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("error", "user not found"));
    }

    private static ResponseEntity<Map<String, String>> internalError() {
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("error", "internal error"));
    }
}

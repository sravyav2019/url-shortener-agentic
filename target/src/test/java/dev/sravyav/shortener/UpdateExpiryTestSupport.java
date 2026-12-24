package dev.sravyav.shortener;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;

/** Helpers for PATCH /api/links/{code}. */
abstract class UpdateExpiryTestSupport extends LinkExpiryTestSupport {
    static final String INVALID_DAYS = "expiresInDays must be a whole number from 1 to 365";
    static final String INVALID_BODY = "request body must be a JSON object with expiresInDays";
    private static final String UTC_WHOLE_SECONDS =
            "^[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}Z$";

    HttpResponse<String> patchBody(String code, String body) throws IOException, InterruptedException {
        var request = HttpRequest.newBuilder(linkUri(code))
                .header("Content-Type", "application/json")
                .method("PATCH", HttpRequest.BodyPublishers.ofString(body))
                .build();
        return HTTP.send(request, HttpResponse.BodyHandlers.ofString());
    }

    /** Sends expiresInDays as a raw JSON literal, so that any JSON type can be sent. */
    HttpResponse<String> patchDays(String code, String expiresInDaysLiteral)
            throws IOException, InterruptedException {
        return patchBody(code, "{\"expiresInDays\":" + expiresInDaysLiteral + "}");
    }

    URI linkUri(String code) {
        return URI.create("http://localhost:" + port + "/api/links/" + code);
    }

    /** Patches the link, checks the whole 200 response and returns its expiresAt. */
    String patchSuccessfully(String code, int days) throws IOException, InterruptedException {
        Instant before = Instant.now().truncatedTo(ChronoUnit.SECONDS);
        var response = patchDays(code, Integer.toString(days));
        Instant after = Instant.now();

        assertEquals(200, response.statusCode(), response.body());
        assertJson(response);
        var body = JSON.readTree(response.body());
        assertEquals(2, body.size(), response.body());
        assertEquals(code, body.get("code").asString());
        assertTrue(body.get("expiresAt").isString(), response.body());
        String expiresAt = body.get("expiresAt").asString();
        assertTrue(expiresAt.matches(UTC_WHOLE_SECONDS), expiresAt);

        Instant expiry = Instant.parse(expiresAt);
        Duration lifetime = Duration.ofHours(24L * days);
        assertFalse(expiry.isBefore(before.plus(lifetime)), expiresAt + " is too early");
        assertFalse(expiry.isAfter(after.plus(lifetime)), expiresAt + " is too late");
        return expiresAt;
    }

    static void assertErrorMessage(int status, String message, HttpResponse<String> response) {
        assertError(status, response);
        assertJson(response);
        var body = JSON.readTree(response.body());
        assertEquals(1, body.size(), response.body());
        assertEquals(message, body.get("error").asString());
    }

    private static void assertJson(HttpResponse<String> response) {
        assertTrue(response.headers().firstValue("Content-Type").orElse("").startsWith("application/json"),
                "response must have a JSON body");
    }
}

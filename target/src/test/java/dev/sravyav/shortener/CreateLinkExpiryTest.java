package dev.sravyav.shortener;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;

// Keep this class below 60 POSTs in total: they share one rate limit window.
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@DirtiesContext
class CreateLinkExpiryTest extends LinkExpiryTestSupport {

    @ParameterizedTest
    @ValueSource(ints = {1, 2, 7, 364, 365})
    void acceptsWholeDaysFrom1To365(int days) throws Exception {
        String url = uniqueUrl();
        Instant before = Instant.now().truncatedTo(ChronoUnit.SECONDS);
        var response = postWithExpiry(url, Integer.toString(days));
        Instant after = Instant.now();

        assertEquals(201, response.statusCode(), response.body());
        var body = JSON.readTree(response.body());
        assertEquals(3, body.size(), response.body());
        String code = body.get("code").asString();
        assertTrue(code.matches(CODE_PATTERN), code);
        assertTrue(body.get("shortUrl").asString().endsWith("/r/" + code), response.body());

        assertTrue(body.get("expiresAt").isString(), response.body());
        String expiresAt = body.get("expiresAt").asString();
        assertTrue(expiresAt.endsWith("Z"), expiresAt);
        Instant expiry = Instant.parse(expiresAt);
        Duration lifetime = Duration.ofDays(days);
        assertFalse(expiry.isBefore(before.plus(lifetime)), expiresAt + " is too early");
        assertFalse(expiry.isAfter(after.plus(lifetime)), expiresAt + " is too late");

        // The expiry is kept in the table, in epoch seconds, and not only in memory.
        assertEquals(Long.toString(expiry.getEpochSecond()), storedItem(code).get("expiresAt").n());

        assertRedirect(get("/r/" + code), url);
        var analytics = analytics(code);
        assertEquals(1, analytics.get("clicks").asLong());
        assertEquals(expiresAt, analytics.get("expiresAt").asString());
    }

    @Test
    void omittedExpiryIsAbsentFromResponsesAndStorage() throws Exception {
        String url = uniqueUrl();
        var response = postUrl(url);

        assertEquals(201, response.statusCode(), response.body());
        var body = JSON.readTree(response.body());
        assertEquals(2, body.size(), response.body());
        assertTrue(body.has("code"), response.body());
        assertTrue(body.has("shortUrl"), response.body());
        assertFalse(body.has("expiresAt"), response.body());

        String code = body.get("code").asString();
        assertFalse(storedItem(code).containsKey("expiresAt"));
        assertRedirect(get("/r/" + code), url);
        var analytics = analytics(code);
        assertEquals(2, analytics.size(), analytics.toString());
        assertEquals(1, analytics.get("clicks").asLong());
        assertFalse(analytics.has("expiresAt"), analytics.toString());
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "0",
        "-1",
        "-7",
        "366",
        "2147483648",
        "4294967297",
        "9223372036854775808",
        "18446744073709551617",
        "0.5",
        "1.5",
        "365.5",
        "7.0",
        "7e0",
        "\"7\"",
        "\"\"",
        "\"abc\"",
        "true",
        "false",
        "[]",
        "[7]",
        "{}",
        "null"
    })
    void rejectsAnyOtherValueAndCreatesNoLink(String literal) throws Exception {
        String url = uniqueUrl();
        assertError(400, postWithExpiry(url, literal));
        assertEquals(0, storedLinksWithUrl(url));
    }

    @Test
    void rejectsAnIntegerWithThousandsOfDigits() throws Exception {
        String url = uniqueUrl();
        assertError(400, postWithExpiry(url, "1".repeat(2000)));
        assertEquals(0, storedLinksWithUrl(url));
    }

    @Test
    void stillValidatesTheUrlWhenAnExpiryIsGiven() throws Exception {
        assertError(400, postWithExpiry("ftp://example.com/a", "7"));
        assertError(400, postWithExpiry("ftp://example.com/a", "0"));
        assertError(400, postBody("{\"expiresInDays\":7}"));
    }
}

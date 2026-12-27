package dev.sravyav.shortener;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.http.HttpResponse;
import java.time.Instant;
import java.util.Locale;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;
import tools.jackson.databind.JsonNode;

// Keep this class below 60 POSTs in total: they share one rate limit window.
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@DirtiesContext
class GetLinkTest extends AliasTestSupport {
    private static final String EXPIRY_FORMAT = "^[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}Z$";

    @Test
    void aGeneratedCodeWithoutExpiryReturnsItsDetails() throws Exception {
        String url = uniqueUrl();
        String code = createCode(url);

        var response = get("/api/links/" + code);

        assertEquals(200, response.statusCode(), response.body());
        assertJsonBody(response);
        JsonNode body = JSON.readTree(response.body());
        assertEquals(3, body.size(), response.body());
        assertEquals(code, body.get("code").asString());
        assertEquals(url, body.get("url").asString());
        assertEquals(0, body.get("clicks").asLong());
        assertFalse(body.has("expiresAt"), response.body());
    }

    @Test
    void aGeneratedCodeWithExpiryReturnsItsExpiry() throws Exception {
        String url = uniqueUrl();
        var created = postWithExpiry(url, "7");
        assertEquals(201, created.statusCode(), created.body());
        String code = JSON.readTree(created.body()).get("code").asString();

        var response = get("/api/links/" + code);

        assertEquals(200, response.statusCode(), response.body());
        JsonNode body = JSON.readTree(response.body());
        assertEquals(4, body.size(), response.body());
        assertEquals(code, body.get("code").asString());
        assertEquals(url, body.get("url").asString());
        assertEquals(0, body.get("clicks").asLong());
        String expiresAt = body.get("expiresAt").asString();
        assertTrue(expiresAt.matches(EXPIRY_FORMAT), expiresAt);
        assertEquals(expiresAt, analytics(code).get("expiresAt").asString());
        assertEquals(Long.toString(Instant.parse(expiresAt).getEpochSecond()),
                storedItem(code).get("expiresAt").n());
    }

    @Test
    void aLinkWithAFutureExpiryShowsTheExpiryAsStored() throws Exception {
        String url = uniqueUrl();
        long expiry = Instant.now().getEpochSecond() + 3600;
        String code = storeLink(url, 3, expiry);

        var response = get("/api/links/" + code);

        assertEquals(200, response.statusCode(), response.body());
        JsonNode body = JSON.readTree(response.body());
        assertEquals(4, body.size(), response.body());
        assertEquals(code, body.get("code").asString());
        assertEquals(url, body.get("url").asString());
        assertEquals(3, body.get("clicks").asLong());
        assertEquals(Instant.ofEpochSecond(expiry).toString(), body.get("expiresAt").asString());
    }

    @Test
    void aLinkWithoutAnExpiryAttributeHasNoExpiresAt() throws Exception {
        String url = uniqueUrl();
        String code = storeLink(url, 5, null);

        var response = get("/api/links/" + code);

        assertEquals(200, response.statusCode(), response.body());
        JsonNode body = JSON.readTree(response.body());
        assertEquals(3, body.size(), response.body());
        assertEquals(5, body.get("clicks").asLong());
        assertFalse(body.has("expiresAt"), response.body());
    }

    @ParameterizedTest
    @ValueSource(ints = {4, 7, 20})
    void anAliasReturnsItsDetails(int length) throws Exception {
        String url = uniqueUrl();
        String alias = freeAlias(length);
        createAlias(url, alias);

        var response = get("/api/links/" + alias);

        assertEquals(200, response.statusCode(), response.body());
        assertJsonBody(response);
        JsonNode body = JSON.readTree(response.body());
        assertEquals(3, body.size(), response.body());
        assertEquals(alias, body.get("code").asString());
        assertEquals(url, body.get("url").asString());
        assertEquals(0, body.get("clicks").asLong());
        assertFalse(body.has("expiresAt"), response.body());
    }

    @ParameterizedTest
    @ValueSource(ints = {4, 7, 20})
    void anAliasWithAFutureExpiryReturnsItsExpiry(int length) throws Exception {
        String url = uniqueUrl();
        String alias = freeAlias(length);
        long expiry = Instant.now().getEpochSecond() + 3600;
        storeAlias(alias, url, 2, expiry);

        var response = get("/api/links/" + alias);

        assertEquals(200, response.statusCode(), response.body());
        JsonNode body = JSON.readTree(response.body());
        assertEquals(4, body.size(), response.body());
        assertEquals(alias, body.get("code").asString());
        assertEquals(url, body.get("url").asString());
        assertEquals(2, body.get("clicks").asLong());
        assertEquals(Instant.ofEpochSecond(expiry).toString(), body.get("expiresAt").asString());
    }

    @Test
    void readingDetailsDoesNotCountAClick() throws Exception {
        String url = uniqueUrl();
        String code = createCode(url);
        assertRedirect(get("/r/" + code), url);
        var before = storedItem(code);
        assertEquals("1", before.get("clicks").n());

        for (int i = 1; i <= 3; i++) {
            var response = get("/api/links/" + code);
            assertEquals(200, response.statusCode(), response.body());
            assertEquals(1, JSON.readTree(response.body()).get("clicks").asLong(), "read " + i);
        }

        assertEquals(before, storedItem(code));
        assertEquals(1, clicks(code));
    }

    @ParameterizedTest
    @ValueSource(longs = {0, 60, 31_536_000})
    void anExpiredGeneratedCodeIsGone(long secondsAgo) throws Exception {
        String code = storeLink(uniqueUrl(), 3, Instant.now().getEpochSecond() - secondsAgo);

        assertGoneForDetails(get("/api/links/" + code));
    }

    @ParameterizedTest
    @ValueSource(longs = {0, 60, 31_536_000})
    void anExpiredAliasIsGone(long secondsAgo) throws Exception {
        String alias = freeAlias(12);
        storeAlias(alias, uniqueUrl(), 3, Instant.now().getEpochSecond() - secondsAgo);

        assertGoneForDetails(get("/api/links/" + alias));
    }

    @Test
    void expiredLinkDetailsDoNotCountAClick() throws Exception {
        String code = storeLink(uniqueUrl(), 3, Instant.now().getEpochSecond() - 60);
        var before = storedItem(code);

        assertGoneForDetails(get("/api/links/" + code));

        assertEquals(before, storedItem(code));
    }

    @Test
    void anUnknownGeneratedCodeIsNotFound() throws Exception {
        assertNotFound(get("/api/links/" + unknownCode()));
    }

    @ParameterizedTest
    @ValueSource(ints = {4, 7, 12, 20})
    void anUnknownAliasIsNotFound(int length) throws Exception {
        assertNotFound(get("/api/links/" + freeAlias(length)));
    }

    @ParameterizedTest
    @ValueSource(strings = {"abc", "abc_def", "abc.def", "abc%20def", "abcdefghijklmnopqrstu"})
    void aCodeOfTheWrongFormIsNotFound(String code) throws Exception {
        assertNotFound(get("/api/links/" + code));
    }

    @Test
    void aliasLookupIsCaseSensitive() throws Exception {
        // The first letter guarantees that the two aliases differ.
        String lower = "a" + freeAlias(16).substring(1).toLowerCase(Locale.ROOT);
        String upper = lower.toUpperCase(Locale.ROOT);
        String url = uniqueUrl();
        createAlias(url, lower);

        assertNotFound(get("/api/links/" + upper));

        var response = get("/api/links/" + lower);
        assertEquals(200, response.statusCode(), response.body());
        JsonNode body = JSON.readTree(response.body());
        assertEquals(lower, body.get("code").asString());
        assertEquals(url, body.get("url").asString());
    }

    private static void assertJsonBody(HttpResponse<String> response) {
        assertTrue(response.headers().firstValue("Content-Type").orElse("").startsWith("application/json"),
                "response must have a JSON body");
    }

    private static void assertGoneForDetails(HttpResponse<String> response) {
        assertErrorMessage(410, "link has expired", response);
        assertTrue(response.headers().firstValue("Cache-Control").orElse("").contains("no-store"),
                "410 must have Cache-Control: no-store");
    }
}

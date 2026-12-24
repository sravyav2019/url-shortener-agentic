package dev.sravyav.shortener;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.http.HttpResponse;
import java.time.Instant;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.UpdateItemRequest;

// Keep this class below 60 POSTs in total: they share one rate limit window.
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@DirtiesContext
class ExpiredLinkTest extends LinkExpiryTestSupport {

    // 0 covers the boundary: a link is expired from the instant expiresAt is reached.
    @ParameterizedTest
    @ValueSource(longs = {0, 1, 60, 31_536_000})
    void expiredLinkIsGoneAndDoesNotCountClicks(long secondsAgo) throws Exception {
        long expiry = Instant.now().getEpochSecond() - secondsAgo;
        String code = storeLink(uniqueUrl(), 3, expiry);

        assertGone(get("/r/" + code));
        assertGone(get("/r/" + code));

        assertEquals("3", storedItem(code).get("clicks").n());
        var analytics = analytics(code);
        assertEquals(3, analytics.size(), analytics.toString());
        assertEquals(code, analytics.get("code").asString());
        assertEquals(3, analytics.get("clicks").asLong());
        assertEquals(Instant.ofEpochSecond(expiry).toString(), analytics.get("expiresAt").asString());
    }

    @Test
    void linkCreatedThroughTheApiKeepsItsClicksAfterExpiring() throws Exception {
        String url = uniqueUrl();
        var response = postWithExpiry(url, "1");
        assertEquals(201, response.statusCode(), response.body());
        String code = JSON.readTree(response.body()).get("code").asString();
        assertRedirect(get("/r/" + code), url);

        // Move the stored expiry into the past instead of waiting a day.
        long expiry = Instant.now().getEpochSecond() - 60;
        dynamo.updateItem(UpdateItemRequest.builder()
                .tableName(TABLE)
                .key(Map.of("code", AttributeValue.builder().s(code).build()))
                .updateExpression("SET #e = :e")
                .expressionAttributeNames(Map.of("#e", "expiresAt"))
                .expressionAttributeValues(Map.of(":e", number(expiry)))
                .build());

        assertGone(get("/r/" + code));
        var analytics = analytics(code);
        assertEquals(1, analytics.get("clicks").asLong());
        assertEquals(Instant.ofEpochSecond(expiry).toString(), analytics.get("expiresAt").asString());
    }

    @Test
    void storedLinkThatHasNotExpiredRedirectsAndCountsClicks() throws Exception {
        String url = uniqueUrl();
        long expiry = Instant.now().getEpochSecond() + 3600;
        String code = storeLink(url, 0, expiry);

        assertRedirect(get("/r/" + code), url);

        var analytics = analytics(code);
        assertEquals(1, analytics.get("clicks").asLong());
        assertEquals(Instant.ofEpochSecond(expiry).toString(), analytics.get("expiresAt").asString());
    }

    @Test
    void linkStoredWithoutAnExpiryAttributeKeepsWorking() throws Exception {
        String url = uniqueUrl();
        String code = storeLink(url, 5, null);

        assertRedirect(get("/r/" + code), url);

        var analytics = analytics(code);
        assertEquals(2, analytics.size(), analytics.toString());
        assertEquals(code, analytics.get("code").asString());
        assertEquals(6, analytics.get("clicks").asLong());
        assertFalse(analytics.has("expiresAt"), analytics.toString());
        assertFalse(storedItem(code).containsKey("expiresAt"));
    }

    private static void assertGone(HttpResponse<String> response) {
        assertError(410, response);
        assertTrue(response.headers().firstValue("Content-Type").orElse("").startsWith("application/json"),
                "410 must have a JSON body");
        assertTrue(response.headers().firstValue("Cache-Control").orElse("").contains("no-store"),
                "410 must have Cache-Control: no-store");
        assertTrue(response.headers().firstValue("Location").isEmpty(), "410 must not have a Location header");
    }
}

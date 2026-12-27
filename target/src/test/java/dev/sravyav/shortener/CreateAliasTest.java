package dev.sravyav.shortener;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Locale;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;

// Keep this class below 60 POSTs in total: they share one rate limit window.
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@DirtiesContext
class CreateAliasTest extends AliasTestSupport {
    @Value("${app.base-url}")
    String baseUrl;

    @ParameterizedTest
    @ValueSource(ints = {4, 5, 7, 8, 19, 20})
    void usesTheAliasAsTheCode(int length) throws Exception {
        String url = uniqueUrl();
        String alias = freeAlias(length);

        var response = postAlias(url, alias);

        assertEquals(201, response.statusCode(), response.body());
        assertTrue(response.headers().firstValue("Content-Type").orElse("").startsWith("application/json"));
        var body = JSON.readTree(response.body());
        assertEquals(2, body.size(), response.body());
        assertEquals(alias, body.get("code").asString());
        String base = baseUrl;
        while (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        assertEquals(base + "/r/" + alias, body.get("shortUrl").asString());
        assertEquals(
                Map.of(
                        "code", AttributeValue.builder().s(alias).build(),
                        "url", AttributeValue.builder().s(url).build(),
                        "clicks", number(0)),
                storedItem(alias));
        assertEquals(1, storedLinksWithUrl(url));
        assertRedirect(get("/r/" + alias), url);
    }

    // These fixed aliases are used only here, and are removed because the table outlives the test run.
    @ParameterizedTest
    @ValueSource(strings = {"----", "--------------------", "-alias-form-", "ALIASFORM", "aliasform", "9081726354"})
    void acceptsAnyMixOfLettersDigitsAndHyphens(String alias) throws Exception {
        removeItem(alias);
        try {
            String url = uniqueUrl();
            createAlias(url, alias);
            assertRedirect(get("/r/" + alias), url);
        } finally {
            removeItem(alias);
        }
    }

    @Test
    void anAliasCanHaveAnExpiry() throws Exception {
        String url = uniqueUrl();
        String alias = freeAlias(12);
        Instant before = Instant.now().truncatedTo(ChronoUnit.SECONDS);
        var response = postAliasWithExpiry(url, alias, "7");
        Instant after = Instant.now();

        assertEquals(201, response.statusCode(), response.body());
        var body = JSON.readTree(response.body());
        assertEquals(3, body.size(), response.body());
        assertEquals(alias, body.get("code").asString());
        String expiresAt = body.get("expiresAt").asString();
        Instant expiry = Instant.parse(expiresAt);
        assertFalse(expiry.isBefore(before.plus(Duration.ofDays(7))), expiresAt + " is too early");
        assertFalse(expiry.isAfter(after.plus(Duration.ofDays(7))), expiresAt + " is too late");
        assertEquals(Long.toString(expiry.getEpochSecond()), storedItem(alias).get("expiresAt").n());
        assertEquals(expiresAt, analytics(alias).get("expiresAt").asString());
        assertRedirect(get("/r/" + alias), url);
    }

    @Test
    void aliasesAreCaseSensitive() throws Exception {
        // The first letter guarantees that the two aliases differ.
        String lower = "a" + freeAlias(16).substring(1).toLowerCase(Locale.ROOT);
        String upper = lower.toUpperCase(Locale.ROOT);
        String lowerUrl = uniqueUrl();
        String upperUrl = uniqueUrl();

        createAlias(lowerUrl, lower);
        assertError(404, get("/r/" + upper));
        createAlias(upperUrl, upper);

        assertRedirect(get("/r/" + lower), lowerUrl);
        assertRedirect(get("/r/" + upper), upperUrl);
    }

    @Test
    void aTakenAliasIsAConflictAndTheExistingLinkIsUnchanged() throws Exception {
        String url = uniqueUrl();
        String alias = freeAlias(12);
        var created = postAliasWithExpiry(url, alias, "7");
        assertEquals(201, created.statusCode(), created.body());
        assertRedirect(get("/r/" + alias), url);
        Map<String, AttributeValue> before = storedItem(alias);
        assertEquals("1", before.get("clicks").n());

        String otherUrl = uniqueUrl();
        assertErrorMessage(409, ALIAS_TAKEN, postAlias(otherUrl, alias));
        assertErrorMessage(409, ALIAS_TAKEN, postAliasWithExpiry(otherUrl, alias, "30"));

        assertEquals(before, storedItem(alias));
        assertEquals(0, storedLinksWithUrl(otherUrl));
        assertRedirect(get("/r/" + alias), url);
    }

    @Test
    void theSameAliasAndUrlAgainIsAConflict() throws Exception {
        String url = uniqueUrl();
        String alias = freeAlias(12);
        createAlias(url, alias);

        assertErrorMessage(409, ALIAS_TAKEN, postAlias(url, alias));

        assertEquals(1, storedLinksWithUrl(url));
    }

    @Test
    void aGeneratedCodeCannotBeTakenAsAnAlias() throws Exception {
        String url = uniqueUrl();
        String code = createCode(url);
        assertTrue(code.matches(CODE_PATTERN), code);
        Map<String, AttributeValue> before = storedItem(code);
        String otherUrl = uniqueUrl();

        assertErrorMessage(409, ALIAS_TAKEN, postAlias(otherUrl, code));

        assertEquals(before, storedItem(code));
        assertEquals(0, storedLinksWithUrl(otherUrl));
    }

    @Test
    void anExpiredLinkKeepsItsAlias() throws Exception {
        String alias = freeAlias(12);
        storeAlias(alias, uniqueUrl(), 3, Instant.now().getEpochSecond() - 60);
        Map<String, AttributeValue> before = storedItem(alias);

        assertErrorMessage(409, ALIAS_TAKEN, postAlias(uniqueUrl(), alias));

        assertEquals(before, storedItem(alias));
        assertError(410, get("/r/" + alias));
    }

    @Test
    void anAliasIsAvailableAgainAfterItsLinkIsDeleted() throws Exception {
        String alias = unknownCode();
        createAlias(uniqueUrl(), alias);
        deleteSuccessfully(alias);
        String url = uniqueUrl();

        createAlias(url, alias);

        assertRedirect(get("/r/" + alias), url);
    }
}

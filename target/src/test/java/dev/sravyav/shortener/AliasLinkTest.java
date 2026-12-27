package dev.sravyav.shortener;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;

/** Checks that the other endpoints work for alias links. */
// Keep this class below 60 POSTs in total: they share one rate limit window.
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@DirtiesContext
class AliasLinkTest extends AliasTestSupport {

    @ParameterizedTest
    @ValueSource(ints = {4, 7, 20})
    void redirectsAndCountsClicks(int length) throws Exception {
        String url = uniqueUrl();
        String alias = freeAlias(length);
        createAlias(url, alias);

        assertEquals(0, clicks(alias));
        assertRedirect(get("/r/" + alias), url);
        assertRedirect(get("/r/" + alias), url);

        assertEquals(2, clicks(alias));
        var analytics = analytics(alias);
        assertEquals(2, analytics.size(), analytics.toString());
        assertFalse(analytics.has("expiresAt"), analytics.toString());
    }

    @ParameterizedTest
    @ValueSource(ints = {4, 7, 20})
    void anUnknownAliasIsNotFoundAndNothingIsCreated(int length) throws Exception {
        String alias = freeAlias(length);

        assertNotFound(get("/r/" + alias));
        assertNotFound(get("/api/links/" + alias + "/analytics"));
        assertNotFound(patchDays(alias, "7"));

        assertTrue(storedItem(alias).isEmpty());
    }

    @Test
    void anExpiredAliasLinkIsGoneUntilItsExpiryIsReplaced() throws Exception {
        String url = uniqueUrl();
        String alias = freeAlias(12);
        long expiry = Instant.now().getEpochSecond() - 60;
        storeAlias(alias, url, 3, expiry);

        var gone = get("/r/" + alias);
        assertErrorMessage(410, "link has expired", gone);
        assertTrue(gone.headers().firstValue("Cache-Control").orElse("").contains("no-store"));
        var analytics = analytics(alias);
        assertEquals(3, analytics.get("clicks").asLong());
        assertEquals(Instant.ofEpochSecond(expiry).toString(), analytics.get("expiresAt").asString());

        patchSuccessfully(alias, 1);

        assertRedirect(get("/r/" + alias), url);
        assertEquals(4, clicks(alias));
    }

    @ParameterizedTest
    @ValueSource(ints = {4, 7, 20})
    void patchSetsAndReplacesOnlyTheExpiry(int length) throws Exception {
        String url = uniqueUrl();
        String alias = freeAlias(length);
        createAlias(url, alias);
        assertRedirect(get("/r/" + alias), url);
        Map<String, AttributeValue> expected = new HashMap<>(storedItem(alias));

        for (int days : new int[] {30, 3}) {
            String expiresAt = patchSuccessfully(alias, days);
            expected.put("expiresAt", number(Instant.parse(expiresAt).getEpochSecond()));
            assertEquals(expected, storedItem(alias));
            assertEquals(expiresAt, analytics(alias).get("expiresAt").asString());
        }
    }

    @Test
    void patchValidatesTheBodyBeforeTheAlias() throws Exception {
        String unknown = freeAlias(12);
        assertErrorMessage(400, INVALID_DAYS, patchDays(unknown, "0"));
        assertErrorMessage(400, INVALID_BODY, patchBody(unknown, "{"));
        assertTrue(storedItem(unknown).isEmpty());

        String alias = freeAlias(12);
        createAlias(uniqueUrl(), alias);
        Map<String, AttributeValue> before = storedItem(alias);
        assertErrorMessage(400, INVALID_DAYS, patchDays(alias, "0"));
        assertEquals(before, storedItem(alias));
    }

    @Test
    void patchIgnoresAnAliasField() throws Exception {
        String alias = freeAlias(12);
        String other = freeAlias(13);
        createAlias(uniqueUrl(), alias);

        var response = patchBody(alias, "{\"expiresInDays\":7,\"alias\":\"" + other + "\"}");

        assertEquals(200, response.statusCode(), response.body());
        assertEquals(alias, JSON.readTree(response.body()).get("code").asString());
        assertTrue(storedItem(other).isEmpty());
        assertFalse(storedItem(alias).isEmpty());
    }

    @Test
    void anAliasOfSevenLettersOrDigitsCanBeDeleted() throws Exception {
        String alias = unknownCode();
        createAlias(uniqueUrl(), alias);

        deleteSuccessfully(alias);

        assertLinkIsGone(alias);
    }

    // The seven character alias contains a hyphen, so it does not have the form of a generated code either.
    @ParameterizedTest
    @ValueSource(ints = {4, 7, 8, 20})
    void anAliasOfAnyOtherFormCannotBeDeleted(int length) throws Exception {
        String url = uniqueUrl();
        String alias = freeAlias(length);
        createAlias(url, alias);
        Map<String, AttributeValue> before = storedItem(alias);

        assertNotFound(delete(alias));

        assertEquals(before, storedItem(alias));
        assertRedirect(get("/r/" + alias), url);
    }
}

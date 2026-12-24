package dev.sravyav.shortener;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;

// Keep this class below 60 POSTs in total: they share one rate limit window.
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@DirtiesContext
class UpdateExpiryTest extends UpdateExpiryTestSupport {

    @ParameterizedTest
    @ValueSource(ints = {1, 2, 7, 364, 365})
    void addsAnExpiryToALinkStoredWithoutOne(int days) throws Exception {
        String url = uniqueUrl();
        String code = storeLink(url, 5, null);
        Map<String, AttributeValue> before = storedItem(code);

        String expiresAt = patchSuccessfully(code, days);

        assertOnlyExpiryChanged(before, code, expiresAt);
        var analytics = analytics(code);
        assertEquals(expiresAt, analytics.get("expiresAt").asString());
        assertEquals(5, analytics.get("clicks").asLong());
        assertRedirect(get("/r/" + code), url);
        assertEquals(6, clicks(code));
    }

    @Test
    void addsAnExpiryToALinkCreatedThroughTheApi() throws Exception {
        String url = uniqueUrl();
        String code = createCode(url);
        assertRedirect(get("/r/" + code), url);
        assertFalse(analytics(code).has("expiresAt"));

        String expiresAt = patchSuccessfully(code, 30);

        var analytics = analytics(code);
        assertEquals(expiresAt, analytics.get("expiresAt").asString());
        assertEquals(1, analytics.get("clicks").asLong());
    }

    @Test
    void replacesTheExpiryGivenAtCreation() throws Exception {
        String url = uniqueUrl();
        var created = postWithExpiry(url, "10");
        assertEquals(201, created.statusCode(), created.body());
        String code = JSON.readTree(created.body()).get("code").asString();

        String expiresAt = patchSuccessfully(code, 3);

        assertEquals(expiresAt, analytics(code).get("expiresAt").asString());
        assertRedirect(get("/r/" + code), url);
    }

    // The old expiry is in 100 days, so 1 day is earlier and 365 days is later.
    @ParameterizedTest
    @ValueSource(ints = {1, 365})
    void replacesAnExistingExpiryWithAnEarlierOrLaterOne(int days) throws Exception {
        long oldExpiry = Instant.now().getEpochSecond() + 100L * 86_400;
        String code = storeLink(uniqueUrl(), 2, oldExpiry);
        Map<String, AttributeValue> before = storedItem(code);

        String expiresAt = patchSuccessfully(code, days);

        assertOnlyExpiryChanged(before, code, expiresAt);
        assertEquals(expiresAt, analytics(code).get("expiresAt").asString());
    }

    @Test
    void repeatedRequestsDoNotAddUp() throws Exception {
        String code = storeLink(uniqueUrl(), 0, null);
        patchSuccessfully(code, 7);
        // The helper checks that this too is counted from the time of the request.
        String expiresAt = patchSuccessfully(code, 7);
        assertEquals(expiresAt, analytics(code).get("expiresAt").asString());
    }

    @ParameterizedTest
    @ValueSource(longs = {0, 60, 31_536_000})
    void makesAnExpiredLinkWorkAgain(long secondsAgo) throws Exception {
        String url = uniqueUrl();
        String code = storeLink(url, 3, Instant.now().getEpochSecond() - secondsAgo);
        assertError(410, get("/r/" + code));
        Map<String, AttributeValue> before = storedItem(code);

        String expiresAt = patchSuccessfully(code, 1);

        assertOnlyExpiryChanged(before, code, expiresAt);
        assertRedirect(get("/r/" + code), url);
        assertRedirect(get("/r/" + code), url);
        assertEquals(5, clicks(code));
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "null",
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
        "{}"
    })
    void rejectsAnyOtherValueAndChangesNothing(String literal) throws Exception {
        assertRejected("{\"expiresInDays\":" + literal + "}", INVALID_DAYS);
    }

    @ParameterizedTest
    @ValueSource(strings = {"{}", "{\"days\":7}", "{\"url\":\"https://example.com/other\"}"})
    void rejectsAMissingValueAndChangesNothing(String body) throws Exception {
        assertRejected(body, INVALID_DAYS);
    }

    @Test
    void rejectsAnIntegerWithThousandsOfDigits() throws Exception {
        assertRejected("{\"expiresInDays\":" + "1".repeat(2000) + "}", INVALID_BODY);
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "",
        "{",
        "not json",
        "{\"expiresInDays\":}",
        "{\"expiresInDays\":7",
        "null",
        "7",
        "\"7\"",
        "true",
        "[]",
        "[7]",
        "[{\"expiresInDays\":7}]"
    })
    void rejectsABodyThatIsNotAJsonObjectAndChangesNothing(String body) throws Exception {
        assertRejected(body, INVALID_BODY);
    }

    @Test
    void rejectsARequestWithNoBodyAndNoContentType() throws Exception {
        String code = storeLink(uniqueUrl(), 4, null);
        Map<String, AttributeValue> before = storedItem(code);
        var request = HttpRequest.newBuilder(linkUri(code))
                .method("PATCH", HttpRequest.BodyPublishers.noBody())
                .build();

        var response = HTTP.send(request, HttpResponse.BodyHandlers.ofString());

        assertErrorMessage(400, INVALID_BODY, response);
        assertEquals(before, storedItem(code));
    }

    @Test
    void anInvalidRequestDoesNotReviveAnExpiredLink() throws Exception {
        String code = storeLink(uniqueUrl(), 3, Instant.now().getEpochSecond() - 60);
        assertErrorMessage(400, INVALID_DAYS, patchDays(code, "0"));
        assertError(410, get("/r/" + code));
    }

    @Test
    void unknownCodeIsNotFoundAndCreatesNothing() throws Exception {
        String code = unknownCode();

        assertErrorMessage(404, "link not found", patchDays(code, "7"));

        assertTrue(storedItem(code).isEmpty());
        assertError(404, get("/r/" + code));
        assertError(404, get("/api/links/" + code + "/analytics"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"abc", "abcdefgh", "abc-def"})
    void codeOfTheWrongFormIsNotFoundAndCreatesNothing(String code) throws Exception {
        assertErrorMessage(404, "link not found", patchDays(code, "7"));
        assertTrue(storedItem(code).isEmpty());
    }

    @Test
    void theBodyIsValidatedBeforeTheCode() throws Exception {
        String code = unknownCode();
        assertErrorMessage(400, INVALID_DAYS, patchDays(code, "0"));
        assertErrorMessage(400, INVALID_BODY, patchBody(code, "{"));
        assertTrue(storedItem(code).isEmpty());
    }

    @Test
    void extraFieldsNeverChangeTheLink() throws Exception {
        String url = uniqueUrl();
        String code = storeLink(url, 9, null);
        Map<String, AttributeValue> before = storedItem(code);

        var response = patchBody(code,
                "{\"expiresInDays\":7,\"url\":\"https://example.com/other\",\"clicks\":0,\"code\":\"AAAAAAA\"}");

        assertEquals(200, response.statusCode(), response.body());
        var body = JSON.readTree(response.body());
        assertEquals(code, body.get("code").asString());
        assertOnlyExpiryChanged(before, code, body.get("expiresAt").asString());
        assertRedirect(get("/r/" + code), url);
    }

    @Test
    void concurrentRedirectsAndUpdatesLoseNoClicks() throws Exception {
        String url = uniqueUrl();
        String code = storeLink(url, 5, Instant.now().getEpochSecond() + 3600);
        int rounds = 30;
        List<Callable<HttpResponse<String>>> tasks = new ArrayList<>();
        for (int i = 0; i < rounds; i++) {
            String days = Integer.toString(i + 1);
            tasks.add(() -> get("/r/" + code));
            tasks.add(() -> patchDays(code, days));
            tasks.add(() -> get("/r/" + code));
        }

        Set<String> expiries = new HashSet<>();
        try (var executor = Executors.newFixedThreadPool(10)) {
            List<Future<HttpResponse<String>>> results = executor.invokeAll(tasks);
            for (int i = 0; i < results.size(); i++) {
                HttpResponse<String> response = results.get(i).get();
                if (i % 3 == 1) {
                    assertEquals(200, response.statusCode(), response.body());
                    expiries.add(JSON.readTree(response.body()).get("expiresAt").asString());
                } else {
                    assertRedirect(response, url);
                }
            }
        }

        assertEquals(url, storedItem(code).get("url").s());
        var analytics = analytics(code);
        assertEquals(5 + 2 * rounds, analytics.get("clicks").asLong());
        assertTrue(expiries.contains(analytics.get("expiresAt").asString()), analytics.toString());
    }

    @Test
    void theMalformedBodyMessageOfPostIsUnchanged() throws Exception {
        assertErrorMessage(400, "request body must be valid JSON with a url string", postBody("{"));
    }

    /** Checks a link with an expiry and one without, because either could be changed by mistake. */
    private void assertRejected(String body, String message) throws Exception {
        String withExpiry = storeLink(uniqueUrl(), 4, Instant.now().getEpochSecond() + 3600);
        String withoutExpiry = storeLink(uniqueUrl(), 4, null);
        for (String code : List.of(withExpiry, withoutExpiry)) {
            Map<String, AttributeValue> before = storedItem(code);
            assertErrorMessage(400, message, patchBody(code, body));
            assertEquals(before, storedItem(code));
        }
    }

    private void assertOnlyExpiryChanged(Map<String, AttributeValue> before, String code, String expiresAt) {
        Map<String, AttributeValue> expected = new HashMap<>(before);
        expected.put("expiresAt", number(Instant.parse(expiresAt).getEpochSecond()));
        assertEquals(expected, storedItem(code));
    }
}

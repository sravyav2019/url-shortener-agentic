package dev.sravyav.shortener;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.http.HttpResponse;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.PutItemRequest;

// Keep this class below 60 POSTs in total: they share one rate limit window.
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@DirtiesContext
class DeleteLinkTest extends DeleteLinkTestSupport {

    @Test
    void deletesALinkCreatedThroughTheApi() throws Exception {
        String url = uniqueUrl();
        String code = createCode(url);
        assertRedirect(get("/r/" + code), url);
        assertEquals(1, clicks(code));

        deleteSuccessfully(code);

        assertLinkIsGone(code);
        assertEquals(0, storedLinksWithUrl(url));
    }

    @Test
    void deletesALinkCreatedWithAnExpiry() throws Exception {
        var created = postWithExpiry(uniqueUrl(), "7");
        assertEquals(201, created.statusCode(), created.body());
        String code = JSON.readTree(created.body()).get("code").asString();

        deleteSuccessfully(code);

        assertLinkIsGone(code);
    }

    @Test
    void deletesALinkStoredWithoutAnExpiryAttribute() throws Exception {
        String code = storeLink(uniqueUrl(), 5, null);
        assertFalse(storedItem(code).containsKey("expiresAt"));

        deleteSuccessfully(code);

        assertLinkIsGone(code);
    }

    @Test
    void deletesALinkWithAFutureExpiry() throws Exception {
        String code = storeLink(uniqueUrl(), 5, Instant.now().getEpochSecond() + 3600);

        deleteSuccessfully(code);

        assertLinkIsGone(code);
    }

    @ParameterizedTest
    @ValueSource(longs = {0, 60, 31_536_000})
    void deletesAnExpiredLinkWhichIsThenNotFoundInsteadOfGone(long secondsAgo) throws Exception {
        String code = storeLink(uniqueUrl(), 3, Instant.now().getEpochSecond() - secondsAgo);
        assertError(410, get("/r/" + code));

        deleteSuccessfully(code);

        assertLinkIsGone(code);
    }

    @Test
    void unknownCodeIsNotFoundAndCreatesNothing() throws Exception {
        String code = unknownCode();

        assertNotFound(delete(code));

        assertTrue(storedItem(code).isEmpty());
    }

    @ParameterizedTest
    @ValueSource(strings = {"abc", "abcdefgh", "abc-def", "abc_def", "abc.def", "abc%20def"})
    void codeOfTheWrongFormIsNotFound(String code) throws Exception {
        assertNotFound(delete(code));
    }

    @Test
    void everyRepeatedDeleteIsNotFound() throws Exception {
        String code = storeLink(uniqueUrl(), 0, null);

        deleteSuccessfully(code);

        assertNotFound(delete(code));
        assertNotFound(delete(code));
    }

    @ParameterizedTest
    @ValueSource(strings = {"{", "not json", "null", "[]", "{}", "{\"expiresInDays\":0}", "{\"code\":\"AAAAAAA\"}"})
    void anyBodyIsIgnored(String body) throws Exception {
        String code = storeLink(uniqueUrl(), 0, null);

        assertDeleted(deleteWithBody(code, body));

        assertTrue(storedItem(code).isEmpty());
        assertNotFound(deleteWithBody(code, body));
    }

    @Test
    void otherLinksAreUnchangedIncludingThoseToTheSameUrl() throws Exception {
        String url = uniqueUrl();
        long now = Instant.now().getEpochSecond();
        String deleted = storeLink(url, 1, null);
        String sameUrl = storeLink(url, 2, null);
        String sameUrlWithExpiry = storeLink(url, 3, now + 3600);
        String sameUrlExpired = storeLink(url, 4, now - 60);
        String otherUrl = storeLink(uniqueUrl(), 5, null);
        List<String> others = List.of(sameUrl, sameUrlWithExpiry, sameUrlExpired, otherUrl);
        Map<String, Map<String, AttributeValue>> before = new HashMap<>();
        for (String code : others) {
            before.put(code, storedItem(code));
        }

        deleteSuccessfully(deleted);

        assertTrue(storedItem(deleted).isEmpty());
        for (String code : others) {
            assertEquals(before.get(code), storedItem(code));
        }
        assertRedirect(get("/r/" + sameUrl), url);
        assertEquals(3, clicks(sameUrl));
        assertError(410, get("/r/" + sameUrlExpired));
    }

    @Test
    void codesAreCaseSensitive() throws Exception {
        // The first letter guarantees that the two codes differ.
        String lower = "a" + unknownCode().substring(1);
        String upper = lower.toUpperCase(Locale.ROOT);
        String url = uniqueUrl();
        storeLinkWithCode(lower, url);
        Map<String, AttributeValue> before = storedItem(lower);

        assertNotFound(delete(upper));
        assertEquals(before, storedItem(lower));

        storeLinkWithCode(upper, uniqueUrl());
        deleteSuccessfully(upper);

        assertTrue(storedItem(upper).isEmpty());
        assertEquals(before, storedItem(lower));
        assertRedirect(get("/r/" + lower), url);
    }

    @Test
    void exactlyOneOfSeveralConcurrentDeletesSucceeds() throws Exception {
        for (int round = 0; round < 5; round++) {
            String code = storeLink(uniqueUrl(), 0, null);
            List<Callable<HttpResponse<String>>> tasks = new ArrayList<>();
            for (int i = 0; i < 10; i++) {
                tasks.add(() -> delete(code));
            }

            int deleted = 0;
            for (HttpResponse<String> response : runTogether(tasks)) {
                if (response.statusCode() == 204) {
                    assertDeleted(response);
                    deleted++;
                } else {
                    assertNotFound(response);
                }
            }

            assertEquals(1, deleted, "round " + round);
            assertTrue(storedItem(code).isEmpty());
        }
    }

    @Test
    void concurrentClicksAndExpiryChangesNeverRecreateTheLink() throws Exception {
        for (int round = 0; round < 10; round++) {
            String url = uniqueUrl();
            String code = storeLink(url, 0, Instant.now().getEpochSecond() + 3600);
            List<Callable<HttpResponse<String>>> tasks = new ArrayList<>();
            tasks.add(() -> delete(code));
            for (int i = 0; i < 5; i++) {
                tasks.add(() -> get("/r/" + code));
                tasks.add(() -> patchDays(code, "7"));
            }

            List<HttpResponse<String>> responses = runTogether(tasks);

            assertDeleted(responses.get(0));
            for (int i = 1; i < responses.size(); i++) {
                HttpResponse<String> response = responses.get(i);
                if (response.statusCode() == 404) {
                    assertNotFound(response);
                } else if (i % 2 == 1) {
                    assertRedirect(response, url);
                } else {
                    assertEquals(200, response.statusCode(), response.body());
                }
            }
            assertTrue(storedItem(code).isEmpty(), "round " + round);
        }
    }

    /** Starts all requests at the same moment and returns the responses in task order. */
    private static List<HttpResponse<String>> runTogether(List<Callable<HttpResponse<String>>> tasks)
            throws Exception {
        CyclicBarrier start = new CyclicBarrier(tasks.size());
        List<Callable<HttpResponse<String>>> waiting = new ArrayList<>();
        for (Callable<HttpResponse<String>> task : tasks) {
            waiting.add(() -> {
                start.await(30, TimeUnit.SECONDS);
                return task.call();
            });
        }
        List<HttpResponse<String>> responses = new ArrayList<>();
        try (var executor = Executors.newFixedThreadPool(tasks.size())) {
            for (var result : executor.invokeAll(waiting)) {
                responses.add(result.get());
            }
        }
        return responses;
    }

    private void storeLinkWithCode(String code, String url) {
        Map<String, AttributeValue> item = Map.of(
                "code", AttributeValue.builder().s(code).build(),
                "url", AttributeValue.builder().s(url).build(),
                "clicks", number(0));
        dynamo.putItem(PutItemRequest.builder().tableName(TABLE).item(item).build());
    }
}

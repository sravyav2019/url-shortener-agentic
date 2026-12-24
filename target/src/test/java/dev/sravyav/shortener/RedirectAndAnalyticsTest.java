package dev.sravyav.shortener;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@DirtiesContext
class RedirectAndAnalyticsTest extends ApiTestSupport {

    @Test
    void redirectsToTheUrlExactlyAsSubmitted() throws Exception {
        String url = uniqueUrl() + "/Path/a%20b?q=1&r=%2F#Frag";
        assertRedirect(get("/r/" + createCode(url)), url);
    }

    @Test
    void unknownCodeIsNotFound() throws Exception {
        String code = unknownCode();
        assertError(404, get("/r/" + code));
        assertError(404, get("/api/links/" + code + "/analytics"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"abc", "abcdefgh", "abc-def"})
    void codeOfTheWrongFormIsNotFound(String code) throws Exception {
        assertError(404, get("/r/" + code));
        assertError(404, get("/api/links/" + code + "/analytics"));
    }

    @Test
    void countsRedirectsPerLinkAndNotAnalyticsReads() throws Exception {
        String url = uniqueUrl();
        String code = createCode(url);
        String other = createCode(uniqueUrl());

        assertEquals(0, clicks(code));
        assertEquals(0, clicks(code));
        assertRedirect(get("/r/" + code), url);
        assertEquals(1, clicks(code));
        assertRedirect(get("/r/" + code), url);
        assertEquals(2, clicks(code));
        assertEquals(0, clicks(other));
    }

    @Test
    void concurrentRedirectsDoNotLoseCounts() throws Exception {
        String code = createCode(uniqueUrl());
        int total = 50;
        List<Callable<Integer>> tasks = new ArrayList<>();
        for (int i = 0; i < total; i++) {
            tasks.add(() -> get("/r/" + code).statusCode());
        }
        try (var executor = Executors.newFixedThreadPool(10)) {
            for (var result : executor.invokeAll(tasks)) {
                assertEquals(302, result.get());
            }
        }
        assertEquals(total, clicks(code));
    }
}

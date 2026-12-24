package dev.sravyav.shortener;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;

// This test uses up the limit of the local address, so it must stay the only one in this class.
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@DirtiesContext
class ExpiryRateLimitTest extends LinkExpiryTestSupport {

    @Test
    void requestsWithAnInvalidExpiryCountTowardsTheLimit() throws Exception {
        for (int i = 1; i <= 60; i++) {
            assertEquals(400, postWithExpiry(uniqueUrl(), "0").statusCode(), "request " + i);
        }
        assertError(429, postWithExpiry(uniqueUrl(), "7"));
    }
}

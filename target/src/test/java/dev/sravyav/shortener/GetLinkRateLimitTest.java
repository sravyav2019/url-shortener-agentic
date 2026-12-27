package dev.sravyav.shortener;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;

// This test uses up the limit of the local address, so it must stay the only one in this class.
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@DirtiesContext
class GetLinkRateLimitTest extends AliasTestSupport {

    @Test
    void readsAreNotLimitedAndDoNotUseUpTheCreateLimit() throws Exception {
        String code = storeLink(uniqueUrl(), 0, null);
        for (int i = 1; i <= 65; i++) {
            assertEquals(200, get("/api/links/" + code).statusCode(), "read " + i);
        }
        assertNotFound(get("/api/links/" + unknownCode()));

        // All 60 create requests are still available.
        for (int i = 1; i <= 59; i++) {
            assertEquals(400, postUrl("ftp://example.com/" + i).statusCode(), "create " + i);
        }
        createCode(uniqueUrl());
        assertError(429, postUrl(uniqueUrl()));

        // An exhausted create limit does not affect reads.
        assertEquals(200, get("/api/links/" + code).statusCode());
    }
}

package dev.sravyav.shortener;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;

// This test uses up the limit of the local address, so it must stay the only one in this class.
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@DirtiesContext
class DeleteLinkRateLimitTest extends DeleteLinkTestSupport {

    @Test
    void deletesAreNotLimitedAndDoNotUseUpTheCreateLimit() throws Exception {
        for (int i = 1; i <= 65; i++) {
            String stored = storeLink(uniqueUrl(), 0, null);
            assertEquals(204, delete(stored).statusCode(), "delete " + i);
        }
        assertNotFound(delete(unknownCode()));
        assertNotFound(delete("abc-def"));

        // All 60 create requests are still available.
        for (int i = 1; i <= 59; i++) {
            assertEquals(400, postUrl("ftp://example.com/" + i).statusCode(), "create " + i);
        }
        String code = createCode(uniqueUrl());
        assertError(429, postUrl(uniqueUrl()));

        // An exhausted create limit does not affect deletes.
        deleteSuccessfully(code);
        assertTrue(storedItem(code).isEmpty());
        assertNotFound(delete(code));
    }
}

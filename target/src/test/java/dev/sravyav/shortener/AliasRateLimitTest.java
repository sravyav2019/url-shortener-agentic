package dev.sravyav.shortener;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;

// This test uses up the limit of the local address, so it must stay the only one in this class.
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@DirtiesContext
class AliasRateLimitTest extends AliasTestSupport {

    @Test
    void createdInvalidAndTakenAliasesAllCountTowardsTheLimit() throws Exception {
        String alias = freeAlias(12);
        String unused = freeAlias(13);
        createAlias(uniqueUrl(), alias);
        for (int i = 2; i <= 30; i++) {
            assertEquals(400, postAlias(uniqueUrl(), "abc").statusCode(), "request " + i);
        }
        for (int i = 31; i <= 60; i++) {
            assertEquals(409, postAlias(uniqueUrl(), alias).statusCode(), "request " + i);
        }

        assertError(429, postAlias(uniqueUrl(), unused));

        assertTrue(storedItem(unused).isEmpty());
    }
}

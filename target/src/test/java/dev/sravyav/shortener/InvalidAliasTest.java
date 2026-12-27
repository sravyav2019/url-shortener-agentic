package dev.sravyav.shortener;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;

// Keep this class below 60 POSTs in total: they share one rate limit window.
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@DirtiesContext
class InvalidAliasTest extends AliasTestSupport {

    // The non-ASCII values are an accented letter, Arabic digits, fullwidth letters and an en dash.
    @ParameterizedTest
    @ValueSource(strings = {
        "",
        " ",
        "    ",
        "a",
        "abc",
        "abcdefghijklmnopqrstu",
        "abc_def",
        "abc def",
        " abcd",
        "abcd ",
        "abc.def",
        "abc/def",
        "abc%20def",
        "abcd\n",
        "abcd\r\n",
        "\nabcd",
        "caf\u00e9s",
        "\u0661\u0662\u0663\u0664",
        "\uff41\uff42\uff43\uff44",
        "abc\u2013def"
    })
    void rejectsStringsThatBreakTheRuleAndCreatesNoLink(String alias) throws Exception {
        String url = uniqueUrl();
        assertErrorMessage(400, INVALID_ALIAS, postAlias(url, alias));
        assertEquals(0, storedLinksWithUrl(url));
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "null",
        "12345",
        "1234.5",
        "true",
        "false",
        "[]",
        "[\"abcd\"]",
        "{}",
        "{\"alias\":\"abcd\"}"
    })
    void rejectsOtherJsonTypesAndCreatesNoLink(String literal) throws Exception {
        String url = uniqueUrl();
        assertErrorMessage(400, INVALID_ALIAS, postAliasLiteral(url, literal));
        assertEquals(0, storedLinksWithUrl(url));
    }

    @Test
    void aNumberTooLongForTheParserIsAMalformedBody() throws Exception {
        String url = uniqueUrl();
        assertErrorMessage(400, "request body must be valid JSON with a url string",
                postAliasLiteral(url, "1".repeat(2000)));
        assertEquals(0, storedLinksWithUrl(url));
    }

    @Test
    void theUrlIsReportedFirstThenTheExpiryThenTheAlias() throws Exception {
        var invalidUrl = postAliasWithExpiry("ftp://example.com/a", "a_b", "0");
        assertError(400, invalidUrl);
        String message = JSON.readTree(invalidUrl.body()).get("error").asString();
        assertNotEquals(INVALID_DAYS, message);
        assertNotEquals(INVALID_ALIAS, message);

        assertErrorMessage(400, INVALID_DAYS, postAliasWithExpiry(uniqueUrl(), "a_b", "0"));
        assertErrorMessage(400, INVALID_ALIAS, postAliasWithExpiry(uniqueUrl(), "a_b", "7"));
    }

    @Test
    void anInvalidFieldIsReportedEvenIfTheAliasIsTaken() throws Exception {
        String alias = freeAlias(12);
        createAlias(uniqueUrl(), alias);
        Map<String, AttributeValue> before = storedItem(alias);

        assertError(400, postAlias("ftp://example.com/a", alias));
        assertErrorMessage(400, INVALID_DAYS, postAliasWithExpiry(uniqueUrl(), alias, "0"));

        assertEquals(before, storedItem(alias));
    }

    @Test
    void anotherInvalidFieldLeavesTheAliasUnclaimed() throws Exception {
        String alias = freeAlias(12);

        assertError(400, postAlias("ftp://example.com/a", alias));
        assertErrorMessage(400, INVALID_DAYS, postAliasWithExpiry(uniqueUrl(), alias, "366"));

        assertTrue(storedItem(alias).isEmpty());
    }
}

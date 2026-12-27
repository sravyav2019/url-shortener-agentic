package dev.sravyav.shortener;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.net.http.HttpResponse;
import java.security.SecureRandom;
import java.util.HashMap;
import java.util.Map;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.DeleteItemRequest;
import software.amazon.awssdk.services.dynamodb.model.PutItemRequest;

/** Helpers for links with a chosen alias. */
abstract class AliasTestSupport extends DeleteLinkTestSupport {
    static final String INVALID_ALIAS = "alias must be 4 to 20 letters, digits or hyphens";
    static final String ALIAS_TAKEN = "alias is already taken";
    private static final String LETTERS_AND_DIGITS =
            "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz";
    private static final SecureRandom RANDOM = new SecureRandom();

    /**
     * Returns an alias that is not in the table. Its second character is always a hyphen, so it never has the form
     * of a generated code and is never "abcdefgh" or "abc-def", which other tests expect to be absent.
     */
    String freeAlias(int length) {
        String alias;
        do {
            StringBuilder value = new StringBuilder();
            for (int i = 0; i < length; i++) {
                value.append(i == 1 ? '-' : LETTERS_AND_DIGITS.charAt(RANDOM.nextInt(LETTERS_AND_DIGITS.length())));
            }
            alias = value.toString();
        } while (!storedItem(alias).isEmpty());
        return alias;
    }

    HttpResponse<String> postAlias(String url, String alias) throws IOException, InterruptedException {
        return postAliasLiteral(url, JSON.writeValueAsString(alias));
    }

    /** Posts alias as a raw JSON literal, so that any JSON type can be sent. */
    HttpResponse<String> postAliasLiteral(String url, String aliasLiteral) throws IOException, InterruptedException {
        return postBody("{\"url\":" + JSON.writeValueAsString(url) + ",\"alias\":" + aliasLiteral + "}");
    }

    HttpResponse<String> postAliasWithExpiry(String url, String alias, String expiresInDaysLiteral)
            throws IOException, InterruptedException {
        return postBody("{\"url\":" + JSON.writeValueAsString(url)
                + ",\"alias\":" + JSON.writeValueAsString(alias)
                + ",\"expiresInDays\":" + expiresInDaysLiteral + "}");
    }

    void createAlias(String url, String alias) throws IOException, InterruptedException {
        var response = postAlias(url, alias);
        assertEquals(201, response.statusCode(), response.body());
        assertEquals(alias, JSON.readTree(response.body()).get("code").asString());
    }

    /** Stores a link directly, so that an expired alias link can be tested without waiting. */
    void storeAlias(String alias, String url, long clicks, long expiresAtEpochSecond) {
        Map<String, AttributeValue> item = new HashMap<>();
        item.put("code", AttributeValue.builder().s(alias).build());
        item.put("url", AttributeValue.builder().s(url).build());
        item.put("clicks", number(clicks));
        item.put("expiresAt", number(expiresAtEpochSecond));
        dynamo.putItem(PutItemRequest.builder().tableName(TABLE).item(item).build());
    }

    void removeItem(String code) {
        dynamo.deleteItem(DeleteItemRequest.builder()
                .tableName(TABLE)
                .key(Map.of("code", AttributeValue.builder().s(code).build()))
                .build());
    }
}

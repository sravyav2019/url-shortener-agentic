package dev.sravyav.shortener;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.net.http.HttpResponse;
import java.security.SecureRandom;
import java.util.HashMap;
import java.util.Map;
import org.springframework.beans.factory.annotation.Autowired;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.GetItemRequest;
import software.amazon.awssdk.services.dynamodb.model.PutItemRequest;
import software.amazon.awssdk.services.dynamodb.model.ScanRequest;
import tools.jackson.databind.JsonNode;

/** Helpers for expiry tests. Items are written directly to DynamoDB so that no test waits for time to pass. */
abstract class LinkExpiryTestSupport extends ApiTestSupport {
    static final String TABLE = "shortener-links";
    private static final String BASE62 = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz";
    private static final SecureRandom RANDOM = new SecureRandom();

    @Autowired
    DynamoDbClient dynamo;

    /** Posts expiresInDays as a raw JSON literal, so that any JSON type can be sent. */
    HttpResponse<String> postWithExpiry(String url, String expiresInDaysLiteral)
            throws IOException, InterruptedException {
        return postBody("{\"url\":" + JSON.writeValueAsString(url)
                + ",\"expiresInDays\":" + expiresInDaysLiteral + "}");
    }

    JsonNode analytics(String code) throws IOException, InterruptedException {
        var response = get("/api/links/" + code + "/analytics");
        assertEquals(200, response.statusCode(), response.body());
        return JSON.readTree(response.body());
    }

    /** Stores a link directly. A null expiry leaves the attribute out, as in links created before expiry existed. */
    String storeLink(String url, long clicks, Long expiresAtEpochSecond) {
        String code = randomCode();
        Map<String, AttributeValue> item = new HashMap<>();
        item.put("code", AttributeValue.builder().s(code).build());
        item.put("url", AttributeValue.builder().s(url).build());
        item.put("clicks", number(clicks));
        if (expiresAtEpochSecond != null) {
            item.put("expiresAt", number(expiresAtEpochSecond));
        }
        dynamo.putItem(PutItemRequest.builder().tableName(TABLE).item(item).build());
        return code;
    }

    Map<String, AttributeValue> storedItem(String code) {
        return dynamo.getItem(GetItemRequest.builder()
                .tableName(TABLE)
                .key(Map.of("code", AttributeValue.builder().s(code).build()))
                .consistentRead(true)
                .build()).item();
    }

    long storedLinksWithUrl(String url) {
        var request = ScanRequest.builder()
                .tableName(TABLE)
                .consistentRead(true)
                .filterExpression("#u = :u")
                .expressionAttributeNames(Map.of("#u", "url"))
                .expressionAttributeValues(Map.of(":u", AttributeValue.builder().s(url).build()))
                .build();
        return dynamo.scanPaginator(request).items().stream().count();
    }

    static AttributeValue number(long value) {
        return AttributeValue.builder().n(Long.toString(value)).build();
    }

    private static String randomCode() {
        StringBuilder code = new StringBuilder();
        for (int i = 0; i < 7; i++) {
            code.append(BASE62.charAt(RANDOM.nextInt(BASE62.length())));
        }
        return code.toString();
    }
}

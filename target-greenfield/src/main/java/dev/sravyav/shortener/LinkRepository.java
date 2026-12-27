package dev.sravyav.shortener;

import java.util.Map;
import java.util.Optional;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.ConditionalCheckFailedException;
import software.amazon.awssdk.services.dynamodb.model.GetItemRequest;
import software.amazon.awssdk.services.dynamodb.model.PutItemRequest;
import software.amazon.awssdk.services.dynamodb.model.ReturnValue;
import software.amazon.awssdk.services.dynamodb.model.UpdateItemRequest;

@Component
public class LinkRepository {
    public static final String TABLE = "links";
    private final DynamoDbClient dynamoDbClient;

    public LinkRepository(DynamoDbClient dynamoDbClient) {
        this.dynamoDbClient = dynamoDbClient;
    }

    /** Writes a new link with clicks 0. Returns false if the code already exists. */
    public boolean putNew(String code, String url) {
        Map<String, AttributeValue> item = Map.of(
                "code", AttributeValue.builder().s(code).build(),
                "url", AttributeValue.builder().s(url).build(),
                "clicks", AttributeValue.builder().n("0").build());
        try {
            dynamoDbClient.putItem(PutItemRequest.builder()
                    .tableName(TABLE)
                    .item(item)
                    .conditionExpression("attribute_not_exists(#c)")
                    .expressionAttributeNames(Map.of("#c", "code"))
                    .build());
            return true;
        } catch (ConditionalCheckFailedException e) {
            return false;
        }
    }

    /** Atomically adds one click. Returns the stored url, or empty if the code does not exist. Never creates an item. */
    public Optional<String> recordClick(String code) {
        try {
            var response = dynamoDbClient.updateItem(UpdateItemRequest.builder()
                    .tableName(TABLE)
                    .key(Map.of("code", AttributeValue.builder().s(code).build()))
                    .updateExpression("ADD #k :one")
                    .conditionExpression("attribute_exists(#c)")
                    .expressionAttributeNames(Map.of("#c", "code", "#k", "clicks"))
                    .expressionAttributeValues(Map.of(":one", AttributeValue.builder().n("1").build()))
                    .returnValues(ReturnValue.ALL_NEW)
                    .build());
            return Optional.ofNullable(response.attributes().get("url")).map(AttributeValue::s);
        } catch (ConditionalCheckFailedException e) {
            return Optional.empty();
        }
    }

    /** Reads the click count with a consistent read. Performs no writes. */
    public Optional<Long> findClicks(String code) {
        var response = dynamoDbClient.getItem(GetItemRequest.builder()
                .tableName(TABLE)
                .key(Map.of("code", AttributeValue.builder().s(code).build()))
                .consistentRead(true)
                .build());
        Map<String, AttributeValue> item = response.item();
        if (item == null || item.isEmpty()) return Optional.empty();
        AttributeValue clicks = item.get("clicks");
        return Optional.of(clicks == null ? 0L : Long.parseLong(clicks.n()));
    }
}

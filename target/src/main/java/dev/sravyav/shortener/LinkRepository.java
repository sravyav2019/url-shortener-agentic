package dev.sravyav.shortener;

import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.stereotype.Repository;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.core.waiters.WaiterOverrideConfiguration;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeDefinition;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.BillingMode;
import software.amazon.awssdk.services.dynamodb.model.ConditionalCheckFailedException;
import software.amazon.awssdk.services.dynamodb.model.CreateTableRequest;
import software.amazon.awssdk.services.dynamodb.model.DescribeTableRequest;
import software.amazon.awssdk.services.dynamodb.model.GetItemRequest;
import software.amazon.awssdk.services.dynamodb.model.GetItemResponse;
import software.amazon.awssdk.services.dynamodb.model.KeySchemaElement;
import software.amazon.awssdk.services.dynamodb.model.KeyType;
import software.amazon.awssdk.services.dynamodb.model.PutItemRequest;
import software.amazon.awssdk.services.dynamodb.model.ResourceInUseException;
import software.amazon.awssdk.services.dynamodb.model.ScalarAttributeType;
import software.amazon.awssdk.services.dynamodb.model.UpdateItemRequest;

/** Stores links and their click counts in a single DynamoDB table, which it creates at startup. */
@Repository
public class LinkRepository implements InitializingBean {
    static final String TABLE = "shortener-links";

    private static final Duration TABLE_WAIT = Duration.ofMinutes(2);
    private static final Duration COUNT_TIMEOUT = Duration.ofSeconds(2);

    private final DynamoDbClient client;

    public LinkRepository(DynamoDbClient client) {
        this.client = client;
    }

    public record Link(String code, String url, long clicks) {}

    /** Runs during bean initialisation, so the table is ready before the web server accepts requests. */
    @Override
    public void afterPropertiesSet() {
        try {
            createTableIfAbsent();
            client.waiter().waitUntilTableExists(
                    DescribeTableRequest.builder().tableName(TABLE).build(),
                    WaiterOverrideConfiguration.builder().waitTimeout(TABLE_WAIT).build());
        } catch (SdkException e) {
            throw new IllegalStateException(
                    "Could not create DynamoDB table '" + TABLE + "': " + e.getMessage(), e);
        }
    }

    private void createTableIfAbsent() {
        CreateTableRequest request = CreateTableRequest.builder()
                .tableName(TABLE)
                .billingMode(BillingMode.PAY_PER_REQUEST)
                .attributeDefinitions(AttributeDefinition.builder()
                        .attributeName("code")
                        .attributeType(ScalarAttributeType.S)
                        .build())
                .keySchema(KeySchemaElement.builder()
                        .attributeName("code")
                        .keyType(KeyType.HASH)
                        .build())
                .build();
        try {
            client.createTable(request);
        } catch (ResourceInUseException e) {
            // The table already exists, which is fine.
        }
    }

    /** Stores a new link. Returns false, leaving the existing link untouched, if the code is taken. */
    public boolean insert(String code, String url) {
        PutItemRequest request = PutItemRequest.builder()
                .tableName(TABLE)
                .item(Map.of(
                        "code", AttributeValue.builder().s(code).build(),
                        "url", AttributeValue.builder().s(url).build(),
                        "clicks", AttributeValue.builder().n("0").build()))
                .conditionExpression("attribute_not_exists(#code)")
                .expressionAttributeNames(Map.of("#code", "code"))
                .build();
        try {
            client.putItem(request);
            return true;
        } catch (ConditionalCheckFailedException e) {
            return false;
        }
    }

    public Optional<Link> find(String code) {
        GetItemResponse response = client.getItem(GetItemRequest.builder()
                .tableName(TABLE)
                .key(key(code))
                .consistentRead(true)
                .build());
        if (!response.hasItem() || response.item().isEmpty()) {
            return Optional.empty();
        }
        Map<String, AttributeValue> item = response.item();
        return Optional.of(new Link(code, item.get("url").s(), Long.parseLong(item.get("clicks").n())));
    }

    /** Atomically adds one click. The short timeout stops a slow count from holding up the redirect. */
    public void countClick(String code) {
        client.updateItem(UpdateItemRequest.builder()
                .tableName(TABLE)
                .key(key(code))
                .updateExpression("ADD #clicks :one")
                .conditionExpression("attribute_exists(#code)")
                .expressionAttributeNames(Map.of("#clicks", "clicks", "#code", "code"))
                .expressionAttributeValues(Map.of(":one", AttributeValue.builder().n("1").build()))
                .overrideConfiguration(config -> config.apiCallTimeout(COUNT_TIMEOUT))
                .build());
    }

    private static Map<String, AttributeValue> key(String code) {
        return Map.of("code", AttributeValue.builder().s(code).build());
    }
}

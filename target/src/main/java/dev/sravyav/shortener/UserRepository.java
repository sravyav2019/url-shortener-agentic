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
import software.amazon.awssdk.services.dynamodb.model.DeleteItemRequest;
import software.amazon.awssdk.services.dynamodb.model.DescribeTableRequest;
import software.amazon.awssdk.services.dynamodb.model.GetItemRequest;
import software.amazon.awssdk.services.dynamodb.model.GetItemResponse;
import software.amazon.awssdk.services.dynamodb.model.KeySchemaElement;
import software.amazon.awssdk.services.dynamodb.model.KeyType;
import software.amazon.awssdk.services.dynamodb.model.PutItemRequest;
import software.amazon.awssdk.services.dynamodb.model.ResourceInUseException;
import software.amazon.awssdk.services.dynamodb.model.ReturnValue;
import software.amazon.awssdk.services.dynamodb.model.ScalarAttributeType;
import software.amazon.awssdk.services.dynamodb.model.UpdateItemRequest;
import software.amazon.awssdk.services.dynamodb.model.UpdateItemResponse;

/** Stores users in a single DynamoDB table, which it creates at startup if absent. */
@Repository
public class UserRepository implements InitializingBean {
    static final String TABLE = "users";

    private static final Duration TABLE_WAIT = Duration.ofMinutes(2);

    private final DynamoDbClient client;

    public UserRepository(DynamoDbClient client) {
        this.client = client;
    }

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
                        .attributeName("userId")
                        .attributeType(ScalarAttributeType.S)
                        .build())
                .keySchema(KeySchemaElement.builder()
                        .attributeName("userId")
                        .keyType(KeyType.HASH)
                        .build())
                .build();
        try {
            client.createTable(request);
        } catch (ResourceInUseException e) {
            // The table already exists, which is fine. An existing table is left unchanged.
        }
    }

    /** Stores a new user. Returns false, leaving the existing item untouched, if the userId is taken. */
    public boolean insert(User user) {
        PutItemRequest request = PutItemRequest.builder()
                .tableName(TABLE)
                .item(Map.of(
                        "userId", s(user.userId()),
                        "name", s(user.name()),
                        "email", s(user.email()),
                        "createdAt", s(user.createdAt())))
                .conditionExpression("attribute_not_exists(#userId)")
                .expressionAttributeNames(Map.of("#userId", "userId"))
                .build();
        try {
            client.putItem(request);
            return true;
        } catch (ConditionalCheckFailedException e) {
            return false;
        }
    }

    /** Reads a user with a consistent GetItem. Returns empty if the user does not exist. */
    public Optional<User> find(String userId) {
        GetItemResponse response = client.getItem(GetItemRequest.builder()
                .tableName(TABLE)
                .key(key(userId))
                .consistentRead(true)
                .build());
        if (!response.hasItem() || response.item().isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(toUser(response.item()));
    }

    /**
     * Replaces name and email of an existing user. userId and createdAt are never changed. The condition
     * stops an item being created for an unknown userId. ALL_NEW returns the stored item, so the response
     * carries the stored createdAt. Returns empty if the user does not exist.
     */
    public Optional<User> update(String userId, String name, String email) {
        UpdateItemRequest request = UpdateItemRequest.builder()
                .tableName(TABLE)
                .key(key(userId))
                .updateExpression("SET #name = :name, #email = :email")
                .conditionExpression("attribute_exists(#userId)")
                .expressionAttributeNames(Map.of(
                        "#name", "name",
                        "#email", "email",
                        "#userId", "userId"))
                .expressionAttributeValues(Map.of(
                        ":name", s(name),
                        ":email", s(email)))
                .returnValues(ReturnValue.ALL_NEW)
                .build();
        try {
            UpdateItemResponse response = client.updateItem(request);
            return Optional.of(toUser(response.attributes()));
        } catch (ConditionalCheckFailedException e) {
            return Optional.empty();
        }
    }

    /** Permanently deletes a user. Returns false if the user does not exist. */
    public boolean delete(String userId) {
        DeleteItemRequest request = DeleteItemRequest.builder()
                .tableName(TABLE)
                .key(key(userId))
                // Without this condition, DeleteItem would also succeed for an unknown userId.
                .conditionExpression("attribute_exists(#userId)")
                .expressionAttributeNames(Map.of("#userId", "userId"))
                .build();
        try {
            client.deleteItem(request);
            return true;
        } catch (ConditionalCheckFailedException e) {
            return false;
        }
    }

    private static User toUser(Map<String, AttributeValue> item) {
        return new User(
                item.get("userId").s(),
                item.get("name").s(),
                item.get("email").s(),
                item.get("createdAt").s());
    }

    private static Map<String, AttributeValue> key(String userId) {
        return Map.of("userId", s(userId));
    }

    private static AttributeValue s(String value) {
        return AttributeValue.builder().s(value).build();
    }
}

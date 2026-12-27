package dev.sravyav.shortener;

import java.time.Duration;
import java.util.Optional;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.stereotype.Repository;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.core.waiters.WaiterOverrideConfiguration;
import software.amazon.awssdk.enhanced.dynamodb.DynamoDbEnhancedClient;
import software.amazon.awssdk.enhanced.dynamodb.DynamoDbTable;
import software.amazon.awssdk.enhanced.dynamodb.Expression;
import software.amazon.awssdk.enhanced.dynamodb.Key;
import software.amazon.awssdk.enhanced.dynamodb.TableSchema;
import software.amazon.awssdk.enhanced.dynamodb.model.DeleteItemEnhancedRequest;
import software.amazon.awssdk.enhanced.dynamodb.model.PutItemEnhancedRequest;
import software.amazon.awssdk.enhanced.dynamodb.model.UpdateItemEnhancedRequest;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeDefinition;
import software.amazon.awssdk.services.dynamodb.model.BillingMode;
import software.amazon.awssdk.services.dynamodb.model.ConditionalCheckFailedException;
import software.amazon.awssdk.services.dynamodb.model.CreateTableRequest;
import software.amazon.awssdk.services.dynamodb.model.DescribeTableRequest;
import software.amazon.awssdk.services.dynamodb.model.KeySchemaElement;
import software.amazon.awssdk.services.dynamodb.model.KeyType;
import software.amazon.awssdk.services.dynamodb.model.ResourceInUseException;
import software.amazon.awssdk.services.dynamodb.model.ScalarAttributeType;

/** Stores users in a single DynamoDB table, which it creates at startup if absent. */
@Repository
public class UserRepository implements InitializingBean {
    static final String TABLE = "users";

    private static final Duration TABLE_WAIT = Duration.ofMinutes(2);

    private final DynamoDbClient client;
    private final DynamoDbTable<User> table;

    public UserRepository(DynamoDbClient client) {
        this.client = client;
        this.table = DynamoDbEnhancedClient.builder()
                .dynamoDbClient(client)
                .build()
                .table(TABLE, TableSchema.fromBean(User.class));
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
        try {
            table.putItem(PutItemEnhancedRequest.builder(User.class)
                    .item(user)
                    .conditionExpression(userIdCondition("attribute_not_exists"))
                    .build());
            return true;
        } catch (ConditionalCheckFailedException e) {
            return false;
        }
    }

    /** Reads a user with a consistent GetItem. Returns empty if the user does not exist. */
    public Optional<User> find(String userId) {
        return Optional.ofNullable(table.getItem(request -> request.key(key(userId)).consistentRead(true)));
    }

    /**
     * Writes the fields that are set, here name and email, and leaves the others such as createdAt. The
     * condition stops an item being created for an unknown userId. Returns the stored user, or empty if
     * the user does not exist.
     */
    public Optional<User> update(User changes) {
        try {
            return Optional.of(table.updateItem(UpdateItemEnhancedRequest.builder(User.class)
                    .item(changes)
                    .ignoreNulls(true)
                    .conditionExpression(userIdCondition("attribute_exists"))
                    .build()));
        } catch (ConditionalCheckFailedException e) {
            return Optional.empty();
        }
    }

    /** Permanently deletes a user. Returns false if the user does not exist. */
    public boolean delete(String userId) {
        try {
            // Without the condition, DeleteItem would also succeed for an unknown userId.
            table.deleteItem(DeleteItemEnhancedRequest.builder()
                    .key(key(userId))
                    .conditionExpression(userIdCondition("attribute_exists"))
                    .build());
            return true;
        } catch (ConditionalCheckFailedException e) {
            return false;
        }
    }

    private static Expression userIdCondition(String function) {
        return Expression.builder()
                .expression(function + "(#userId)")
                .putExpressionName("#userId", "userId")
                .build();
    }

    private static Key key(String userId) {
        return Key.builder().partitionValue(userId).build();
    }
}

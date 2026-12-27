package dev.sravyav.shortener;

import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeDefinition;
import software.amazon.awssdk.services.dynamodb.model.BillingMode;
import software.amazon.awssdk.services.dynamodb.model.CreateTableRequest;
import software.amazon.awssdk.services.dynamodb.model.KeySchemaElement;
import software.amazon.awssdk.services.dynamodb.model.KeyType;
import software.amazon.awssdk.services.dynamodb.model.ResourceInUseException;
import software.amazon.awssdk.services.dynamodb.model.ResourceNotFoundException;
import software.amazon.awssdk.services.dynamodb.model.ScalarAttributeType;

@Component
public class LinkTableInitializer implements ApplicationRunner {
    private final DynamoDbClient dynamoDbClient;

    public LinkTableInitializer(DynamoDbClient dynamoDbClient) {
        this.dynamoDbClient = dynamoDbClient;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (!tableExists()) {
            createTable();
        }
        dynamoDbClient.waiter().waitUntilTableExists(r -> r.tableName(LinkRepository.TABLE));
    }

    private boolean tableExists() {
        try {
            dynamoDbClient.describeTable(r -> r.tableName(LinkRepository.TABLE));
            return true;
        } catch (ResourceNotFoundException e) {
            return false;
        }
    }

    private void createTable() {
        try {
            dynamoDbClient.createTable(CreateTableRequest.builder()
                    .tableName(LinkRepository.TABLE)
                    .attributeDefinitions(AttributeDefinition.builder()
                            .attributeName("code")
                            .attributeType(ScalarAttributeType.S)
                            .build())
                    .keySchema(KeySchemaElement.builder()
                            .attributeName("code")
                            .keyType(KeyType.HASH)
                            .build())
                    .billingMode(BillingMode.PAY_PER_REQUEST)
                    .build());
        } catch (ResourceInUseException e) {
            // Another instance is creating or has created the table.
        }
    }
}

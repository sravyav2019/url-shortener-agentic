package dev.sravyav.shortener;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.util.ClassUtils;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.BillingMode;
import software.amazon.awssdk.services.dynamodb.model.DescribeTableRequest;
import software.amazon.awssdk.services.dynamodb.model.KeyType;
import software.amazon.awssdk.services.dynamodb.model.ScalarAttributeType;
import software.amazon.awssdk.services.dynamodb.model.TableDescription;
import software.amazon.awssdk.services.dynamodb.model.TableStatus;
import tools.jackson.databind.JsonNode;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@DirtiesContext
class UserTableTest extends UserTestSupport {
    private static final String TABLE = "users";

    @Autowired
    DynamoDbClient dynamo;

    @Autowired
    ApplicationContext context;

    @Test
    void theUsersTableIsActiveWithAStringUserIdKeyAndOnDemandBilling() {
        TableDescription table = describe();

        assertEquals(TableStatus.ACTIVE, table.tableStatus());
        assertEquals(1, table.keySchema().size());
        assertEquals("userId", table.keySchema().get(0).attributeName());
        assertEquals(KeyType.HASH, table.keySchema().get(0).keyType());
        assertTrue(table.attributeDefinitions().stream().anyMatch(definition ->
                definition.attributeName().equals("userId")
                        && definition.attributeType() == ScalarAttributeType.S),
                table.attributeDefinitions().toString());
        assertNotNull(table.billingModeSummary(), "billing mode must be on demand");
        assertEquals(BillingMode.PAY_PER_REQUEST, table.billingModeSummary().billingMode());
    }

    @Test
    void restartingKeepsTheExistingTableAndItsUsers() throws Exception {
        TableDescription before = describe();
        JsonNode created = createUser(uniqueName(), uniqueEmail());
        String userId = created.get("userId").asString();

        try (var second = new SpringApplicationBuilder(applicationClass()).run("--server.port=0")) {
            int secondPort = second.getEnvironment().getRequiredProperty("local.server.port", Integer.class);
            var request = HttpRequest.newBuilder(
                    URI.create("http://localhost:" + secondPort + "/api/users/" + userId)).build();
            HttpResponse<String> response = HTTP.send(request, HttpResponse.BodyHandlers.ofString());
            assertEquals(200, response.statusCode(), response.body());
            assertEquals(created, JSON.readTree(response.body()));
        }

        TableDescription after = describe();
        assertEquals(TableStatus.ACTIVE, after.tableStatus());
        assertEquals(before.keySchema(), after.keySchema());
        assertEquals(created, fetch(userId));
    }

    private TableDescription describe() {
        return dynamo.describeTable(DescribeTableRequest.builder().tableName(TABLE).build()).table();
    }

    /** Finds the application class at run time so that the test does not name it. */
    private Class<?> applicationClass() {
        Object bean = context.getBeansWithAnnotation(SpringBootConfiguration.class).values().iterator().next();
        return ClassUtils.getUserClass(bean);
    }
}

package dev.sravyav.shortener;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.util.ClassUtils;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.DescribeTableRequest;
import software.amazon.awssdk.services.dynamodb.model.GetItemRequest;
import software.amazon.awssdk.services.dynamodb.model.TableStatus;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@DirtiesContext
class StartupAndStorageTest extends ApiTestSupport {
    private static final String TABLE = "shortener-links";

    @Autowired
    ApplicationContext context;

    @Autowired
    DynamoDbClient dynamo;

    @Test
    void tableIsActiveOnceTheApplicationHasStarted() {
        var table = dynamo.describeTable(DescribeTableRequest.builder().tableName(TABLE).build()).table();
        assertEquals(TableStatus.ACTIVE, table.tableStatus());
        assertEquals(1, table.keySchema().size());
        assertEquals("code", table.keySchema().get(0).attributeName());
    }

    @Test
    void linkAndClicksAreStoredInDynamoDb() throws Exception {
        String url = uniqueUrl();
        String code = createCode(url);
        assertRedirect(get("/r/" + code), url);

        var item = dynamo.getItem(GetItemRequest.builder()
                .tableName(TABLE)
                .key(Map.of("code", AttributeValue.builder().s(code).build()))
                .consistentRead(true)
                .build()).item();
        assertEquals(url, item.get("url").s());
        assertEquals("1", item.get("clicks").n());
    }

    @Test
    void startsAgainWhenTheTableExistsAndKeepsItsData() throws Exception {
        String url = uniqueUrl();
        String code = createCode(url);

        try (var second = new SpringApplicationBuilder(applicationClass()).run("--server.port=0")) {
            int secondPort = second.getEnvironment().getRequiredProperty("local.server.port", Integer.class);
            assertRedirect(get(secondPort, "/r/" + code), url);
        }
        assertEquals(1, clicks(code));
    }

    @Test
    void startupFailsWithAClearErrorWhenTheTableCannotBeCreated() {
        Class<?> application = applicationClass();
        Exception failure = assertThrows(Exception.class, () -> {
            try (var broken = new SpringApplicationBuilder(application)
                    .run("--server.port=0", "--app.dynamodb.endpoint=http://localhost:1")) {
                broken.getId();
            }
        });

        boolean clear = false;
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof IllegalStateException
                    && String.valueOf(cause.getMessage()).contains("Could not create DynamoDB table '" + TABLE + "'")) {
                clear = true;
            }
        }
        assertTrue(clear, "no clear table creation error in: " + failure);
    }

    /** Finds the application class at run time so that the test does not name it. */
    private Class<?> applicationClass() {
        Object bean = context.getBeansWithAnnotation(SpringBootConfiguration.class).values().iterator().next();
        return ClassUtils.getUserClass(bean);
    }
}

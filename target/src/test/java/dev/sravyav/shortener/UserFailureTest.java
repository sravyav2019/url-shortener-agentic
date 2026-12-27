package dev.sravyav.shortener;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doCallRealMethod;
import static org.mockito.Mockito.doThrow;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.DeleteItemRequest;
import software.amazon.awssdk.services.dynamodb.model.GetItemRequest;
import software.amazon.awssdk.services.dynamodb.model.PutItemRequest;
import software.amazon.awssdk.services.dynamodb.model.UpdateItemRequest;
import tools.jackson.databind.JsonNode;

/** Checks that DynamoDB failures become 500 errors. Each operation fails once, then works again. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@DirtiesContext
class UserFailureTest extends UserTestSupport {
    @MockitoSpyBean
    DynamoDbClient dynamo;

    @Test
    void aDynamoDbFailureIsAServerErrorWithAJsonErrorAndNoDetails() throws Exception {
        JsonNode created = createUser(uniqueName(), uniqueEmail());
        String userId = created.get("userId").asString();

        doThrow(SdkClientException.create("simulated read failure"))
                .when(dynamo).getItem(any(GetItemRequest.class));
        assertErrorMessage(500, INTERNAL_ERROR, get(userId));
        doCallRealMethod().when(dynamo).getItem(any(GetItemRequest.class));

        doThrow(SdkClientException.create("simulated create failure"))
                .when(dynamo).putItem(any(PutItemRequest.class));
        assertErrorMessage(500, INTERNAL_ERROR, post(userJson(uniqueName(), uniqueEmail())));
        doCallRealMethod().when(dynamo).putItem(any(PutItemRequest.class));

        doThrow(SdkClientException.create("simulated update failure"))
                .when(dynamo).updateItem(any(UpdateItemRequest.class));
        assertErrorMessage(500, INTERNAL_ERROR, put(userId, userJson(uniqueName(), uniqueEmail())));
        doCallRealMethod().when(dynamo).updateItem(any(UpdateItemRequest.class));

        doThrow(SdkClientException.create("simulated delete failure"))
                .when(dynamo).deleteItem(any(DeleteItemRequest.class));
        assertErrorMessage(500, INTERNAL_ERROR, delete(userId));
        doCallRealMethod().when(dynamo).deleteItem(any(DeleteItemRequest.class));

        assertEquals(created, fetch(userId));
    }
}

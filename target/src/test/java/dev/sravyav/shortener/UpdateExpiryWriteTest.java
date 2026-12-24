package dev.sravyav.shortener;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import java.util.Map;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.ConditionalCheckFailedException;
import software.amazon.awssdk.services.dynamodb.model.GetItemRequest;
import software.amazon.awssdk.services.dynamodb.model.PutItemRequest;
import software.amazon.awssdk.services.dynamodb.model.UpdateItemRequest;

/** Checks the DynamoDB write itself, which HTTP responses alone cannot show to be atomic. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@DirtiesContext
class UpdateExpiryWriteTest extends UpdateExpiryTestSupport {
    @MockitoSpyBean
    DynamoDbClient dynamoSpy;

    @Test
    void usesOneConditionalUpdateOfTheExpiryOnly() throws Exception {
        String code = storeLink(uniqueUrl(), 3, null);
        clearInvocations(dynamoSpy);

        patchSuccessfully(code, 7);

        ArgumentCaptor<UpdateItemRequest> writes = ArgumentCaptor.forClass(UpdateItemRequest.class);
        verify(dynamoSpy, times(1)).updateItem(writes.capture());
        verify(dynamoSpy, never()).putItem(any(PutItemRequest.class));
        verify(dynamoSpy, never()).getItem(any(GetItemRequest.class));

        UpdateItemRequest write = writes.getValue();
        assertEquals(Map.of("code", AttributeValue.builder().s(code).build()), write.key());
        assertNotNull(write.conditionExpression(), "the update must be conditional");
        assertFalse(write.updateExpression().contains("url"), write.updateExpression());
        assertFalse(write.updateExpression().contains("clicks"), write.updateExpression());
        assertFalse(write.expressionAttributeNames().containsValue("url"));
        assertFalse(write.expressionAttributeNames().containsValue("clicks"));

        // Replaying the application's own write for an unknown code must be refused by DynamoDB.
        String unknown = unknownCode();
        UpdateItemRequest sameWrite = write.toBuilder()
                .key(Map.of("code", AttributeValue.builder().s(unknown).build()))
                .build();
        assertThrows(ConditionalCheckFailedException.class, () -> dynamoSpy.updateItem(sameWrite));
        assertTrue(storedItem(unknown).isEmpty());
    }

    @Test
    void invalidRequestsWriteNothing() throws Exception {
        String code = storeLink(uniqueUrl(), 3, null);
        clearInvocations(dynamoSpy);

        assertError(400, patchDays(code, "0"));
        assertError(400, patchBody(code, "{}"));
        assertError(400, patchBody(code, "{"));
        assertError(404, patchDays("abc-def", "7"));

        verify(dynamoSpy, never()).updateItem(any(UpdateItemRequest.class));
        verify(dynamoSpy, never()).putItem(any(PutItemRequest.class));
    }

    @Test
    void aDynamoDbFailureIsAServerErrorAndNotNotFound() throws Exception {
        String code = storeLink(uniqueUrl(), 3, null);
        Map<String, AttributeValue> before = storedItem(code);
        doThrow(SdkClientException.create("simulated update failure"))
                .when(dynamoSpy).updateItem(any(UpdateItemRequest.class));

        assertEquals(500, patchDays(code, "7").statusCode());

        assertEquals(before, storedItem(code));
    }
}

package dev.sravyav.shortener;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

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
import software.amazon.awssdk.services.dynamodb.model.DeleteItemRequest;
import software.amazon.awssdk.services.dynamodb.model.GetItemRequest;
import software.amazon.awssdk.services.dynamodb.model.PutItemRequest;
import software.amazon.awssdk.services.dynamodb.model.ResourceNotFoundException;
import software.amazon.awssdk.services.dynamodb.model.UpdateItemRequest;

/** Checks the DynamoDB calls of a delete, its failures, and races forced into a fixed order. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@DirtiesContext
class DeleteLinkWriteTest extends DeleteLinkTestSupport {
    @MockitoSpyBean
    DynamoDbClient dynamoSpy;

    @Test
    void usesOneConditionalDeleteWithNoPriorRead() throws Exception {
        String code = storeLink(uniqueUrl(), 3, null);
        clearInvocations(dynamoSpy);

        deleteSuccessfully(code);

        DeleteItemRequest write = verifySingleDelete();
        assertEquals(TABLE, write.tableName());
        assertEquals(Map.of("code", AttributeValue.builder().s(code).build()), write.key());
        assertNotNull(write.conditionExpression(), "the delete must be conditional");
        assertTrue(storedItem(code).isEmpty());

        // Replaying the application's own write for a code that no longer exists must be refused by DynamoDB.
        assertThrows(ConditionalCheckFailedException.class, () -> dynamoSpy.deleteItem(write));
    }

    @Test
    void anUnknownCodeAlsoUsesOneConditionalDelete() throws Exception {
        String code = unknownCode();
        clearInvocations(dynamoSpy);

        assertNotFound(delete(code));

        assertNotNull(verifySingleDelete().conditionExpression(), "the delete must be conditional");
    }

    @Test
    void aCodeOfTheWrongFormMakesNoDynamoDbCall() throws Exception {
        clearInvocations(dynamoSpy);

        assertNotFound(delete("abc"));
        assertNotFound(delete("abcdefgh"));
        assertNotFound(delete("abc-def"));

        verifyNoInteractions(dynamoSpy);
    }

    @Test
    void aClientFailureIsAServerErrorAndKeepsTheLink() throws Exception {
        assertServerErrorAndLinkKept(SdkClientException.create("simulated delete failure"));
    }

    @Test
    void aMissingTableIsAServerErrorAndNotNotFound() throws Exception {
        assertServerErrorAndLinkKept(
                ResourceNotFoundException.builder().message("simulated missing table").build());
    }

    @Test
    void aClickCountedJustAfterTheDeleteDoesNotRecreateTheLink() throws Exception {
        String url = uniqueUrl();
        String code = storeLink(url, 3, null);
        deleteJustBeforeTheNextUpdate(code);

        var response = get("/r/" + code);

        // A redirect already in progress may still succeed.
        if (response.statusCode() == 404) {
            assertNotFound(response);
        } else {
            assertRedirect(response, url);
        }
        verify(dynamoSpy, atLeastOnce()).updateItem(any(UpdateItemRequest.class));
        assertTrue(storedItem(code).isEmpty());
    }

    @Test
    void anExpiryChangeAppliedJustAfterTheDeleteDoesNotRecreateTheLink() throws Exception {
        String code = storeLink(uniqueUrl(), 3, null);
        deleteJustBeforeTheNextUpdate(code);

        assertNotFound(patchDays(code, "7"));

        verify(dynamoSpy, atLeastOnce()).updateItem(any(UpdateItemRequest.class));
        assertTrue(storedItem(code).isEmpty());
    }

    private DeleteItemRequest verifySingleDelete() {
        ArgumentCaptor<DeleteItemRequest> writes = ArgumentCaptor.forClass(DeleteItemRequest.class);
        verify(dynamoSpy, times(1)).deleteItem(writes.capture());
        verify(dynamoSpy, never()).getItem(any(GetItemRequest.class));
        verify(dynamoSpy, never()).putItem(any(PutItemRequest.class));
        verify(dynamoSpy, never()).updateItem(any(UpdateItemRequest.class));
        return writes.getValue();
    }

    private void assertServerErrorAndLinkKept(RuntimeException failure) throws Exception {
        String code = storeLink(uniqueUrl(), 3, null);
        Map<String, AttributeValue> before = storedItem(code);
        doThrow(failure).when(dynamoSpy).deleteItem(any(DeleteItemRequest.class));

        assertEquals(500, delete(code).statusCode());

        assertEquals(before, storedItem(code));
    }

    /** Sends a DELETE request once the other request has reached its write, then lets that write continue. */
    private void deleteJustBeforeTheNextUpdate(String code) {
        doAnswer(invocation -> {
            delete(code);
            return invocation.callRealMethod();
        }).when(dynamoSpy).updateItem(any(UpdateItemRequest.class));
    }
}

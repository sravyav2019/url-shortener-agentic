package dev.sravyav.shortener;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.DeleteItemRequest;
import software.amazon.awssdk.services.dynamodb.model.GetItemRequest;
import software.amazon.awssdk.services.dynamodb.model.PutItemRequest;
import software.amazon.awssdk.services.dynamodb.model.UpdateItemRequest;

/** Checks the DynamoDB calls made by GET /api/links/{code}, which HTTP responses alone cannot show. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@DirtiesContext
class GetLinkWriteTest extends AliasTestSupport {
    @MockitoSpyBean
    DynamoDbClient dynamoSpy;

    @Test
    void aGetUsesOneConsistentReadAndNoWrite() throws Exception {
        String code = createCode(uniqueUrl());
        var before = storedItem(code);
        clearInvocations(dynamoSpy);

        var response = get("/api/links/" + code);
        assertEquals(200, response.statusCode(), response.body());

        ArgumentCaptor<GetItemRequest> reads = ArgumentCaptor.forClass(GetItemRequest.class);
        verify(dynamoSpy, times(1)).getItem(reads.capture());
        assertTrue(Boolean.TRUE.equals(reads.getValue().consistentRead()), "the read must be consistent");
        verify(dynamoSpy, never()).updateItem(any(UpdateItemRequest.class));
        verify(dynamoSpy, never()).putItem(any(PutItemRequest.class));
        verify(dynamoSpy, never()).deleteItem(any(DeleteItemRequest.class));

        assertEquals(before, storedItem(code));
    }

    @Test
    void anAliasGetUsesOneConsistentReadAndNoWrite() throws Exception {
        String alias = freeAlias(12);
        createAlias(uniqueUrl(), alias);
        clearInvocations(dynamoSpy);

        var response = get("/api/links/" + alias);
        assertEquals(200, response.statusCode(), response.body());

        verify(dynamoSpy, times(1)).getItem(any(GetItemRequest.class));
        verify(dynamoSpy, never()).updateItem(any(UpdateItemRequest.class));
        verify(dynamoSpy, never()).putItem(any(PutItemRequest.class));
        verify(dynamoSpy, never()).deleteItem(any(DeleteItemRequest.class));
    }

    @Test
    void aCodeOfTheWrongFormMakesNoDynamoDbCall() throws Exception {
        clearInvocations(dynamoSpy);

        assertNotFound(get("/api/links/abc"));
        assertNotFound(get("/api/links/abc_def"));
        assertNotFound(get("/api/links/abc.def"));
        assertNotFound(get("/api/links/abcdefghijklmnopqrstu"));

        verifyNoInteractions(dynamoSpy);
    }

    @Test
    void anExpiredLinkIsReadWithoutWriting() throws Exception {
        String code = storeLink(uniqueUrl(), 3, java.time.Instant.now().getEpochSecond() - 60);
        clearInvocations(dynamoSpy);

        assertError(410, get("/api/links/" + code));

        verify(dynamoSpy, never()).updateItem(any(UpdateItemRequest.class));
        verify(dynamoSpy, never()).putItem(any(PutItemRequest.class));
        verify(dynamoSpy, never()).deleteItem(any(DeleteItemRequest.class));
    }
}

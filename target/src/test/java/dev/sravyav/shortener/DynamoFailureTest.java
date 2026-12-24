package dev.sravyav.shortener;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.ConditionalCheckFailedException;
import software.amazon.awssdk.services.dynamodb.model.PutItemRequest;
import software.amazon.awssdk.services.dynamodb.model.UpdateItemRequest;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@DirtiesContext
class DynamoFailureTest extends ApiTestSupport {
    @MockitoSpyBean
    DynamoDbClient dynamo;

    @Test
    void stillRedirectsWhenCountingFails() throws Exception {
        String url = uniqueUrl();
        String code = createCode(url);
        doThrow(SdkClientException.create("simulated counting failure"))
                .when(dynamo).updateItem(any(UpdateItemRequest.class));

        assertRedirect(get("/r/" + code), url);

        verify(dynamo, atLeastOnce()).updateItem(any(UpdateItemRequest.class));
        assertEquals(0, clicks(code));
    }

    @Test
    void generatesANewCodeAfterACollision() throws Exception {
        doThrow(ConditionalCheckFailedException.builder().message("simulated collision").build())
                .doCallRealMethod()
                .when(dynamo).putItem(any(PutItemRequest.class));
        String url = uniqueUrl();

        String code = createCode(url);

        ArgumentCaptor<PutItemRequest> writes = ArgumentCaptor.forClass(PutItemRequest.class);
        verify(dynamo, times(2)).putItem(writes.capture());
        String first = writes.getAllValues().get(0).item().get("code").s();
        String second = writes.getAllValues().get(1).item().get("code").s();
        assertNotEquals(first, second);
        assertEquals(second, code);
        assertRedirect(get("/r/" + code), url);
    }

    @Test
    void theCreateWriteCannotOverwriteAnExistingLink() throws Exception {
        String url = uniqueUrl();
        String code = createCode(url);
        ArgumentCaptor<PutItemRequest> write = ArgumentCaptor.forClass(PutItemRequest.class);
        verify(dynamo).putItem(write.capture());
        PutItemRequest sameWrite = write.getValue();

        // Replaying the application's own write for a code in use must be refused by DynamoDB.
        assertThrows(ConditionalCheckFailedException.class, () -> dynamo.putItem(sameWrite));
        assertRedirect(get("/r/" + code), url);
    }
}

package dev.sravyav.shortener;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doAnswer;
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
import software.amazon.awssdk.services.dynamodb.model.GetItemRequest;
import software.amazon.awssdk.services.dynamodb.model.PutItemRequest;
import software.amazon.awssdk.services.dynamodb.model.UpdateItemRequest;

/** Checks the DynamoDB calls made for aliases, which HTTP responses alone cannot show. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@DirtiesContext
class AliasWriteTest extends AliasTestSupport {
    @MockitoSpyBean
    DynamoDbClient dynamoSpy;

    @Test
    void createUsesOneConditionalPutWithNoPriorRead() throws Exception {
        String alias = freeAlias(12);
        clearInvocations(dynamoSpy);

        createAlias(uniqueUrl(), alias);

        verifySinglePut(alias);
    }

    @Test
    void aTakenAliasIsNotRetriedWithAnotherCode() throws Exception {
        String alias = freeAlias(12);
        createAlias(uniqueUrl(), alias);
        clearInvocations(dynamoSpy);

        assertErrorMessage(409, ALIAS_TAKEN, postAlias(uniqueUrl(), alias));

        verifySinglePut(alias);
    }

    @Test
    void anInvalidAliasMakesNoDynamoDbCall() throws Exception {
        clearInvocations(dynamoSpy);

        assertErrorMessage(400, INVALID_ALIAS, postAlias(uniqueUrl(), "abc_def"));

        verifyNoInteractions(dynamoSpy);
    }

    @Test
    void patchReadsOnceThenUsesOneConditionalUpdate() throws Exception {
        String alias = freeAlias(12);
        createAlias(uniqueUrl(), alias);
        clearInvocations(dynamoSpy);

        patchSuccessfully(alias, 7);

        ArgumentCaptor<UpdateItemRequest> writes = ArgumentCaptor.forClass(UpdateItemRequest.class);
        verify(dynamoSpy, times(1)).updateItem(writes.capture());
        assertNotNull(writes.getValue().conditionExpression(), "the update must be conditional");
        verify(dynamoSpy, times(1)).getItem(any(GetItemRequest.class));
        verify(dynamoSpy, never()).putItem(any(PutItemRequest.class));
    }

    @Test
    void patchOfAnUnknownAliasWritesNothing() throws Exception {
        String alias = freeAlias(12);
        clearInvocations(dynamoSpy);

        assertNotFound(patchDays(alias, "7"));

        verify(dynamoSpy, never()).updateItem(any(UpdateItemRequest.class));
        verify(dynamoSpy, never()).putItem(any(PutItemRequest.class));
    }

    @Test
    void patchDoesNotRecreateALinkRemovedAfterTheRead() throws Exception {
        String alias = freeAlias(12);
        createAlias(uniqueUrl(), alias);
        doAnswer(invocation -> {
            removeItem(alias);
            return invocation.callRealMethod();
        }).when(dynamoSpy).updateItem(any(UpdateItemRequest.class));

        assertNotFound(patchDays(alias, "7"));

        verify(dynamoSpy, times(1)).updateItem(any(UpdateItemRequest.class));
        assertTrue(storedItem(alias).isEmpty());
    }

    @Test
    void deleteOfAnExistingAliasOfAnotherFormMakesNoDynamoDbCall() throws Exception {
        String alias = freeAlias(12);
        createAlias(uniqueUrl(), alias);
        clearInvocations(dynamoSpy);

        assertNotFound(delete(alias));

        verifyNoInteractions(dynamoSpy);
    }

    private void verifySinglePut(String alias) {
        ArgumentCaptor<PutItemRequest> writes = ArgumentCaptor.forClass(PutItemRequest.class);
        verify(dynamoSpy, times(1)).putItem(writes.capture());
        verify(dynamoSpy, never()).getItem(any(GetItemRequest.class));
        assertEquals(alias, writes.getValue().item().get("code").s());
        assertNotNull(writes.getValue().conditionExpression(), "the write must be conditional");
    }
}

package dev.sravyav.shortener;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;
import tools.jackson.databind.JsonNode;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@DirtiesContext
class UserCrudTest extends UserTestSupport {

    @ParameterizedTest
    @ValueSource(strings = {"ann@example.com", "first.last+tag@sub.example.com", "a@b"})
    void createAcceptsValidEmails(String email) throws Exception {
        var response = post(userJson(uniqueName(), email));
        assertEquals(201, response.statusCode(), response.body());
        assertEquals(email, JSON.readTree(response.body()).get("email").asString());
    }

    @Test
    void createReturnsTheStoredUserWithAGeneratedIdAndCreatedAt() throws Exception {
        String name = uniqueName();
        String email = uniqueEmail();
        Instant before = Instant.now().minusSeconds(1);

        var response = post(userJson(name, email));

        Instant after = Instant.now().plusSeconds(1);
        assertEquals(201, response.statusCode(), response.body());
        assertJson(response);
        JsonNode body = JSON.readTree(response.body());
        assertUserBody(body, name, email);
        Instant createdAt = Instant.parse(body.get("createdAt").asString());
        assertFalse(createdAt.isBefore(before), createdAt + " is too early");
        assertFalse(createdAt.isAfter(after), createdAt + " is too late");
    }

    @Test
    void eachCreateGetsANewUserId() throws Exception {
        String email = uniqueEmail();
        JsonNode first = createUser(uniqueName(), email);
        JsonNode second = createUser(uniqueName(), email);
        assertNotEquals(first.get("userId").asString(), second.get("userId").asString());
    }

    @Test
    void readReturnsTheCreatedUser() throws Exception {
        JsonNode created = createUser(uniqueName(), uniqueEmail());
        String userId = created.get("userId").asString();
        assertEquals(created, fetch(userId));
    }

    @Test
    void readOfAnUnknownUserIsNotFound() throws Exception {
        assertErrorMessage(404, USER_NOT_FOUND, get(UUID.randomUUID().toString()));
    }

    @ParameterizedTest
    @ValueSource(strings = {"abc", "not-a-uuid", "12345"})
    void anyUnknownUserIdFormIsNotFound(String userId) throws Exception {
        assertErrorMessage(404, USER_NOT_FOUND, get(userId));
    }

    @Test
    void updateReplacesNameAndEmailAndKeepsTheIdAndCreatedAt() throws Exception {
        JsonNode created = createUser(uniqueName(), uniqueEmail());
        String userId = created.get("userId").asString();
        String newName = uniqueName();
        String newEmail = uniqueEmail();

        var response = put(userId, userJson(newName, newEmail));

        assertEquals(200, response.statusCode(), response.body());
        assertJson(response);
        JsonNode updated = JSON.readTree(response.body());
        assertUserBody(updated, newName, newEmail);
        assertEquals(userId, updated.get("userId").asString());
        assertEquals(created.get("createdAt").asString(), updated.get("createdAt").asString());
        assertEquals(updated, fetch(userId));
    }

    @Test
    void updateIgnoresAnAttemptToChangeTheIdOrCreatedAt() throws Exception {
        JsonNode created = createUser(uniqueName(), uniqueEmail());
        String userId = created.get("userId").asString();
        String newName = uniqueName();
        String newEmail = uniqueEmail();
        String body = json("{'name':'" + newName + "','email':'" + newEmail
                + "','userId':'someone-else','createdAt':'2001-01-01T00:00:00Z'}");

        var response = put(userId, body);

        assertEquals(200, response.statusCode(), response.body());
        JsonNode updated = JSON.readTree(response.body());
        assertUserBody(updated, newName, newEmail);
        assertEquals(userId, updated.get("userId").asString());
        assertEquals(created.get("createdAt").asString(), updated.get("createdAt").asString());
        assertEquals(updated, fetch(userId));
    }

    @Test
    void updateOfAnUnknownUserIsNotFoundAndCreatesNothing() throws Exception {
        String userId = UUID.randomUUID().toString();

        assertErrorMessage(404, USER_NOT_FOUND, put(userId, userJson(uniqueName(), uniqueEmail())));

        assertErrorMessage(404, USER_NOT_FOUND, get(userId));
    }

    @Test
    void deleteRemovesTheUserAndARepeatedDeleteIsNotFound() throws Exception {
        String userId = createUser(uniqueName(), uniqueEmail()).get("userId").asString();

        var response = delete(userId);

        assertEquals(204, response.statusCode(), response.body());
        assertEquals("", response.body());
        assertErrorMessage(404, USER_NOT_FOUND, get(userId));
        assertErrorMessage(404, USER_NOT_FOUND, delete(userId));
        assertErrorMessage(404, USER_NOT_FOUND, put(userId, userJson(uniqueName(), uniqueEmail())));
    }

    @Test
    void deleteOfAnUnknownUserIsNotFoundAndCreatesNothing() throws Exception {
        String userId = UUID.randomUUID().toString();

        assertErrorMessage(404, USER_NOT_FOUND, delete(userId));

        assertErrorMessage(404, USER_NOT_FOUND, get(userId));
    }
}

package dev.sravyav.shortener;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;
import tools.jackson.databind.JsonNode;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@DirtiesContext
class UserValidationTest extends UserTestSupport {

    @ParameterizedTest
    @ValueSource(strings = {
        "",
        "{",
        "not json",
        "null",
        "[]",
        "'just a string'",
        "42",
        "{}",
        "{'email':'ann@example.com'}",
        "{'name':'Ann'}",
        "{'name':'','email':'ann@example.com'}",
        "{'name':'   ','email':'ann@example.com'}",
        "{'name':null,'email':'ann@example.com'}",
        "{'name':42,'email':'ann@example.com'}",
        "{'name':['Ann'],'email':'ann@example.com'}",
        "{'name':'Ann','email':''}",
        "{'name':'Ann','email':'   '}",
        "{'name':'Ann','email':'ann.example.com'}",
        "{'name':'Ann','email':'ann@@example.com'}",
        "{'name':'Ann','email':'ann@b@example.com'}",
        "{'name':'Ann','email':'@example.com'}",
        "{'name':'Ann','email':'ann@'}",
        "{'name':'Ann','email':'an n@example.com'}",
        "{'name':'Ann','email':'ann@example.com '}",
        "{'name':'Ann','email':7}",
        "{'name':'Ann','email':true}",
        "{'name':'Ann','email':null}",
        "{'name':'Ann','email':'ann@example.com',}"
    })
    void createRejectsInvalidBodiesWith400(String body) throws Exception {
        assertError(400, post(json(body)));
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "",
        "{",
        "null",
        "[]",
        "{}",
        "{'name':'Ann'}",
        "{'name':'Ann','email':''}",
        "{'name':'','email':'ann@example.com'}",
        "{'name':42,'email':'ann@example.com'}",
        "{'name':'Ann','email':'ann.example.com'}",
        "{'name':'Ann','email':'an n@example.com'}"
    })
    void updateRejectsInvalidBodiesAndChangesNothing(String body) throws Exception {
        JsonNode created = createUser(uniqueName(), uniqueEmail());
        String userId = created.get("userId").asString();

        assertError(400, put(userId, json(body)));

        assertEquals(created, fetch(userId));
    }

    @Test
    void aBodyLargerThan10KbIsRejectedWith413() throws Exception {
        String body = json("{'name':'Ann','email':'ann@example.com','pad':'" + "x".repeat(10_240) + "'}");

        assertError(413, post(body));
    }
}

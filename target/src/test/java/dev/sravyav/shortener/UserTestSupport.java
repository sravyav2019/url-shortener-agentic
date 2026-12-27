package dev.sravyav.shortener;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Shared HTTP helpers for the user endpoints. The client does not follow redirects and never sends credentials. */
abstract class UserTestSupport {
    static final String USER_NOT_FOUND = "user not found";
    static final String INTERNAL_ERROR = "internal error";
    static final HttpClient HTTP = HttpClient.newHttpClient();
    static final ObjectMapper JSON = new ObjectMapper();

    @Value("${local.server.port}")
    int port;

    static String uniqueName() {
        return "Name " + UUID.randomUUID();
    }

    static String uniqueEmail() {
        return "user." + UUID.randomUUID() + "@example.com";
    }

    /** Replaces single quotes with double quotes, so that JSON bodies can be written without escaping. */
    static String json(String text) {
        return text.replace((char) 39, (char) 34);
    }

    static String userJson(String name, String email) {
        return JSON.writeValueAsString(Map.of("name", name, "email", email));
    }

    HttpResponse<String> send(String method, String path, String body) throws IOException, InterruptedException {
        var builder = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path));
        if (body == null) {
            builder.method(method, HttpRequest.BodyPublishers.noBody());
        } else {
            builder.header("Content-Type", "application/json")
                    .method(method, HttpRequest.BodyPublishers.ofString(body));
        }
        return HTTP.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    HttpResponse<String> post(String body) throws IOException, InterruptedException {
        return send("POST", "/api/users", body);
    }

    HttpResponse<String> get(String userId) throws IOException, InterruptedException {
        return send("GET", "/api/users/" + userId, null);
    }

    HttpResponse<String> put(String userId, String body) throws IOException, InterruptedException {
        return send("PUT", "/api/users/" + userId, body);
    }

    HttpResponse<String> delete(String userId) throws IOException, InterruptedException {
        return send("DELETE", "/api/users/" + userId, null);
    }

    JsonNode createUser(String name, String email) throws IOException, InterruptedException {
        var response = post(userJson(name, email));
        assertEquals(201, response.statusCode(), response.body());
        assertJson(response);
        JsonNode body = JSON.readTree(response.body());
        assertUserBody(body, name, email);
        return body;
    }

    /** Reads a user that must exist and returns its body. */
    JsonNode fetch(String userId) throws IOException, InterruptedException {
        var response = get(userId);
        assertEquals(200, response.statusCode(), response.body());
        assertJson(response);
        return JSON.readTree(response.body());
    }

    static void assertUserBody(JsonNode body, String name, String email) {
        assertEquals(4, body.size(), body.toString());
        assertTrue(body.has("userId") && body.get("userId").isString(), body.toString());
        UUID.fromString(body.get("userId").asString());
        assertTrue(body.has("name") && body.get("name").isString(), body.toString());
        assertEquals(name, body.get("name").asString());
        assertTrue(body.has("email") && body.get("email").isString(), body.toString());
        assertEquals(email, body.get("email").asString());
        assertTrue(body.has("createdAt") && body.get("createdAt").isString(), body.toString());
        String createdAt = body.get("createdAt").asString();
        assertTrue(createdAt.endsWith("Z"), createdAt);
        Instant.parse(createdAt);
    }

    static void assertJson(HttpResponse<String> response) {
        assertTrue(response.headers().firstValue("Content-Type").orElse("").startsWith("application/json"),
                "response must have a JSON body: " + response.body());
    }

    /** Checks an error response: the status, a JSON body with only a string error field, and no stack trace. */
    static void assertError(int status, HttpResponse<String> response) {
        assertEquals(status, response.statusCode(), response.body());
        assertJson(response);
        JsonNode body = JSON.readTree(response.body());
        assertEquals(1, body.size(), response.body());
        assertTrue(body.has("error") && body.get("error").isString(), response.body());
        assertFalse(response.body().contains("Exception"), response.body());
        assertFalse(response.body().contains("at dev."), response.body());
    }

    static void assertErrorMessage(int status, String message, HttpResponse<String> response) {
        assertError(status, response);
        assertEquals(message, JSON.readTree(response.body()).get("error").asString());
    }
}

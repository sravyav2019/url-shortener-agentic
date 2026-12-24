package dev.sravyav.shortener;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Shared HTTP helpers. The client does not follow redirects and never sends credentials. */
abstract class ApiTestSupport {
    static final String CODE_PATTERN = "^[0-9A-Za-z]{7}$";
    static final HttpClient HTTP = HttpClient.newHttpClient();
    static final ObjectMapper JSON = new ObjectMapper();

    @Value("${local.server.port}")
    int port;

    static String uniqueUrl() {
        return "https://example.com/" + UUID.randomUUID();
    }

    static String unknownCode() {
        return UUID.randomUUID().toString().replace("-", "").substring(0, 7);
    }

    static String jsonFor(String url) {
        return JSON.writeValueAsString(Map.of("url", url));
    }

    HttpResponse<String> get(String path) throws IOException, InterruptedException {
        return get(port, path);
    }

    static HttpResponse<String> get(int targetPort, String path) throws IOException, InterruptedException {
        var request = HttpRequest.newBuilder(URI.create("http://localhost:" + targetPort + path)).build();
        return HTTP.send(request, HttpResponse.BodyHandlers.ofString());
    }

    HttpResponse<String> postBody(String body) throws IOException, InterruptedException {
        var request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/links"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
        return HTTP.send(request, HttpResponse.BodyHandlers.ofString());
    }

    HttpResponse<String> postUrl(String url) throws IOException, InterruptedException {
        return postBody(jsonFor(url));
    }

    String createCode(String url) throws IOException, InterruptedException {
        var response = postUrl(url);
        assertEquals(201, response.statusCode(), response.body());
        return JSON.readTree(response.body()).get("code").asString();
    }

    long clicks(String code) throws IOException, InterruptedException {
        var response = get("/api/links/" + code + "/analytics");
        assertEquals(200, response.statusCode(), response.body());
        JsonNode body = JSON.readTree(response.body());
        assertEquals(code, body.get("code").asString());
        assertTrue(body.get("clicks").isIntegralNumber(), response.body());
        return body.get("clicks").asLong();
    }

    static void assertRedirect(HttpResponse<String> response, String url) {
        assertEquals(302, response.statusCode());
        assertEquals(url, response.headers().firstValue("Location").orElse(null));
        assertTrue(response.headers().firstValue("Cache-Control").orElse("").contains("no-store"),
                "redirect must have Cache-Control: no-store");
    }

    static void assertError(int status, HttpResponse<String> response) {
        assertEquals(status, response.statusCode(), response.body());
        JsonNode error = JSON.readTree(response.body()).get("error");
        assertNotNull(error, "missing error field: " + response.body());
        assertTrue(error.isString(), response.body());
    }
}

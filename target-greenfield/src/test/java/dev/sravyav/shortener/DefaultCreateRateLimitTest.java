package dev.sravyav.shortener;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Collections;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@DirtiesContext
class DefaultCreateRateLimitTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final HttpClient CLIENT = HttpClient.newHttpClient();

    @Value("${local.server.port}")
    int port;

    @Test
    void sixtyFirstCreateWithinAMinuteReturns429() throws Exception {
        for (int i = 0; i < 60; i++) {
            var response = post(urlBody("https://example.com/default/" + UUID.randomUUID()));
            assertEquals(201, response.statusCode(), "create " + (i + 1));
        }

        var limited = post(urlBody("https://example.com/default/" + UUID.randomUUID()));
        assertEquals(429, limited.statusCode());
        assertTrue(MAPPER.readTree(limited.body()).has("error"));
    }

    private HttpResponse<String> post(String body) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/links"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
        return CLIENT.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private static String urlBody(Object url) {
        return MAPPER.writeValueAsString(Collections.singletonMap("url", url));
    }
}

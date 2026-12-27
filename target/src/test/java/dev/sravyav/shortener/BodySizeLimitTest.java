package dev.sravyav.shortener;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;

// Keep this class below 60 POSTs in total: they share one rate limit window.
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@DirtiesContext
class BodySizeLimitTest extends ApiTestSupport {
    private static final int LIMIT = 10_240;
    private static final String TOO_LARGE = "request body must not be larger than 10 KB";

    @Test
    void aBodyOfExactlyTheLimitIsNotRejectedForSize() throws Exception {
        String body = paddedJson(LIMIT);
        assertEquals(LIMIT, body.getBytes(StandardCharsets.UTF_8).length);

        var response = sendWithBody("POST", "/api/links", body);

        assertEquals(201, response.statusCode(), response.body());
    }

    @Test
    void aBodyOneByteOverTheLimitIsRejectedWithA413JsonError() throws Exception {
        String body = paddedJson(LIMIT + 1);
        assertEquals(LIMIT + 1, body.getBytes(StandardCharsets.UTF_8).length);

        assertTooLarge(sendWithBody("POST", "/api/links", body));
    }

    @Test
    void aLargeBodyWithAContentLengthIsRejectedWith413() throws Exception {
        assertTooLarge(sendWithBody("POST", "/api/links", paddedJson(1_048_576)));
    }

    @Test
    void aChunkedBodyOverTheLimitIsRejected() throws Exception {
        byte[] body = paddedJson(20_000).getBytes(StandardCharsets.UTF_8);
        // ofInputStream sends no Content-Length, so the body is chunked.
        var request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/links"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofInputStream(() -> new ByteArrayInputStream(body)))
                .build();
        try {
            var response = HTTP.send(request, HttpResponse.BodyHandlers.ofString());
            assertTooLarge(response);
        } catch (IOException expected) {
            // The server may close the connection early after sending 413, which is acceptable.
        }
    }

    @Test
    void aPatchWithAnOversizedBodyIsRejectedWith413NotA400() throws Exception {
        String code = unknownCode();

        assertTooLarge(sendWithBody("PATCH", "/api/links/" + code, paddedJson(LIMIT + 1)));
    }

    @Test
    void aDeleteWithAnOversizedBodyIsRejectedWith413NotA204Or404() throws Exception {
        String code = unknownCode();

        assertTooLarge(sendWithBody("DELETE", "/api/links/" + code, paddedJson(LIMIT + 1)));
    }

    @Test
    void aGetWithAnOversizedBodyIsRejectedWith413NotA404() throws Exception {
        String code = unknownCode();

        assertTooLarge(sendWithBody("GET", "/api/links/" + code, paddedJson(LIMIT + 1)));
    }

    /** Sends a body with the given method. The body is ASCII, so its length in characters equals its length in bytes. */
    private HttpResponse<String> sendWithBody(String method, String path, String body)
            throws IOException, InterruptedException {
        var request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("Content-Type", "application/json")
                .method(method, HttpRequest.BodyPublishers.ofString(body))
                .build();
        return HTTP.send(request, HttpResponse.BodyHandlers.ofString());
    }

    /** Returns a valid JSON object of exactly the given number of bytes, padded with whitespace before the closing brace. */
    private static String paddedJson(int bytes) {
        String json = "{\"url\":\"" + uniqueUrl() + "\"}";
        return json.substring(0, json.length() - 1) + " ".repeat(bytes - json.length()) + "}";
    }

    private static void assertTooLarge(HttpResponse<String> response) throws IOException {
        assertEquals(413, response.statusCode(), response.body());
        assertTrue(response.headers().firstValue("Content-Type").orElse("").startsWith("application/json"),
                "413 must have a JSON body");
        assertTrue(response.headers().firstValue("Location").isEmpty(), "413 must not have a Location header");
        assertTrue(response.headers().firstValue("Cache-Control").isEmpty(),
                "413 must not have a Cache-Control header");
        var body = JSON.readTree(response.body());
        assertEquals(1, body.size(), response.body());
        assertTrue(body.has("error"), response.body());
        assertEquals(TOO_LARGE, body.get("error").asString());
    }
}

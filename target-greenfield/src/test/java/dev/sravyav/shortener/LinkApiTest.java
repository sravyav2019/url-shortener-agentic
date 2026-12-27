package dev.sravyav.shortener;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "app.rate-limit.max-creates=1000")
class LinkApiTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final HttpClient CLIENT = HttpClient.newHttpClient();
    private static final String SHORT_PREFIX = "http://localhost:8081/r/";

    @Value("${local.server.port}")
    int port;

    @Test
    void createReturns201WithSevenCharCodeAndShortUrl() throws Exception {
        var response = post(urlBody("https://example.com/create/" + unique()));

        assertEquals(201, response.statusCode());
        assertJsonContentType(response);
        var node = MAPPER.readTree(response.body());
        assertEquals(2, node.size());
        var code = node.get("code").asString();
        assertTrue(code.matches("[A-Za-z0-9]{7}"), code);
        assertEquals(SHORT_PREFIX + code, node.get("shortUrl").asString());
    }

    @Test
    void createdLinkRedirectsToSubmittedUrlAndCountsOneClick() throws Exception {
        var url = "https://example.com/redirect/" + unique();
        var code = createLink(url);

        var response = get("/r/" + code);

        assertEquals(302, response.statusCode());
        assertEquals(url, response.headers().firstValue("Location").orElseThrow());
        assertEquals(1, clicks(code));
        assertEquals(1, clicks(code));
    }

    @Test
    void concurrentRedirectsEachCountExactlyOnce() throws Exception {
        var code = createLink("https://example.com/concurrent/" + unique());
        int n = 20;
        List<CompletableFuture<HttpResponse<String>>> futures = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            var request = HttpRequest.newBuilder(URI.create(base() + "/r/" + code)).GET().build();
            futures.add(CLIENT.sendAsync(request, HttpResponse.BodyHandlers.ofString()));
        }
        for (var future : futures) {
            assertEquals(302, future.get().statusCode());
        }
        assertEquals(n, clicks(code));
    }

    @Test
    void analyticsReturnsCodeAndClicksWithoutCountingAClick() throws Exception {
        var code = createLink("https://example.com/analytics/" + unique());

        var first = get("/api/links/" + code + "/analytics");
        assertEquals(200, first.statusCode());
        assertJsonContentType(first);
        var node = MAPPER.readTree(first.body());
        assertEquals(2, node.size());
        assertEquals(code, node.get("code").asString());
        assertEquals(0, node.get("clicks").asLong());

        assertEquals(0, clicks(code));
        assertEquals(0, clicks(code));
    }

    @Test
    void httpAndUppercaseSchemeUrlsAreAccepted() throws Exception {
        var httpUrl = "http://example.com/plain/" + unique();
        var upperUrl = "HTTPS://EXAMPLE.COM/upper/" + unique();
        for (var url : List.of(httpUrl, upperUrl)) {
            var code = createLink(url);
            var response = get("/r/" + code);
            assertEquals(302, response.statusCode(), url);
            assertEquals(url, response.headers().firstValue("Location").orElseThrow());
        }
    }

    @Test
    void urlOfExactly2048CharactersIsAccepted() throws Exception {
        var url = "https://example.com/" + "a".repeat(2028);
        assertEquals(2048, url.length());
        var code = createLink(url);

        var response = get("/r/" + code);

        assertEquals(302, response.statusCode());
        assertEquals(url, response.headers().firstValue("Location").orElseThrow());
    }

    @Test
    void invalidCreateRequestsReturn400WithErrorOnly() throws Exception {
        var tooLong = "https://example.com/" + "a".repeat(2029);
        assertEquals(2049, tooLong.length());
        List<String> bodies = List.of(
                "",
                "{",
                "[1,2]",
                "42",
                "{}",
                urlBody(null),
                urlBody(123),
                urlBody(List.of(1, 2)),
                urlBody("ftp://example.com/a"),
                urlBody("example.com"),
                urlBody("http://"),
                urlBody(""),
                urlBody("javascript:alert(1)"),
                urlBody(tooLong));
        for (int i = 0; i < bodies.size(); i++) {
            var response = post(bodies.get(i));
            assertEquals(400, response.statusCode(), "case " + i);
            assertJsonContentType(response);
            var node = MAPPER.readTree(response.body());
            assertTrue(node.has("error"), "case " + i);
            assertEquals(1, node.size(), "case " + i);
        }
    }

    @Test
    void unknownCodeReturns404OnBothGetEndpoints() throws Exception {
        var code = unusedCode();

        var redirect = get("/r/" + code);
        assertEquals(404, redirect.statusCode());
        assertTrue(MAPPER.readTree(redirect.body()).has("error"));

        var analytics = get("/api/links/" + code + "/analytics");
        assertEquals(404, analytics.statusCode());
        assertTrue(MAPPER.readTree(analytics.body()).has("error"));

        assertEquals(404, get("/api/links/" + code + "/analytics").statusCode());
    }

    @Test
    void malformedCodesReturn404OnBothGetEndpoints() throws Exception {
        for (var code : List.of("abc", "not-valid", "toolongcode123")) {
            assertEquals(404, get("/r/" + code).statusCode(), code);
            var analytics = get("/api/links/" + code + "/analytics");
            assertEquals(404, analytics.statusCode(), code);
            assertTrue(MAPPER.readTree(analytics.body()).has("error"), code);
        }
    }

    private String base() {
        return "http://localhost:" + port;
    }

    private HttpResponse<String> post(String body) throws Exception {
        var request = HttpRequest.newBuilder(URI.create(base() + "/api/links"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
        return CLIENT.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> get(String path) throws Exception {
        var request = HttpRequest.newBuilder(URI.create(base() + path)).GET().build();
        return CLIENT.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private String createLink(String url) throws Exception {
        var response = post(urlBody(url));
        assertEquals(201, response.statusCode());
        return MAPPER.readTree(response.body()).get("code").asString();
    }

    private long clicks(String code) throws Exception {
        var response = get("/api/links/" + code + "/analytics");
        assertEquals(200, response.statusCode());
        return MAPPER.readTree(response.body()).get("clicks").asLong();
    }

    private static String urlBody(Object url) {
        return MAPPER.writeValueAsString(Collections.singletonMap("url", url));
    }

    private static void assertJsonContentType(HttpResponse<String> response) {
        var contentType = response.headers().firstValue("Content-Type").orElse("");
        assertTrue(contentType.startsWith("application/json"), contentType);
    }

    private static String unique() {
        return UUID.randomUUID().toString();
    }

    private static String unusedCode() {
        return UUID.randomUUID().toString().replace("-", "").substring(0, 7);
    }
}

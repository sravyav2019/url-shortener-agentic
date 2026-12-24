package dev.sravyav.shortener;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

// Only one test here may POST over real HTTP, because it uses up the limit of the local address.
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@DirtiesContext
class RateLimitTest extends ApiTestSupport {
    @Autowired
    WebApplicationContext context;

    @Test
    void the61stCreateRequestInAMinuteIsRefused() throws Exception {
        // Rejected requests count towards the limit too.
        for (int i = 1; i <= 59; i++) {
            assertEquals(400, postUrl("ftp://example.com/" + i).statusCode(), "request " + i);
        }
        String url = uniqueUrl();
        String code = createCode(url);

        assertError(429, postUrl(uniqueUrl()));
        // The limit is checked before the body is read.
        assertError(429, postBody("{"));

        // X-Forwarded-For does not give the client a new identity.
        var spoofed = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/links"))
                .header("Content-Type", "application/json")
                .header("X-Forwarded-For", "203.0.113.99")
                .POST(HttpRequest.BodyPublishers.ofString(jsonFor(uniqueUrl())))
                .build();
        assertError(429, HTTP.send(spoofed, HttpResponse.BodyHandlers.ofString()));

        // Only creation is limited.
        assertRedirect(get("/r/" + code), url);
        assertEquals(1, clicks(code));
    }

    @Test
    void eachClientHasItsOwnLimit() throws Exception {
        MockMvc mvc = MockMvcBuilders.webAppContextSetup(context).build();
        for (int i = 1; i <= 60; i++) {
            assertEquals(400, postFrom(mvc, "203.0.113.10", "ftp://example.com/" + i), "request " + i);
        }
        assertEquals(429, postFrom(mvc, "203.0.113.10", uniqueUrl()));
        assertEquals(201, postFrom(mvc, "203.0.113.11", uniqueUrl()));
    }

    private static int postFrom(MockMvc mvc, String address, String url) throws Exception {
        return mvc.perform(post("/api/links")
                        .with(request -> {
                            request.setRemoteAddr(address);
                            return request;
                        })
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jsonFor(url)))
                .andReturn()
                .getResponse()
                .getStatus();
    }
}

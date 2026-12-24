package dev.sravyav.shortener;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;

@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "app.base-url=https://short.example/")
@DirtiesContext
class BaseUrlTest extends ApiTestSupport {

    @Test
    void shortUrlUsesTheConfiguredBaseUrlWithoutADoubleSlash() throws Exception {
        var response = postUrl(uniqueUrl());
        assertEquals(201, response.statusCode(), response.body());
        var body = JSON.readTree(response.body());
        assertEquals("https://short.example/r/" + body.get("code").asString(), body.get("shortUrl").asString());
    }
}

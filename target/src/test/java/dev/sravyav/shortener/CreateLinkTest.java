package dev.sravyav.shortener;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;

// Keep this class below 60 POSTs in total: they share one rate limit window.
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@DirtiesContext
class CreateLinkTest extends ApiTestSupport {
    @Value("${app.base-url}")
    String baseUrl;

    @Test
    void returnsCodeAndShortUrlBuiltFromConfiguredBaseUrl() throws Exception {
        var response = postUrl(uniqueUrl());

        assertEquals(201, response.statusCode(), response.body());
        assertTrue(response.headers().firstValue("Content-Type").orElse("").startsWith("application/json"));
        var body = JSON.readTree(response.body());
        String code = body.get("code").asString();
        assertTrue(code.matches(CODE_PATTERN), code);
        String base = baseUrl;
        while (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        assertEquals(base + "/r/" + code, body.get("shortUrl").asString());
    }

    @Test
    void sameUrlGetsADifferentBase62CodeEachTime() throws Exception {
        String url = uniqueUrl();
        Set<String> codes = new HashSet<>();
        for (int i = 0; i < 20; i++) {
            String code = createCode(url);
            assertTrue(code.matches(CODE_PATTERN), code);
            codes.add(code);
        }
        assertEquals(20, codes.size());
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "http://example.com",
        "HTTPS://Example.com/x",
        "https://example.com:8443/a?b=c#d",
        "https://localhost.example.com/",
        "http://10.example.com/",
        "http://8.8.8.8/",
        "http://172.15.0.1/",
        "http://172.32.0.1/",
        "http://[2001:4860:4860::8888]/"
    })
    void acceptsPublicHttpAndHttpsUrls(String url) throws Exception {
        assertRedirect(get("/r/" + createCode(url)), url);
    }

    @Test
    void acceptsUrlOfExactly2048Characters() throws Exception {
        String url = urlOfLength(2048);
        assertRedirect(get("/r/" + createCode(url)), url);
    }

    @Test
    void rejectsUrlOf2049Characters() throws Exception {
        assertError(400, postUrl(urlOfLength(2049)));
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "",
        "{",
        "null",
        "{}",
        "{\"url\":null}",
        "{\"url\":\"\"}",
        "{\"url\":\"   \"}"
    })
    void rejectsMissingOrMalformedInput(String body) throws Exception {
        assertError(400, postBody(body));
    }

    private static String urlOfLength(int length) {
        String prefix = "https://example.com/";
        String url = prefix + "a".repeat(length - prefix.length());
        assertEquals(length, url.length());
        return url;
    }
}

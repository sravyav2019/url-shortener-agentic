package dev.sravyav.shortener;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;

// Keep this class below 60 POSTs in total: they share one rate limit window.
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@DirtiesContext
class RejectedUrlTest extends ApiTestSupport {

    @ParameterizedTest
    @ValueSource(strings = {
        "ftp://example.com/a",
        "file:///etc/passwd",
        "javascript:alert(1)",
        "mailto:someone@example.com",
        "//example.com/a",
        "example.com"
    })
    void rejectsOtherSchemes(String url) throws Exception {
        assertError(400, postUrl(url));
    }

    @ParameterizedTest
    @ValueSource(strings = {"http://", "http:///path", "https://exa mple.com/", "not a url"})
    void rejectsUnparseableUrlsAndMissingHosts(String url) throws Exception {
        assertError(400, postUrl(url));
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "http://localhost",
        "https://localhost:8080/a",
        "http://LOCALHOST/",
        "http://localhost./",
        "http://app.localhost/",
        "http://user@localhost/"
    })
    void rejectsLocalhost(String url) throws Exception {
        assertError(400, postUrl(url));
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "http://0.0.0.0/",
        "http://0.1.2.3/",
        "http://10.0.0.1/",
        "http://10.255.255.255/",
        "http://127.0.0.1:8080/",
        "http://127.8.9.10/",
        "http://169.254.169.254/",
        "http://172.16.0.1/",
        "http://172.31.255.255/",
        "http://192.168.0.1/",
        "https://192.168.255.255/"
    })
    void rejectsPrivateIpv4Addresses(String url) throws Exception {
        assertError(400, postUrl(url));
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "http://[::]/",
        "http://[::1]/",
        "http://[fe80::1]/",
        "http://[fec0::1]/",
        "http://[fc00::1]/",
        "http://[fd12:3456::1]/",
        "http://[::ffff:127.0.0.1]/",
        "http://[::ffff:10.0.0.1]/",
        "http://[::127.0.0.1]/"
    })
    void rejectsPrivateIpv6Addresses(String url) throws Exception {
        assertError(400, postUrl(url));
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "http://2130706433/",
        "http://0x7f000001/",
        "http://127.1/",
        "http://0177.0.0.1/"
    })
    void rejectsAlternativeNumericIpv4Forms(String url) throws Exception {
        assertError(400, postUrl(url));
    }
}

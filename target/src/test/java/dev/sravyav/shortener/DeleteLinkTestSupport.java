package dev.sravyav.shortener;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

/** Helpers for DELETE /api/links/{code}. */
abstract class DeleteLinkTestSupport extends UpdateExpiryTestSupport {
    static final String NOT_FOUND = "link not found";

    HttpResponse<String> delete(String code) throws IOException, InterruptedException {
        var request = HttpRequest.newBuilder(linkUri(code)).DELETE().build();
        return HTTP.send(request, HttpResponse.BodyHandlers.ofString());
    }

    HttpResponse<String> deleteWithBody(String code, String body) throws IOException, InterruptedException {
        var request = HttpRequest.newBuilder(linkUri(code))
                .header("Content-Type", "application/json")
                .method("DELETE", HttpRequest.BodyPublishers.ofString(body))
                .build();
        return HTTP.send(request, HttpResponse.BodyHandlers.ofString());
    }

    void deleteSuccessfully(String code) throws IOException, InterruptedException {
        assertDeleted(delete(code));
    }

    static void assertDeleted(HttpResponse<String> response) {
        assertEquals(204, response.statusCode(), response.body());
        assertEquals("", response.body());
    }

    static void assertNotFound(HttpResponse<String> response) {
        assertErrorMessage(404, NOT_FOUND, response);
    }

    /** Checks that no endpoint finds the link and that none of them recreates it. */
    void assertLinkIsGone(String code) throws IOException, InterruptedException {
        assertTrue(storedItem(code).isEmpty(), "the item must not be in the table");
        assertNotFound(get("/r/" + code));
        assertNotFound(get("/api/links/" + code + "/analytics"));
        assertNotFound(patchDays(code, "7"));
        assertNotFound(delete(code));
        assertTrue(storedItem(code).isEmpty(), "the item must not be recreated");
    }
}

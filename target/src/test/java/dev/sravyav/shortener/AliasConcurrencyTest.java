package dev.sravyav.shortener;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;

// Keep this class below 60 POSTs in total: they share one rate limit window.
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@DirtiesContext
class AliasConcurrencyTest extends AliasTestSupport {

    @Test
    void exactlyOneOfSeveralConcurrentClaimsSucceeds() throws Exception {
        int clients = 10;
        for (int round = 0; round < 5; round++) {
            String alias = freeAlias(16);
            CyclicBarrier start = new CyclicBarrier(clients);
            List<String> urls = new ArrayList<>();
            List<Callable<HttpResponse<String>>> tasks = new ArrayList<>();
            for (int i = 0; i < clients; i++) {
                String url = uniqueUrl();
                urls.add(url);
                tasks.add(() -> {
                    start.await(30, TimeUnit.SECONDS);
                    return postAlias(url, alias);
                });
            }

            List<String> winners = new ArrayList<>();
            try (var executor = Executors.newFixedThreadPool(clients)) {
                List<Future<HttpResponse<String>>> results = executor.invokeAll(tasks);
                for (int i = 0; i < clients; i++) {
                    HttpResponse<String> response = results.get(i).get();
                    if (response.statusCode() == 201) {
                        assertEquals(alias, JSON.readTree(response.body()).get("code").asString());
                        winners.add(urls.get(i));
                    } else {
                        assertErrorMessage(409, ALIAS_TAKEN, response);
                    }
                }
            }

            assertEquals(1, winners.size(), "round " + round);
            assertEquals(winners.get(0), storedItem(alias).get("url").s());
            for (String url : urls) {
                assertEquals(winners.contains(url) ? 1 : 0, storedLinksWithUrl(url));
            }
        }
    }
}

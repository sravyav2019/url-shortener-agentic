package dev.sravyav.shortener;

import java.util.Optional;
import org.springframework.stereotype.Service;

@Service
public class LinkService {
    private static final int MAX_ATTEMPTS = 5;
    private final LinkRepository repository;
    private final CodeGenerator codes;

    public LinkService(LinkRepository repository, CodeGenerator codes) {
        this.repository = repository;
        this.codes = codes;
    }

    /** Stores the url under a new code, retrying on collisions. Throws IllegalStateException if all attempts collide. */
    public String createLink(String url) {
        for (int attempt = 0; attempt < MAX_ATTEMPTS; attempt++) {
            String code = codes.generate();
            if (repository.putNew(code, url)) {
                return code;
            }
        }
        throw new IllegalStateException("could not generate a unique code");
    }

    public Optional<String> recordClick(String code) {
        return repository.recordClick(code);
    }

    public Optional<Long> findClicks(String code) {
        return repository.findClicks(code);
    }
}

package dev.sravyav.shortener;

import java.net.URI;
import java.net.URISyntaxException;
import org.springframework.stereotype.Component;

@Component
public class UrlValidator {
    static final int MAX_LENGTH = 2048;

    /** Returns an error message, or null when the url is acceptable. */
    public String validate(Object url) {
        if (url == null) return "url is required";
        if (!(url instanceof String text)) return "url must be a string";
        if (text.length() > MAX_LENGTH) return "url must be at most 2048 characters";
        URI uri;
        try {
            uri = new URI(text);
        } catch (URISyntaxException e) {
            return "url must be an absolute http or https URI";
        }
        String scheme = uri.getScheme();
        if (!uri.isAbsolute() || scheme == null
                || !(scheme.equalsIgnoreCase("http") || scheme.equalsIgnoreCase("https"))) {
            return "url must use the http or https scheme";
        }
        if (uri.getHost() == null) return "url must include a host";
        return null;
    }
}

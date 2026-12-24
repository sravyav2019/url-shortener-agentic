package dev.sravyav.shortener;

import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.UnknownHostException;
import java.util.Arrays;
import java.util.Locale;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/** Checks submitted URLs without ever resolving a host name through DNS. */
@Component
public class UrlValidator {
    static final int MAX_LENGTH = 2048;

    private static final Pattern NUMERIC_LABEL = Pattern.compile("[0-9]+|0x[0-9a-f]*");
    private static final Pattern IPV4_PART = Pattern.compile("0|[1-9][0-9]{0,2}");

    public void validate(String url) {
        if (url == null || url.isBlank()) {
            throw new InvalidUrlException("url is required");
        }
        if (url.length() > MAX_LENGTH) {
            throw new InvalidUrlException("url must not be longer than " + MAX_LENGTH + " characters");
        }
        URI uri;
        try {
            uri = new URI(url);
        } catch (URISyntaxException e) {
            throw new InvalidUrlException("url is not valid");
        }
        String scheme = uri.getScheme();
        if (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme)) {
            throw new InvalidUrlException("url must use http or https");
        }
        if (uri.getHost() == null) {
            throw new InvalidUrlException("url must have a valid host");
        }
        validateHost(uri.getHost().toLowerCase(Locale.ROOT));
    }

    private static void validateHost(String rawHost) {
        String host = rawHost.endsWith(".") ? rawHost.substring(0, rawHost.length() - 1) : rawHost;
        if (host.equals("localhost") || host.endsWith(".localhost")) {
            throw new InvalidUrlException("url must not point to localhost");
        }
        if (host.startsWith("[")) {
            if (host.contains("%")) {
                throw new InvalidUrlException("url must not contain an IPv6 zone identifier");
            }
            rejectIfBlocked(host);
            return;
        }
        // A numeric last label means an IPv4 address, possibly in a shortened, octal or hex form.
        String lastLabel = host.substring(host.lastIndexOf('.') + 1);
        if (NUMERIC_LABEL.matcher(lastLabel).matches()) {
            if (!isStrictIpv4(host)) {
                throw new InvalidUrlException("url must use a plain dotted decimal IPv4 address");
            }
            rejectIfBlocked(host);
        }
    }

    private static boolean isStrictIpv4(String host) {
        String[] parts = host.split("[.]", -1);
        if (parts.length != 4) {
            return false;
        }
        for (String part : parts) {
            if (!IPV4_PART.matcher(part).matches() || Integer.parseInt(part) > 255) {
                return false;
            }
        }
        return true;
    }

    /** Must only be called with an IP literal, for which getByName does no DNS lookup. */
    private static void rejectIfBlocked(String literal) {
        boolean blocked;
        try {
            blocked = isBlocked(InetAddress.getByName(literal));
        } catch (UnknownHostException e) {
            throw new InvalidUrlException("url must have a valid host");
        }
        if (blocked) {
            throw new InvalidUrlException("url must not point to a private address");
        }
    }

    private static boolean isBlocked(InetAddress address) throws UnknownHostException {
        if (address.isLoopbackAddress() || address.isAnyLocalAddress()
                || address.isLinkLocalAddress() || address.isSiteLocalAddress()) {
            return true;
        }
        byte[] bytes = address.getAddress();
        if (address instanceof Inet4Address) {
            return bytes[0] == 0;
        }
        if ((bytes[0] & 0xfe) == 0xfc) {
            return true;
        }
        // IPv4-mapped addresses were already converted to IPv4 by InetAddress; compatible ones were not.
        return address instanceof Inet6Address ipv6
                && ipv6.isIPv4CompatibleAddress()
                && isBlocked(InetAddress.getByAddress(Arrays.copyOfRange(bytes, 12, 16)));
    }
}

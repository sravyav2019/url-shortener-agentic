package dev.sravyav.shortener;

/** Thrown when a submitted expiresInDays is not acceptable. The message is returned to the client. */
public class InvalidExpiryException extends RuntimeException {
    public InvalidExpiryException(String message) {
        super(message);
    }
}

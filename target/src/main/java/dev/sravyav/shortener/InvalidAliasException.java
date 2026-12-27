package dev.sravyav.shortener;

/** Thrown when a submitted alias is not acceptable. The message is returned to the client. */
public class InvalidAliasException extends RuntimeException {
    public InvalidAliasException(String message) {
        super(message);
    }
}

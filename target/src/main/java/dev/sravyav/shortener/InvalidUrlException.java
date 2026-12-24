package dev.sravyav.shortener;

/** Thrown when a submitted URL cannot be shortened. The message is returned to the client. */
public class InvalidUrlException extends RuntimeException {
    public InvalidUrlException(String message) {
        super(message);
    }
}

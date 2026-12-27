package dev.sravyav.shortener;

/** Thrown when a submitted user name or email is not acceptable. The message is returned to the client. */
public class InvalidUserException extends RuntimeException {
    public InvalidUserException(String message) {
        super(message);
    }
}

package dev.sravyav.shortener;

import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/** Checks a user's name and email in plain code. */
@Component
public class UserValidator {
    static final String BODY_MESSAGE = "request body must be a JSON object with name and email";
    static final String NAME_MESSAGE = "name must be a non-blank string";
    static final String EMAIL_MESSAGE = "email must be a valid email address";

    /** A name and email that have passed the checks. */
    public record UserInput(String name, String email) {}

    public UserInput parse(JsonNode body) {
        if (body == null || !body.isObject()) {
            throw new InvalidUserException(BODY_MESSAGE);
        }
        String name = stringField(body, "name", NAME_MESSAGE);
        String email = stringField(body, "email", EMAIL_MESSAGE);
        if (!isEmail(email)) {
            throw new InvalidUserException(EMAIL_MESSAGE);
        }
        return new UserInput(name, email);
    }

    private static String stringField(JsonNode body, String field, String message) {
        JsonNode node = body.get(field);
        if (node == null || !node.isString() || node.stringValue().isBlank()) {
            throw new InvalidUserException(message);
        }
        return node.stringValue();
    }

    /** Checks the shape only: exactly one '@', non-blank local and domain parts, and no whitespace. */
    static boolean isEmail(String email) {
        int at = email.indexOf('@');
        if (at < 0 || at != email.lastIndexOf('@')) {
            return false;
        }
        String local = email.substring(0, at);
        String domain = email.substring(at + 1);
        return !local.isBlank()
                && !domain.isBlank()
                && email.chars().noneMatch(c -> Character.isWhitespace(c));
    }
}

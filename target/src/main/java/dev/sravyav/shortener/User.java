package dev.sravyav.shortener;

/** A stored user. createdAt is an ISO-8601 UTC instant in whole seconds, set at creation. */
public record User(String userId, String name, String email, String createdAt) {}

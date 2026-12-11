package com.course.waitinglist.service;

/** Business-rule failure carrying a stable code and an HTTP-friendly status. */
public class RegistrationException extends RuntimeException {
    /** Failure category; {@code status} is the HTTP status the web layer maps it to. */
    public enum Type {
        INVALID_REQUEST(400), NOT_FOUND(404), CONFLICT(409), INELIGIBLE(422);

        public final int status;

        Type(int status) { this.status = status; }
    }

    private final Type type;

    public RegistrationException(Type type, String message) {
        super(message);
        this.type = type;
    }

    public Type type() { return type; }
}

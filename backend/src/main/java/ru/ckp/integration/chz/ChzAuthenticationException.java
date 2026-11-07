package ru.ckp.integration.chz;

/** Sanitized authentication failure; denied distinguishes access rejection from unavailability. */
public final class ChzAuthenticationException extends RuntimeException {
    private final boolean denied;

    public ChzAuthenticationException(String reason, boolean denied) {
        super(reason);
        this.denied = denied;
    }

    public boolean denied() {
        return denied;
    }
}

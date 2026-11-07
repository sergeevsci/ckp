package ru.ckp.integration.chz;

/** Tenant-scoped tokens obtained from trusted configuration; tokens must never be logged. */
public interface TokenProvider {
    String token(AccessContext context) throws ChzAuthenticationException;

    void invalidate(AccessContext context);
}

package ru.ckp.integration.chz;

/**
 * External UKЭП signing boundary. Return attached signature in base64 for the original challenge
 * string, without changing it. Implementations own key access; this module stores no private keys.
 */
@FunctionalInterface
public interface ChzSigner {
    String sign(AccessContext context, TenantCredentials credentials, String challenge)
            throws ChzAuthenticationException;
}

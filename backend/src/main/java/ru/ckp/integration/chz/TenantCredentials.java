package ru.ckp.integration.chz;

/** Server-configured INN and opaque reference to an external signing key; contains no private key. */
public record TenantCredentials(String inn, String signingKeyReference) {
}

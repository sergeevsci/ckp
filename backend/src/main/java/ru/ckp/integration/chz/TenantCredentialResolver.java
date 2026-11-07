package ru.ckp.integration.chz;

import java.util.Optional;
import java.util.UUID;

/** Resolves credentials from trusted environment/secret-store configuration by organization ID. */
@FunctionalInterface
public interface TenantCredentialResolver {
    Optional<TenantCredentials> resolve(UUID organizationId);
}

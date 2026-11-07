package ru.ckp.integration.chz;

import java.util.UUID;

/** Trusted application tenant context; obtain it from server-side authorization, never request credentials. */
public record AccessContext(UUID organizationId, String inn) {
}

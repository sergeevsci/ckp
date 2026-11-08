/**
 * Stage-one marking-code evidence integration. The application supplies a trusted tenant
 * {@link ru.ckp.integration.chz.AccessContext} and normalized identities; it remains responsible
 * for shipment/GTIN/status/batch decisions. UNKNOWN, UNAVAILABLE and DENIED must not be accepted
 * as successful verification. Even AVAILABLE evidence can have a non-shippable status or wrong GTIN.
 *
 * <p>Configuration: {@code ckp.chz.mode=MOCK} (default) or {@code LIVE},
 * {@code ckp.chz.base-url=https://host/api/v3/true-api/},
 * {@code ckp.chz.connect-timeout=3s}, {@code ckp.chz.request-timeout=10s},
 * {@code ckp.chz.max-retries=2} (0..3 retries per HTTP request).
 * HTTP responses are limited to 8 MiB of received body bytes, including chunked transfers;
 * oversized responses cancel the HTTP subscription and produce UNAVAILABLE evidence.
 * A code-information response may contain at most 1000 items.
 *
 * <p>LIVE has no built-in credentials or signer. Register a
 * {@link ru.ckp.integration.chz.TenantCredentialResolver} backed by trusted environment/secret-store
 * configuration and a {@link ru.ckp.integration.chz.ChzSigner} backed by an external UKЭП signer,
 * or provide a tenant-aware {@link ru.ckp.integration.chz.TokenProvider}. Never populate them from
 * request payloads. No private keys, token values or upstream response bodies are persisted/logged
 * by this module. Authentication uses a requested UUID token ({@code unitedToken=true}) and
 * handles both {@code uuidToken} and the documented legacy {@code token} response field.
 */
package ru.ckp.integration.chz;

package ru.ckp.integration.chz;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.http.HttpResponse;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

/**
 * Implements GET auth/key then POST auth/simpleSignIn with an externally generated attached
 * signature. Tokens are cached by organization and INN, expire early, and are invalidated on 401.
 * No requests are made without matching server-configured tenant credentials.
 */
public final class TrueApiTokenProvider implements TokenProvider {
    private final TrueApiTransport transport;
    private final ObjectMapper mapper;
    private final TenantCredentialResolver credentials;
    private final ChzSigner signer;
    private final Clock clock;
    private final Map<AccessContext, CachedToken> tokens = new HashMap<>();

    public TrueApiTokenProvider(ChzProperties properties, ObjectMapper mapper,
                                TenantCredentialResolver credentials, ChzSigner signer) {
        this(new TrueApiTransport(properties, false), mapper, credentials, signer);
    }

    TrueApiTokenProvider(TrueApiTransport transport, ObjectMapper mapper,
                         TenantCredentialResolver credentials, ChzSigner signer) {
        this(transport, mapper, credentials, signer, Clock.systemUTC());
    }

    TrueApiTokenProvider(TrueApiTransport transport, ObjectMapper mapper,
                         TenantCredentialResolver credentials, ChzSigner signer, Clock clock) {
        this.transport = transport;
        this.mapper = mapper;
        this.credentials = credentials;
        this.signer = signer;
        this.clock = clock;
    }

    @Override
    public synchronized String token(AccessContext context) {
        if (context == null || context.organizationId() == null || context.inn() == null) {
            throw new ChzAuthenticationException("CHZ_TENANT_CONTEXT_REQUIRED", true);
        }
        TenantCredentials configured = credentials.resolve(context.organizationId())
                .orElseThrow(() -> new ChzAuthenticationException("CHZ_CREDENTIALS_NOT_CONFIGURED", false));
        if (configured.inn() == null || !configured.inn().matches("[0-9]{10}|[0-9]{12}")
                || !configured.inn().equals(context.inn())) {
            throw new ChzAuthenticationException("CHZ_TENANT_CREDENTIAL_MISMATCH", true);
        }
        if (configured.signingKeyReference() == null || configured.signingKeyReference().isBlank()
                || !transport.configured()) {
            throw new ChzAuthenticationException("CHZ_AUTH_NOT_CONFIGURED", false);
        }
        Instant now = clock.instant();
        tokens.values().removeIf(cached -> !cached.expiresAt().isAfter(now.plusSeconds(30)));
        CachedToken cached = tokens.get(context);
        if (cached != null && cached.credentials().equals(configured)) {
            return cached.value();
        }
        tokens.remove(context);
        try {
            JsonNode challenge = successful(transport.send("auth/key", null, null));
            String uuid = text(challenge, "uuid");
            String data = text(challenge, "data");
            if (uuid == null || data == null) {
                throw new ChzAuthenticationException("CHZ_INVALID_AUTH_CHALLENGE", false);
            }
            String signature = signer.sign(context, configured, data);
            if (signature == null || signature.isBlank()) {
                throw new ChzAuthenticationException("CHZ_SIGNER_UNAVAILABLE", false);
            }
            String body = mapper.writeValueAsString(Map.of("uuid", uuid, "data", signature,
                    "inn", configured.inn(), "unitedToken", true));
            JsonNode authenticated = successful(transport.send("auth/simpleSignIn", body, null));
            String value = Optional.ofNullable(text(authenticated, "uuidToken"))
                    .orElseGet(() -> text(authenticated, "token"));
            if (value == null || !value.matches("[A-Za-z0-9._~+/=-]+")) {
                throw new ChzAuthenticationException("CHZ_INVALID_AUTH_TOKEN", false);
            }
            Instant expiresAt = now.plus(10, ChronoUnit.HOURS);
            String expiry = text(authenticated, "expireDate");
            if (expiry != null) {
                Instant suppliedExpiry = Instant.parse(expiry);
                if (suppliedExpiry.isBefore(expiresAt)) {
                    expiresAt = suppliedExpiry;
                }
            }
            if (!expiresAt.isAfter(clock.instant().plusSeconds(30))) {
                throw new ChzAuthenticationException("CHZ_EXPIRED_AUTH_TOKEN", false);
            }
            tokens.put(context, new CachedToken(value, expiresAt, configured));
            return value;
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new ChzAuthenticationException("CHZ_AUTH_INTERRUPTED", false);
        } catch (IOException | IllegalArgumentException | java.time.format.DateTimeParseException exception) {
            throw new ChzAuthenticationException("CHZ_AUTH_UNAVAILABLE", false);
        }
    }

    @Override
    public synchronized void invalidate(AccessContext context) {
        tokens.remove(context);
    }

    private JsonNode successful(HttpResponse<String> response) throws IOException {
        if (response.statusCode() == 401 || response.statusCode() == 403) {
            throw new ChzAuthenticationException("CHZ_AUTH_DENIED", true);
        }
        if (response.statusCode() != 200) {
            throw new ChzAuthenticationException("CHZ_AUTH_UNAVAILABLE", false);
        }
        JsonNode value = mapper.readTree(response.body());
        if (value == null || !value.isObject()) {
            throw new ChzAuthenticationException("CHZ_INVALID_AUTH_RESPONSE", false);
        }
        String code = text(value, "code");
        if (code != null || text(value, "error_message") != null) {
            throw new ChzAuthenticationException("CHZ_AUTH_REJECTED", "401".equals(code) || "403".equals(code));
        }
        return value;
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value != null && value.isValueNode() && !value.isNull() && !value.asText().isBlank()
                ? value.asText() : null;
    }

    private record CachedToken(String value, Instant expiresAt, TenantCredentials credentials) {
        @Override
        public String toString() {
            return "CachedToken[REDACTED]";
        }
    }
}

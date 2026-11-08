package ru.ckp.integration.chz;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class TrueApiTokenProviderTest {
    private final ObjectMapper mapper = new ObjectMapper();
    private final AccessContext tenant = new AccessContext(UUID.randomUUID(), "7701234567");
    private final TenantCredentials credentials = new TenantCredentials(tenant.inn(), "hsm:key-reference");
    private final TenantCredentialResolver resolver = mock(TenantCredentialResolver.class);
    private final ChzSigner signer = mock(ChzSigner.class);
    private LocalTrueApiServer server;

    @BeforeEach
    void start() throws Exception {
        server = new LocalTrueApiServer();
        when(resolver.resolve(tenant.organizationId())).thenReturn(Optional.of(credentials));
        when(signer.sign(any(), any(), anyString())).thenReturn("c2lnbmF0dXJl");
        server.handler = request -> request.path().endsWith("auth/key")
                ? new LocalTrueApiServer.Reply(200, "{\"uuid\":\"7052bf68-01e2-48bc-a17b-13fd9f2b5eae\",\"data\":\"original challenge\"}")
                : new LocalTrueApiServer.Reply(200, "{\"uuidToken\":\"tenant-token\",\"token\":\"legacy-token\",\"expireDate\":\""
                        + Instant.now().plusSeconds(3600) + "\"}");
    }

    @AfterEach
    void stop() {
        server.close();
    }

    @Test
    void signsOriginalChallengeAndSendsDocumentedUuidTokenPayload() throws Exception {
        TrueApiTokenProvider provider = provider();
        assertEquals("tenant-token", provider.token(tenant));
        assertEquals("tenant-token", provider.token(tenant));
        assertEquals(2, server.requests.size());
        LocalTrueApiServer.Request challenge = server.requests.get(0);
        assertEquals("GET", challenge.method());
        assertEquals("/api/v3/true-api/auth/key", challenge.path());
        assertNull(challenge.authorization());
        verify(signer).sign(tenant, credentials, "original challenge");
        LocalTrueApiServer.Request signIn = server.requests.get(1);
        assertEquals("POST", signIn.method());
        assertEquals("/api/v3/true-api/auth/simpleSignIn", signIn.path());
        assertNull(signIn.authorization());
        JsonNode payload = mapper.readTree(signIn.body());
        assertEquals("7052bf68-01e2-48bc-a17b-13fd9f2b5eae", payload.path("uuid").asText());
        assertEquals("c2lnbmF0dXJl", payload.path("data").asText());
        assertEquals(tenant.inn(), payload.path("inn").asText());
        assertTrue(payload.path("unitedToken").asBoolean());
        assertFalse(signIn.body().contains("hsm:key-reference"));
    }

    @Test
    void keepsTokensSeparateEvenForOrganizationsSharingAnInn() {
        AccessContext other = new AccessContext(UUID.randomUUID(), tenant.inn());
        when(resolver.resolve(other.organizationId())).thenReturn(Optional.of(new TenantCredentials(other.inn(), "other-key")));
        AtomicInteger issued = new AtomicInteger();
        server.handler = request -> request.path().endsWith("auth/key")
                ? new LocalTrueApiServer.Reply(200, "{\"uuid\":\"challenge-id\",\"data\":\"challenge\"}")
                : new LocalTrueApiServer.Reply(200, "{\"token\":\"token-" + issued.incrementAndGet() + "\"}");
        TrueApiTokenProvider provider = provider();
        assertEquals("token-1", provider.token(tenant));
        assertEquals("token-2", provider.token(other));
        provider.invalidate(tenant);
        assertEquals("token-2", provider.token(other));
        assertEquals("token-3", provider.token(tenant));
        assertEquals(6, server.requests.size());
    }

    @Test
    void checksTenantBindingBeforeUsingCachedToken() {
        TrueApiTokenProvider provider = provider();
        provider.token(tenant);
        AccessContext forged = new AccessContext(tenant.organizationId(), "7801234567");
        ChzAuthenticationException failure = assertThrows(ChzAuthenticationException.class, () -> provider.token(forged));
        assertTrue(failure.denied());
        assertEquals(2, server.requests.size());
    }

    @Test
    void rechecksCredentialPresenceBeforeReturningCachedToken() {
        TrueApiTokenProvider provider = provider();
        provider.token(tenant);
        when(resolver.resolve(tenant.organizationId())).thenReturn(Optional.empty());
        ChzAuthenticationException failure = assertThrows(ChzAuthenticationException.class, () -> provider.token(tenant));
        assertFalse(failure.denied());
        assertEquals(2, server.requests.size());
    }

    @Test
    void credentialRotationRequiresNewAuthentication() {
        TrueApiTokenProvider provider = provider();
        provider.token(tenant);
        TenantCredentials rotated = new TenantCredentials(tenant.inn(), "rotated-key-reference");
        when(resolver.resolve(tenant.organizationId())).thenReturn(Optional.of(rotated));
        provider.token(tenant);
        assertEquals(4, server.requests.size());
        verify(signer).sign(tenant, rotated, "original challenge");
    }

    @Test
    void missingTenantCredentialsMakesNoHttpRequests() {
        when(resolver.resolve(tenant.organizationId())).thenReturn(Optional.empty());
        ChzAuthenticationException failure = assertThrows(ChzAuthenticationException.class, () -> provider().token(tenant));
        assertFalse(failure.denied());
        assertTrue(server.requests.isEmpty());
        verifyNoInteractions(signer);
    }

    @Test
    void missingSigningKeyReferenceMakesNoHttpRequests() {
        when(resolver.resolve(tenant.organizationId())).thenReturn(Optional.of(new TenantCredentials(tenant.inn(), "")));
        assertThrows(ChzAuthenticationException.class, () -> provider().token(tenant));
        assertTrue(server.requests.isEmpty());
    }

    @Test
    void auth403IsDeniedAndResponseDetailsAreNotExposed() {
        server.handler = request -> new LocalTrueApiServer.Reply(403, "{\"error_message\":\"secret-details\"}");
        ChzAuthenticationException failure = assertThrows(ChzAuthenticationException.class, () -> provider().token(tenant));
        assertTrue(failure.denied());
        assertEquals("CHZ_AUTH_DENIED", failure.getMessage());
        assertEquals(1, server.requests.size());
    }

    @Test
    void refusesExpiredMalformedAndMissingTokens() {
        for (Map<String, String> response : java.util.List.of(
                Map.of("uuidToken", "expired-token", "expireDate", Instant.now().minusSeconds(1).toString()),
                Map.of("uuidToken", "bad-token", "expireDate", "not-a-date"),
                Map.of("uuidToken", "injected\r\nHeader: value"),
                Map.of("error_message", "secret-details"))) {
            server.handler = request -> {
                try {
                    return new LocalTrueApiServer.Reply(200, mapper.writeValueAsString(request.path().endsWith("auth/key")
                            ? Map.of("uuid", "challenge-id", "data", "challenge") : response));
                } catch (Exception exception) {
                    throw new AssertionError(exception);
                }
            };
            ChzAuthenticationException failure = assertThrows(ChzAuthenticationException.class, () -> provider().token(tenant));
            assertFalse(failure.denied());
            assertFalse(failure.getMessage().contains("secret-details"));
        }
    }

    @Test
    void expiresOnlyTheAffectedTenantTokenWithThirtySecondSafetyMargin() {
        AccessContext other = new AccessContext(UUID.randomUUID(), tenant.inn());
        when(resolver.resolve(other.organizationId())).thenReturn(Optional.of(new TenantCredentials(other.inn(), "other-key")));
        Instant start = Instant.parse("2030-01-01T00:00:00Z");
        Clock clock = mock(Clock.class);
        when(clock.instant()).thenReturn(start);
        AtomicInteger issued = new AtomicInteger();
        server.handler = request -> {
            if (request.path().endsWith("auth/key")) {
                return new LocalTrueApiServer.Reply(200, "{\"uuid\":\"challenge-id\",\"data\":\"challenge\"}");
            }
            int sequence = issued.incrementAndGet();
            Instant expiry = start.plusSeconds(sequence == 1 ? 60 : 3600);
            return new LocalTrueApiServer.Reply(200, "{\"uuidToken\":\"token-" + sequence
                    + "\",\"expireDate\":\"" + expiry + "\"}");
        };
        ChzProperties properties = new ChzProperties(ChzProperties.Mode.LIVE, server.baseUrl(),
                Duration.ofSeconds(1), Duration.ofSeconds(2), 0);
        TrueApiTokenProvider provider = new TrueApiTokenProvider(new TrueApiTransport(properties, true),
                mapper, resolver, signer, clock);
        assertEquals("token-1", provider.token(tenant));
        assertEquals("token-2", provider.token(other));
        when(clock.instant()).thenReturn(start.plusSeconds(29));
        assertEquals("token-1", provider.token(tenant));
        when(clock.instant()).thenReturn(start.plusSeconds(30));
        assertEquals("token-2", provider.token(other));
        assertEquals("token-3", provider.token(tenant));
        assertEquals(3, issued.get());
        assertEquals(6, server.requests.size());
    }

    @Test
    void rejectsOversizedAuthenticationResponseWithoutExposingBody() {
        server.handler = request -> new LocalTrueApiServer.Reply(200,
                "{\"uuid\":\"challenge-id\",\"data\":\"secret-challenge-" + "x".repeat(256) + "\"}",
                Map.of("Transfer-Encoding", "chunked"));
        ChzProperties properties = new ChzProperties(ChzProperties.Mode.LIVE, server.baseUrl(),
                Duration.ofSeconds(1), Duration.ofSeconds(2), 2);
        TrueApiTokenProvider provider = new TrueApiTokenProvider(new TrueApiTransport(properties, true, 128),
                mapper, resolver, signer);
        ChzAuthenticationException failure = assertThrows(ChzAuthenticationException.class, () -> provider.token(tenant));
        assertEquals("CHZ_AUTH_UNAVAILABLE", failure.getMessage());
        assertFalse(failure.denied());
        assertEquals(1, server.requests.size());
        verifyNoInteractions(signer);
    }

    @Test
    void doesNotFollowAuthenticationRedirect() {
        server.handler = request -> new LocalTrueApiServer.Reply(307, "{}",
                Map.of("Location", server.baseUrl().resolve("redirected").toString()));
        assertThrows(ChzAuthenticationException.class, () -> provider().token(tenant));
        assertEquals(1, server.requests.size());
        verifyNoInteractions(signer);
    }

    private TrueApiTokenProvider provider() {
        ChzProperties properties = new ChzProperties(ChzProperties.Mode.LIVE, server.baseUrl(),
                Duration.ofSeconds(1), Duration.ofSeconds(2), 0);
        return new TrueApiTokenProvider(new TrueApiTransport(properties, true), mapper, resolver, signer);
    }
}

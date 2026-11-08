package ru.ckp.integration.chz;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static ru.ckp.integration.chz.MockChzGatewayTest.query;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class TrueApiChzGatewayTest {
    private final ObjectMapper mapper = new ObjectMapper();
    private final AccessContext tenant = new AccessContext(UUID.randomUUID(), "7701234567");
    private final TokenProvider tokens = mock(TokenProvider.class);
    private LocalTrueApiServer server;

    @BeforeEach
    void start() throws Exception {
        server = new LocalTrueApiServer();
        when(tokens.token(any())).thenReturn("tenant-token");
    }

    @AfterEach
    void stop() {
        server.close();
    }

    @Test
    void sendsNormalizedIdentityAndMapsReorderedEvidenceWithoutInventingPartyNumber() throws Exception {
        CodeQuery first = query("DEMO0001");
        CodeQuery second = query("DEMO0002");
        server.handler = request -> reply(200, List.of(success(second.identity(), "party-42"), success(first.identity(), null)));
        List<CodeEvidence> result = gateway(0).check(tenant, List.of(first, second));
        assertEquals(List.of(first.identity(), second.identity()), result.stream().map(CodeEvidence::identity).toList());
        assertTrue(result.stream().allMatch(e -> e.outcome().equals("AVAILABLE") && e.source().equals("TRUE_API")));
        assertNull(result.get(0).partyNumber());
        assertEquals("party-42", result.get(1).partyNumber());
        assertEquals(MockChzGateway.DEMO_GTIN, result.get(0).gtin());
        assertEquals("INTRODUCED", result.get(0).status());
        LocalTrueApiServer.Request request = server.requests.getFirst();
        assertEquals("POST", request.method());
        assertEquals("/api/v3/true-api/cises/info", request.path());
        assertEquals("Bearer tenant-token", request.authorization());
        assertEquals(mapper.valueToTree(List.of(first.identity(), second.identity())), mapper.readTree(request.body()));
        assertEquals("LIVE", gateway(0).mode());
    }

    @Test
    void respectsPerCodeErrorsMissingCodesAndIncompleteEvidenceInHttp200() {
        List<CodeQuery> queries = IntStream.rangeClosed(1, 6).mapToObj(i -> query("S" + i)).toList();
        server.handler = request -> reply(200, List.of(success(queries.get(0).identity(), null),
                error(queries.get(1).identity(), "404"), error(queries.get(2).identity(), "504"),
                error(queries.get(3).identity(), "403"),
                Map.of("cisInfo", Map.of("requestedCis", queries.get(5).identity(), "gtin", MockChzGateway.DEMO_GTIN))));
        List<CodeEvidence> result = gateway(0).check(tenant, queries);
        assertEquals(List.of("AVAILABLE", "UNKNOWN", "UNAVAILABLE", "DENIED", "UNKNOWN", "UNAVAILABLE"),
                result.stream().map(CodeEvidence::outcome).toList());
        assertEquals("CHZ_MISSING_RESPONSE", result.get(4).reason());
        assertEquals("CHZ_INCOMPLETE_EVIDENCE", result.get(5).reason());
        assertTrue(result.stream().noneMatch(e -> "secret-upstream-detail".equals(e.reason())));
    }

    @Test
    void preservesUnknownCodeEvidenceReturnedWithHttp404() {
        CodeQuery code = query("NOT_FOUND");
        server.handler = request -> reply(404, List.of(error(code.identity(), "404")));
        assertEquals("UNKNOWN", gateway(0).check(tenant, List.of(code)).getFirst().outcome());
    }

    @Test
    void handlesSingleObjectResponseAndTreatsDuplicatesAsAmbiguous() {
        CodeQuery code = query("DEMO0001");
        server.handler = request -> reply(200, success(code.identity(), null));
        assertEquals("AVAILABLE", gateway(0).check(tenant, List.of(code)).getFirst().outcome());
        server.handler = request -> reply(200, List.of(success(code.identity(), null), success(code.identity(), null)));
        CodeEvidence result = gateway(0).check(tenant, List.of(code)).getFirst();
        assertEquals("UNAVAILABLE", result.outcome());
        assertEquals("CHZ_AMBIGUOUS_RESPONSE", result.reason());
    }

    @Test
    void ignoresUnrequestedRowsAndNeverUsesArrayPositionAsAnIdentity() {
        server.handler = request -> reply(200, List.of(success("other-identity", null),
                Map.of("cisInfo", Map.of("gtin", MockChzGateway.DEMO_GTIN, "status", "INTRODUCED"))));
        assertEquals("UNKNOWN", gateway(0).check(tenant, List.of(query("DEMO0001"))).getFirst().outcome());
    }

    @Test
    void splitsRequestsAt1000AndPreservesInputOrder() throws Exception {
        List<CodeQuery> queries = IntStream.range(0, 1001).mapToObj(i -> query("BATCH" + i)).toList();
        server.handler = request -> {
            try {
                List<Object> rows = new ArrayList<>();
                for (JsonNode identity : mapper.readTree(request.body())) {
                    rows.add(success(identity.asText(), null));
                }
                return reply(200, rows);
            } catch (Exception exception) {
                throw new AssertionError(exception);
            }
        };
        List<CodeEvidence> result = gateway(0).check(tenant, queries);
        assertEquals(1001, result.size());
        assertTrue(result.stream().allMatch(e -> e.outcome().equals("AVAILABLE")));
        assertEquals(queries.stream().map(CodeQuery::identity).toList(), result.stream().map(CodeEvidence::identity).toList());
        assertEquals(2, server.requests.size());
        assertEquals(1000, mapper.readTree(server.requests.get(0).body()).size());
        assertEquals(1, mapper.readTree(server.requests.get(1).body()).size());
        verify(tokens, times(1)).token(tenant);
    }

    @Test
    void invalidates401AndRefreshesOnlyOnceAcrossAllBatches() {
        when(tokens.token(tenant)).thenReturn("old-token", "new-token");
        server.handler = request -> reply(401, Map.of());
        List<CodeQuery> queries = IntStream.range(0, 1001).mapToObj(i -> query("BATCH" + i)).toList();
        List<CodeEvidence> result = gateway(0).check(tenant, queries);
        assertTrue(result.stream().allMatch(e -> e.outcome().equals("DENIED")));
        assertEquals(3, server.requests.size());
        assertEquals("Bearer old-token", server.requests.get(0).authorization());
        assertEquals("Bearer new-token", server.requests.get(1).authorization());
        verify(tokens, times(2)).token(tenant);
        verify(tokens, times(3)).invalidate(tenant);
    }

    @Test
    void refreshesOnPerCode401InsideHttp200() {
        CodeQuery code = query("DEMO0001");
        AtomicInteger calls = new AtomicInteger();
        server.handler = request -> reply(200, List.of(calls.getAndIncrement() == 0
                ? error(code.identity(), "401") : success(code.identity(), null)));
        when(tokens.token(tenant)).thenReturn("old-token", "new-token");
        assertEquals("AVAILABLE", gateway(0).check(tenant, List.of(code)).getFirst().outcome());
        verify(tokens).invalidate(tenant);
        verify(tokens, times(2)).token(tenant);
    }

    @Test
    void forbiddenIsDeniedWithoutRetryOrRefresh() {
        server.handler = request -> reply(403, Map.of());
        assertEquals("DENIED", gateway(3).check(tenant, List.of(query("DEMO0001"))).getFirst().outcome());
        assertEquals(1, server.requests.size());
        verify(tokens, never()).invalidate(any());
        verify(tokens).token(tenant);
    }

    @Test
    void retries429And5xxThenReturnsEvidence() {
        CodeQuery code = query("DEMO0001");
        AtomicInteger calls = new AtomicInteger();
        server.handler = request -> switch (calls.getAndIncrement()) {
            case 0 -> new LocalTrueApiServer.Reply(429, "{}", Map.of("Retry-After", "0"));
            case 1 -> reply(503, Map.of());
            default -> reply(200, List.of(success(code.identity(), null)));
        };
        assertEquals("AVAILABLE", gateway(2).check(tenant, List.of(code)).getFirst().outcome());
        assertEquals(3, calls.get());
    }

    @Test
    void capsRetriesAndDoesNotRetryOtherErrors() {
        server.handler = request -> reply(500, Map.of());
        assertEquals("UNAVAILABLE", gateway(1).check(tenant, List.of(query("DEMO0001"))).getFirst().outcome());
        assertEquals(2, server.requests.size());
        server.requests.clear();
        server.handler = request -> reply(400, Map.of());
        assertEquals("UNAVAILABLE", gateway(3).check(tenant, List.of(query("DEMO0001"))).getFirst().outcome());
        assertEquals(1, server.requests.size());
    }

    @Test
    void neverFollowsRedirectsOrForwardsTokenToRedirectTarget() {
        server.handler = request -> new LocalTrueApiServer.Reply(302, "{}",
                Map.of("Location", server.baseUrl().resolve("redirected").toString()));
        assertEquals("UNAVAILABLE", gateway(0).check(tenant, List.of(query("DEMO0001"))).getFirst().outcome());
        assertEquals(1, server.requests.size());
        assertEquals("/api/v3/true-api/cises/info", server.requests.getFirst().path());
    }

    @Test
    void malformedOrEmptyResponseNeverBecomesAvailable() {
        for (String body : List.of("not json", "", "null", "{}", "[]", "[null]")) {
            server.handler = request -> new LocalTrueApiServer.Reply(200, body);
            assertNotEquals("AVAILABLE", gateway(0).check(tenant, List.of(query("DEMO0001"))).getFirst().outcome());
        }
    }

    @Test
    void boundsActualResponseBytesForFixedLengthAndChunkedTransfers() {
        CodeQuery code = query("DEMO0001");
        String validBody = reply(200, List.of(success(code.identity(), null))).body();
        int limit = validBody.getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
        TrueApiChzGateway bounded = new TrueApiChzGateway(new TrueApiTransport(properties(2), true, limit), mapper, tokens);
        for (Map<String, String> headers : List.of(Map.<String, String>of(), Map.of("Transfer-Encoding", "chunked"))) {
            server.handler = request -> new LocalTrueApiServer.Reply(200, validBody, headers);
            assertEquals("AVAILABLE", bounded.check(tenant, List.of(code)).getFirst().outcome());
            server.requests.clear();
            // A single trailing whitespace byte makes the JSON valid but exceeds the byte limit.
            server.handler = request -> new LocalTrueApiServer.Reply(200, validBody + " ", headers);
            CodeEvidence result = bounded.check(tenant, List.of(code)).getFirst();
            assertEquals("UNAVAILABLE", result.outcome());
            assertEquals("CHZ_REQUEST_FAILED", result.reason());
            assertEquals(1, server.requests.size());
        }
    }

    @Test
    void rejectsTooManyResponseItemsBeforeRefreshingUnauthorizedEntries() {
        CodeQuery code = query("DEMO0001");
        List<Object> rows = new ArrayList<>();
        rows.add(success(code.identity(), null));
        IntStream.range(0, 1000).forEach(i -> rows.add(error("unrequested-" + i, "401")));
        server.handler = request -> reply(200, rows);
        CodeEvidence result = gateway(2).check(tenant, List.of(code)).getFirst();
        assertEquals("UNAVAILABLE", result.outcome());
        assertEquals("CHZ_TOO_MANY_RESPONSE_ITEMS", result.reason());
        assertEquals(1, server.requests.size());
        verify(tokens, never()).invalidate(any());
        verify(tokens).token(tenant);
    }

    @Test
    void preservesUnrecognizedStatusAsEvidenceForTheApplicationToAssess() {
        CodeQuery code = query("DEMO0001");
        server.handler = request -> reply(200, List.of(Map.of("cisInfo", Map.of(
                "requestedCis", code.identity(), "gtin", MockChzGateway.DEMO_GTIN, "status", "FUTURE_STATUS"))));
        CodeEvidence result = gateway(0).check(tenant, List.of(code)).getFirst();
        assertEquals("AVAILABLE", result.outcome());
        assertEquals("FUTURE_STATUS", result.status());
    }

    @Test
    void timesOutSlowRequests() {
        server.handler = request -> {
            try {
                Thread.sleep(1500);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
            }
            return reply(200, List.of(success(query("DEMO0001").identity(), null)));
        };
        TrueApiChzGateway gateway = new TrueApiChzGateway(server.baseUrl(), mapper, tokens,
                Duration.ofSeconds(1), Duration.ofMillis(100), 0, true);
        assertEquals("UNAVAILABLE", gateway.check(tenant, List.of(query("DEMO0001"))).getFirst().outcome());
    }

    @Test
    void missingEndpointAndMissingCredentialsNeverMakeHttpRequests() {
        ChzProperties unconfigured = new ChzProperties(ChzProperties.Mode.LIVE, null, null, null, null);
        assertEquals("UNAVAILABLE", new TrueApiChzGateway(unconfigured, mapper, tokens)
                .check(tenant, List.of(query("DEMO0001"))).getFirst().outcome());
        verify(tokens, never()).token(any());
        TrueApiTransport transport = new TrueApiTransport(properties(0), true);
        ChzSigner signer = mock(ChzSigner.class);
        TokenProvider realTokens = new TrueApiTokenProvider(transport, mapper, id -> Optional.empty(), signer);
        assertEquals("UNAVAILABLE", new TrueApiChzGateway(transport, mapper, realTokens)
                .check(tenant, List.of(query("DEMO0001"))).getFirst().outcome());
        assertTrue(server.requests.isEmpty());
        verifyNoInteractions(signer);
    }

    @Test
    void emptyRequestAndMissingTenantNeverObtainToken() {
        assertTrue(gateway(0).check(tenant, List.of()).isEmpty());
        assertEquals("DENIED", gateway(0).check(null, List.of(query("DEMO0001"))).getFirst().outcome());
        verify(tokens, never()).token(any());
        assertTrue(server.requests.isEmpty());
    }

    @Test
    void refusesUnsafeEndpointConfiguration() {
        assertThrows(IllegalArgumentException.class, () -> new TrueApiChzGateway(properties(0), mapper, tokens));
        for (String endpoint : List.of("http://example.org/api/v3/true-api/", "https://example.org/api/v2/true-api/",
                "https://user:password@example.org/api/v3/true-api/", "https://example.org/api/v3/true-api/?token=secret",
                "https://example.org/api/v3/true-api/#fragment")) {
            assertThrows(IllegalArgumentException.class, () -> new TrueApiChzGateway(URI.create(endpoint), mapper,
                    tokens, Duration.ofSeconds(1), Duration.ofSeconds(1), 0, true));
        }
    }

    private TrueApiChzGateway gateway(int retries) {
        return new TrueApiChzGateway(server.baseUrl(), mapper, tokens,
                Duration.ofSeconds(1), Duration.ofSeconds(2), retries, true);
    }

    private ChzProperties properties(int retries) {
        return new ChzProperties(ChzProperties.Mode.LIVE, server.baseUrl(), Duration.ofSeconds(1),
                Duration.ofSeconds(2), retries);
    }

    private LocalTrueApiServer.Reply reply(int status, Object body) {
        try {
            return new LocalTrueApiServer.Reply(status, mapper.writeValueAsString(body));
        } catch (Exception exception) {
            throw new AssertionError(exception);
        }
    }

    private static Map<String, Object> success(String identity, String party) {
        Map<String, Object> info = new java.util.HashMap<>();
        info.put("requestedCis", identity);
        info.put("cis", identity);
        info.put("gtin", MockChzGateway.DEMO_GTIN);
        info.put("status", "INTRODUCED");
        if (party != null) {
            info.put("partyNumber", party);
        }
        return Map.of("cisInfo", info);
    }

    private static Map<String, Object> error(String identity, String code) {
        return Map.of("cisInfo", Map.of("requestedCis", identity),
                "errorCode", code, "errorMessage", "secret-upstream-detail");
    }
}

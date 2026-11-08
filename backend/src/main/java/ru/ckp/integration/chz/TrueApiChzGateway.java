package ru.ckp.integration.chz;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** True API v3 evidence adapter; one result per input, in input order, in batches of at most 1000. */
public final class TrueApiChzGateway implements ChzGateway {
    private static final int BATCH_SIZE = 1000;
    private final TrueApiTransport transport;
    private final ObjectMapper mapper;
    private final TokenProvider tokens;

    public TrueApiChzGateway(ChzProperties properties, ObjectMapper mapper, TokenProvider tokens) {
        this(new TrueApiTransport(properties, false), mapper, tokens);
    }

    /** Explicit test-only constructor; HTTP is permitted only for numeric loopback addresses. */
    public TrueApiChzGateway(URI testBaseUrl, ObjectMapper mapper, TokenProvider tokens,
                             Duration connectTimeout, Duration requestTimeout, int maxRetries,
                             boolean allowLoopbackHttpForTests) {
        this(new TrueApiTransport(new ChzProperties(ChzProperties.Mode.LIVE, testBaseUrl,
                connectTimeout, requestTimeout, maxRetries), allowLoopbackHttpForTests), mapper, tokens);
    }

    TrueApiChzGateway(TrueApiTransport transport, ObjectMapper mapper, TokenProvider tokens) {
        this.transport = transport;
        this.mapper = mapper;
        this.tokens = tokens;
    }

    @Override
    public List<CodeEvidence> check(AccessContext context, List<CodeQuery> codes) {
        List<CodeQuery> requested = List.copyOf(codes);
        if (requested.isEmpty()) {
            return List.of();
        }
        if (!transport.configured()) {
            return failure(requested, "UNAVAILABLE", "CHZ_ENDPOINT_NOT_CONFIGURED");
        }
        if (context == null || context.organizationId() == null || context.inn() == null || context.inn().isBlank()) {
            return failure(requested, "DENIED", "CHZ_TENANT_CONTEXT_REQUIRED");
        }
        TokenState state;
        try {
            state = new TokenState(tokens.token(context));
        } catch (ChzAuthenticationException exception) {
            return authFailure(requested, exception);
        } catch (RuntimeException exception) {
            return failure(requested, "UNAVAILABLE", "CHZ_AUTH_UNAVAILABLE");
        }
        List<CodeEvidence> result = new ArrayList<>(requested.size());
        for (int start = 0; start < requested.size(); start += BATCH_SIZE) {
            List<CodeQuery> batch = requested.subList(start, Math.min(start + BATCH_SIZE, requested.size()));
            if (Thread.currentThread().isInterrupted()) {
                result.addAll(failure(batch, "UNAVAILABLE", "CHZ_INTERRUPTED"));
            } else {
                result.addAll(checkBatch(context, batch, state));
            }
        }
        return List.copyOf(result);
    }

    private List<CodeEvidence> checkBatch(AccessContext context, List<CodeQuery> batch, TokenState state) {
        try {
            if (batch.stream().anyMatch(code -> code.identity() == null || code.identity().isBlank())) {
                return failure(batch, "UNAVAILABLE", "CHZ_INVALID_IDENTITY");
            }
            String body = mapper.writeValueAsString(batch.stream().map(CodeQuery::identity).toList());
            while (true) {
                if (state.value == null || state.value.isBlank()) {
                    return failure(batch, "UNAVAILABLE", "CHZ_AUTH_UNAVAILABLE");
                }
                HttpResponse<String> response = transport.send("cises/info", body, state.value);
                int status = response.statusCode();
                JsonNode root = null;
                if (status == 200 || status == 404) {
                    root = mapper.readTree(response.body());
                    if (root != null && root.isArray() && root.size() > BATCH_SIZE) {
                        return failure(batch, "UNAVAILABLE", "CHZ_TOO_MANY_RESPONSE_ITEMS");
                    }
                }
                boolean unauthorized = status == 401 || containsUnauthorized(root);
                if (unauthorized) {
                    tokens.invalidate(context);
                    if (!state.refreshed) {
                        state.refreshed = true;
                        state.value = null;
                        state.value = tokens.token(context);
                        continue;
                    }
                }
                if (status == 401 || status == 403) {
                    return failure(batch, "DENIED", "CHZ_ACCESS_DENIED");
                }
                if (status != 200 && status != 404) {
                    return failure(batch, "UNAVAILABLE", "CHZ_HTTP_" + status);
                }
                return parse(batch, root);
            }
        } catch (ChzAuthenticationException exception) {
            return authFailure(batch, exception);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            return failure(batch, "UNAVAILABLE", "CHZ_INTERRUPTED");
        } catch (IOException | RuntimeException exception) {
            return failure(batch, "UNAVAILABLE", "CHZ_REQUEST_FAILED");
        }
    }

    private List<CodeEvidence> parse(List<CodeQuery> batch, JsonNode root) {
        if (root == null || !(root.isArray() || root.isObject() && root.has("cisInfo"))) {
            return failure(batch, "UNAVAILABLE", "CHZ_INVALID_RESPONSE");
        }
        Map<String, JsonNode> byIdentity = new HashMap<>();
        Set<String> duplicates = new HashSet<>();
        for (JsonNode row : rows(root)) {
            JsonNode info = row.path("cisInfo");
            String identity = text(info, "requestedCis");
            if (identity == null) {
                identity = text(info, "cis");
            }
            if (identity != null && byIdentity.putIfAbsent(identity, row) != null) {
                duplicates.add(identity);
            }
        }
        Instant now = Instant.now();
        return batch.stream().map(query -> {
            String identity = query.identity();
            JsonNode row = byIdentity.get(identity);
            if (duplicates.contains(identity)) {
                return unavailable(identity, now, "CHZ_AMBIGUOUS_RESPONSE");
            }
            if (row == null) {
                return new CodeEvidence(identity, "TRUE_API", "UNKNOWN", null, null, null, now, "CHZ_MISSING_RESPONSE");
            }
            JsonNode info = row.path("cisInfo");
            String error = errorCode(row);
            if (error != null || text(row, "errorMessage") != null || text(row, "error_message") != null
                    || text(info, "errorMessage") != null || text(info, "error_message") != null) {
                String outcome = "404".equals(error) ? "UNKNOWN"
                        : "401".equals(error) || "403".equals(error) ? "DENIED" : "UNAVAILABLE";
                return new CodeEvidence(identity, "TRUE_API", outcome, null, null, null, now,
                        "404".equals(error) ? "CHZ_UNKNOWN_CODE" : "DENIED".equals(outcome)
                                ? "CHZ_ACCESS_DENIED" : "CHZ_CODE_ERROR");
            }
            String gtin = text(info, "gtin");
            String status = text(info, "status");
            if (gtin == null || status == null) {
                return unavailable(identity, now, "CHZ_INCOMPLETE_EVIDENCE");
            }
            return new CodeEvidence(identity, "TRUE_API", "AVAILABLE", gtin, status,
                    text(info, "partyNumber"), now, null);
        }).toList();
    }

    private static boolean containsUnauthorized(JsonNode root) {
        if (root == null) {
            return false;
        }
        for (JsonNode row : rows(root)) {
            if ("401".equals(errorCode(row))) {
                return true;
            }
        }
        return false;
    }

    private static Iterable<JsonNode> rows(JsonNode root) {
        return root.isArray() ? root : List.of(root);
    }

    private static String errorCode(JsonNode row) {
        String error = text(row, "errorCode");
        return error != null ? error : text(row.path("cisInfo"), "errorCode");
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value != null && value.isValueNode() && !value.isNull() && !value.asText().isBlank()
                ? value.asText() : null;
    }

    private static CodeEvidence unavailable(String identity, Instant now, String reason) {
        return new CodeEvidence(identity, "TRUE_API", "UNAVAILABLE", null, null, null, now, reason);
    }

    private static List<CodeEvidence> authFailure(List<CodeQuery> batch, ChzAuthenticationException exception) {
        return failure(batch, exception.denied() ? "DENIED" : "UNAVAILABLE",
                exception.denied() ? "CHZ_AUTH_DENIED" : "CHZ_AUTH_UNAVAILABLE");
    }

    private static List<CodeEvidence> failure(List<CodeQuery> batch, String outcome, String reason) {
        Instant now = Instant.now();
        return batch.stream().map(code -> new CodeEvidence(code.identity(), "TRUE_API", outcome,
                null, null, null, now, reason)).toList();
    }

    @Override
    public String mode() {
        return "LIVE";
    }

    private static final class TokenState {
        private String value;
        private boolean refreshed;

        private TokenState(String value) {
            this.value = value;
        }
    }
}

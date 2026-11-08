package ru.ckp.integration.chz;

import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.IntStream;

/** Closed synthetic fixture set; it never derives successful evidence from user-supplied GTIN. */
public final class MockChzGateway implements ChzGateway {
    public static final String DEMO_GTIN = "04601234567893";
    public static final String OTHER_GTIN = "04601234567909";
    private static final String PREFIX = "01" + DEMO_GTIN + "21";
    private static final Set<String> INTRODUCED = new HashSet<>(IntStream.rangeClosed(1, 65)
            .mapToObj(i -> PREFIX + String.format(Locale.ROOT, "DEMO%04d", i)).toList());

    @Override
    public List<CodeEvidence> check(AccessContext context, List<CodeQuery> codes) {
        Instant now = Instant.now();
        return codes.stream().map(code -> evidence(code.identity(), now)).toList();
    }

    private CodeEvidence evidence(String identity, Instant now) {
        if (INTRODUCED.contains(identity)) {
            // Explicit synthetic registry: 25 units in B-12, 40 units in B-15. Never infer from the request's batch.
            int index = Integer.parseInt(identity.substring(identity.length() - 4));
            return new CodeEvidence(identity, "MOCK", "AVAILABLE", DEMO_GTIN, "INTRODUCED", index <= 25 ? "B-12" : "B-15", now, null);
        }
        if ((PREFIX + "DEMO_BAD_STATUS").equals(identity)) {
            return new CodeEvidence(identity, "MOCK", "AVAILABLE", DEMO_GTIN, "EMITTED", "B-12", now, null);
        }
        if ((PREFIX + "DEMO_BAD_GTIN").equals(identity)) {
            return new CodeEvidence(identity, "MOCK", "AVAILABLE", OTHER_GTIN, "INTRODUCED", "B-12", now, null);
        }
        if ((PREFIX + "DEMO_UNAVAILABLE").equals(identity)) {
            return new CodeEvidence(identity, "MOCK", "UNAVAILABLE", null, null, null, now, "MOCK_UNAVAILABLE");
        }
        return new CodeEvidence(identity, "MOCK", "UNKNOWN", null, null, null, now, "MOCK_UNKNOWN_CODE");
    }

    @Override
    public String mode() {
        return "MOCK";
    }
}

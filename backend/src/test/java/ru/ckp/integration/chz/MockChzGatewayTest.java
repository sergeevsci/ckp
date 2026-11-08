package ru.ckp.integration.chz;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class MockChzGatewayTest {
    private final MockChzGateway gateway = new MockChzGateway();
    private final AccessContext tenant = new AccessContext(UUID.randomUUID(), "7701234567");

    @Test
    void supportsExactlyThe65IntroducedFixturesWithExplicitSyntheticBatches() {
        List<CodeQuery> queries = IntStream.rangeClosed(1, 65)
                .mapToObj(i -> query(String.format(Locale.ROOT, "DEMO%04d", i))).toList();
        List<CodeEvidence> evidence = gateway.check(tenant, queries);
        assertEquals(65, evidence.size());
        for (int i = 0; i < evidence.size(); i++) {
            CodeEvidence item = evidence.get(i);
            assertEquals(queries.get(i).identity(), item.identity());
            assertEquals("MOCK", item.source());
            assertEquals("AVAILABLE", item.outcome());
            assertEquals("INTRODUCED", item.status());
            assertEquals(MockChzGateway.DEMO_GTIN, item.gtin());
            assertEquals(i < 25 ? "B-12" : "B-15", item.partyNumber());
            assertNotNull(item.receivedAt());
        }
        assertEquals("MOCK", gateway.mode());
    }

    @Test
    void syntheticGtinsHaveValidCheckDigits() {
        for (String gtin : List.of(MockChzGateway.DEMO_GTIN, MockChzGateway.OTHER_GTIN)) {
            int sum = IntStream.range(0, 13).map(i -> (gtin.charAt(i) - '0') * (i % 2 == 0 ? 3 : 1)).sum();
            assertEquals((10 - sum % 10) % 10, gtin.charAt(13) - '0');
        }
    }

    @Test
    void representsBadStatusBadGtinAndUnavailableFixtures() {
        List<CodeEvidence> result = gateway.check(tenant, List.of(query("DEMO_BAD_STATUS"),
                query("DEMO_BAD_GTIN"), query("DEMO_UNAVAILABLE")));
        assertEquals("AVAILABLE", result.get(0).outcome());
        assertEquals("EMITTED", result.get(0).status());
        assertEquals("AVAILABLE", result.get(1).outcome());
        assertEquals(MockChzGateway.OTHER_GTIN, result.get(1).gtin());
        assertEquals("UNAVAILABLE", result.get(2).outcome());
        assertNull(result.get(2).status());
        assertEquals("B-12", result.get(0).partyNumber());
        assertEquals("B-12", result.get(1).partyNumber());
        assertNull(result.get(2).partyNumber());
    }

    @Test
    void doesNotTrustExpectedGtinRawOrRecognizableSerialOnAnUnrecognizedIdentity() {
        CodeQuery known = query("DEMO0001");
        List<CodeEvidence> result = gateway.check(tenant, List.of(query("DEMO0066"), query("DEMO0000"),
                new CodeQuery("01" + MockChzGateway.OTHER_GTIN + "21DEMO0001", known.raw(), MockChzGateway.DEMO_GTIN),
                new CodeQuery("invented", known.raw(), MockChzGateway.DEMO_GTIN),
                new CodeQuery(known.identity(), "unrelated", MockChzGateway.OTHER_GTIN)));
        assertTrue(result.subList(0, 4).stream().allMatch(item -> item.outcome().equals("UNKNOWN")));
        assertEquals(MockChzGateway.DEMO_GTIN, result.get(4).gtin());
    }

    static CodeQuery query(String serial) {
        String identity = "01" + MockChzGateway.DEMO_GTIN + "21" + serial;
        return new CodeQuery(identity, identity + "\u001d91scanner-crypto", MockChzGateway.DEMO_GTIN);
    }
}

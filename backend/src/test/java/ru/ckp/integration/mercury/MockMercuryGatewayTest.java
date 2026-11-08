package ru.ckp.integration.mercury;

import org.junit.jupiter.api.Test;
import java.time.Instant;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

class MockMercuryGatewayTest {
    @Test void allDocumentNumbersRemainUnknownAndExplicitlyMock() {
        var gateway=new MockMercuryGateway();
        Instant now=Instant.parse("2026-11-08T10:00:00Z");
        for (String number : new String[]{"DEMO_VALID","ACTIVE","REAL-123",""}) {
            var result=gateway.check(UUID.randomUUID(),number,now);
            assertEquals("UNKNOWN",result.status());
            assertEquals("MOCK",result.source());
            assertEquals(now,result.checkedAt());
        }
    }
}

package ru.ckp.integration.chz;

import java.time.Instant;

/**
 * Evidence for one requested identity. Source is MOCK or TRUE_API; outcome is AVAILABLE,
 * UNKNOWN, UNAVAILABLE or DENIED. AVAILABLE means data was received, not that the code is valid
 * for shipment. Missing fields (in particular partyNumber) remain null. Reason is a safe local
 * diagnostic code, never an upstream response body or a credential.
 */
public record CodeEvidence(String identity, String source, String outcome, String gtin,
                           String status, String partyNumber, Instant receivedAt, String reason) {
}

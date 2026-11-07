package ru.ckp.integration.mercury;

import java.time.Instant;
import java.util.UUID;

public interface MercuryGateway {
    record Result(String status,String source,String explanation,Instant checkedAt) {}
    Result check(UUID organizationId,String documentNumber,Instant now);
}

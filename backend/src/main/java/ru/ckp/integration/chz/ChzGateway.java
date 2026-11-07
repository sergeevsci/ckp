package ru.ckp.integration.chz;

import java.util.List;

/** Supplies evidence, not a shipment verdict; callers must validate GTIN, status and batch. */
public interface ChzGateway {
    List<CodeEvidence> check(AccessContext context, List<CodeQuery> codes);

    String mode();
}

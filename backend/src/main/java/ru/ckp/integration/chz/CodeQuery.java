package ru.ckp.integration.chz;

/** A normalized identity, original scanner input and expected GTIN. Only identity is sent to True API. */
public record CodeQuery(String identity, String raw, String expectedGtin) {
}

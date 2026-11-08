/**
 * Optional, locally checked manufacturer aggregation, not a universal legal KITU requirement.
 * Missing aggregation is NOT_APPLICABLE; partial declarations may leave independent marking codes.
 * Empty individual packages are business errors. An empty POST is rejected; GET without an import returns no packages.
 * Raw identifiers and repeated children are retained; package identifiers are never guessed to be GTIN or SSCC.
 * Local PASS is not True API confirmation, and packaging never changes the shipment codes' production batches.
 */
package ru.ckp.aggregation;

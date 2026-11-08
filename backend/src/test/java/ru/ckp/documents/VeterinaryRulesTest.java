package ru.ckp.documents;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import ru.ckp.catalog.CatalogService;
import ru.ckp.shipment.ShipmentService;
import ru.ckp.verification.Finding;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

class VeterinaryRulesTest {
    static final Instant NOW=Instant.parse("2026-11-08T10:00:00Z");
    static final LocalDate PRODUCTION=LocalDate.of(2026,11,1), EXPIRY=LocalDate.of(2026,12,1);
    static final ShipmentService.LineView LINE=line("SKU","BATCH","10","kg",PRODUCTION,EXPIRY);

    @Test void nonVeterinaryProductIsNotApplicableWithoutDocuments() {
        var findings=evaluate(List.of(LINE),List.of(product("SKU","kg",false)),List.of());
        assertEquals(1,findings.size());
        assertEquals("NOT_APPLICABLE",findings.getFirst().status());
    }
    @Test void requiredDocumentsMissingOrWrongBatchAreHoldAndUnknownCatalogIsIncomplete() {
        assertEquals("HOLD",rule(evaluate(List.of()),"VET_DOCUMENT").status());
        var wrong=doc("D1","SKU","OTHER","10","kg",PRODUCTION,EXPIRY);
        var findings=evaluate(List.of(wrong));
        assertEquals("HOLD",rule(findings,"VET_DOCUMENT").status());
        assertEquals("HOLD",rule(findings,"VET_DOCUMENT_MATCH").status());
        assertEquals("INCOMPLETE",evaluate(List.of(LINE),List.of(),List.of()).getFirst().status());
    }
    @Test void severalDocumentsAreSummedOnlyForMatchingSkuBatchAndUnit() {
        var first=doc("D1","SKU","BATCH","4.125","kg",PRODUCTION,EXPIRY);
        var second=doc("D2","SKU","BATCH","5.875","kg",PRODUCTION,EXPIRY);
        var otherSku=doc("D3","OTHER","BATCH","100","kg",PRODUCTION,EXPIRY);
        var otherBatch=doc("D4","SKU","OTHER","100","kg",PRODUCTION,EXPIRY);
        var findings=evaluate(List.of(first,second,otherSku,otherBatch));
        assertEquals("PASS",rule(findings,"VET_QUANTITY").status());
        assertEquals("PASS",rule(findings,"VET_DATES").status());
        assertEquals("INCOMPLETE",rule(findings,"VET_IMPORTED_STATUS").status());
        assertEquals("INCOMPLETE",rule(findings,"VET_PARTIES").status());
        assertTrue(rule(findings,"VET_PARTIES").explanation().contains("нет целевых идентификаторов"));
    }
    @ParameterizedTest @CsvSource({"9.999","10.001"})
    void quantityShortfallAndExcessAreHold(String quantity) {
        assertEquals("HOLD",rule(evaluate(List.of(doc("D1","SKU","BATCH",quantity,"kg",PRODUCTION,EXPIRY))),"VET_QUANTITY").status());
    }
    @ParameterizedTest @CsvSource({"10000,g","10000,grams","10,KG","10,pcs","10,l"})
    void neverGuessesUnitConversions(String quantity,String unit) {
        var finding=rule(evaluate(List.of(doc("D1","SKU","BATCH",quantity,unit,PRODUCTION,EXPIRY))),"VET_QUANTITY");
        assertEquals("INCOMPLETE",finding.status());
        assertTrue(finding.explanation().contains("преобразование не выполнялось"));
        assertTrue(finding.explanation().contains("только в kg: 0"));
    }
    @Test void matchingQuantityDoesNotHideAdditionalIncompatibleUnit() {
        var matching=doc("D1","SKU","BATCH","10","kg",PRODUCTION,EXPIRY);
        var other=doc("D2","SKU","BATCH","1000","g",PRODUCTION,EXPIRY);
        var finding=rule(evaluate(List.of(matching,other)),"VET_QUANTITY");
        assertEquals("INCOMPLETE",finding.status());
        assertTrue(finding.explanation().contains("только в kg: 10"));
    }
    @Test void catalogUnitMismatchIsIncompleteEvenWhenDocumentAndShipmentAgree() {
        var findings=evaluate(List.of(LINE),List.of(product("SKU","pcs",true)),List.of(doc("D","SKU","BATCH","10","kg",PRODUCTION,EXPIRY)));
        assertEquals("INCOMPLETE",rule(findings,"VET_QUANTITY").status());
    }
    @Test void sameBatchOnMultipleShipmentLinesIsComparedToCombinedQuantityOncePerLine() {
        var second=line("SKU","BATCH","5","kg",PRODUCTION,EXPIRY);
        var documents=List.of(doc("D","SKU","BATCH","15","kg",PRODUCTION,EXPIRY));
        var findings=evaluate(List.of(LINE,second),List.of(product("SKU","kg",true)),documents);
        assertTrue(findings.stream().filter(f -> f.ruleId().equals("VET_QUANTITY")).allMatch(f -> f.status().equals("PASS")));
        var reused=evaluate(List.of(LINE,second),List.of(product("SKU","kg",true)),List.of(doc("D","SKU","BATCH","10","kg",PRODUCTION,EXPIRY)));
        assertTrue(reused.stream().filter(f -> f.ruleId().equals("VET_QUANTITY")).allMatch(f -> f.status().equals("HOLD")));
    }
    @Test void oneDocumentCanCoverDifferentSkuBatchLinesWithoutCrossCounting() {
        var second=line("OTHER","SECOND","2","pcs",PRODUCTION,EXPIRY);
        var findings=evaluate(List.of(LINE,second),List.of(product("SKU","kg",true),product("OTHER","pcs",true)),
                List.of(doc("D","SKU","BATCH","10","kg",PRODUCTION,EXPIRY),doc("D","OTHER","SECOND","2","pcs",PRODUCTION,EXPIRY)));
        assertEquals(2,findings.stream().filter(f -> f.ruleId().equals("VET_QUANTITY") && f.status().equals("PASS")).count());
    }
    @Test void datesMustAgreeAndBeValidAtShippingAndCheckDate() {
        for (var invalid : List.of(
                doc("D","SKU","BATCH","10","kg",PRODUCTION.plusDays(1),EXPIRY),
                doc("D","SKU","BATCH","10","kg",PRODUCTION,EXPIRY.minusDays(1)),
                doc("D","SKU","BATCH","10","kg",LocalDate.of(2026,12,2),EXPIRY),
                doc("D","SKU","BATCH","10","kg",PRODUCTION,LocalDate.of(2026,11,7)))) {
            assertEquals("HOLD",rule(evaluate(List.of(invalid)),"VET_DATES").status());
        }
        var expiresBeforeShipping=line("SKU","BATCH","10","kg",PRODUCTION,LocalDate.of(2026,11,8));
        var document=doc("D","SKU","BATCH","10","kg",PRODUCTION,LocalDate.of(2026,11,8));
        assertEquals("HOLD",rule(evaluate(List.of(expiresBeforeShipping),List.of(product("SKU","kg",true)),List.of(document)),"VET_DATES").status());
    }
    @Test void missingDatesAndPartiesAreIncompleteNotPass() {
        var source=doc("D","SKU","BATCH","10","kg",null,null);
        var missing=new VeterinaryService.DocumentView(source.id(),source.documentId(),source.number(),source.batchNumber(),source.sku(),source.quantity(),
                source.unit(),null,null,null," ",null,null,"LIVE_VALID",source.source(),source.receivedAt(),"UNKNOWN");
        var findings=evaluate(List.of(missing));
        assertEquals("INCOMPLETE",rule(findings,"VET_DATES").status());
        assertEquals("INCOMPLETE",rule(findings,"VET_PARTIES").status());
        assertEquals("INCOMPLETE",rule(findings,"VET_IMPORTED_STATUS").status());
    }

    static List<Finding> evaluate(List<VeterinaryService.DocumentView> documents) {
        return evaluate(List.of(LINE),List.of(product("SKU","kg",true)),documents);
    }
    static List<Finding> evaluate(List<ShipmentService.LineView> lines,List<CatalogService.ProductView> products,List<VeterinaryService.DocumentView> documents) {
        return VeterinaryRules.evaluate(shipment(lines),products,documents,NOW);
    }
    static ShipmentService.ShipmentView shipment(List<ShipmentService.LineView> lines) {
        return new ShipmentService.ShipmentView(UUID.randomUUID(),"SHIP","Manufacturer",LocalDate.of(2026,11,9),lines);
    }
    static Finding rule(List<Finding> findings,String rule) { return findings.stream().filter(f -> f.ruleId().equals(rule)).findFirst().orElseThrow(); }
    static CatalogService.ProductView product(String sku,String unit,boolean required) {
        return new CatalogService.ProductView(UUID.randomUUID(),sku,"Name","04607012345677",unit,"DAIRY",required,List.of());
    }
    static ShipmentService.LineView line(String sku,String batch,String quantity,String unit,LocalDate production,LocalDate expiry) {
        return new ShipmentService.LineView(UUID.randomUUID(),sku,batch,production,expiry,new BigDecimal(quantity),unit,null,null,List.of());
    }
    static VeterinaryService.DocumentView doc(String number,String sku,String batch,String quantity,String unit,LocalDate production,LocalDate expiry) {
        return new VeterinaryService.DocumentView(UUID.randomUUID(),UUID.nameUUIDFromBytes(number.getBytes(java.nio.charset.StandardCharsets.UTF_8)),
                number,batch,sku,new BigDecimal(quantity),unit,production,expiry,"Sender","Recipient","Site1","Site2","ACTIVE",
                VeterinaryService.SOURCE,NOW,"UNKNOWN");
    }
}

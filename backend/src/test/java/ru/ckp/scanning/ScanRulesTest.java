package ru.ckp.scanning;

import org.junit.jupiter.api.Test;
import ru.ckp.catalog.CatalogService;
import ru.ckp.marking.Gs1;
import ru.ckp.shipment.ShipmentService;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

class ScanRulesTest {
    private static final String GTIN="04607012345677";
    private final CatalogService.ProductView product=product("GROUP-CODE","EXACT");
    private final ShipmentService.LineView line=line(UUID.randomUUID(),"A","B");
    private final List<ScanRules.Previous> history=new ArrayList<>();

    @Test void twoDifferentSpecimensCompleteInOrderAndThirdPartialIsIncomplete() {
        assertEquals("INCOMPLETE",ScanRules.status(history));
        sample("A");
        assertEquals("PASS",ScanRules.status(history));
        sample("B");
        assertEquals("PASS",ScanRules.status(history));
        assertEquals(6,history.size());
        assertEquals("PASS",append(line,"GROUP","GROUP-CODE").status());
        assertEquals("INCOMPLETE",ScanRules.status(history));
    }

    @Test void wrongSequenceIsRecordedAndHoldSurvivesSubsequentCompleteSample() {
        var wrong=append(line,"UNIT","UNIT-CODE");
        assertEquals("HOLD",wrong.status());
        assertTrue(wrong.reason().contains("GROUP"));
        sample("A");
        assertEquals("HOLD",ScanRules.status(history));
        assertEquals(4,history.size());
    }

    @Test void normalizedDuplicateMarkingWithDifferentRawRemainsHold() {
        sample("A");
        append(line,"GROUP","GROUP-CODE");
        append(line,"UNIT","UNIT-CODE");
        var duplicate=append(line,"MARKING", "]d2"+raw("A")+"\u001d91different-crypto\r\n");
        assertEquals("HOLD",duplicate.status());
        assertEquals(raw("A"),duplicate.identity());
        assertTrue(duplicate.reason().contains("уже сканировался"));
        assertEquals("HOLD",ScanRules.status(history));
    }

    @Test void cannotSwitchLinesMidSampleButCanAfterCompletion() {
        var second=line(UUID.randomUUID(),"C");
        append(line,"GROUP","GROUP-CODE");
        assertEquals("HOLD",append(second,"UNIT","UNIT-CODE").status());
        append(line,"UNIT","UNIT-CODE");
        append(line,"MARKING",raw("A"));
        assertEquals("PASS",append(second,"GROUP","GROUP-CODE").status());
        assertEquals("HOLD",ScanRules.status(history));
    }

    @Test void markingMustBelongToSelectedLineAndCatalogGtin() {
        append(line,"GROUP","GROUP-CODE"); append(line,"UNIT","UNIT-CODE");
        assertEquals("HOLD",append(line,"MARKING",raw("FOREIGN")).status());
        var differentProduct=new CatalogService.ProductView(UUID.randomUUID(),"SKU","Name","04607012345684","pcs","DAIRY",false,product.barcodes());
        assertEquals("HOLD",ScanRules.evaluate(history,line,differentProduct,"MARKING",raw("A")).status());
    }

    @Test void exactBarcodeDoesNotUsePrefixOrWhitespaceMatching() {
        assertEquals("HOLD",append(line,"GROUP","GROUP-CODE-extra").status());
        assertEquals("HOLD",append(line,"GROUP"," GROUP-CODE").status());
        assertEquals("PASS",append(line,"GROUP","GROUP-CODE").status());
        assertEquals("HOLD",append(line,"UNIT","OTHER-CODE").status());
    }

    @Test void gs1CatalogBarcodeRequiresValidCheckDigitEvenOnExactTextMatch() {
        assertTrue(Gs1.validGtin(GTIN));
        var gs1Line=new ShipmentService.LineView(line.id(),"SKU","BATCH",null,null,BigDecimal.ONE,"pcs",null,null,line.codes());
        assertEquals("PASS",ScanRules.evaluate(List.of(),gs1Line,product(GTIN,"GS1"),"GROUP",GTIN).status());
        String invalid=GTIN.substring(0,13)+"0";
        assertEquals("HOLD",ScanRules.evaluate(List.of(),gs1Line,product(invalid,"GS1"),"GROUP",invalid).status());
        assertEquals("HOLD",ScanRules.evaluate(List.of(),gs1Line,product("UNKNOWN","GS1"),"GROUP","UNKNOWN").status());
    }

    @Test void shipmentDeclaredBarcodeAlsoMustMatchAndMissingCatalogIsHold() {
        var other=new ShipmentService.LineView(line.id(),"SKU","BATCH",null,null,BigDecimal.ONE,"pcs","UNIT-CODE","OTHER",line.codes());
        assertEquals("HOLD",ScanRules.evaluate(List.of(),other,product,"GROUP","GROUP-CODE").status());
        assertEquals("HOLD",ScanRules.evaluate(List.of(),line,null,"GROUP","GROUP-CODE").status());
    }

    private void sample(String serial) {
        assertEquals("PASS",append(line,"GROUP","GROUP-CODE").status());
        assertEquals("PASS",append(line,"UNIT","UNIT-CODE").status());
        assertEquals("PASS",append(line,"MARKING",raw(serial)).status());
    }
    private ScanRules.Decision append(ShipmentService.LineView selected,String step,String raw) {
        var decision=ScanRules.evaluate(history,selected,product,step,raw);
        history.add(new ScanRules.Previous(selected.id(),step,decision.identity(),decision.status()));
        return decision;
    }
    private static String raw(String serial) { return "01"+GTIN+"21"+serial; }
    private static ShipmentService.LineView line(UUID id,String... serials) {
        return new ShipmentService.LineView(id,"SKU","BATCH",null,null,BigDecimal.valueOf(serials.length),"pcs","UNIT-CODE","GROUP-CODE",
                java.util.Arrays.stream(serials).map(s -> new ShipmentService.CodeView(UUID.randomUUID(),raw(s),raw(s),GTIN)).toList());
    }
    private static CatalogService.ProductView product(String group,String format) {
        return new CatalogService.ProductView(UUID.randomUUID(),"SKU","Name",GTIN,"pcs","DAIRY",false,
                List.of(new CatalogService.BarcodeInput("GROUP",group,format),new CatalogService.BarcodeInput("UNIT","UNIT-CODE","EXACT")));
    }
}

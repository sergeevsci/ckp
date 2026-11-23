package ru.ckp.verification;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import ru.ckp.shared.ApiException;
import ru.ckp.shipment.DemoFixtures;
import java.time.Instant;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class ShipmentIssuesTest {
    private static final ObjectMapper JSON=new ObjectMapper();
    private static final String LINE=UUID.randomUUID().toString(),CODE=UUID.randomUUID().toString(),
            PRODUCT=UUID.randomUUID().toString(),DOC=UUID.randomUUID().toString();
    private static final String IDENTITY=DemoFixtures.code("DEMO0001").raw();
    private static final String RAW="]d2"+IDENTITY+'\u001d'+"91ABCD"+'\u001d'+"92signature\r\n";
    private static final Instant NOW=Instant.parse("2026-11-10T10:00:00Z");

    private ObjectNode snapshot() {
        return JSON.valueToTree(Map.of(
                "inputs",Map.of("shipmentRevision",7),
                "shipment",Map.of("plannedShipDate","2026-11-10","lines",List.of(Map.of(
                        "id",LINE,"sku","DEMO-MILK","batchNumber","B-12","productionDate","2026-10-12",
                        "expiryDate","2026-12-01","quantity",4,"unit","PCS","unitBarcode","wrong-unit",
                        "groupBarcode","wrong-group","codes",List.of(
                                Map.of("id",CODE,"raw",RAW,"identity",IDENTITY),
                                Map.of("id","duplicate","raw",IDENTITY+'\u001d'+"91DIFFERENT","identity",IDENTITY),
                                Map.of("id","second","raw",DemoFixtures.code("DEMO0002").raw()),
                                Map.of("id","invalid","raw","not a GS1 code"))))),
                "catalog",List.of(Map.of("id",PRODUCT,"sku","DEMO-MILK","gtin",DemoFixtures.GTIN,"unit","PCS",
                        "barcodes",List.of(Map.of("kind","UNIT","value",DemoFixtures.UNIT),
                                Map.of("kind","GROUP","value",DemoFixtures.GROUP)))),
                "updDocuments",List.of(Map.of("id",DOC,"document",Map.of("lines",List.of(
                        Map.of("number","1","sku","DEMO-MILK","quantity",3,"unit","PCS")))))));
    }
    private Finding finding(String rule,String object) {
        // Deliberately misleading prose: addressing must use rule/object IDs only.
        return new Finding(rule,object,"HOLD","BLOCKER","LOCAL_RULE",
                "SKU FOREIGN, партия OTHER, строка 999: измените реестр","Измените государственный статус",NOW);
    }
    private ShipmentIssues.Issue address(String rule,String object) {
        return ShipmentIssues.address(finding(rule,object),snapshot());
    }

    @Test void quantityUsesStableLineAndProductIdsAndCountsUniqueValidRawIdentities() {
        var issue=address("QUANTITY",LINE);
        assertThat(issue.shipmentRevision()).isEqualTo(7);
        assertThat(issue.lineId()).isEqualTo(LINE);
        assertThat(issue.sku()).isEqualTo("DEMO-MILK");
        assertThat(issue.batchNumber()).isEqualTo("B-12");
        assertThat(issue.productId()).isEqualTo(PRODUCT);
        assertThat(issue.target()).isEqualTo("SHIPMENT");
        assertThat(issue.field()).isEqualTo("quantity");
        assertThat(issue.expected()).isEqualTo(2);
        assertThat(issue.actual()).isEqualTo(JSON.getNodeFactory().numberNode(4));
        var snapshot=snapshot();
        ((ObjectNode)snapshot.path("shipment").path("lines").get(0)).put("unit","KG");
        assertThat(ShipmentIssues.address(finding("QUANTITY",LINE),snapshot).expected()).isNull();
    }

    @ParameterizedTest
    @ValueSource(strings={"CODE_FORMAT","DUPLICATE","CODE_GTIN","UPD_SHIPMENT_DUPLICATE"})
    void codeRulesPreserveGsSeparatorsLeadingZeroesAndOriginalScannerSuffix(String rule) {
        var issue=address(rule,CODE);
        assertThat(issue.objectId()).isEqualTo(CODE);
        assertThat(issue.lineId()).isEqualTo(LINE);
        assertThat(issue.sku()).isEqualTo("DEMO-MILK");
        assertThat(issue.productId()).isEqualTo(PRODUCT);
        assertThat(issue.target()).isEqualTo("SHIPMENT");
        assertThat(issue.field()).isEqualTo("codes");
        assertThat(issue.actual()).isEqualTo(RAW);
        assertThat(issue.expected()).isEqualTo("CODE_GTIN".equals(rule)?DemoFixtures.GTIN:null);
        assertThat(issue.recommendation()).contains("ведущие нули","GS1");
    }

    @Test void catalogUnitAndBarcodeRulesSelectTheirOwnExpectedValuesAndEditTargets() {
        var catalog=address("CATALOG",LINE);
        assertThat(catalog.target()).isEqualTo("SHIPMENT");
        assertThat(catalog.field()).isEqualTo("sku");
        assertThat(catalog.actual()).isEqualTo("DEMO-MILK");
        var gtin=address("GTIN_CHECK_DIGIT",LINE);
        assertThat(gtin.target()).isEqualTo("CATALOG");
        assertThat(gtin.field()).isEqualTo("gtin");
        assertThat(gtin.actual()).isEqualTo(DemoFixtures.GTIN);
        var unit=address("UNIT",LINE);
        assertThat(unit.target()).isEqualTo("SHIPMENT");
        assertThat(unit.field()).isEqualTo("unit");
        assertThat(unit.expected()).isEqualTo("PCS");
        assertThat(unit.actual()).isEqualTo("PCS");
        for (String kind:List.of("UNIT","GROUP")) {
            var issue=address("BARCODE_"+kind,LINE);
            assertThat(issue.field()).isEqualTo(kind.equals("UNIT")?"unitBarcode":"groupBarcode");
            assertThat(issue.expected()).isEqualTo(List.of(kind.equals("UNIT")?DemoFixtures.UNIT:DemoFixtures.GROUP));
            assertThat(issue.actual()).isEqualTo(kind.equals("UNIT")?"wrong-unit":"wrong-group");
            assertThat(issue.target()).isEqualTo("SHIPMENT");
        }
        assertThat(address("PROFILE",LINE).target()).isEqualTo("NONE");
    }

    @Test void batchDatesExposeStructuredExpectedAndActualDates() {
        var snapshot=snapshot();
        var issue=ShipmentIssues.address(finding("BATCH_DATES",LINE),snapshot);
        assertThat(issue.field()).isEqualTo("productionDate");
        assertThat(issue.target()).isEqualTo("SHIPMENT");
        assertThat(issue.expected()).isEqualTo(Map.of("plannedShipDate",JSON.getNodeFactory().textNode("2026-11-10")));
        assertThat(issue.actual()).isEqualTo(Map.of(
                "productionDate",JSON.getNodeFactory().textNode("2026-10-12"),
                "expiryDate",JSON.getNodeFactory().textNode("2026-12-01")));
    }

    @ParameterizedTest
    @ValueSource(strings={"CHZ_STATUS","CHZ_GTIN","CHZ_BATCH","VSD_STATUS","VET_STATUS"})
    void externalFailuresNeverRecommendEditingGovernmentRegistryOrLocalCodeToChangeStatus(String rule) {
        var issue=address(rule,CODE);
        assertThat(issue.target()).isEqualTo("EXTERNAL");
        assertThat(issue.field()).isNull();
        assertThat(issue.expected()).isNull();
        assertThat(issue.actual()).isEqualTo(IDENTITY);
        assertThat(issue.recommendation()).contains("первоисточником","не меняет государственный статус","повторите проверку");
        assertThat(issue.recommendation()).doesNotContain("Измените государственный статус");
        assertThat(issue.lineId()).isEqualTo(LINE);
    }

    @Test void updLineUsesDocumentAndLineNumberRatherThanShipmentLineOrProse() {
        var issue=address("UPD_QUANTITY","upd:"+DOC+":line:1");
        assertThat(issue.target()).isEqualTo("UPD");
        assertThat(issue.field()).isEqualTo("document");
        assertThat(issue.lineId()).isNull();
        assertThat(issue.batchNumber()).isNull();
        assertThat(issue.sku()).isEqualTo("DEMO-MILK");
        assertThat(issue.productId()).isEqualTo(PRODUCT);
        assertThat(issue.actual()).isEqualTo(snapshot().path("updDocuments").get(0).path("document").path("lines").get(0));
        assertThat(issue.recommendation()).contains("новую локальную редакцию","не исправительный УПД в ЭДО");
        assertThat(address("UPD_CODE",CODE).actual()).isEqualTo(IDENTITY);
    }

    @Test void unknownObjectNeverBorrowsAddressFromExplanationAndLegacyRevisionRemainsUnknown() {
        var snapshot=snapshot();
        snapshot.remove("inputs");
        var issue=ShipmentIssues.address(finding("QUANTITY","unknown-object"),snapshot);
        assertThat(issue.shipmentRevision()).isNull();
        assertThat(issue.lineId()).isNull();
        assertThat(issue.sku()).isNull();
        assertThat(issue.productId()).isNull();
        assertThat(issue.expected()).isNull();
        var aggregation=address("AGGREGATION_CONTENT","unknown-object");
        assertThat(aggregation.target()).isEqualTo("NONE");
        assertThat(aggregation.recommendation()).contains("ГИС МТ здесь не изменяется");
    }

    @Test void listFiltersStructuredIssuesBeforePaginationAndExcludesSuccessfulFindings() {
        var verification=mock(VerificationService.class);
        var service=new ShipmentIssues(verification);
        UUID org=UUID.randomUUID(),shipment=UUID.randomUUID();
        var results=List.of(
                Finding.of("UNIT",LINE,"PASS","LOCAL_RULE","Pass",NOW),
                finding("QUANTITY",LINE),
                Finding.of("CHZ_STATUS",CODE,"INCOMPLETE","UNAVAILABLE","Unavailable",NOW),
                finding("CODE_GTIN",CODE));
        var report=new VerificationService.Report(UUID.randomUUID(),shipment,"MOCK","HOLD","HOLD","COMPLETED",
                "test",NOW,List.of(),results,snapshot(),"HOLD","NOT_APPLICABLE");
        when(verification.latest(org,shipment)).thenReturn(Optional.of(report));
        assertThat(service.list(org,shipment,0,100,"","","","")).extracting(ShipmentIssues.Issue::ruleId)
                .containsExactly("QUANTITY","CHZ_STATUS","CODE_GTIN");
        assertThat(service.list(org,shipment,1,1,"HOLD","DEMO-MILK","B-12",""))
                .extracting(ShipmentIssues.Issue::ruleId).containsExactly("CODE_GTIN");
        assertThat(service.list(org,shipment,0,1,"INCOMPLETE","DEMO-MILK","B-12","CHZ"))
                .extracting(ShipmentIssues.Issue::ruleId).containsExactly("CHZ_STATUS");
        assertThat(service.list(org,shipment,0,100,"","FOREIGN","","")).isEmpty();
        assertThat(service.list(org,shipment,0,100,"","","OTHER","")).isEmpty();
        assertThat(service.list(org,shipment,3,1,"","","","")).isEmpty();
        when(verification.latest(org,shipment)).thenReturn(Optional.empty());
        assertThat(service.list(org,shipment,0,100,"","","","")).isEmpty();
    }

    @Test void invalidPaginationAndStatusesAreRejectedBeforeReadingReports() {
        var verification=mock(VerificationService.class);
        var service=new ShipmentIssues(verification);
        UUID org=UUID.randomUUID(),shipment=UUID.randomUUID();
        for (int[] page:new int[][]{{-1,50},{0,0},{0,101}})
            assertThatThrownBy(() -> service.list(org,shipment,page[0],page[1],"","","",""))
                    .isInstanceOfSatisfying(ApiException.class,e -> assertThat(e.status.value()).isEqualTo(400));
        assertThatThrownBy(() -> service.list(org,shipment,0,50,"PASS","","",""))
                .isInstanceOfSatisfying(ApiException.class,e -> assertThat(e.status.value()).isEqualTo(400));
        verifyNoInteractions(verification);
    }
}

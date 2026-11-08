package ru.ckp.verification;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import ru.ckp.catalog.CatalogService.*;
import ru.ckp.integration.chz.*;
import ru.ckp.marking.Gs1;
import ru.ckp.shipment.DemoFixtures;
import ru.ckp.shipment.ShipmentService.*;
import java.time.Instant;
import java.util.*;
import static org.assertj.core.api.Assertions.*;

class VerificationEngineTest {
    private final VerificationEngine engine=new VerificationEngine(new RuleProfiles());
    private final Instant now=Instant.parse("2026-11-08T12:00:00Z");
    @ParameterizedTest @CsvSource({"GOOD,PASS", "BAD_STATUS,HOLD", "GTIN_MISMATCH,HOLD", "DUPLICATE,HOLD",
            "BARCODE_MISMATCH,HOLD", "BAD_DATES,HOLD", "BAD_QUANTITY,HOLD", "UNAVAILABLE,INCOMPLETE", "MULTI_BATCH,PASS"})
    void syntheticScenarios(String scenario,String expected) {
        var shipment=view(DemoFixtures.shipment(scenario));
        var findings=engine.evaluate(shipment,catalog(),evidence(shipment),now);
        assertThat(VerificationEngine.overall(findings)).isEqualTo(expected);
        if (!"PASS".equals(expected)) assertThat(findings).anyMatch(f -> f.status().equals(expected));
    }
    @Test void missingReferenceNeverPasses() {
        var shipment=view(DemoFixtures.shipment("GOOD"));
        assertThat(VerificationEngine.overall(engine.evaluate(shipment,List.of(),evidence(shipment),now))).isEqualTo("INCOMPLETE");
    }
    @Test void unsupportedProductGroupDoesNotUseMilkPolicy() {
        var shipment=view(DemoFixtures.shipment("GOOD")); var p=catalog().getFirst();
        var unknown=new ProductView(p.id(),p.sku(),p.name(),p.gtin(),p.unit(),"unconfigured",false,p.barcodes());
        assertThat(engine.evaluate(shipment,List.of(unknown),evidence(shipment),now)).anyMatch(f -> f.ruleId().equals("PROFILE") && f.status().equals("INCOMPLETE"));
    }
    @Test void unavailableOrAmbiguousProviderResponseNeverPasses() {
        var shipment=view(DemoFixtures.shipment("GOOD"));
        var duplicate=new ArrayList<>(evidence(shipment)); duplicate.add(duplicate.getFirst());
        assertThat(VerificationEngine.overall(engine.evaluate(shipment,catalog(),duplicate,now))).isEqualTo("INCOMPLETE");
        assertThat(VerificationEngine.overall(engine.evaluate(shipment,catalog(),List.of(),now))).isEqualTo("INCOMPLETE");
    }
    @Test void missingApiBatchIsIncompleteRatherThanAssumedMatching() {
        var shipment=view(DemoFixtures.shipment("GOOD"));
        var absent=evidence(shipment).stream().map(e -> new CodeEvidence(e.identity(),e.source(),e.outcome(),e.gtin(),e.status(),null,now,null)).toList();
        assertThat(engine.evaluate(shipment,catalog(),absent,now)).filteredOn(f -> f.ruleId().equals("CHZ_BATCH"))
                .allMatch(f -> f.status().equals("INCOMPLETE") && f.explanation().contains("не выполнена"));
    }
    @Test void newUnknownApiStatusRequiresUpdatedPolicy() {
        var shipment=view(DemoFixtures.shipment("GOOD"));
        var responses=evidence(shipment).stream().map(e -> new CodeEvidence(e.identity(),e.source(),e.outcome(),e.gtin(),"FUTURE_NEW_STATUS",null,now,null)).toList();
        assertThat(VerificationEngine.overall(engine.evaluate(shipment,catalog(),responses,now))).isEqualTo("INCOMPLETE");
    }
    @Test void producerPolicyCannotAffectAnotherOrganization() {
        var rules=new RuleProfiles(); UUID producer=UUID.randomUUID();
        var profile=new RuleProfiles.Profile(); profile.setAllowedStatuses(Set.of("EMITTED"));
        rules.setOrganizations(Map.of(producer.toString(),Map.of("milk",profile)));
        var customEngine=new VerificationEngine(rules); var shipment=view(DemoFixtures.shipment("BAD_STATUS"));
        var responses=evidence(shipment);
        assertThat(customEngine.evaluate(producer,shipment,catalog(),responses,now)).anyMatch(f -> f.ruleId().equals("CHZ_STATUS") && f.status().equals("PASS") && f.explanation().contains("EMITTED"));
        assertThat(VerificationEngine.overall(customEngine.evaluate(UUID.randomUUID(),shipment,catalog(),responses,now))).isEqualTo("HOLD");
    }
    @Test void holdOverridesIncompleteAndEmptyCannotPass() {
        assertThat(VerificationEngine.overall(List.of())).isEqualTo("INCOMPLETE");
        assertThat(VerificationEngine.overall(List.of(Finding.of("a","1","HOLD","LOCAL","bad",now),Finding.of("b","2","INCOMPLETE","LOCAL","missing",now)))).isEqualTo("HOLD");
    }
    @Test void allSixtyFiveCodesKeepTheirOwnBatchDate() {
        var shipment=view(DemoFixtures.shipment("MULTI_BATCH"));
        assertThat(shipment.lines().get(0).codes()).hasSize(25);
        assertThat(shipment.lines().get(1).codes()).hasSize(40);
        assertThat(shipment.lines().get(0).productionDate()).isNotEqualTo(shipment.lines().get(1).productionDate());
    }
    private List<CodeEvidence> evidence(ShipmentView s) {
        var queries=s.lines().stream().flatMap(l -> l.codes().stream()).map(c -> new CodeQuery(c.identity(),c.raw(),c.gtin())).distinct().toList();
        return new MockChzGateway().check(new AccessContext(UUID.randomUUID(),""),queries);
    }
    static List<ProductView> catalog() { return DemoFixtures.catalog().products().stream().map(p -> new ProductView(UUID.randomUUID(),p.sku(),p.name(),p.gtin(),p.unit(),p.productGroup(),p.veterinaryRequired(),p.barcodes())).toList(); }
    static ShipmentView view(ShipmentInput s) { return new ShipmentView(UUID.randomUUID(),s.reference(),s.manufacturer(),s.plannedShipDate(),s.lines().stream().map(l -> new LineView(UUID.randomUUID(),l.sku(),l.batchNumber(),l.productionDate(),l.expiryDate(),l.quantity(),l.unit(),l.unitBarcode(),l.groupBarcode(),l.codes().stream().map(c -> {
        var p=Gs1.parse(c.raw()); return new CodeView(UUID.randomUUID(),c.raw(),p.identity(),p.gtin());
    }).toList())).toList()); }
}

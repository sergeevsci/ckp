package ru.ckp.aggregation;

import org.junit.jupiter.api.Test;
import ru.ckp.aggregation.AggregationService.*;
import ru.ckp.marking.Gs1;
import ru.ckp.shipment.DemoFixtures;
import ru.ckp.shipment.ShipmentService.*;
import ru.ckp.verification.Finding;
import java.time.Instant;
import java.util.*;
import static org.assertj.core.api.Assertions.*;

class AggregationRulesTest {
    private static final Instant NOW=Instant.parse("2026-11-08T00:00:00Z");
    private final ShipmentView shipment=shipment();
    private static ShipmentView shipment() {
        var input=DemoFixtures.shipment("MULTI_BATCH");
        return new ShipmentView(UUID.randomUUID(),input.reference(),input.manufacturer(),input.plannedShipDate(),input.lines().stream()
                .map(l -> new LineView(UUID.randomUUID(),l.sku(),l.batchNumber(),l.productionDate(),l.expiryDate(),l.quantity(),l.unit(),
                        l.unitBarcode(),l.groupBarcode(),l.codes().stream().map(c -> new CodeView(UUID.randomUUID(),c.raw(),
                                Gs1.parse(c.raw()).identity(),Gs1.parse(c.raw()).gtin())).toList())).toList());
    }
    private static ContentInput code(String raw) { return new ContentInput("CODE",raw); }
    private static ContentInput ref(String value) { return new ContentInput("PACKAGE",value); }
    private static PackageView pack(String value,ContentInput... children) {
        return new PackageView(UUID.randomUUID(),value,"KITU",AggregationService.SOURCE,NOW,List.of(children));
    }
    private List<Finding> evaluate(PackageView... packages) {
        return AggregationRules.evaluate(shipment,new View(shipment.id(),List.of(packages)),NOW);
    }
    private String raw(int line,int index) { return shipment.lines().get(line).codes().get(index).raw(); }
    private void holds(String rule,PackageView... packages) {
        assertThat(evaluate(packages)).anySatisfy(f -> { assertThat(f.ruleId()).isEqualTo(rule); assertThat(f.status()).isEqualTo("HOLD"); });
    }
    @Test void noDeclarationIsNotApplicable() {
        assertThat(evaluate()).extracting(Finding::status).containsExactly("NOT_APPLICABLE");
    }
    @Test void twentyFivePackagedPlusFortyIndependentIsValid() {
        var children=shipment.lines().getFirst().codes().stream().map(c -> code(c.raw())).toArray(ContentInput[]::new);
        assertThat(evaluate(pack("manufacturer-arbitrary-id",children))).extracting(Finding::status).containsExactly("PASS");
        assertThat(shipment.lines().get(1).codes()).hasSize(40);
    }
    @Test void nestedMixedDateCodesRetainOwnBatches() {
        var before=shipment.lines();
        assertThat(evaluate(pack("pallet",ref("box"),code(raw(1,0))),pack("box",code(raw(0,0)))))
                .extracting(Finding::status).containsExactly("PASS");
        assertThat(shipment.lines()).isSameAs(before);
        assertThat(shipment.lines().get(0).productionDate()).isNotEqualTo(shipment.lines().get(1).productionDate());
    }
    @Test void foreignValidAndUnknownValuesAreBusinessErrors() {
        holds("AGGREGATION_CODE_MATCH",pack("box",code(DemoFixtures.code("FOREIGN").raw())));
        holds("AGGREGATION_CODE_MATCH",pack("box",code("not-an-existing-code")));
    }
    @Test void missingPackageAndEmptyPackageHold() {
        holds("AGGREGATION_PACKAGE_MATCH",pack("box",ref("unknown")));
        holds("AGGREGATION_EMPTY",pack("empty"));
    }
    @Test void duplicateChildrenAndCanonicalAliasesHold() {
        holds("AGGREGATION_DUPLICATE_CODE",pack("box",code(raw(0,0)),code(raw(0,0))));
        String alias="]d2"+raw(0,0)+"\u001d91signature";
        holds("AGGREGATION_DUPLICATE_CODE",pack("box",code(raw(0,0))),pack("other",code(alias)));
    }
    @Test void canonicalAliasMatchesShipment() {
        assertThat(evaluate(pack("box",code("]d2"+raw(0,0)+"\u001d91signature")))).extracting(Finding::status).containsExactly("PASS");
    }
    @Test void repeatedAggregateCodesAreRetainedAndHold() {
        holds("AGGREGATION_DUPLICATE_PACKAGE",pack("box",code(raw(0,0))),pack("box",code(raw(0,1))));
    }
    @Test void packageCannotHaveTwoParentsOrRepeatWithinParent() {
        holds("AGGREGATION_DUPLICATE_CHILD",pack("a",ref("box")),pack("b",ref("box")),pack("box",code(raw(0,0))));
        holds("AGGREGATION_DUPLICATE_CHILD",pack("a",ref("box"),ref("box")),pack("box",code(raw(0,0))));
    }
    @Test void selfReferenceAndDisconnectedCyclesHold() {
        holds("AGGREGATION_SELF_REFERENCE",pack("a",ref("a")));
        holds("AGGREGATION_CYCLE",pack("root",code(raw(0,0))),pack("a",ref("b")),pack("b",ref("a")));
    }
    @Test void thousandDeepGraphUsesNoRecursion() {
        var packages=new ArrayList<PackageView>();
        for (int i=0;i<999;i++) packages.add(pack("p"+i,ref("p"+(i+1))));
        packages.add(pack("p999",code(raw(0,0))));
        assertThat(evaluate(packages.toArray(PackageView[]::new))).extracting(Finding::status).containsExactly("PASS");
        packages.set(999,pack("p999",ref("p500")));
        holds("AGGREGATION_CYCLE",packages.toArray(PackageView[]::new));
    }
    @Test void validatesTotalLimitsAndEnumsWithoutRemovingEvidence() {
        var child=code(raw(0,0));
        var duplicate=new PackageInput("box","KITU",List.of(child,child));
        assertThatCode(() -> AggregationService.validateImport(new ImportInput(List.of(duplicate,duplicate)))).doesNotThrowAnyException();
        for (var input:List.of(new ImportInput(List.of()),new ImportInput(Collections.nCopies(1001,duplicate)),
                new ImportInput(List.of(new PackageInput("box","OTHER",List.of(child)))),
                new ImportInput(List.of(new PackageInput("x".repeat(129),"KITU",List.of(child)))),
                new ImportInput(List.of(new PackageInput("box","KIGU",List.of(new ContentInput("OTHER","x"))))),
                new ImportInput(List.of(new PackageInput("a","KITU",Collections.nCopies(5001,child)),
                        new PackageInput("b","KIGU",Collections.nCopies(5000,child))))))
            assertThatThrownBy(() -> AggregationService.validateImport(input)).isInstanceOf(ru.ckp.shared.ApiException.class);
    }
}

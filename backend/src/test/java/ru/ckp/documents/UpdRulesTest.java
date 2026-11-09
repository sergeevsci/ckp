package ru.ckp.documents;

import org.junit.jupiter.api.Test;
import ru.ckp.aggregation.AggregationService;
import ru.ckp.catalog.CatalogService;
import ru.ckp.documents.UpdService.*;
import ru.ckp.marking.Gs1;
import ru.ckp.shipment.DemoFixtures;
import ru.ckp.shipment.ShipmentService.*;
import ru.ckp.verification.Finding;
import ru.ckp.verification.VerificationEngine;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static ru.ckp.documents.UpdService.SOURCE;

class UpdRulesTest {
    private static final Instant NOW=Instant.parse("2026-11-08T00:00:00Z");
    private final ShipmentView shipment=shipment();
    private final List<CatalogService.ProductView> catalog=DemoFixtures.catalog().products().stream().map(p ->
            new CatalogService.ProductView(UUID.randomUUID(),p.sku(),p.name(),p.gtin(),p.unit(),p.productGroup(),p.veterinaryRequired(),p.barcodes())).toList();
    static ShipmentView shipment() {
        var input=DemoFixtures.shipment("MULTI_BATCH");
        return new ShipmentView(UUID.randomUUID(),input.reference(),input.manufacturer(),input.plannedShipDate(),input.lines().stream()
                .map(l -> new LineView(UUID.randomUUID(),l.sku(),l.batchNumber(),l.productionDate(),l.expiryDate(),l.quantity(),l.unit(),
                        l.unitBarcode(),l.groupBarcode(),l.codes().stream().map(c -> new CodeView(UUID.randomUUID(),c.raw(),Gs1.parse(c.raw()).identity(),Gs1.parse(c.raw()).gtin())).toList())).toList());
    }
    private List<Identifier> codes(int row) { return shipment.lines().get(row).codes().stream().map(c -> new Identifier("CODE",c.raw())).toList(); }
    private Group group(List<Identifier> codes) { return new Group(null,null,false,codes); }
    private Line line(int row,List<Group> groups) {
        var expected=shipment.lines().get(row);
        return new Line(String.valueOf(row+1),expected.sku(),null,expected.quantity(),expected.unit(),groups);
    }
    private List<Line> lines() { return List.of(line(0,List.of(group(codes(0)))),line(1,List.of(group(codes(1))))); }
    private List<Finding> check(List<Line> lines,AggregationService.PackageView... packs) {
        var document=new Document(UUID.randomUUID(),SOURCE,"CKP_JSON",NOW,null,new Input("UPD",LocalDate.of(2026,11,8),lines));
        return UpdRules.evaluate(shipment,catalog,List.of(document),new AggregationService.View(shipment.id(),List.of(packs)),NOW);
    }
    private AggregationService.PackageView pack(String name,List<Identifier> children) {
        return new AggregationService.PackageView(UUID.randomUUID(),name,"KITU",SOURCE,NOW,
                children.stream().map(i -> new AggregationService.ContentInput(i.kind(),i.raw())).toList());
    }
    private void finding(List<Finding> result,String rule,String status) {
        assertThat(result).anySatisfy(f -> { assertThat(f.ruleId()).isEqualTo(rule); assertThat(f.status()).isEqualTo(status); });
    }
    @Test void exactMultiBatchSetPassesLocally() {
        assertThat(VerificationEngine.overall(check(lines()))).isEqualTo("PASS");
        finding(check(lines()),"UPD_BATCH","NOT_APPLICABLE");
    }
    @Test void missingDocumentIsIncomplete() {
        finding(UpdRules.evaluate(shipment,catalog,List.of(),new AggregationService.View(shipment.id(),List.of()),NOW),"UPD_PRESENT","INCOMPLETE");
    }
    @Test void sameCountWithForeignReplacementFindsBothMissingAndExtra() {
        var changed=new ArrayList<>(codes(0)); changed.set(0,new Identifier("CODE",DemoFixtures.code("FOREIGN").raw()));
        var result=check(List.of(line(0,List.of(group(changed))),lines().get(1)));
        finding(result,"UPD_MISSING_CODE","HOLD"); finding(result,"UPD_EXTRA_CODE","HOLD");
    }
    @Test void aliasesAcrossRowsAndWithinGroupAreDuplicates() {
        var duplicate=new Identifier("CODE","]d2"+codes(0).getFirst().raw()+"\u001d91signature");
        var changed=new ArrayList<>(codes(0)); changed.add(duplicate);
        finding(check(List.of(line(0,List.of(group(changed))),lines().get(1))),"UPD_DUPLICATE_CODE","HOLD");
        changed=new ArrayList<>(codes(1)); changed.add(duplicate);
        finding(check(List.of(lines().getFirst(),line(1,List.of(group(changed))))),"UPD_DUPLICATE_CODE","HOLD");
    }
    @Test void gtinAndBatchAreComparedToIndependentExpectedFacts() {
        var first=lines().getFirst();
        var wrong=new Line(first.number(),first.sku(),"04601234567800",first.quantity(),"PCS",List.of(new Group(null,"OTHER",false,codes(0))));
        var result=check(List.of(wrong,lines().get(1)));
        finding(result,"UPD_GTIN","HOLD"); finding(result,"UPD_BATCH","HOLD");
    }
    @Test void itemWithoutGtinOrCatalogMappingCannotPassFromItsOwnCodes() {
        var first=lines().getFirst();
        var noProduct=new Line("1",null,null,first.quantity(),"PCS",first.groups());
        finding(check(List.of(noProduct,lines().get(1))),"UPD_PRODUCT","INCOMPLETE");
    }
    @Test void quantityAndNonPcsUnitsAreDifferentFailures() {
        var first=lines().getFirst();
        finding(check(List.of(new Line("1",first.sku(),null,BigDecimal.ONE,"PCS",first.groups()),lines().get(1))),"UPD_QUANTITY","HOLD");
        finding(check(List.of(new Line("1",first.sku(),null,first.quantity(),"KG",first.groups()),lines().get(1))),"UPD_QUANTITY","INCOMPLETE");
    }
    @Test void twentyFivePackagedAndFortyStandaloneAndNestedPackagesPass() {
        var rows=List.of(line(0,List.of(group(List.of(new Identifier("PACKAGE","pallet"))))),lines().get(1));
        var result=check(rows,pack("pallet",List.of(new Identifier("PACKAGE","box"))),pack("box",codes(0)));
        assertThat(VerificationEngine.overall(result)).isEqualTo("PASS");
    }
    @Test void parentAndListedChildrenCountOnceButMismatchedContentsHold() {
        var rows=List.of(line(0,List.of(new Group("box","B-12",false,codes(0)))),lines().get(1));
        assertThat(VerificationEngine.overall(check(rows,pack("box",codes(0))))).isEqualTo("PASS");
        finding(check(rows,pack("box",codes(1))),"UPD_AGGREGATION_CONTENT","HOLD");
    }
    @Test void unknownAggregateDoesNotTurnUnresolvedCodesIntoProvenMissing() {
        var result=check(List.of(line(0,List.of(group(List.of(new Identifier("PACKAGE","unknown"))))),lines().get(1)));
        finding(result,"UPD_AGGREGATION_UNKNOWN","INCOMPLETE"); finding(result,"UPD_MISSING_CODE","INCOMPLETE");
        assertThat(result).noneMatch(f -> f.status().equals("HOLD"));
    }
    @Test void repeatedPackageAndCodeAcrossDirectAndAggregatedReferencesHold() {
        var ids=new ArrayList<>(List.of(new Identifier("PACKAGE","box"))); ids.add(codes(0).getFirst());
        finding(check(List.of(line(0,List.of(group(ids))),lines().get(1)),pack("box",codes(0))),"UPD_DUPLICATE_CODE","HOLD");
    }
    @Test void cyclesDoNotRecurseAndCannotPass() {
        var result=check(List.of(line(0,List.of(group(List.of(new Identifier("PACKAGE","box"))))),lines().get(1)),
                pack("box",List.of(new Identifier("PACKAGE","box"))));
        finding(result,"UPD_AGGREGATION_GRAPH","HOLD");
    }
    @Test void unrecognizedRawAndQuantityOnlyCannotYieldPass() {
        var result=check(List.of(line(0,List.of(new Group(null,null,true,List.of(new Identifier("CODE","unrecognized"))))),lines().get(1)));
        finding(result,"UPD_CODE_FORMAT","INCOMPLETE"); finding(result,"UPD_ACCOUNTING_MODE","INCOMPLETE");
        finding(result,"UPD_MISSING_CODE","INCOMPLETE");
    }
    @Test void multipleBatchGroupsInOneRowKeepTheirOwnBatches() {
        var groups=List.of(new Group(null,"B-12",false,codes(0)),new Group(null,"B-15",false,codes(1)));
        var combined=new Line("1",lines().getFirst().sku(),null,BigDecimal.valueOf(65),"PCS",groups);
        assertThat(VerificationEngine.overall(check(List.of(combined)))).isEqualTo("PASS");
    }
}

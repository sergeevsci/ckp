package ru.ckp.shipment;

import ru.ckp.catalog.CatalogService.*;
import ru.ckp.shipment.ShipmentService.*;
import ru.ckp.integration.chz.MockChzGateway;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.stream.IntStream;

/** Reproducible teaching data; no company identifiers or real marking codes. */
public final class DemoFixtures {
    private DemoFixtures() {}
    public static final String GTIN=MockChzGateway.DEMO_GTIN;
    public static final String UNIT="4601234567893";
    public static final String GROUP="DEMO-BOX-MILK";
    public static final List<String> SCENARIOS=List.of("GOOD","BAD_STATUS","GTIN_MISMATCH","DUPLICATE","BARCODE_MISMATCH",
            "BAD_DATES","BAD_QUANTITY","MISSING_VSD","VSD_BATCH_MISMATCH","UNAVAILABLE","MULTI_BATCH","INVALID_AGGREGATION");
    public static CatalogInput catalog() {
        return new CatalogInput(List.of(product("DEMO-MILK",false),product("DEMO-VET",true)));
    }
    private static ProductInput product(String sku,boolean vet) {
        // Barcodes are unique per SKU. Veterinary fixture has a separate custom group/unit identity.
        return new ProductInput(sku,"Учебное молоко "+(vet?"с ВСД":"без ветконтроля в учебном профиле"),GTIN,"PCS","milk",vet,
                List.of(new BarcodeInput("UNIT",vet?"DEMO-VET-UNIT":UNIT,vet?"EXACT":"GS1"),
                        new BarcodeInput("GROUP",vet?"DEMO-VET-BOX":GROUP,"EXACT")));
    }
    public static ShipmentInput shipment(String scenario) {
        if (!SCENARIOS.contains(scenario)) throw new IllegalArgumentException("Unknown demo scenario");
        boolean vet=scenario.equals("MISSING_VSD") || scenario.equals("VSD_BATCH_MISMATCH");
        List<CodeInput> codes=new ArrayList<>(List.of(code("DEMO0001"),code("DEMO0002")));
        switch(scenario) {
            case "BAD_STATUS" -> codes.set(0,code("DEMO_BAD_STATUS"));
            case "GTIN_MISMATCH" -> codes.set(0,code("DEMO_BAD_GTIN"));
            case "DUPLICATE" -> codes.set(1,code("DEMO0001"));
            case "UNAVAILABLE" -> codes.set(0,code("DEMO_UNAVAILABLE"));
            default -> { }
        }
        var production=scenario.equals("BAD_DATES")?LocalDate.of(2026,11,20):LocalDate.of(2026,10,12);
        var line=new LineInput(vet?"DEMO-VET":"DEMO-MILK","B-12",production,LocalDate.of(2026,12,1),
                new BigDecimal(scenario.equals("BAD_QUANTITY")?"3":"2"),"PCS",vet?"DEMO-VET-UNIT":UNIT,
                scenario.equals("BARCODE_MISMATCH")?"OTHER-BOX":vet?"DEMO-VET-BOX":GROUP,codes);
        List<LineInput> lines=List.of(line);
        if (scenario.equals("MULTI_BATCH") || scenario.equals("INVALID_AGGREGATION")) lines=List.of(multi("B-12",12,1,25),multi("B-15",15,26,65));
        return new ShipmentInput("DEMO-"+scenario+"-"+UUID.randomUUID().toString().substring(0,8),"Синтетический производитель",
                LocalDate.of(2026,11,10),lines);
    }
    private static LineInput multi(String batch,int day,int start,int end) {
        return new LineInput("DEMO-MILK",batch,LocalDate.of(2026,10,day),LocalDate.of(2026,12,1),BigDecimal.valueOf(end-start+1),"PCS",UNIT,GROUP,
                IntStream.rangeClosed(start,end).mapToObj(i -> code(String.format(Locale.ROOT,"DEMO%04d",i))).toList());
    }
    public static CodeInput code(String serial) { return new CodeInput("01"+GTIN+"21"+serial); }
}

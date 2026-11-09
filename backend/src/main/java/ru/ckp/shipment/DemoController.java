package ru.ckp.shipment;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import ru.ckp.catalog.CatalogService;
import ru.ckp.documents.VeterinaryService;
import ru.ckp.documents.UpdService;
import ru.ckp.aggregation.AggregationService;
import ru.ckp.identity.TenantPrincipal;
import ru.ckp.integration.chz.ChzGateway;
import ru.ckp.shared.ApiException;
import java.util.List;

@RestController
@RequestMapping("/api/v1/demo")
public class DemoController {
    private final CatalogService catalog;
    private final ShipmentService shipments;
    private final ChzGateway chz;
    private final VeterinaryService veterinary;
    private final AggregationService aggregation;
    private final UpdService upd;
    public DemoController(CatalogService catalog,ShipmentService shipments,ChzGateway chz,VeterinaryService veterinary,AggregationService aggregation,UpdService upd) { this.catalog=catalog; this.shipments=shipments; this.chz=chz; this.veterinary=veterinary; this.aggregation=aggregation; this.upd=upd; }
    @PostMapping("/{scenario}") @ResponseStatus(org.springframework.http.HttpStatus.CREATED)
    @Transactional public ShipmentService.ShipmentView create(@AuthenticationPrincipal TenantPrincipal user,@PathVariable String scenario) {
        if (!"MOCK".equals(chz.mode())) throw ApiException.invalid("Учебные сценарии доступны только в MOCK");
        if (!DemoFixtures.SCENARIOS.contains(scenario)) throw ApiException.invalid("Неизвестный учебный сценарий");
        var existing=catalog.list(user.organizationId());
        for (var product:DemoFixtures.catalog().products()) {
            var found=existing.stream().filter(p -> p.sku().equals(product.sku())).findFirst();
            if (found.isEmpty()) catalog.create(user,new CatalogService.CatalogInput(List.of(product)));
            else if (!found.get().gtin().equals(product.gtin()) || found.get().veterinaryRequired()!=product.veterinaryRequired()
                    || !found.get().barcodes().containsAll(product.barcodes())) throw ApiException.invalid("Учебный SKU занят другим товаром");
        }
        var shipment=shipments.create(user,DemoFixtures.shipment(scenario));
        if ("MULTI_BATCH".equals(scenario) || "INVALID_AGGREGATION".equals(scenario)) {
            entityManager.flush();
            var contents=new java.util.ArrayList<>(shipment.lines().getFirst().codes().stream()
                    .map(code -> new AggregationService.ContentInput("CODE",code.identity())).toList());
            if ("INVALID_AGGREGATION".equals(scenario)) contents.add(contents.getFirst());
            aggregation.create(user,shipment.id(),new AggregationService.ImportInput(List.of(
                    new AggregationService.PackageInput("DEMO-KITU-25","KITU",contents))));
        }
        if ("VSD_BATCH_MISMATCH".equals(scenario)) {
            // Flush the JPA insert before the JDBC document importer locks its parent shipment.
            entityManager.flush();
            var line=shipment.lines().getFirst();
            veterinary.create(user,shipment.id(),new VeterinaryService.ImportInput(List.of(new VeterinaryService.DocumentInput(
                    "DEMO-VSD-OTHER-BATCH","OTHER-BATCH",line.sku(),line.quantity(),line.unit(),line.productionDate(),line.expiryDate(),
                    "Синтетический отправитель","Синтетический получатель","DEMO-SITE-A","DEMO-SITE-B","CONFIRMED"))));
        }
        entityManager.flush();
        var updLines=new java.util.ArrayList<UpdService.Line>();
        for (var line:shipment.lines()) updLines.add(new UpdService.Line(String.valueOf(updLines.size()+1),line.sku(),null,
                line.quantity(),line.unit(),List.of(new UpdService.Group(null,line.batchNumber(),false,
                line.codes().stream().map(c -> new UpdService.Identifier("CODE",c.raw())).toList()))));
        upd.create(user,shipment.id(),new UpdService.Input("DEMO-UPD",shipment.plannedShipDate(),updLines));
        return shipment;
    }
    @jakarta.persistence.PersistenceContext private jakarta.persistence.EntityManager entityManager;
}

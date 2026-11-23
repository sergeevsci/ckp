package ru.ckp.shared;

import jakarta.validation.Valid;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import ru.ckp.catalog.CatalogService;
import ru.ckp.identity.TenantPrincipal;
import ru.ckp.reporting.CsvReport;
import ru.ckp.shipment.ShipmentService;
import ru.ckp.verification.VerificationService;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
public class ApiController {
    private final CatalogService catalog;
    private final ShipmentService shipments;
    private final VerificationService verification;
    private final IdempotencyService idempotency;
    public ApiController(CatalogService catalog,ShipmentService shipments,VerificationService verification,IdempotencyService idempotency) {
        this.catalog=catalog; this.shipments=shipments; this.verification=verification; this.idempotency=idempotency;
    }
    @GetMapping("/api/health") public Map<String,String> health() { return Map.of("status","UP"); }
    @GetMapping("/api/v1/products") public List<CatalogService.ProductView> products(@AuthenticationPrincipal TenantPrincipal user) { return catalog.list(user.organizationId()); }
    @PostMapping("/api/v1/catalog/import") @ResponseStatus(org.springframework.http.HttpStatus.CREATED)
    public List<CatalogService.ProductView> catalog(@AuthenticationPrincipal TenantPrincipal user,@Valid @RequestBody CatalogService.CatalogInput input) { return catalog.create(user,input); }
    @GetMapping("/api/v1/shipments") public List<ShipmentService.ShipmentSummary> shipments(@AuthenticationPrincipal TenantPrincipal user,@RequestParam(defaultValue="0") int page) {
        return shipments.list(user.organizationId(),page).stream().map(s -> new ShipmentService.ShipmentSummary(s.id(),s.reference(),s.manufacturer(),s.plannedShipDate(),s.lineCount(),verification.latestStatus(user.organizationId(),s.id()))).toList();
    }
    @PostMapping("/api/v1/shipments/import") @ResponseStatus(org.springframework.http.HttpStatus.CREATED)
    public ShipmentService.ShipmentView create(@AuthenticationPrincipal TenantPrincipal user,@Valid @RequestBody ShipmentService.ShipmentInput input,
                                               @RequestHeader(value="Idempotency-Key",required=false) String key) {
        return idempotency.execute(user,key,"SHIPMENT_CREATE",null,input,ShipmentService.ShipmentView.class,() -> shipments.create(user,input));
    }
    @GetMapping("/api/v1/shipments/{id}") public ShipmentService.ShipmentView shipment(@AuthenticationPrincipal TenantPrincipal user,@PathVariable UUID id) { return shipments.get(user.organizationId(),id); }
    @PostMapping("/api/v1/shipments/{id}/verifications") @ResponseStatus(org.springframework.http.HttpStatus.CREATED)
    public VerificationService.Report verify(@AuthenticationPrincipal TenantPrincipal user,@PathVariable UUID id) { return verification.run(user,id); }
    @GetMapping("/api/v1/shipments/{id}/verifications") public List<VerificationService.Report> history(@AuthenticationPrincipal TenantPrincipal user,@PathVariable UUID id) { return verification.list(user.organizationId(),id); }
    @GetMapping({"/api/v1/verifications/{id}","/api/v1/verifications/{id}/report"})
    public VerificationService.Report report(@AuthenticationPrincipal TenantPrincipal user,@PathVariable UUID id) { return verification.get(user.organizationId(),id); }
    @GetMapping("/api/v1/verifications/{id}/report.csv") public ResponseEntity<String> csv(@AuthenticationPrincipal TenantPrincipal user,@PathVariable UUID id) {
        var report=verification.get(user.organizationId(),id);
        return ResponseEntity.ok().header(HttpHeaders.CONTENT_DISPOSITION,"attachment; filename=ckp-report-"+id+".csv")
                .header(HttpHeaders.CONTENT_TYPE,"text/csv;charset=UTF-8").body(CsvReport.export(report));
    }
}

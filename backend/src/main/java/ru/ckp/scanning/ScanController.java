package ru.ckp.scanning;

import jakarta.validation.Valid;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import ru.ckp.identity.TenantPrincipal;
import ru.ckp.shared.IdempotencyService;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1")
public class ScanController {
    private final ScanService service;
    private final IdempotencyService idempotency;
    public ScanController(ScanService service,IdempotencyService idempotency) { this.service=service; this.idempotency=idempotency; }
    @PostMapping("/shipments/{id}/scan-sessions")
    public ScanService.SessionView create(@AuthenticationPrincipal TenantPrincipal actor,@PathVariable UUID id,
                                         @RequestHeader(value="Idempotency-Key",required=false) String key) {
        return idempotency.execute(actor,key,"SCAN_SESSION_CREATE",id,null,ScanService.SessionView.class,()->service.create(actor,id));
    }
    @GetMapping("/shipments/{id}/scan-sessions")
    public List<ScanService.SessionView> list(@AuthenticationPrincipal TenantPrincipal actor,@PathVariable UUID id,
                                            @RequestParam(required=false) Long revision) {
        return revision==null?service.list(actor.organizationId(),id):service.list(actor.organizationId(),id,revision);
    }
    @GetMapping("/scan-sessions/{id}")
    public ScanService.SessionView get(@AuthenticationPrincipal TenantPrincipal actor,@PathVariable UUID id) { return service.get(actor.organizationId(),id); }
    @PostMapping("/scan-sessions/{id}/events")
    public ScanService.SessionView append(@AuthenticationPrincipal TenantPrincipal actor,@PathVariable UUID id,@Valid @RequestBody ScanService.EventInput input,
                                         @RequestHeader(value="Idempotency-Key",required=false) String key) {
        return idempotency.execute(actor,key,"SCAN_EVENT",id,input,ScanService.SessionView.class,()->service.append(actor,id,input));
    }
}

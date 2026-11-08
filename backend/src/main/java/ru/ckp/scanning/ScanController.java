package ru.ckp.scanning;

import jakarta.validation.Valid;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import ru.ckp.identity.TenantPrincipal;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1")
public class ScanController {
    private final ScanService service;
    public ScanController(ScanService service) { this.service=service; }
    @PostMapping("/shipments/{id}/scan-sessions")
    public ScanService.SessionView create(@AuthenticationPrincipal TenantPrincipal actor,@PathVariable UUID id) { return service.create(actor,id); }
    @GetMapping("/shipments/{id}/scan-sessions")
    public List<ScanService.SessionView> list(@AuthenticationPrincipal TenantPrincipal actor,@PathVariable UUID id) { return service.list(actor.organizationId(),id); }
    @GetMapping("/scan-sessions/{id}")
    public ScanService.SessionView get(@AuthenticationPrincipal TenantPrincipal actor,@PathVariable UUID id) { return service.get(actor.organizationId(),id); }
    @PostMapping("/scan-sessions/{id}/events")
    public ScanService.SessionView append(@AuthenticationPrincipal TenantPrincipal actor,@PathVariable UUID id,@Valid @RequestBody ScanService.EventInput input) {
        return service.append(actor,id,input);
    }
}

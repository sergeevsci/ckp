package ru.ckp.verification;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import ru.ckp.identity.TenantPrincipal;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/shipments/{id}")
public class ShipmentVerificationController {
    private final VerificationService verification;
    private final ShipmentIssues issues;
    public ShipmentVerificationController(VerificationService verification,ShipmentIssues issues) {
        this.verification=verification; this.issues=issues;
    }
    @GetMapping("/state")
    public VerificationService.State state(@AuthenticationPrincipal TenantPrincipal actor,@PathVariable UUID id) {
        return verification.state(actor.organizationId(),id);
    }
    @GetMapping("/verification-state")
    public List<VerificationService.RunState> states(@AuthenticationPrincipal TenantPrincipal actor,@PathVariable UUID id) {
        return verification.states(actor.organizationId(),id);
    }
    @GetMapping("/issues")
    public List<ShipmentIssues.Issue> issues(@AuthenticationPrincipal TenantPrincipal actor,@PathVariable UUID id,
            @RequestParam(defaultValue="0") int page,@RequestParam(defaultValue="50") int size,
            @RequestParam(defaultValue="") String status,@RequestParam(defaultValue="") String sku,
            @RequestParam(defaultValue="") String batch,@RequestParam(defaultValue="") String rule) {
        return issues.list(actor.organizationId(),id,page,size,status,sku,batch,rule);
    }
}

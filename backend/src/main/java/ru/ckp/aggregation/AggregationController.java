package ru.ckp.aggregation;

import jakarta.validation.Valid;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import ru.ckp.identity.TenantPrincipal;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/shipments/{id}/aggregation")
public class AggregationController {
    private final AggregationService service;
    public AggregationController(AggregationService service) { this.service=service; }
    @PostMapping public AggregationService.View create(@AuthenticationPrincipal TenantPrincipal actor,@PathVariable UUID id,
                                                       @Valid @RequestBody AggregationService.ImportInput input) {
        return service.create(actor,id,input);
    }
    @GetMapping public AggregationService.View get(@AuthenticationPrincipal TenantPrincipal actor,@PathVariable UUID id,
                                                  @RequestParam(required=false) Long revision) {
        return revision==null?service.get(actor.organizationId(),id):service.get(actor.organizationId(),id,revision);
    }
}

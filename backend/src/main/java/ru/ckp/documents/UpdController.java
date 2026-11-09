package ru.ckp.documents;

import jakarta.validation.Valid;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import ru.ckp.identity.TenantPrincipal;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/shipments/{id}/upd")
public class UpdController {
    private final UpdService service;
    public UpdController(UpdService service) { this.service=service; }
    @GetMapping public List<UpdService.Document> list(@AuthenticationPrincipal TenantPrincipal actor,@PathVariable UUID id) {
        return service.list(actor.organizationId(),id);
    }
    @PostMapping public UpdService.Document create(@AuthenticationPrincipal TenantPrincipal actor,@PathVariable UUID id,
                                                  @Valid @RequestBody UpdService.Input input) {
        return service.create(actor,id,input);
    }
    @PostMapping("/xml") public UpdService.Document xml(@AuthenticationPrincipal TenantPrincipal actor,@PathVariable UUID id,
                                                       @Valid @RequestBody UpdService.XmlInput input) {
        return service.createXml(actor,id,input);
    }
}

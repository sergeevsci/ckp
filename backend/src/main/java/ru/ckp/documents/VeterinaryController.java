package ru.ckp.documents;

import jakarta.validation.Valid;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import ru.ckp.identity.TenantPrincipal;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/shipments/{id}/veterinary-documents")
public class VeterinaryController {
    private final VeterinaryService service;
    public VeterinaryController(VeterinaryService service) { this.service=service; }
    @PostMapping public List<VeterinaryService.DocumentView> create(@AuthenticationPrincipal TenantPrincipal actor,@PathVariable UUID id,
                                                                   @Valid @RequestBody VeterinaryService.ImportInput input) {
        return service.create(actor,id,input);
    }
    @GetMapping public List<VeterinaryService.DocumentView> list(@AuthenticationPrincipal TenantPrincipal actor,@PathVariable UUID id,
                                                               @RequestParam(required=false) Long revision) {
        return revision==null?service.list(actor.organizationId(),id):service.list(actor.organizationId(),id,revision);
    }
}

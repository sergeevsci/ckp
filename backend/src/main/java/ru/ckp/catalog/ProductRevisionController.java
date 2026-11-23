package ru.ckp.catalog;

import jakarta.validation.Valid;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import ru.ckp.identity.TenantPrincipal;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/products/{productId}/revisions")
public class ProductRevisionController {
    private final CatalogService catalog;
    public ProductRevisionController(CatalogService catalog) { this.catalog=catalog; }

    @GetMapping public List<CatalogService.Revision> list(@AuthenticationPrincipal TenantPrincipal actor,
            @PathVariable UUID productId,@RequestParam(defaultValue="0") int page,@RequestParam(defaultValue="50") int size) {
        return catalog.revisions(actor.organizationId(),productId,page,size);
    }

    @GetMapping("/{revision}") public CatalogService.Revision get(@AuthenticationPrincipal TenantPrincipal actor,
            @PathVariable UUID productId,@PathVariable long revision) {
        return catalog.revision(actor.organizationId(),productId,revision);
    }

    @PostMapping
    public CatalogService.Revision create(@AuthenticationPrincipal TenantPrincipal actor,@PathVariable UUID productId,
            @Valid @RequestBody CatalogService.RevisionInput input) {
        return catalog.revise(actor,productId,input);
    }
}

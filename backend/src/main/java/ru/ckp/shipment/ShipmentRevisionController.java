package ru.ckp.shipment;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import ru.ckp.identity.TenantPrincipal;
import ru.ckp.shared.ApiException;
import ru.ckp.shared.IdempotencyService;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/shipments/{id}")
public class ShipmentRevisionController {
    public record RevisionInput(@NotNull @Positive Long expectedRevision,@NotBlank @Size(max=1000) String reason,
                                @NotNull @Valid ShipmentService.ShipmentInput data) {}
    public record ArchiveInput(@NotNull @Positive Long expectedRevision) {}
    private final ShipmentService shipments;
    private final IdempotencyService idempotency;
    public ShipmentRevisionController(ShipmentService shipments,IdempotencyService idempotency) {
        this.shipments=shipments; this.idempotency=idempotency;
    }

    @GetMapping("/revisions")
    public List<ShipmentService.RevisionSummary> history(@AuthenticationPrincipal TenantPrincipal actor,@PathVariable UUID id,
            @RequestParam(defaultValue="0") int page,@RequestParam(defaultValue="100") int size) {
        return shipments.history(actor.organizationId(),id,page,size);
    }

    @GetMapping("/revisions/{revision}")
    public ShipmentService.ShipmentView revision(@AuthenticationPrincipal TenantPrincipal actor,@PathVariable UUID id,@PathVariable long revision) {
        return shipments.revision(actor.organizationId(),id,revision);
    }

    @PostMapping("/revisions") @ResponseStatus(HttpStatus.CREATED)
    public ShipmentService.ShipmentView revise(@AuthenticationPrincipal TenantPrincipal actor,@PathVariable UUID id,
            @RequestHeader(value="Idempotency-Key",required=false) String key,@Valid @RequestBody RevisionInput input) {
        if (key==null) throw ApiException.invalid("Укажите Idempotency-Key");
        return idempotency.execute(actor,key,"SHIPMENT_REVISE",id,input,ShipmentService.ShipmentView.class,
                () -> shipments.revise(actor,id,input.expectedRevision(),input.reason(),input.data()));
    }

    @PostMapping("/archive")
    public ShipmentService.ShipmentView archive(@AuthenticationPrincipal TenantPrincipal actor,@PathVariable UUID id,
            @RequestHeader(value="Idempotency-Key",required=false) String key,@Valid @RequestBody ArchiveInput input) {
        if (key==null) throw ApiException.invalid("Укажите Idempotency-Key");
        return idempotency.execute(actor,key,"SHIPMENT_ARCHIVE",id,input,ShipmentService.ShipmentView.class,
                () -> shipments.archive(actor,id,input.expectedRevision()));
    }
}

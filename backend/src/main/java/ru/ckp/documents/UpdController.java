package ru.ckp.documents;

import jakarta.validation.Valid;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import ru.ckp.identity.TenantPrincipal;
import ru.ckp.shared.ApiException;
import ru.ckp.shared.IdempotencyService;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/shipments/{id}/upd")
public class UpdController {
    private final UpdService service;
    private final IdempotencyService idempotency;
    public UpdController(UpdService service,IdempotencyService idempotency) { this.service=service; this.idempotency=idempotency; }
    @GetMapping public List<UpdService.Document> list(@AuthenticationPrincipal TenantPrincipal actor,@PathVariable UUID id) {
        return service.list(actor.organizationId(),id);
    }
    @PostMapping public UpdService.Document create(@AuthenticationPrincipal TenantPrincipal actor,@PathVariable UUID id,
                                                  @RequestHeader(value="Idempotency-Key",required=false) String key,
                                                  @Valid @RequestBody UpdService.Input input) {
        return key==null?service.create(actor,id,input):
                idempotency.execute(actor,key,"UPD_CREATE",id,input,UpdService.Document.class,()->service.create(actor,id,input));
    }
    @PostMapping("/xml") public UpdService.Document xml(@AuthenticationPrincipal TenantPrincipal actor,@PathVariable UUID id,
                                                       @RequestHeader(value="Idempotency-Key",required=false) String key,
                                                        @Valid @RequestBody UpdService.XmlInput input) {
        return key==null?service.createXml(actor,id,input):
                idempotency.execute(actor,key,"UPD_XML_CREATE",id,input,UpdService.Document.class,()->service.createXml(actor,id,input));
    }
    @PostMapping("/revisions") public UpdService.Document revise(@AuthenticationPrincipal TenantPrincipal actor,@PathVariable UUID id,
                                                                @RequestHeader("Idempotency-Key") String key,
                                                                @Valid @RequestBody UpdService.RevisionInput input) {
        if (key.isBlank()) throw ApiException.invalid("Требуется Idempotency-Key");
        return idempotency.execute(actor,key,"UPD_REVISION_IMPORT",id,input,UpdService.Document.class,
                ()->service.createRevision(actor,id,input));
    }
    @GetMapping("/revisions") public UpdService.RevisionPage history(@AuthenticationPrincipal TenantPrincipal actor,@PathVariable UUID id,
                                                                    @RequestParam(defaultValue="0") int page,
                                                                    @RequestParam(defaultValue="50") int size) {
        return service.history(actor.organizationId(),id,page,size);
    }
    @GetMapping("/revisions/{revision}") public UpdService.Document revision(@AuthenticationPrincipal TenantPrincipal actor,
                                                                            @PathVariable UUID id,@PathVariable long revision) {
        return service.get(actor.organizationId(),id,revision);
    }
    @GetMapping("/revisions/{revision}/original") public ResponseEntity<byte[]> original(@AuthenticationPrincipal TenantPrincipal actor,
                                                                                       @PathVariable UUID id,@PathVariable long revision) {
        return download(service.original(actor.organizationId(),id,revision),"upd-"+revision+".bin");
    }
    @GetMapping("/{documentId}/original") public ResponseEntity<byte[]> originalById(@AuthenticationPrincipal TenantPrincipal actor,
                                                                                    @PathVariable UUID id,@PathVariable UUID documentId) {
        return download(service.originalById(actor.organizationId(),id,documentId),"upd-"+documentId+".bin");
    }
    private ResponseEntity<byte[]> download(byte[] bytes,String filename) {
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_OCTET_STREAM)
                .header(HttpHeaders.CONTENT_DISPOSITION,"attachment; filename=\""+filename+"\"")
                .header(HttpHeaders.CACHE_CONTROL,"no-store").header("X-Content-Type-Options","nosniff").body(bytes);
    }
}

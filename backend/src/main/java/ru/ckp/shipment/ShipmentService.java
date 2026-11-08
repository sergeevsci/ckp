package ru.ckp.shipment;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.ckp.identity.TenantPrincipal;
import ru.ckp.marking.Gs1;
import ru.ckp.shared.ApiException;
import ru.ckp.shared.Audit;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

@Service
public class ShipmentService {
    public record CodeInput(@NotBlank @Size(max=512) String raw) {}
    public record LineInput(@NotBlank @Size(max=80) String sku, @NotBlank @Size(max=100) String batchNumber,
                            LocalDate productionDate, LocalDate expiryDate,
                            @NotNull @DecimalMin("0.001") @Digits(integer=9,fraction=3) BigDecimal quantity,
                            @NotBlank @Size(max=20) String unit, @Size(max=128) String unitBarcode,
                            @Size(max=128) String groupBarcode, @NotNull @Size(max=10000) List<@NotNull @Valid CodeInput> codes) {}
    public record ShipmentInput(@NotBlank @Size(max=100) String reference, @NotBlank @Size(max=200) String manufacturer,
                                @NotNull LocalDate plannedShipDate, @NotEmpty @Size(max=500) List<@NotNull @Valid LineInput> lines) {}
    public record CodeView(UUID id,String raw,String identity,String gtin) {}
    public record LineView(UUID id,String sku,String batchNumber,LocalDate productionDate,LocalDate expiryDate,
                           BigDecimal quantity,String unit,String unitBarcode,String groupBarcode,List<CodeView> codes) {}
    public record ShipmentView(UUID id,String reference,String manufacturer,LocalDate plannedShipDate,List<LineView> lines) {}
    public record ShipmentSummary(UUID id,String reference,String manufacturer,LocalDate plannedShipDate,int lineCount,String status) {}
    private final ShipmentRepository shipments;
    private final Audit audit;
    public ShipmentService(ShipmentRepository shipments,Audit audit) { this.shipments=shipments; this.audit=audit; }

    @Transactional public ShipmentView create(TenantPrincipal actor,ShipmentInput input) {
        if (input.lines.stream().mapToInt(l -> l.codes.size()).sum()>10000) throw ApiException.invalid("Не более 10000 кодов в поставке");
        Shipment s=new Shipment(); s.id=UUID.randomUUID(); s.organizationId=actor.organizationId();
        s.reference=input.reference; s.manufacturer=input.manufacturer; s.plannedShipDate=input.plannedShipDate;
        s.createdAt=Instant.now(); s.source="MANUFACTURER_IMPORT";
        for (var line : input.lines) {
            Shipment.Batch batch=new Shipment.Batch(); batch.id=UUID.randomUUID(); batch.organizationId=s.organizationId;
            batch.sku=line.sku; batch.batchNumber=line.batchNumber; batch.productionDate=line.productionDate;
            batch.expiryDate=line.expiryDate; batch.source=s.source; batch.receivedAt=s.createdAt;
            Shipment.Item item=new Shipment.Item(); item.id=UUID.randomUUID(); item.organizationId=s.organizationId;
            item.lineNumber=s.lines.size()+1; item.sku=line.sku; item.batch=batch; item.quantity=line.quantity;
            item.unit=line.unit; item.unitBarcode=line.unitBarcode; item.groupBarcode=line.groupBarcode;
            for (var code : line.codes) {
                var parsed=Gs1.parse(code.raw);
                Shipment.Code c=new Shipment.Code(); c.id=UUID.randomUUID(); c.organizationId=s.organizationId;
                c.ordinal=item.codes.size()+1; c.raw=code.raw; c.identity=parsed.identity(); c.gtin=parsed.gtin(); c.parseError=parsed.error();
                item.codes.add(c);
            }
            s.lines.add(item);
        }
        shipments.save(s); audit.record(actor,"SHIPMENT_IMPORT",s.id); return view(s);
    }
    @Transactional(readOnly=true) public ShipmentView get(UUID org,UUID id) { return view(load(org,id)); }
    public Shipment load(UUID org,UUID id) { return shipments.findByIdAndOrganizationId(id,org).orElseThrow(ApiException::notFound); }
    @Transactional(readOnly=true) public List<ShipmentSummary> list(UUID org,int page) {
        if (page<0) throw ApiException.invalid("Неверный номер страницы");
        return shipments.findByOrganizationIdOrderByCreatedAtDesc(org,PageRequest.of(page,100)).stream()
                .map(s -> new ShipmentSummary(s.id,s.reference,s.manufacturer,s.plannedShipDate,s.lines.size(),"NOT_CHECKED")).toList();
    }
    public static ShipmentView view(Shipment s) { return new ShipmentView(s.id,s.reference,s.manufacturer,s.plannedShipDate,
            s.lines.stream().map(l -> new LineView(l.id,l.sku,l.batch.batchNumber,l.batch.productionDate,l.batch.expiryDate,l.quantity,l.unit,l.unitBarcode,l.groupBarcode,
                    l.codes.stream().map(c -> new CodeView(c.id,c.raw,c.identity,c.gtin)).toList())).toList()); }
}

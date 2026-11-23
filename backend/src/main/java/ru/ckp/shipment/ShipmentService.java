package ru.ckp.shipment;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.data.domain.PageRequest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.ckp.identity.TenantPrincipal;
import ru.ckp.marking.Gs1;
import ru.ckp.shared.ApiException;
import ru.ckp.shared.Audit;
import ru.ckp.shared.RevisionService;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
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
    public record ShipmentView(UUID id,String reference,String manufacturer,LocalDate plannedShipDate,List<LineView> lines,
                               long currentRevision,long inputVersion,Instant archivedAt) {
        public ShipmentView(UUID id,String reference,String manufacturer,LocalDate plannedShipDate,List<LineView> lines) {
            this(id,reference,manufacturer,plannedShipDate,lines,1,1,null);
        }
    }
    public record RevisionSummary(long revision,Instant createdAt,UUID createdBy,String reason) {}
    public record ShipmentSummary(UUID id,String reference,String manufacturer,LocalDate plannedShipDate,int lineCount,String status) {}
    private final ShipmentRepository shipments;
    private final Audit audit;
    private final RevisionService revisions;
    private final JdbcClient jdbc;
    private final ObjectMapper json;
    public ShipmentService(ShipmentRepository shipments,Audit audit,RevisionService revisions,JdbcClient jdbc,ObjectMapper json) {
        this.shipments=shipments; this.audit=audit; this.revisions=revisions; this.jdbc=jdbc; this.json=json;
    }

    @Transactional public ShipmentView create(TenantPrincipal actor,ShipmentInput input) {
        validateSize(input);
        Shipment s=new Shipment(); s.id=UUID.randomUUID(); s.organizationId=actor.organizationId();
        s.createdAt=Instant.now(); s.source="MANUFACTURER_IMPORT";
        append(s,input);
        shipments.saveAndFlush(s);
        var result=view(s);
        snapshot(actor,result,"Импорт поставки");
        audit.record(actor,"SHIPMENT_IMPORT",s.id); return result;
    }

    /** Draft corrections also append a new immutable revision; there is no in-place draft edit. */
    @Transactional public ShipmentView revise(TenantPrincipal actor,UUID id,Long expectedRevision,String reason,ShipmentInput input) {
        var head=revisions.lock(actor.organizationId(),id);
        revisions.expect(head,expectedRevision); revisions.assertEditable(head);
        if (reason==null || reason.isBlank() || reason.length()>1000) throw ApiException.invalid("Укажите причину изменения (до 1000 символов)");
        validateSize(input);
        Shipment s=load(actor.organizationId(),id);
        s.currentRevision=head.revision()+1;
        append(s,input);
        shipments.flush();
        s.inputVersion=revisions.changed(actor.organizationId(),id);
        var result=view(s);
        snapshot(actor,result,reason.trim());
        audit.record(actor,"SHIPMENT_REVISION_CREATED",id,"SUCCESS",Map.of(
                "previousRevision",Long.toString(head.revision()),"newRevision",Long.toString(s.currentRevision),"reason",reason.trim()));
        return result;
    }

    @Transactional public ShipmentView archive(TenantPrincipal actor,UUID id,Long expectedRevision) {
        var head=revisions.lock(actor.organizationId(),id);
        revisions.expect(head,expectedRevision); revisions.assertEditable(head);
        Shipment s=load(actor.organizationId(),id);
        s.archivedAt=Instant.now();
        shipments.flush();
        s.inputVersion=revisions.changed(actor.organizationId(),id);
        audit.record(actor,"SHIPMENT_ARCHIVED",id,"SUCCESS",Map.of(
                "previousRevision",Long.toString(head.revision()),"newRevision",Long.toString(s.currentRevision),"reason","Архивирование поставки"));
        return view(s);
    }

    private void validateSize(ShipmentInput input) {
        if (input.lines.stream().mapToInt(l -> l.codes.size()).sum()>10000) throw ApiException.invalid("Не более 10000 кодов в поставке");
    }

    private void append(Shipment s,ShipmentInput input) {
        s.reference=input.reference; s.manufacturer=input.manufacturer; s.plannedShipDate=input.plannedShipDate;
        int lineNumber=0;
        for (var line : input.lines) {
            Shipment.Batch batch=new Shipment.Batch(); batch.id=UUID.randomUUID(); batch.organizationId=s.organizationId;
            batch.sku=line.sku; batch.batchNumber=line.batchNumber; batch.productionDate=line.productionDate;
            batch.expiryDate=line.expiryDate; batch.source=s.source; batch.receivedAt=Instant.now();
            Shipment.Item item=new Shipment.Item(); item.id=UUID.randomUUID(); item.organizationId=s.organizationId;
            item.lineNumber=++lineNumber; item.shipmentRevision=s.currentRevision; item.sku=line.sku; item.batch=batch; item.quantity=line.quantity;
            item.unit=line.unit; item.unitBarcode=line.unitBarcode; item.groupBarcode=line.groupBarcode;
            for (var code : line.codes) {
                var parsed=Gs1.parse(code.raw);
                Shipment.Code c=new Shipment.Code(); c.id=UUID.randomUUID(); c.organizationId=s.organizationId;
                c.ordinal=item.codes.size()+1; c.raw=code.raw; c.identity=parsed.identity(); c.gtin=parsed.gtin(); c.parseError=parsed.error();
                item.codes.add(c);
            }
            s.lines.add(item);
        }
    }

    private void snapshot(TenantPrincipal actor,ShipmentView shipment,String reason) {
        try {
            jdbc.sql("""
                    insert into shipment_revisions(organization_id,shipment_id,revision,snapshot,created_at,created_by,reason)
                    values (?,?,?,?,?,?,?)
                    """).params(actor.organizationId(),shipment.id(),shipment.currentRevision(),json.writeValueAsString(shipment),
                            Timestamp.from(Instant.now()),actor.userId(),reason).update();
        } catch (JsonProcessingException e) { throw new IllegalStateException("Не удалось сохранить ревизию поставки",e); }
    }

    @Transactional(readOnly=true) public List<RevisionSummary> history(UUID org,UUID id,int page,int size) {
        revisions.head(org,id);
        if (page<0 || size<1 || size>100) throw ApiException.invalid("Неверные параметры страницы (size: 1–100)");
        return jdbc.sql("""
                select revision,created_at,created_by,reason from shipment_revisions
                where organization_id=? and shipment_id=? order by revision desc limit ? offset ?
                """).params(org,id,size,(long)page*size).query((rs,n) -> new RevisionSummary(rs.getLong("revision"),
                        rs.getTimestamp("created_at").toInstant(),rs.getObject("created_by",UUID.class),rs.getString("reason"))).list();
    }

    @Transactional(readOnly=true) public ShipmentView revision(UUID org,UUID id,long revision) {
        String snapshot=jdbc.sql("""
                select snapshot from shipment_revisions where organization_id=? and shipment_id=? and revision=?
                """).params(org,id,revision).query(String.class).optional().orElseThrow(ApiException::notFound);
        return readSnapshot(snapshot);
    }
    private ShipmentView readSnapshot(String snapshot) {
        try { return json.readValue(snapshot,ShipmentView.class); }
        catch (JsonProcessingException e) { throw new IllegalStateException("Не удалось прочитать ревизию поставки",e); }
    }
    @Transactional(readOnly=true) public ShipmentView get(UUID org,UUID id) { return view(load(org,id)); }
    public Shipment load(UUID org,UUID id) { return shipments.findByIdAndOrganizationId(id,org).orElseThrow(ApiException::notFound); }
    @Transactional(readOnly=true) public List<ShipmentSummary> list(UUID org,int page) {
        if (page<0) throw ApiException.invalid("Неверный номер страницы");
        return shipments.findByOrganizationIdOrderByCreatedAtDesc(org,PageRequest.of(page,100)).stream()
                .map(s -> new ShipmentSummary(s.id,s.reference,s.manufacturer,s.plannedShipDate,
                        (int)s.lines.stream().filter(l -> l.shipmentRevision==s.currentRevision).count(),s.archivedAt==null ? "NOT_CHECKED" : "ARCHIVED")).toList();
    }
    public static ShipmentView view(Shipment s) { return new ShipmentView(s.id,s.reference,s.manufacturer,s.plannedShipDate,
            s.lines.stream().filter(l -> l.shipmentRevision==s.currentRevision).map(l -> new LineView(l.id,l.sku,l.batch.batchNumber,l.batch.productionDate,l.batch.expiryDate,l.quantity,l.unit,l.unitBarcode,l.groupBarcode,
                    l.codes.stream().map(c -> new CodeView(c.id,c.raw,c.identity,c.gtin)).toList())).toList(),s.currentRevision,s.inputVersion,s.archivedAt); }
}

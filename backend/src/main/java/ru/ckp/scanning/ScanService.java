package ru.ckp.scanning;

import jakarta.validation.constraints.*;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import ru.ckp.catalog.CatalogService;
import ru.ckp.identity.TenantPrincipal;
import ru.ckp.shared.ApiException;
import ru.ckp.shared.Audit;
import ru.ckp.shipment.ShipmentService;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

@Service
public class ScanService {
    public record EventInput(@NotNull UUID lineId,@NotBlank @Pattern(regexp="GROUP|UNIT|MARKING") String step,
                             @NotBlank @Size(max=512) String raw) {}
    public record EventView(UUID id,String operator,Instant occurredAt,UUID lineId,String step,String raw,
                            String identity,String status,String reason) {}
    public record SessionView(UUID id,UUID shipmentId,String status,String digitalStatus,String scope,List<EventView> events) {}
    private final JdbcClient jdbc;
    private final ShipmentService shipments;
    private final CatalogService catalog;
    private final Audit audit;
    public ScanService(JdbcClient jdbc,ShipmentService shipments,CatalogService catalog,Audit audit) {
        this.jdbc=jdbc; this.shipments=shipments; this.catalog=catalog; this.audit=audit;
    }

    @Transactional public SessionView create(TenantPrincipal actor,UUID shipmentId) {
        shipments.get(actor.organizationId(),shipmentId);
        String digital=digitalStatus(actor.organizationId(),shipmentId);
        boolean executed=jdbc.sql("select exists(select 1 from verification_runs where organization_id=? and shipment_id=? and execution_state='COMPLETED')")
                .params(actor.organizationId(),shipmentId).query(Boolean.class).single();
        if (!executed) throw ApiException.invalid("Сначала выполните цифровую проверку поставки");
        UUID id=UUID.randomUUID();
        jdbc.sql("insert into scan_sessions(id,organization_id,shipment_id,created_by,created_at,status) values (?,?,?,?,?,?)")
                .params(id,actor.organizationId(),shipmentId,actor.userId(),Timestamp.from(Instant.now()),"INCOMPLETE").update();
        audit.record(actor,"SCAN_SESSION_CREATE",id);
        return new SessionView(id,shipmentId,"INCOMPLETE",digital,"SAMPLE_ONLY",List.of());
    }
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public SessionView get(UUID org,UUID id) { return load(org,id,false); }

    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public List<SessionView> list(UUID org,UUID shipmentId) {
        shipments.get(org,shipmentId);
        return jdbc.sql("select id from scan_sessions where organization_id=? and shipment_id=? order by created_at,id")
                .params(org,shipmentId).query(UUID.class).list().stream().map(id -> load(org,id,false)).toList();
    }

    @Transactional public SessionView append(TenantPrincipal actor,UUID id,EventInput input) {
        var session=load(actor.organizationId(),id,true);
        var shipment=shipments.get(actor.organizationId(),session.shipmentId());
        var line=shipment.lines().stream().filter(l -> l.id().equals(input.lineId())).findFirst().orElseThrow(ApiException::notFound);
        var product=catalog.list(actor.organizationId()).stream().filter(p -> p.sku().equals(line.sku())).findFirst().orElse(null);
        var history=new ArrayList<>(session.events().stream().map(e -> new ScanRules.Previous(e.lineId(),e.step(),e.identity(),e.status())).toList());
        var decision=ScanRules.evaluate(history,line,product,input.step(),input.raw());
        UUID eventId=UUID.randomUUID(); Instant now=Instant.now();
        jdbc.sql("""
                insert into scan_events(id,organization_id,session_id,shipment_id,ordinal,operator_id,operator_name,
                  occurred_at,line_id,step,raw,identity,status,reason) values (?,?,?,?,?,?,?,?,?,?,?,?,?,?)
                """).params(eventId,actor.organizationId(),id,session.shipmentId(),history.size()+1,actor.userId(),actor.username(),
                        Timestamp.from(now),line.id(),input.step(),input.raw(),decision.identity(),decision.status(),decision.reason()).update();
        history.add(new ScanRules.Previous(line.id(),input.step(),decision.identity(),decision.status()));
        String status=ScanRules.status(history);
        jdbc.sql("update scan_sessions set status=? where id=? and organization_id=?").params(status,id,actor.organizationId()).update();
        audit.record(actor,"SCAN_EVENT",eventId);
        var events=new ArrayList<>(session.events());
        events.add(new EventView(eventId,actor.username(),now,line.id(),input.step(),input.raw(),decision.identity(),decision.status(),decision.reason()));
        return new SessionView(id,session.shipmentId(),status,session.digitalStatus(),"SAMPLE_ONLY",List.copyOf(events));
    }

    private SessionView load(UUID org,UUID id,boolean lock) {
        var row=jdbc.sql("select shipment_id,status from scan_sessions where id=? and organization_id=?"+(lock ? " for update" : ""))
                .params(id,org).query((rs,n) -> new SessionView(id,rs.getObject("shipment_id",UUID.class),rs.getString("status"),null,"SAMPLE_ONLY",List.of()))
                .optional().orElseThrow(ApiException::notFound);
        var events=jdbc.sql("select * from scan_events where session_id=? and organization_id=? order by ordinal").params(id,org)
                .query((rs,n) -> new EventView(rs.getObject("id",UUID.class),rs.getString("operator_name"),rs.getTimestamp("occurred_at").toInstant(),
                        rs.getObject("line_id",UUID.class),rs.getString("step"),rs.getString("raw"),rs.getString("identity"),rs.getString("status"),rs.getString("reason"))).list();
        return new SessionView(id,row.shipmentId(),row.status(),digitalStatus(org,row.shipmentId()),"SAMPLE_ONLY",events);
    }
    private String digitalStatus(UUID org,UUID shipmentId) {
        return jdbc.sql("select status from verification_runs where organization_id=? and shipment_id=? order by checked_at desc,id desc limit 1")
                .params(org,shipmentId).query(String.class).optional().orElse("NOT_CHECKED");
    }
}

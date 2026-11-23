package ru.ckp.scanning;

import jakarta.validation.constraints.*;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import ru.ckp.catalog.CatalogService;
import ru.ckp.identity.TenantPrincipal;
import ru.ckp.shared.ApiException;
import ru.ckp.shared.Audit;
import ru.ckp.shared.RevisionService;
import ru.ckp.shared.VerificationFingerprint;
import ru.ckp.shipment.ShipmentService;
import ru.ckp.verification.RuleProfiles;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

@Service
public class ScanService {
    public record EventInput(@NotNull UUID lineId,@NotBlank @Pattern(regexp="GROUP|UNIT|MARKING") String step,
                             @NotBlank @Size(max=512) String raw) {}
    public record EventView(UUID id,String operator,Instant occurredAt,UUID lineId,String step,String raw,
                            String identity,String status,String reason) {}
    public record SessionView(UUID id,UUID shipmentId,String status,String digitalStatus,String scope,List<EventView> events,
                              long shipmentRevision,long catalogVersion) {
        public SessionView(UUID id,UUID shipmentId,String status,String digitalStatus,String scope,List<EventView> events) {
            this(id,shipmentId,status,digitalStatus,scope,events,1,1);
        }
    }
    private final JdbcClient jdbc;
    private final ShipmentService shipments;
    private final CatalogService catalog;
    private final Audit audit;
    private final RevisionService revisions;
    private final RuleProfiles profiles;
    private final VerificationFingerprint fingerprint;
    public ScanService(JdbcClient jdbc,ShipmentService shipments,CatalogService catalog,Audit audit,RevisionService revisions,
                       RuleProfiles profiles,VerificationFingerprint fingerprint) {
        this.jdbc=jdbc; this.shipments=shipments; this.catalog=catalog; this.audit=audit; this.revisions=revisions; this.profiles=profiles;
        this.fingerprint=fingerprint;
    }

    @Transactional public SessionView create(TenantPrincipal actor,UUID shipmentId) {
        UUID org=actor.organizationId();
        var head=lockInputs(org,shipmentId);
        revisions.assertEditable(head);
        if ("STALE".equals(digitalStatus(org,shipmentId,head))) {
            boolean checked=jdbc.sql("select exists(select 1 from verification_runs where organization_id=? and shipment_id=? and execution_state='COMPLETED')")
                    .params(org,shipmentId).query(Boolean.class).single();
            if (!checked) throw ApiException.invalid("Сначала выполните цифровую проверку поставки");
            throw new ApiException(HttpStatus.CONFLICT,"VERIFICATION_STALE","Сначала выполните актуальную цифровую проверку поставки");
        }
        UUID id=UUID.randomUUID();
        jdbc.sql("insert into scan_sessions(id,organization_id,shipment_id,created_by,created_at,status,shipment_revision,catalog_version) values (?,?,?,?,?,?,?,?)")
                .params(id,org,shipmentId,actor.userId(),Timestamp.from(Instant.now().truncatedTo(ChronoUnit.MICROS)),
                        "INCOMPLETE",head.revision(),head.catalogVersion()).update();
        audit.record(actor,"SCAN_SESSION_CREATE",id);
        revisions.changed(org,shipmentId);
        return new SessionView(id,shipmentId,"INCOMPLETE","STALE","SAMPLE_ONLY",List.of(),head.revision(),head.catalogVersion());
    }
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public SessionView get(UUID org,UUID id) { return load(org,id,false); }

    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public List<SessionView> list(UUID org,UUID shipmentId) {
        var head=revisions.head(org,shipmentId);
        return jdbc.sql("select id from scan_sessions where organization_id=? and shipment_id=? and shipment_revision=? and catalog_version=? order by created_at,id")
                .params(org,shipmentId,head.revision(),head.catalogVersion()).query(UUID.class).list().stream().map(id -> load(org,id,false)).toList();
    }

    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public List<SessionView> list(UUID org,UUID shipmentId,long revision) {
        jdbc.sql("select shipment_id from shipment_revisions where organization_id=? and shipment_id=? and revision=?")
                .params(org,shipmentId,revision).query(UUID.class).optional().orElseThrow(ApiException::notFound);
        return jdbc.sql("select id from scan_sessions where organization_id=? and shipment_id=? and shipment_revision=? order by created_at,id")
                .params(org,shipmentId,revision).query(UUID.class).list().stream().map(id -> load(org,id,false)).toList();
    }

    @Transactional public SessionView append(TenantPrincipal actor,UUID id,EventInput input) {
        UUID org=actor.organizationId();
        UUID shipmentId=jdbc.sql("select shipment_id from scan_sessions where id=? and organization_id=?")
                .params(id,org).query(UUID.class).optional().orElseThrow(ApiException::notFound);
        var head=lockInputs(org,shipmentId);
        revisions.assertEditable(head);
        var session=load(org,id,true);
        if (session.shipmentRevision()!=head.revision() || session.catalogVersion()!=head.catalogVersion())
            throw new ApiException(HttpStatus.CONFLICT,"SCAN_SESSION_STALE","Ревизия поставки или каталог изменились; создайте новую сессию");
        var shipment=shipments.get(org,shipmentId);
        var line=shipment.lines().stream().filter(l -> l.id().equals(input.lineId())).findFirst().orElseThrow(ApiException::notFound);
        var product=catalog.list(actor.organizationId()).stream().filter(p -> p.sku().equals(line.sku())).findFirst().orElse(null);
        var history=new ArrayList<>(session.events().stream().map(e -> new ScanRules.Previous(e.lineId(),e.step(),e.identity(),e.status())).toList());
        var decision=ScanRules.evaluate(history,line,product,input.step(),input.raw());
        UUID eventId=UUID.randomUUID(); Instant now=Instant.now().truncatedTo(ChronoUnit.MICROS);
        jdbc.sql("""
                insert into scan_events(id,organization_id,session_id,shipment_id,shipment_revision,ordinal,operator_id,operator_name,
                  occurred_at,line_id,step,raw,identity,status,reason) values (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
                """).params(eventId,actor.organizationId(),id,session.shipmentId(),head.revision(),history.size()+1,actor.userId(),actor.username(),
                        Timestamp.from(now),line.id(),input.step(),input.raw(),decision.identity(),decision.status(),decision.reason()).update();
        history.add(new ScanRules.Previous(line.id(),input.step(),decision.identity(),decision.status()));
        String status=ScanRules.status(history);
        jdbc.sql("update scan_sessions set status=? where id=? and organization_id=?").params(status,id,actor.organizationId()).update();
        audit.record(actor,"SCAN_EVENT",eventId);
        revisions.changed(org,shipmentId);
        var events=new ArrayList<>(session.events());
        events.add(new EventView(eventId,actor.username(),now,line.id(),input.step(),input.raw(),decision.identity(),decision.status(),decision.reason()));
        return new SessionView(id,session.shipmentId(),status,"STALE","SAMPLE_ONLY",List.copyOf(events),head.revision(),head.catalogVersion());
    }

    private SessionView load(UUID org,UUID id,boolean lock) {
        var row=jdbc.sql("select shipment_id,status,shipment_revision,catalog_version from scan_sessions where id=? and organization_id=?"+(lock ? " for update" : ""))
                .params(id,org).query((rs,n) -> new SessionView(id,rs.getObject("shipment_id",UUID.class),rs.getString("status"),null,"SAMPLE_ONLY",List.of(),
                        rs.getLong("shipment_revision"),rs.getLong("catalog_version")))
                .optional().orElseThrow(ApiException::notFound);
        var events=jdbc.sql("select * from scan_events where session_id=? and organization_id=? order by ordinal").params(id,org)
                .query((rs,n) -> new EventView(rs.getObject("id",UUID.class),rs.getString("operator_name"),rs.getTimestamp("occurred_at").toInstant(),
                        rs.getObject("line_id",UUID.class),rs.getString("step"),rs.getString("raw"),rs.getString("identity"),rs.getString("status"),rs.getString("reason"))).list();
        var head=revisions.head(org,row.shipmentId());
        String digital=row.shipmentRevision()==head.revision() && row.catalogVersion()==head.catalogVersion()
                ?digitalStatus(org,row.shipmentId(),head):"STALE";
        return new SessionView(id,row.shipmentId(),row.status(),digital,"SAMPLE_ONLY",events,row.shipmentRevision(),row.catalogVersion());
    }
    private String digitalStatus(UUID org,UUID shipmentId,RevisionService.Head head) {
        if (head.archived()) return "STALE";
        var report=jdbc.sql("""
                select id from verification_runs where organization_id=? and shipment_id=? and execution_state='COMPLETED'
                and shipment_revision=? and input_version=? and catalog_version=? and rule_version=? and input_fingerprint=?
                order by checked_at desc,id desc limit 1
                """).params(org,shipmentId,head.revision(),head.inputVersion(),head.catalogVersion(),profiles.getVersion(),
                        fingerprint.calculate(org,catalog.list(org)))
                .query(UUID.class).optional();
        if (report.isEmpty()) return "STALE";
        var statuses=jdbc.sql("select status from verification_results where organization_id=? and run_id=? and rule_id<>'PHYSICAL_SAMPLE'")
                .params(org,report.get()).query(String.class).list();
        if (statuses.contains("HOLD")) return "HOLD";
        return statuses.isEmpty() || statuses.contains("INCOMPLETE")?"INCOMPLETE":"PASS";
    }

    private RevisionService.Head lockInputs(UUID org,UUID shipmentId) {
        // Same organization -> shipment -> session lock order as verification completion.
        jdbc.sql("select id from organizations where id=? for share").param(org)
                .query(UUID.class).optional().orElseThrow(ApiException::notFound);
        return revisions.lock(org,shipmentId);
    }
}

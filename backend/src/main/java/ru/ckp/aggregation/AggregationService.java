package ru.ckp.aggregation;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.ckp.identity.TenantPrincipal;
import ru.ckp.shared.ApiException;
import ru.ckp.shared.Audit;
import ru.ckp.shared.RevisionService;
import ru.ckp.shipment.ShipmentService.ShipmentView;
import ru.ckp.verification.Finding;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;

@Service
public class AggregationService {
    public static final String SOURCE="MANUFACTURER_IMPORT";
    public record ImportInput(@NotEmpty @Size(max=1000) List<@NotNull @Valid PackageInput> packages) {}
    public record PackageInput(@NotBlank @Size(max=128) String code,
                               @NotNull @Pattern(regexp="KITU|KIGU") String type,
                               @NotNull @Size(max=10000) List<@NotNull @Valid ContentInput> children) {}
    public record ContentInput(@NotNull @Pattern(regexp="CODE|PACKAGE") String kind,
                               @NotBlank @Size(max=128) String value) {}
    public record PackageView(UUID id,String code,String type,String source,Instant receivedAt,List<ContentInput> children) {}
    public record View(UUID shipmentId,List<PackageView> packages) {}
    private final JdbcClient jdbc;
    private final Audit audit;
    private final RevisionService revisions;
    public AggregationService(JdbcClient jdbc,Audit audit,RevisionService revisions) {
        this.jdbc=jdbc; this.audit=audit; this.revisions=revisions;
    }

    @Transactional public View create(TenantPrincipal actor,UUID shipmentId,ImportInput input) {
        UUID org=actor.organizationId();
        var head=revisions.lock(org,shipmentId);
        revisions.assertEditable(head);
        validateImport(input);
        if (jdbc.sql("select count(*) from package_units where organization_id=? and shipment_id=? and shipment_revision=?")
                .params(org,shipmentId,head.revision()).query(Integer.class).single()>0)
            throw new ApiException(HttpStatus.CONFLICT,"AGGREGATION_EXISTS","Агрегация поставки уже импортирована");
        Instant now=Instant.now().truncatedTo(ChronoUnit.MICROS);
        for (var unit : input.packages()) {
            UUID id=UUID.randomUUID();
            jdbc.sql("insert into package_units(id,organization_id,shipment_id,shipment_revision,code,type,source,received_at) values (?,?,?,?,?,?,?,?)")
                    .params(id,org,shipmentId,head.revision(),unit.code(),unit.type(),SOURCE,Timestamp.from(now)).update();
            int ordinal=0;
            for (var child : unit.children())
                jdbc.sql("insert into package_contents(id,organization_id,package_id,kind,value,ordinal) values (?,?,?,?,?,?)")
                        .params(UUID.randomUUID(),org,id,child.kind(),child.value(),++ordinal).update();
        }
        audit.record(actor,"AGGREGATION_IMPORT",shipmentId);
        revisions.changed(org,shipmentId);
        return get(org,shipmentId,head.revision());
    }

    static void validateImport(ImportInput input) {
        if (input==null || input.packages()==null || input.packages().isEmpty() || input.packages().size()>1000)
            throw ApiException.invalid("Импорт должен содержать от 1 до 1000 упаковок");
        int total=0;
        for (var unit : input.packages()) {
            if (unit==null || !validRaw(unit.code()) || !("KITU".equals(unit.type()) || "KIGU".equals(unit.type())) || unit.children()==null)
                throw ApiException.invalid("Некорректные реквизиты упаковки");
            total+=unit.children().size();
            if (total>10000) throw ApiException.invalid("Не более 10000 вложений во всём импорте");
            for (var child : unit.children())
                if (child==null || !validRaw(child.value()) || !("CODE".equals(child.kind()) || "PACKAGE".equals(child.kind())))
                    throw ApiException.invalid("Некорректные реквизиты вложения");
        }
    }
    private static boolean validRaw(String value) { return value!=null && !value.isBlank() && value.length()<=128; }

    @Transactional(readOnly=true) public View get(UUID org,UUID shipmentId) {
        return get(org,shipmentId,revisions.head(org,shipmentId).revision());
    }

    @Transactional(readOnly=true) public View get(UUID org,UUID shipmentId,long revision) {
        jdbc.sql("select shipment_id from shipment_revisions where organization_id=? and shipment_id=? and revision=?")
                .params(org,shipmentId,revision).query(UUID.class).optional().orElseThrow(ApiException::notFound);
        var children=new HashMap<UUID,List<ContentInput>>();
        jdbc.sql("""
                select c.package_id,c.kind,c.value from package_contents c
                join package_units p on p.id=c.package_id and p.organization_id=c.organization_id
                where p.organization_id=? and p.shipment_id=? and p.shipment_revision=? order by c.package_id,c.ordinal
                """).params(org,shipmentId,revision).query((rs,n) -> {
                    children.computeIfAbsent(rs.getObject("package_id",UUID.class),key -> new ArrayList<>())
                            .add(new ContentInput(rs.getString("kind"),rs.getString("value")));
                    return rs.getObject("package_id",UUID.class);
                }).list();
        var packages=jdbc.sql("select * from package_units where organization_id=? and shipment_id=? and shipment_revision=? order by code,id")
                .params(org,shipmentId,revision).query((rs,n) -> new PackageView(rs.getObject("id",UUID.class),rs.getString("code"),
                        rs.getString("type"),rs.getString("source"),rs.getTimestamp("received_at").toInstant(),
                        List.copyOf(children.getOrDefault(rs.getObject("id",UUID.class),List.of())))).list();
        return new View(shipmentId,packages);
    }

    @Transactional(readOnly=true) public List<Finding> evaluate(UUID org,ShipmentView shipment,Instant now) {
        return AggregationRules.evaluate(shipment,get(org,shipment.id()),now);
    }
}

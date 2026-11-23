package ru.ckp.documents;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.ckp.catalog.CatalogService;
import ru.ckp.identity.TenantPrincipal;
import ru.ckp.integration.mercury.MercuryGateway;
import ru.ckp.shared.ApiException;
import ru.ckp.shared.Audit;
import ru.ckp.shared.RevisionService;
import ru.ckp.shipment.ShipmentService;
import ru.ckp.verification.Finding;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.*;

@Service
public class VeterinaryService {
    public static final String SOURCE="MANUFACTURER_IMPORT";
    public record DocumentInput(@NotBlank @Size(max=100) String number,
                                @NotBlank @Size(max=100) String batchNumber,
                                @NotBlank @Size(max=80) String sku,
                                @NotNull @DecimalMin("0.001") @Digits(integer=9,fraction=3) BigDecimal quantity,
                                @NotBlank @Size(max=20) String unit,LocalDate productionDate,LocalDate expiryDate,
                                @Size(max=200) String sender,@Size(max=200) String recipient,
                                @Size(max=200) String senderSite,@Size(max=200) String recipientSite,
                                @Size(max=80) String status,
                                @Pattern(regexp="MANUFACTURER_IMPORT") String source) {
        public DocumentInput(String number,String batchNumber,String sku,BigDecimal quantity,String unit,
                             LocalDate productionDate,LocalDate expiryDate,String sender,String recipient,
                             String senderSite,String recipientSite,String status) {
            this(number,batchNumber,sku,quantity,unit,productionDate,expiryDate,sender,recipient,senderSite,recipientSite,status,null);
        }
    }
    public record ImportInput(@NotEmpty @Size(max=1000) List<@NotNull @Valid DocumentInput> documents) {}
    /** One row per document line; documentId identifies the shared header. Status is only the importer's assertion. */
    public record DocumentView(UUID id,UUID documentId,String number,String batchNumber,String sku,BigDecimal quantity,
                               String unit,LocalDate productionDate,LocalDate expiryDate,String sender,String recipient,
                               String senderSite,String recipientSite,String status,String source,Instant receivedAt,
                               String authoritativeStatus) {}
    private record Header(UUID id,String sender,String recipient,String senderSite,String recipientSite,String status) {}
    private record LineKey(String number,String sku,String batchNumber) {}
    private final JdbcClient jdbc;
    private final ShipmentService shipments;
    private final Audit audit;
    private final MercuryGateway mercury;
    private final RevisionService revisions;
    public VeterinaryService(JdbcClient jdbc,ShipmentService shipments,Audit audit,MercuryGateway mercury) {
        this(jdbc,shipments,audit,mercury,new RevisionService(jdbc));
    }
    @Autowired
    public VeterinaryService(JdbcClient jdbc,ShipmentService shipments,Audit audit,MercuryGateway mercury,RevisionService revisions) {
        this.jdbc=jdbc; this.shipments=shipments; this.audit=audit; this.mercury=mercury; this.revisions=revisions;
    }

    @Transactional public List<DocumentView> create(TenantPrincipal actor,UUID shipmentId,ImportInput input) {
        UUID org=actor.organizationId();
        var head=revisions.lock(org,shipmentId);
        revisions.assertEditable(head);
        validateImport(input);
        Instant now=Instant.now().truncatedTo(ChronoUnit.MICROS);
        for (var document : input.documents()) {
            var existing=jdbc.sql("select * from veterinary_documents where organization_id=? and shipment_id=? and shipment_revision=? and number=?")
                    .params(org,shipmentId,head.revision(),document.number()).query((rs,n) -> new Header(rs.getObject("id",UUID.class),
                            rs.getString("sender"),rs.getString("recipient"),rs.getString("sender_site"),rs.getString("recipient_site"),
                            rs.getString("imported_status"))).optional();
            UUID headerId;
            if (existing.isPresent()) {
                var header=existing.get();
                if (!sameHeader(header,document)) throw ApiException.invalid("Противоречивые реквизиты одного ВСД: "+document.number());
                headerId=header.id();
            } else {
                headerId=UUID.randomUUID();
                jdbc.sql("""
                        insert into veterinary_documents(id,organization_id,shipment_id,shipment_revision,number,sender,recipient,sender_site,
                          recipient_site,imported_status,source,received_at,imported_by) values (?,?,?,?,?,?,?,?,?,?,?,?,?)
                        """).params(headerId,org,shipmentId,head.revision(),document.number(),document.sender(),document.recipient(),document.senderSite(),
                                document.recipientSite(),document.status(),SOURCE,Timestamp.from(now),actor.userId()).update();
            }
            int count=jdbc.sql("select count(*) from veterinary_document_lines where organization_id=? and document_id=? and sku=? and batch_number=?")
                    .params(org,headerId,document.sku(),document.batchNumber()).query(Integer.class).single();
            if (count>0) throw ApiException.invalid("Повтор строки ВСД (номер/SKU/партия): "+document.number());
            UUID lineId=UUID.randomUUID();
            jdbc.sql("""
                    insert into veterinary_document_lines(id,organization_id,document_id,sku,batch_number,quantity,unit,
                      production_date,expiry_date,received_at) values (?,?,?,?,?,?,?,?,?,?)
                    """).params(lineId,org,headerId,document.sku(),document.batchNumber(),document.quantity(),document.unit(),
                            document.productionDate(),document.expiryDate(),Timestamp.from(now)).update();
            audit.record(actor,"VETERINARY_DOCUMENT_IMPORT",lineId);
        }
        revisions.changed(org,shipmentId);
        return list(org,shipmentId,head.revision());
    }

    static void validateImport(ImportInput input) {
        var keys=new HashSet<LineKey>();
        var headers=new HashMap<String,Header>();
        for (var document : input.documents()) {
            if (document.source()!=null && !SOURCE.equals(document.source()))
                throw ApiException.invalid("Допустим только источник MANUFACTURER_IMPORT");
            if (!keys.add(new LineKey(document.number(),document.sku(),document.batchNumber())))
                throw ApiException.invalid("Повтор строки ВСД (номер/SKU/партия): "+document.number());
            var header=headers.putIfAbsent(document.number(),new Header(null,document.sender(),document.recipient(),
                    document.senderSite(),document.recipientSite(),document.status()));
            if (header!=null && !sameHeader(header,document)) throw ApiException.invalid("Противоречивые реквизиты одного ВСД: "+document.number());
        }
    }
    private static boolean sameHeader(Header header,DocumentInput input) {
        return Objects.equals(header.sender(),input.sender()) && Objects.equals(header.recipient(),input.recipient())
                && Objects.equals(header.senderSite(),input.senderSite()) && Objects.equals(header.recipientSite(),input.recipientSite())
                && Objects.equals(header.status(),input.status());
    }

    @Transactional(readOnly=true) public List<DocumentView> list(UUID org,UUID shipmentId) {
        return list(org,shipmentId,revisions.head(org,shipmentId).revision());
    }

    @Transactional(readOnly=true) public List<DocumentView> list(UUID org,UUID shipmentId,long revision) {
        jdbc.sql("select shipment_id from shipment_revisions where organization_id=? and shipment_id=? and revision=?")
                .params(org,shipmentId,revision).query(UUID.class).optional().orElseThrow(ApiException::notFound);
        return jdbc.sql("""
                select l.id,l.document_id,d.number,l.batch_number,l.sku,l.quantity,l.unit,l.production_date,l.expiry_date,
                  d.sender,d.recipient,d.sender_site,d.recipient_site,d.imported_status,d.source,l.received_at
                from veterinary_documents d join veterinary_document_lines l on l.document_id=d.id and l.organization_id=d.organization_id
                where d.organization_id=? and d.shipment_id=? and d.shipment_revision=? order by d.number,l.sku,l.batch_number
                """).params(org,shipmentId,revision).query((rs,n) -> new DocumentView(rs.getObject("id",UUID.class),rs.getObject("document_id",UUID.class),
                        rs.getString("number"),rs.getString("batch_number"),rs.getString("sku"),rs.getBigDecimal("quantity"),rs.getString("unit"),
                        rs.getObject("production_date",LocalDate.class),rs.getObject("expiry_date",LocalDate.class),rs.getString("sender"),
                        rs.getString("recipient"),rs.getString("sender_site"),rs.getString("recipient_site"),rs.getString("imported_status"),
                        rs.getString("source"),rs.getTimestamp("received_at").toInstant(),"UNKNOWN")).list();
    }

    public List<Finding> evaluate(UUID org,ShipmentService.ShipmentView shipment,List<CatalogService.ProductView> catalog,Instant now) {
        var documents=list(org,shipment.id());
        return evaluateSnapshot(org,shipment,catalog,documents,now);
    }

    public List<Finding> evaluateSnapshot(UUID org,ShipmentService.ShipmentView shipment,List<CatalogService.ProductView> catalog,
                                         List<DocumentView> documents,Instant now) {
        var findings=new ArrayList<>(VeterinaryRules.evaluate(shipment,catalog,documents,now));
        // Imported status never becomes authoritative, even if a future gateway accidentally returns a positive status.
        var checked=new HashSet<UUID>();
        for (var document : documents) {
            boolean required=shipment.lines().stream().anyMatch(l -> l.sku().equals(document.sku()) && l.batchNumber().equals(document.batchNumber())
                    && catalog.stream().anyMatch(p -> p.sku().equals(l.sku()) && p.veterinaryRequired()));
            if (required && checked.add(document.documentId())) {
                var result=mercury.check(org,document.number(),now);
                findings.add(Finding.of("VET_AUTHORITY",document.documentId().toString(),"INCOMPLETE",result.source(),
                        "Статус ВСД не подтверждён авторитетным источником. "+result.explanation(),now));
            }
        }
        return List.copyOf(findings);
    }
}

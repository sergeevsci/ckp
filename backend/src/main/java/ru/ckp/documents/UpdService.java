package ru.ckp.documents;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.validation.Valid;
import jakarta.validation.Validator;
import jakarta.validation.constraints.*;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.ckp.identity.TenantPrincipal;
import ru.ckp.shared.ApiException;
import ru.ckp.shared.Audit;
import ru.ckp.shared.RevisionService;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.*;

/** Append-only seller documents; the latest UPD applies to the current shipment contents. */
@Service
public class UpdService {
    public static final String SOURCE="MANUFACTURER_IMPORT";
    public record Identifier(@NotNull @Pattern(regexp="CODE|PACKAGE") String kind,
                             @NotBlank @Size(max=512) String raw) {}
    public record Group(@Size(max=255) String transportPackage, @Size(max=100) String batchNumber,
                        boolean quantityOnly, @NotNull @Size(max=10000) List<@NotNull @Valid Identifier> identifiers) {}
    public record Line(@NotBlank @Size(max=30) String number, @Size(max=100) String sku,
                       @Size(max=14) String gtin, @Digits(integer=15,fraction=11) BigDecimal quantity,
                       @Size(max=30) String unit, @NotNull @Size(max=10000) List<@NotNull @Valid Group> groups) {}
    public record Input(@NotBlank @Size(max=100) String number, @NotNull LocalDate date,
                        @NotEmpty @Size(max=500) List<@NotNull @Valid Line> lines) {}
    public record XmlInput(@NotBlank @Size(max=4194304) String base64) {}
    public record RevisionInput(@NotNull @Min(0) Long expectedRevision,
                                @NotNull @Min(1) Long expectedShipmentRevision,
                                @Size(max=1000) String reason, @Valid Input document,
                                @Size(max=4194304) String base64) {}
    public record Document(UUID id, String source, String format, Instant receivedAt, String sha256, Input document,
                           long revision, long shipmentRevision, UUID createdBy, String reason, UUID previousId) {
        public Document(UUID id,String source,String format,Instant receivedAt,String sha256,Input document) {
            this(id,source,format,receivedAt,sha256,document,1,1,null,null,null);
        }
    }
    public record RevisionPage(List<Document> items,int page,int size,long total) {}
    private final JdbcClient jdbc;
    private final ObjectMapper mapper;
    private final Validator validator;
    private final Audit audit;
    private final RevisionService revisions;
    public UpdService(JdbcClient jdbc,ObjectMapper mapper,Validator validator,Audit audit,RevisionService revisions) {
        this.jdbc=jdbc; this.mapper=mapper; this.validator=validator; this.audit=audit; this.revisions=revisions;
    }

    @Transactional public Document create(TenantPrincipal actor,UUID shipmentId,Input input) {
        var head=lock(actor.organizationId(),shipmentId);
        requireEmpty(actor.organizationId(),shipmentId);
        return save(actor,shipmentId,input,"CKP_JSON",null,1,head.revision(),null,null,"UPD_IMPORT");
    }
    @Transactional public Document createXml(TenantPrincipal actor,UUID shipmentId,XmlInput input) {
        var head=lock(actor.organizationId(),shipmentId);
        requireEmpty(actor.organizationId(),shipmentId);
        byte[] bytes=decodeXml(input==null?null:input.base64());
        return save(actor,shipmentId,UpdXmlParser.parse(bytes),"FNS_5_03",bytes,1,head.revision(),null,null,"UPD_IMPORT");
    }
    @Transactional public Document createRevision(TenantPrincipal actor,UUID shipmentId,RevisionInput input) {
        var head=lock(actor.organizationId(),shipmentId);
        if (input==null || !validator.validate(input).isEmpty() || (input.document()==null)==(input.base64()==null))
            throw ApiException.invalid("Укажите ожидаемые версии и ровно один формат УПД: document или base64");
        var previous=latest(actor.organizationId(),shipmentId);
        long revision=previous.isEmpty()?0:previous.getFirst().revision();
        if (revision!=input.expectedRevision())
            throw new ApiException(HttpStatus.CONFLICT,"UPD_REVISION_CONFLICT","Версия УПД изменилась; обновите документ");
        if (head.revision()!=input.expectedShipmentRevision())
            throw new ApiException(HttpStatus.CONFLICT,"SHIPMENT_REVISION_CONFLICT","Версия поставки изменилась; обновите поставку");
        String reason=revisionReason(input.reason(),revision>0);
        byte[] xml=input.base64()==null?null:decodeXml(input.base64());
        return save(actor,shipmentId,xml==null?input.document():UpdXmlParser.parse(xml),
                xml==null?"CKP_JSON":"FNS_5_03",xml,revision+1,head.revision(),
                previous.isEmpty()?null:previous.getFirst().id(),reason,"UPD_REVISION_IMPORTED");
    }
    private String revisionReason(String reason,boolean replacement) {
        String normalized=reason==null?null:reason.trim();
        if (replacement && (normalized==null || normalized.isEmpty()))
            throw ApiException.invalid("Укажите причину замены УПД (до 1000 символов)");
        return normalized==null || normalized.isEmpty()?null:normalized;
    }
    private byte[] decodeXml(String base64) {
        if (base64==null || base64.length()>4194304)
            throw ApiException.invalid("XML должен быть не более 3 MiB");
        byte[] bytes;
        try { bytes=Base64.getDecoder().decode(base64); }
        catch (IllegalArgumentException e) { throw ApiException.invalid("Некорректный Base64 XML"); }
        if (bytes.length==0 || bytes.length>3*1024*1024) throw ApiException.invalid("XML должен быть от 1 байта до 3 MiB");
        return bytes;
    }
    private RevisionService.Head lock(UUID org,UUID shipmentId) {
        var head=revisions.lock(org,shipmentId);
        if (head.archived()) throw new ApiException(HttpStatus.CONFLICT,"SHIPMENT_ARCHIVED","Поставка архивирована");
        return head;
    }
    private void requireEmpty(UUID org,UUID shipmentId) {
        if (jdbc.sql("select count(*) from upd_documents where organization_id=? and shipment_id=?")
                .params(org,shipmentId).query(Integer.class).single()>0)
            throw new ApiException(HttpStatus.CONFLICT,"UPD_EXISTS","УПД этой поставки уже сохранён; импорт не заменяет документ");
    }
    private Document save(TenantPrincipal actor,UUID shipmentId,Input input,String format,byte[] xml,
                          long revision,long shipmentRevision,UUID previousId,String reason,String action) {
        validate(input);
        String payload;
        try { payload=mapper.writeValueAsString(input); }
        catch (JsonProcessingException e) { throw new IllegalStateException(e); }
        String hash;
        try { hash=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(xml==null?payload.getBytes(StandardCharsets.UTF_8):xml)); }
        catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
        var result=new Document(UUID.randomUUID(),SOURCE,format,Instant.now().truncatedTo(ChronoUnit.MICROS),hash,input,
                revision,shipmentRevision,actor.userId(),reason,previousId);
        jdbc.sql("""
                insert into upd_documents(id,organization_id,shipment_id,source,format,received_at,imported_by,payload,raw_xml,sha256,
                                          revision,shipment_revision,previous_id,reason)
                values (?,?,?,?,?,?,?,?,?,?,?,?,?,?)
                """).params(result.id(),actor.organizationId(),shipmentId,SOURCE,format,Timestamp.from(result.receivedAt()),
                        actor.userId(),payload,xml,hash,revision,shipmentRevision,previousId,reason).update();
        revisions.changed(actor.organizationId(),shipmentId);
        audit.record(actor,action,result.id(),"SUCCESS",Map.of(
                "previousRevision",Long.toString(revision-1),"newRevision",Long.toString(revision),
                "reason",Objects.toString(reason,""),"sha256",hash));
        return result;
    }
    void validate(Input input) {
        if (input==null || !validator.validate(input).isEmpty()) throw ApiException.invalid("Некорректная структура УПД или превышены ограничения полей");
        var numbers=new HashSet<String>();
        int total=0,groups=0;
        for (var line:input.lines()) {
            if (!numbers.add(line.number())) throw ApiException.invalid("Повтор номера строки УПД: "+line.number());
            groups+=line.groups().size();
            for (var group:line.groups()) total+=group.identifiers().size()+(group.transportPackage()==null?0:1);
        }
        if (groups>10000 || total>10000) throw ApiException.invalid("Не более 10000 групп и идентификаторов во всём УПД");
    }
    @Transactional(readOnly=true) public List<Document> list(UUID org,UUID shipmentId) {
        revisions.head(org,shipmentId);
        return latest(org,shipmentId);
    }
    private List<Document> latest(UUID org,UUID shipmentId) {
        return jdbc.sql("select * from upd_documents where organization_id=? and shipment_id=? order by revision desc limit 1")
                .params(org,shipmentId).query(this::document).list();
    }
    @Transactional(readOnly=true) public RevisionPage history(UUID org,UUID shipmentId,int page,int size) {
        revisions.head(org,shipmentId);
        if (page<0 || size<1 || size>100) throw ApiException.invalid("page должен быть >= 0, size — от 1 до 100");
        long total=jdbc.sql("select count(*) from upd_documents where organization_id=? and shipment_id=?")
                .params(org,shipmentId).query(Long.class).single();
        var items=jdbc.sql("select * from upd_documents where organization_id=? and shipment_id=? order by revision desc limit ? offset ?")
                .params(org,shipmentId,size,(long)page*size).query(this::document).list();
        return new RevisionPage(items,page,size,total);
    }
    @Transactional(readOnly=true) public Document get(UUID org,UUID shipmentId,long revision) {
        return jdbc.sql("select * from upd_documents where organization_id=? and shipment_id=? and revision=?")
                .params(org,shipmentId,revision).query(this::document).optional().orElseThrow(ApiException::notFound);
    }
    @Transactional(readOnly=true) public byte[] original(UUID org,UUID shipmentId,long revision) {
        return jdbc.sql("select raw_xml,payload from upd_documents where organization_id=? and shipment_id=? and revision=?")
                .params(org,shipmentId,revision).query(this::originalBytes).optional().orElseThrow(ApiException::notFound);
    }
    @Transactional(readOnly=true) public byte[] originalById(UUID org,UUID shipmentId,UUID documentId) {
        return jdbc.sql("select raw_xml,payload from upd_documents where organization_id=? and shipment_id=? and id=?")
                .params(org,shipmentId,documentId).query(this::originalBytes).optional().orElseThrow(ApiException::notFound);
    }
    private byte[] originalBytes(ResultSet rs,int row) throws SQLException {
        byte[] xml=rs.getBytes("raw_xml");
        return xml==null?rs.getString("payload").getBytes(StandardCharsets.UTF_8):xml;
    }
    private Document document(ResultSet rs,int row) throws SQLException {
        try { return new Document(rs.getObject("id",UUID.class),rs.getString("source"),rs.getString("format"),
                rs.getTimestamp("received_at").toInstant(),rs.getString("sha256"),mapper.readValue(rs.getString("payload"),Input.class),
                rs.getLong("revision"),rs.getLong("shipment_revision"),rs.getObject("imported_by",UUID.class),
                rs.getString("reason"),rs.getObject("previous_id",UUID.class)); }
        catch (JsonProcessingException e) { throw new IllegalStateException("Stored UPD is unreadable",e); }
    }
}

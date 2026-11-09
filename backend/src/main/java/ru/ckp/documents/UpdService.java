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
import java.math.BigDecimal;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.*;

/** One immutable, complete seller document per shipment. Imported statements are never authority evidence. */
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
    public record Document(UUID id, String source, String format, Instant receivedAt, String sha256, Input document) {}
    private final JdbcClient jdbc;
    private final ObjectMapper mapper;
    private final Validator validator;
    private final Audit audit;
    public UpdService(JdbcClient jdbc,ObjectMapper mapper,Validator validator,Audit audit) {
        this.jdbc=jdbc; this.mapper=mapper; this.validator=validator; this.audit=audit;
    }

    @Transactional public Document create(TenantPrincipal actor,UUID shipmentId,Input input) {
        lock(actor.organizationId(),shipmentId);
        return save(actor,shipmentId,input,"CKP_JSON",null);
    }
    @Transactional public Document createXml(TenantPrincipal actor,UUID shipmentId,XmlInput input) {
        lock(actor.organizationId(),shipmentId);
        if (input==null || input.base64()==null || input.base64().length()>4194304)
            throw ApiException.invalid("XML должен быть не более 3 MiB");
        byte[] bytes;
        try { bytes=Base64.getDecoder().decode(input.base64()); }
        catch (IllegalArgumentException e) { throw ApiException.invalid("Некорректный Base64 XML"); }
        if (bytes.length==0 || bytes.length>3*1024*1024) throw ApiException.invalid("XML должен быть от 1 байта до 3 MiB");
        return save(actor,shipmentId,UpdXmlParser.parse(bytes),"FNS_5_03",bytes);
    }
    private void lock(UUID org,UUID shipmentId) {
        jdbc.sql("select id from shipments where id=? and organization_id=? for update").params(shipmentId,org)
                .query(UUID.class).optional().orElseThrow(ApiException::notFound);
        if (jdbc.sql("select count(*) from upd_documents where organization_id=? and shipment_id=?")
                .params(org,shipmentId).query(Integer.class).single()>0)
            throw new ApiException(HttpStatus.CONFLICT,"UPD_EXISTS","УПД этой поставки уже сохранён; импорт не заменяет документ");
    }
    private Document save(TenantPrincipal actor,UUID shipmentId,Input input,String format,byte[] xml) {
        validate(input);
        String payload;
        try { payload=mapper.writeValueAsString(input); }
        catch (JsonProcessingException e) { throw new IllegalStateException(e); }
        String hash=null;
        if (xml!=null) try { hash=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(xml)); }
        catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
        var result=new Document(UUID.randomUUID(),SOURCE,format,Instant.now().truncatedTo(ChronoUnit.MICROS),hash,input);
        jdbc.sql("""
                insert into upd_documents(id,organization_id,shipment_id,source,format,received_at,imported_by,payload,raw_xml,sha256)
                values (?,?,?,?,?,?,?,?,?,?)
                """).params(result.id(),actor.organizationId(),shipmentId,SOURCE,format,Timestamp.from(result.receivedAt()),
                        actor.userId(),payload,xml,hash).update();
        audit.record(actor,"UPD_IMPORT",result.id());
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
        jdbc.sql("select id from shipments where id=? and organization_id=?").params(shipmentId,org)
                .query(UUID.class).optional().orElseThrow(ApiException::notFound);
        return jdbc.sql("select id,source,format,received_at,sha256,payload from upd_documents where organization_id=? and shipment_id=?")
                .params(org,shipmentId).query((rs,n) -> {
                    try { return new Document(rs.getObject("id",UUID.class),rs.getString("source"),rs.getString("format"),
                            rs.getTimestamp("received_at").toInstant(),rs.getString("sha256"),mapper.readValue(rs.getString("payload"),Input.class)); }
                    catch (JsonProcessingException e) { throw new IllegalStateException("Stored UPD is unreadable",e); }
                }).list();
    }
}

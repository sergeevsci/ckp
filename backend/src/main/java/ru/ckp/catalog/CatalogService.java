package ru.ckp.catalog;

import jakarta.validation.Valid;
import jakarta.validation.Validator;
import jakarta.validation.constraints.*;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.JsonDeserializer;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.ckp.identity.TenantPrincipal;
import ru.ckp.shared.ApiException;
import ru.ckp.shared.Audit;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Service
public class CatalogService {
    public record BarcodeInput(@NotBlank @Pattern(regexp="UNIT|GROUP") String kind,
                               @NotBlank @Size(max=128) String value,
                               @NotBlank @Pattern(regexp="GS1|EXACT") String format) {}
    public record ProductInput(@NotBlank @Size(max=80) String sku, @NotBlank @Size(max=200) String name,
                               @NotBlank @Size(max=32) String gtin, @NotBlank @Size(max=20) String unit,
                               @NotBlank @Size(max=40) String productGroup, boolean veterinaryRequired,
                               @NotNull @Size(max=50) List<@NotNull @Valid BarcodeInput> barcodes) {}
    public record CatalogInput(@NotEmpty @Size(max=500) List<@NotNull @Valid ProductInput> products) {}
    public record ProductView(UUID id, String sku, String name, String gtin, String unit, String productGroup,
                              boolean veterinaryRequired, List<BarcodeInput> barcodes, long currentRevision) {
        public ProductView(UUID id,String sku,String name,String gtin,String unit,String productGroup,
                           boolean veterinaryRequired,List<BarcodeInput> barcodes) {
            this(id,sku,name,gtin,unit,productGroup,veterinaryRequired,barcodes,1);
        }
    }
    public record RevisionInput(@NotNull @Positive @JsonDeserialize(using=RevisionNumberDeserializer.class) Long expectedRevision,
                                @NotBlank @Size(max=2000) String reason,
                                @NotNull Boolean gtinCorrection, @NotNull @Valid ProductInput data) {}
    public static class RevisionNumberDeserializer extends JsonDeserializer<Long> {
        @Override public Long deserialize(JsonParser parser,DeserializationContext context) throws IOException {
            if (!parser.hasToken(JsonToken.VALUE_NUMBER_INT)) return (Long)context.handleUnexpectedToken(Long.class,parser);
            return parser.getLongValue();
        }
    }
    public record Revision(long revision,Instant createdAt,UUID createdBy,String reason,ProductView data) {}
    private final ProductRepository products;
    private final Audit audit;
    private final JdbcClient jdbc;
    private final ObjectMapper mapper;
    private final Validator validator;
    public CatalogService(ProductRepository products,Audit audit,JdbcClient jdbc,ObjectMapper mapper,Validator validator) {
        this.products=products; this.audit=audit; this.jdbc=jdbc; this.mapper=mapper; this.validator=validator;
    }

    @Transactional public List<ProductView> create(TenantPrincipal actor, CatalogInput input) {
        lockOrganization(actor.organizationId());
        validate(input);
        if (input.products.stream().map(ProductInput::sku).distinct().count() != input.products.size()) throw ApiException.invalid("Повтор SKU в справочнике");
        List<ProductView> result=new ArrayList<>();
        for (var p:input.products) {
            Product entity = new Product();
            entity.id=UUID.randomUUID(); entity.organizationId=actor.organizationId();
            entity.sku=p.sku;
            entity.source="MANUFACTURER_IMPORT"; entity.receivedAt=Instant.now();
            apply(entity,p);
            entity=products.saveAndFlush(entity);
            result.add(snapshot(actor,entity,"MANUFACTURER_IMPORT").data());
            audit.record(actor,"CATALOG_IMPORT",entity.id);
        }
        bumpCatalog(actor.organizationId());
        return List.copyOf(result);
    }

    @Transactional public Revision revise(TenantPrincipal actor,UUID productId,RevisionInput input) {
        // Also protect direct service callers and installations without method-security enabled.
        if (!"ADMIN".equals(actor.role())) throw new ApiException(HttpStatus.FORBIDDEN,"FORBIDDEN","Исправлять карточку может только администратор");
        lockOrganization(actor.organizationId());
        var entity=products.findByOrganizationIdAndId(actor.organizationId(),productId).orElseThrow(ApiException::notFound);
        validate(input);
        if (entity.currentRevision!=input.expectedRevision)
            throw new ApiException(HttpStatus.CONFLICT,"REVISION_CONFLICT","Карточка уже изменена; загрузите актуальную версию");
        if (!entity.sku.equals(input.data.sku))
            throw ApiException.invalid("SKU карточки неизменяем; для замены товара измените SKU строки поставки");
        if (!entity.gtin.equals(input.data.gtin) && !Boolean.TRUE.equals(input.gtinCorrection))
            throw ApiException.invalid("Для исправления GTIN подтвердите gtinCorrection=true; замену товара оформляйте через SKU строки поставки");
        // Delete old orphans before inserting replacements with the same tenant/kind/value key.
        entity.barcodes.clear();
        products.flush();
        apply(entity,input.data);
        entity.currentRevision=Math.addExact(entity.currentRevision,1);
        products.flush();
        var result=snapshot(actor,entity,input.reason);
        bumpCatalog(actor.organizationId());
        return result;
    }

    @Transactional(readOnly=true) public List<Revision> revisions(UUID org,UUID productId,int page,int size) {
        requireProduct(org,productId);
        if (page<0 || size<1 || size>100) throw ApiException.invalid("page >= 0, size от 1 до 100");
        return jdbc.sql("""
                select revision,created_at,created_by,reason,snapshot from product_revisions
                where organization_id=? and product_id=? order by revision desc limit ? offset ?
                """).params(org,productId,size,(long)page*size).query(this::readRevision).list();
    }

    @Transactional(readOnly=true) public Revision revision(UUID org,UUID productId,long revision) {
        requireProduct(org,productId);
        return jdbc.sql("""
                select revision,created_at,created_by,reason,snapshot from product_revisions
                where organization_id=? and product_id=? and revision=?
                """).params(org,productId,revision).query(this::readRevision).optional().orElseThrow(ApiException::notFound);
    }

    private void requireProduct(UUID org,UUID productId) {
        jdbc.sql("select id from products where organization_id=? and id=?").params(org,productId)
                .query(UUID.class).optional().orElseThrow(ApiException::notFound);
    }
    private void lockOrganization(UUID org) {
        jdbc.sql("select id from organizations where id=? for update").param(org)
                .query(UUID.class).optional().orElseThrow(ApiException::notFound);
    }
    private void bumpCatalog(UUID org) {
        jdbc.sql("update organizations set catalog_version=catalog_version+1 where id=?").param(org).update();
    }
    private void validate(Object input) {
        if (input==null || !validator.validate(input).isEmpty()) throw ApiException.invalid("Некорректная карточка или параметры ревизии");
    }
    private static void apply(Product entity,ProductInput p) {
        entity.name=p.name; entity.gtin=p.gtin; entity.unit=p.unit;
        entity.productGroup=p.productGroup; entity.veterinaryRequired=p.veterinaryRequired;
        for (var b:p.barcodes) {
            Product.Barcode barcode=new Product.Barcode(); barcode.id=UUID.randomUUID();
            barcode.organizationId=entity.organizationId; barcode.kind=b.kind; barcode.value=b.value; barcode.format=b.format;
            entity.barcodes.add(barcode);
        }
    }
    private Revision snapshot(TenantPrincipal actor,Product entity,String reason) {
        var result=new Revision(entity.currentRevision,Instant.now().truncatedTo(ChronoUnit.MICROS),actor.userId(),reason,view(entity));
        String snapshot;
        try { snapshot=mapper.writeValueAsString(result.data); }
        catch (JsonProcessingException e) { throw new IllegalStateException(e); }
        jdbc.sql("""
                insert into product_revisions(organization_id,product_id,revision,snapshot,created_at,created_by,reason)
                values (?,?,?,?,?,?,?)
                """).params(actor.organizationId(),entity.id,result.revision,snapshot,Timestamp.from(result.createdAt),actor.userId(),reason).update();
        audit.record(actor,"PRODUCT_REVISION_CREATED",entity.id,"SUCCESS",Map.of(
                "previousRevision",Long.toString(result.revision-1),
                "newRevision",Long.toString(result.revision),
                "reason",reason));
        return result;
    }
    private Revision readRevision(ResultSet rs,int row) throws SQLException {
        try {
            return new Revision(rs.getLong("revision"),rs.getTimestamp("created_at").toInstant(),
                    rs.getObject("created_by",UUID.class),rs.getString("reason"),mapper.readValue(rs.getString("snapshot"),ProductView.class));
        } catch (JsonProcessingException e) { throw new IllegalStateException("Stored product revision is unreadable",e); }
    }
    @Transactional(readOnly=true) public List<ProductView> list(UUID org) { return products.findByOrganizationIdOrderBySku(org).stream().map(CatalogService::view).toList(); }
    public static ProductView view(Product p) { return new ProductView(p.id,p.sku,p.name,p.gtin,p.unit,p.productGroup,p.veterinaryRequired,
            p.barcodes.stream().sorted(Comparator.comparing((Product.Barcode b) -> b.kind).thenComparing(b -> b.value))
                    .map(b -> new BarcodeInput(b.kind,b.value,b.format)).toList(),p.currentRevision); }
}

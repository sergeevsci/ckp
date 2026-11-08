package ru.ckp.catalog;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.ckp.identity.TenantPrincipal;
import ru.ckp.shared.ApiException;
import ru.ckp.shared.Audit;
import java.time.Instant;
import java.util.List;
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
                              boolean veterinaryRequired, List<BarcodeInput> barcodes) {}
    private final ProductRepository products;
    private final Audit audit;
    public CatalogService(ProductRepository products, Audit audit) { this.products=products; this.audit=audit; }

    @Transactional public List<ProductView> create(TenantPrincipal actor, CatalogInput input) {
        if (input.products.stream().map(ProductInput::sku).distinct().count() != input.products.size()) throw ApiException.invalid("Повтор SKU в справочнике");
        return input.products.stream().map(p -> {
            Product entity = new Product();
            entity.id=UUID.randomUUID(); entity.organizationId=actor.organizationId();
            entity.sku=p.sku; entity.name=p.name; entity.gtin=p.gtin; entity.unit=p.unit;
            entity.productGroup=p.productGroup; entity.veterinaryRequired=p.veterinaryRequired;
            entity.source="MANUFACTURER_IMPORT"; entity.receivedAt=Instant.now();
            for (var b : p.barcodes) {
                Product.Barcode barcode = new Product.Barcode(); barcode.id=UUID.randomUUID();
                barcode.organizationId=actor.organizationId(); barcode.kind=b.kind; barcode.value=b.value; barcode.format=b.format;
                entity.barcodes.add(barcode);
            }
            products.save(entity); audit.record(actor,"CATALOG_IMPORT",entity.id);
            return view(entity);
        }).toList();
    }
    @Transactional(readOnly=true) public List<ProductView> list(UUID org) { return products.findByOrganizationIdOrderBySku(org).stream().map(CatalogService::view).toList(); }
    public static ProductView view(Product p) { return new ProductView(p.id,p.sku,p.name,p.gtin,p.unit,p.productGroup,p.veterinaryRequired,
            p.barcodes.stream().map(b -> new BarcodeInput(b.kind,b.value,b.format)).toList()); }
}

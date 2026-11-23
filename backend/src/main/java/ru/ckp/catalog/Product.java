package ru.ckp.catalog;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

@Entity @Table(name = "products")
public class Product {
    @Id public UUID id;
    @Column(nullable=false) public UUID organizationId;
    public String sku;
    public String name;
    public String gtin;
    public String unit;
    public String productGroup;
    public boolean veterinaryRequired;
    public String source;
    public Instant receivedAt;
    @Column(nullable=false) public long currentRevision=1;
    @OneToMany(cascade=CascadeType.ALL, orphanRemoval=true)
    @JoinColumn(name="product_id", nullable=false)
    @OrderBy("kind, value")
    public List<Barcode> barcodes = new ArrayList<>();

    @Entity @Table(name="product_barcodes")
    public static class Barcode {
        @Id public UUID id;
        @Column(nullable=false) public UUID organizationId;
        public String kind;
        public String value;
        public String format;
    }
}

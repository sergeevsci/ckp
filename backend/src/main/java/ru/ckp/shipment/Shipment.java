package ru.ckp.shipment;

import jakarta.persistence.*;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

@Entity @Table(name="shipments")
public class Shipment {
    @Id public UUID id;
    public UUID organizationId;
    public String reference;
    public String manufacturer;
    public LocalDate plannedShipDate;
    public Instant createdAt;
    public String source;
    public long currentRevision=1;
    @Column(insertable=false,updatable=false) public long inputVersion=1;
    public Instant archivedAt;
    @OneToMany(cascade={CascadeType.PERSIST,CascadeType.MERGE}) @JoinColumn(name="shipment_id",nullable=false)
    @OrderBy("lineNumber") public List<Item> lines = new ArrayList<>();

    @Entity @Table(name="production_batches")
    public static class Batch {
        @Id public UUID id;
        public UUID organizationId;
        public String sku;
        public String batchNumber;
        public LocalDate productionDate;
        public LocalDate expiryDate;
        public String source;
        public Instant receivedAt;
    }

    @Entity @Table(name="shipment_items")
    public static class Item {
        @Id public UUID id;
        public UUID organizationId;
        public int lineNumber;
        public long shipmentRevision=1;
        public String sku;
        @ManyToOne(cascade=CascadeType.ALL, optional=false) @JoinColumn(name="batch_id") public Batch batch;
        public BigDecimal quantity;
        public String unit;
        public String unitBarcode;
        public String groupBarcode;
        @OneToMany(cascade=CascadeType.ALL, orphanRemoval=true) @JoinColumn(name="item_id",nullable=false)
        @OrderBy("ordinal") public List<Code> codes = new ArrayList<>();
    }

    @Entity @Table(name="marking_codes")
    public static class Code {
        @Id public UUID id;
        public UUID organizationId;
        public int ordinal;
        @Column(length=512) public String raw;
        public String identity;
        public String gtin;
        public String parseError;
    }
}

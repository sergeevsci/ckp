create table organizations (
    id uuid primary key, name varchar(200) not null, inn varchar(12) not null default ''
);
create table app_users (
    id uuid primary key, organization_id uuid not null references organizations(id),
    username varchar(100) not null unique, password_hash varchar(100) not null,
    role varchar(20) not null check(role in ('ADMIN','VIEWER')), enabled boolean not null,
    unique(id,organization_id)
);
create table products (
    id uuid primary key, organization_id uuid not null references organizations(id),
    sku varchar(80) not null, name varchar(200) not null, gtin varchar(32) not null,
    unit varchar(20) not null, product_group varchar(40) not null, veterinary_required boolean not null,
    source varchar(40) not null, received_at timestamptz not null,
    unique(organization_id,sku), unique(id,organization_id)
);
create table product_barcodes (
    id uuid primary key, organization_id uuid not null references organizations(id), product_id uuid not null,
    kind varchar(10) not null check(kind in ('UNIT','GROUP')), value varchar(128) not null,
    format varchar(10) not null check(format in ('GS1','EXACT')),
    foreign key(product_id,organization_id) references products(id,organization_id),
    unique(organization_id,kind,value)
);
create table shipments (
    id uuid primary key, organization_id uuid not null references organizations(id),
    reference varchar(100) not null, manufacturer varchar(200) not null, planned_ship_date date not null,
    created_at timestamptz not null, source varchar(40) not null, unique(id,organization_id)
);
create index shipments_tenant_date on shipments(organization_id,created_at desc);
create table production_batches (
    id uuid primary key, organization_id uuid not null references organizations(id), sku varchar(80) not null,
    batch_number varchar(100) not null, production_date date, expiry_date date,
    source varchar(40) not null, received_at timestamptz not null, unique(id,organization_id)
);
create table shipment_items (
    id uuid primary key, organization_id uuid not null references organizations(id), shipment_id uuid not null,
    line_number integer not null, sku varchar(80) not null, batch_id uuid not null,
    quantity numeric(12,3) not null check(quantity>0), unit varchar(20) not null,
    unit_barcode varchar(128), group_barcode varchar(128), unique(id,organization_id),
    unique(shipment_id,line_number),
    foreign key(shipment_id,organization_id) references shipments(id,organization_id),
    foreign key(batch_id,organization_id) references production_batches(id,organization_id)
);
create table marking_codes (
    id uuid primary key, organization_id uuid not null references organizations(id), item_id uuid not null,
    ordinal integer not null, raw varchar(512) not null, identity varchar(100), gtin varchar(14), parse_error varchar(200),
    foreign key(item_id,organization_id) references shipment_items(id,organization_id)
);
create index marking_identity on marking_codes(organization_id,identity);
create table verification_runs (
    id uuid primary key, organization_id uuid not null references organizations(id), shipment_id uuid not null,
    mode varchar(20) not null, status varchar(20) not null, real_readiness varchar(20) not null,
    execution_state varchar(20) not null, rule_version varchar(100) not null, checked_at timestamptz not null,
    snapshot text not null, limitations text not null, unique(id,organization_id),
    foreign key(shipment_id,organization_id) references shipments(id,organization_id)
);
create index verification_shipment on verification_runs(organization_id,shipment_id,checked_at desc);
create table verification_results (
    id uuid primary key, organization_id uuid not null references organizations(id), run_id uuid not null,
    ordinal integer not null, rule_id varchar(100) not null, object_id varchar(100) not null,
    status varchar(20) not null check(status in ('PASS','HOLD','INCOMPLETE','NOT_APPLICABLE')),
    severity varchar(20) not null, source varchar(50) not null, explanation text not null,
    recommendation text not null, checked_at timestamptz not null,
    foreign key(run_id,organization_id) references verification_runs(id,organization_id)
);
create table audit_events (
    id uuid primary key, organization_id uuid not null references organizations(id), actor_id uuid not null,
    action varchar(60) not null, entity_id uuid not null, occurred_at timestamptz not null,
    foreign key(actor_id,organization_id) references app_users(id,organization_id)
);

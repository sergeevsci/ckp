-- Optional manufacturer-declared aggregation. Identifiers are evidence, not foreign keys to marking codes.
create table package_units (
    id uuid primary key, organization_id uuid not null references organizations(id), shipment_id uuid not null,
    code varchar(128) not null, type varchar(4) not null check(type in ('KITU','KIGU')),
    source varchar(40) not null check(source='MANUFACTURER_IMPORT'), received_at timestamptz not null,
    unique(id,organization_id),
    foreign key(shipment_id,organization_id) references shipments(id,organization_id)
);
create index package_units_shipment on package_units(organization_id,shipment_id);
create table package_contents (
    id uuid primary key, organization_id uuid not null references organizations(id), package_id uuid not null,
    kind varchar(7) not null check(kind in ('CODE','PACKAGE')), value varchar(128) not null,
    ordinal integer not null check(ordinal>0), unique(package_id,ordinal),
    foreign key(package_id,organization_id) references package_units(id,organization_id)
);
create index package_contents_parent on package_contents(organization_id,package_id);

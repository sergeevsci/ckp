-- Immutable input document. JSON preserves marking groups/transport parents and all duplicate evidence.
create table upd_documents (
    id uuid primary key, organization_id uuid not null references organizations(id), shipment_id uuid not null,
    source varchar(40) not null check(source='MANUFACTURER_IMPORT'),
    format varchar(20) not null check(format in ('CKP_JSON','FNS_5_03')),
    received_at timestamptz not null, imported_by uuid not null,
    payload text not null, raw_xml bytea, sha256 varchar(64),
    unique(shipment_id,organization_id),
    foreign key(shipment_id,organization_id) references shipments(id,organization_id),
    foreign key(imported_by,organization_id) references app_users(id,organization_id),
    check ((format='CKP_JSON' and raw_xml is null and sha256 is null)
        or (format='FNS_5_03' and raw_xml is not null and sha256 is not null))
);

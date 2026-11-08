-- Composite keys prevent both cross-tenant references and lines from another shipment.
alter table shipment_items add constraint shipment_items_id_org_shipment unique(id,organization_id,shipment_id);

create table scan_sessions (
    id uuid primary key, organization_id uuid not null references organizations(id), shipment_id uuid not null,
    created_by uuid not null, created_at timestamptz not null,
    status varchar(20) not null check(status in ('PASS','HOLD','INCOMPLETE')),
    unique(id,organization_id), unique(id,organization_id,shipment_id),
    foreign key(shipment_id,organization_id) references shipments(id,organization_id),
    foreign key(created_by,organization_id) references app_users(id,organization_id)
);
create index scan_sessions_shipment on scan_sessions(organization_id,shipment_id,created_at);
create table scan_events (
    id uuid primary key, organization_id uuid not null references organizations(id), session_id uuid not null,
    shipment_id uuid not null, ordinal integer not null check(ordinal>0), operator_id uuid not null,
    operator_name varchar(100) not null, occurred_at timestamptz not null, line_id uuid not null,
    step varchar(10) not null check(step in ('GROUP','UNIT','MARKING')), raw varchar(512) not null,
    identity varchar(512), status varchar(20) not null check(status in ('PASS','HOLD')), reason text not null,
    unique(session_id,ordinal),
    foreign key(session_id,organization_id,shipment_id) references scan_sessions(id,organization_id,shipment_id),
    foreign key(line_id,organization_id,shipment_id) references shipment_items(id,organization_id,shipment_id),
    foreign key(operator_id,organization_id) references app_users(id,organization_id)
);
create index scan_events_session on scan_events(organization_id,session_id,ordinal);

create table veterinary_documents (
    id uuid primary key, organization_id uuid not null references organizations(id), shipment_id uuid not null,
    number varchar(100) not null, sender varchar(200), recipient varchar(200), sender_site varchar(200), recipient_site varchar(200),
    imported_status varchar(80), source varchar(40) not null check(source='MANUFACTURER_IMPORT'),
    received_at timestamptz not null, imported_by uuid not null,
    unique(id,organization_id), unique(organization_id,shipment_id,number),
    foreign key(shipment_id,organization_id) references shipments(id,organization_id),
    foreign key(imported_by,organization_id) references app_users(id,organization_id)
);
create table veterinary_document_lines (
    id uuid primary key, organization_id uuid not null references organizations(id), document_id uuid not null,
    sku varchar(80) not null, batch_number varchar(100) not null, quantity numeric(12,3) not null check(quantity>0),
    unit varchar(20) not null, production_date date, expiry_date date, received_at timestamptz not null,
    unique(document_id,sku,batch_number),
    foreign key(document_id,organization_id) references veterinary_documents(id,organization_id)
);
create index veterinary_lines_document on veterinary_document_lines(organization_id,document_id);

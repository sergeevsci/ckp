alter table organizations add column catalog_version bigint not null default 1 check (catalog_version>0);
alter table shipments
    add column current_revision bigint not null default 1 check (current_revision>0),
    add column input_version bigint not null default 1 check (input_version>0),
    add column archived_at timestamptz;

create table shipment_revisions (
    organization_id uuid not null,
    shipment_id uuid not null,
    revision bigint not null check (revision>0),
    snapshot text not null,
    created_at timestamptz not null,
    created_by uuid,
    reason varchar(1000) not null,
    primary key (organization_id,shipment_id,revision),
    foreign key (shipment_id,organization_id) references shipments(id,organization_id),
    foreign key (created_by,organization_id) references app_users(id,organization_id)
);

alter table shipment_items
    add column shipment_revision bigint not null default 1 check (shipment_revision>0),
    drop constraint shipment_items_shipment_id_line_number_key,
    add constraint shipment_items_revision_line unique(shipment_id,shipment_revision,line_number),
    add constraint shipment_items_revision_identity unique(id,organization_id,shipment_id,shipment_revision);

-- Reproduce ShipmentView, including exact original IDs and raw marking payloads.
-- Verification report snapshots are intentionally never rewritten.
insert into shipment_revisions(organization_id,shipment_id,revision,snapshot,created_at,created_by,reason)
select s.organization_id,s.id,1,
       jsonb_build_object(
           'id',s.id,'reference',s.reference,'manufacturer',s.manufacturer,
           'plannedShipDate',s.planned_ship_date,'currentRevision',1,'inputVersion',1,'archivedAt',null,
           'lines',coalesce((
               select jsonb_agg(jsonb_build_object(
                   'id',i.id,'sku',i.sku,'batchNumber',b.batch_number,
                   'productionDate',b.production_date,'expiryDate',b.expiry_date,
                   'quantity',i.quantity,'unit',i.unit,'unitBarcode',i.unit_barcode,'groupBarcode',i.group_barcode,
                   'codes',coalesce((
                       select jsonb_agg(jsonb_build_object(
                           'id',c.id,'raw',c.raw,'identity',c.identity,'gtin',c.gtin
                       ) order by c.ordinal,c.id)
                       from marking_codes c where c.organization_id=i.organization_id and c.item_id=i.id
                   ),'[]'::jsonb)
               ) order by i.line_number,i.id)
               from shipment_items i join production_batches b on b.id=i.batch_id and b.organization_id=i.organization_id
               where i.shipment_id=s.id and i.organization_id=s.organization_id
           ),'[]'::jsonb)
       )::text,
       s.created_at,
       (select a.actor_id from audit_events a
        where a.organization_id=s.organization_id and a.entity_id=s.id and a.action='SHIPMENT_IMPORT'
        order by a.occurred_at,a.id limit 1),
       'Импорт существующей поставки'
from shipments s;

-- Deferred constraints allow JPA to flush newly appended items before serializing their snapshot.
alter table shipments add constraint shipments_current_revision_fk
    foreign key (organization_id,id,current_revision)
    references shipment_revisions(organization_id,shipment_id,revision) deferrable initially deferred;
alter table shipment_items add constraint shipment_items_revision_fk
    foreign key (organization_id,shipment_id,shipment_revision)
    references shipment_revisions(organization_id,shipment_id,revision) deferrable initially deferred;

create function reject_shipment_revision_mutation() returns trigger language plpgsql as $$
begin
    raise exception 'Shipment revision history is immutable' using errcode='23514';
end;
$$;
create trigger shipment_revisions_immutable before update or delete on shipment_revisions
    for each row execute function reject_shipment_revision_mutation();

alter table verification_runs
    add column shipment_revision bigint,
    add column input_version bigint,
    add column catalog_version bigint,
    add column input_fingerprint varchar(64),
    add constraint verification_runs_revision_fk foreign key (organization_id,shipment_id,shipment_revision)
        references shipment_revisions(organization_id,shipment_id,revision);

alter table scan_sessions
    add column shipment_revision bigint not null default 1,
    add column catalog_version bigint not null default 1,
    add constraint scan_sessions_revision_identity unique(id,organization_id,shipment_id,shipment_revision),
    add constraint scan_sessions_revision_fk foreign key (organization_id,shipment_id,shipment_revision)
        references shipment_revisions(organization_id,shipment_id,revision);
alter table scan_events
    add column shipment_revision bigint not null default 1,
    add constraint scan_events_session_revision_fk foreign key (session_id,organization_id,shipment_id,shipment_revision)
        references scan_sessions(id,organization_id,shipment_id,shipment_revision),
    add constraint scan_events_item_revision_fk foreign key (line_id,organization_id,shipment_id,shipment_revision)
        references shipment_items(id,organization_id,shipment_id,shipment_revision);

alter table veterinary_documents
    add column shipment_revision bigint not null default 1,
    drop constraint veterinary_documents_organization_id_shipment_id_number_key,
    add constraint veterinary_documents_revision_number unique(organization_id,shipment_id,shipment_revision,number),
    add constraint veterinary_documents_revision_fk foreign key (organization_id,shipment_id,shipment_revision)
        references shipment_revisions(organization_id,shipment_id,revision);
alter table package_units
    add column shipment_revision bigint not null default 1,
    add constraint package_units_revision_fk foreign key (organization_id,shipment_id,shipment_revision)
        references shipment_revisions(organization_id,shipment_id,revision);

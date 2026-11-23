-- Preserve existing imports as the first revision; subsequent imports are append-only.
alter table upd_documents
    drop constraint upd_documents_shipment_id_organization_id_key,
    drop constraint upd_documents_check,
    add column revision bigint not null default 1 check (revision > 0),
    add column shipment_revision bigint not null default 1 check (shipment_revision > 0),
    add column previous_id uuid,
    add column reason varchar(1000);

-- JSON originals are the canonical UTF-8 payload already stored by the legacy endpoint.
update upd_documents
set sha256 = encode(sha256(convert_to(payload, 'UTF8')), 'hex')
where format = 'CKP_JSON';

alter table upd_documents
    alter column sha256 set not null,
    add constraint upd_documents_revision_key unique (organization_id, shipment_id, revision),
    add constraint upd_documents_tenant_shipment_id_key unique (id, organization_id, shipment_id),
    add constraint upd_documents_previous_fk foreign key (previous_id, organization_id, shipment_id)
        references upd_documents(id, organization_id, shipment_id),
    add constraint upd_documents_shipment_revision_fk foreign key (organization_id, shipment_id, shipment_revision)
        references shipment_revisions(organization_id, shipment_id, revision),
    add constraint upd_documents_original_check check (
        (format = 'CKP_JSON' and raw_xml is null) or
        (format = 'FNS_5_03' and raw_xml is not null)),
    add constraint upd_documents_previous_check check (
        (revision = 1 and previous_id is null) or (revision > 1 and previous_id is not null));

-- Install only after legacy hashes have been backfilled.
create function reject_upd_document_mutation() returns trigger language plpgsql as $$
begin
    raise exception 'UPD revision history is immutable' using errcode = '23514';
end;
$$;

create trigger upd_documents_immutable before update or delete on upd_documents
    for each row execute function reject_upd_document_mutation();

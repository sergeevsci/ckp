alter table products add column current_revision bigint not null default 1 check (current_revision > 0);

create table product_revisions (
    organization_id uuid not null references organizations(id),
    product_id uuid not null,
    revision bigint not null check (revision > 0),
    snapshot text not null,
    created_at timestamptz not null,
    created_by uuid,
    reason varchar(2000) not null check (length(trim(reason)) > 0),
    primary key (organization_id,product_id,revision),
    foreign key (product_id,organization_id) references products(id,organization_id),
    foreign key (created_by,organization_id) references app_users(id,organization_id),
    check (created_by is not null or reason = 'LEGACY_BACKFILL')
);

-- Preserve only each existing card; no full-catalog copies and no historical report rewrites.
insert into product_revisions(organization_id,product_id,revision,snapshot,created_at,created_by,reason)
select p.organization_id,p.id,1,
       jsonb_build_object(
           'id',p.id,'sku',p.sku,'name',p.name,'gtin',p.gtin,'unit',p.unit,
           'productGroup',p.product_group,'veterinaryRequired',p.veterinary_required,
           'barcodes',coalesce((
               select jsonb_agg(jsonb_build_object('kind',b.kind,'value',b.value,'format',b.format) order by b.kind,b.value)
               from product_barcodes b where b.organization_id=p.organization_id and b.product_id=p.id
           ),'[]'::jsonb),'currentRevision',1
       )::text,p.received_at,null,'LEGACY_BACKFILL'
from products p;

alter table products add constraint products_current_revision_fk
    foreign key (organization_id,id,current_revision)
    references product_revisions(organization_id,product_id,revision)
    deferrable initially deferred;

create function reject_product_revision_mutation() returns trigger language plpgsql as $$
begin
    raise exception 'Product revisions are immutable' using errcode = '23514';
end;
$$;

create trigger product_revisions_immutable
before update or delete on product_revisions
for each row execute function reject_product_revision_mutation();

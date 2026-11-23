-- Successful local mutations and their responses commit together. No request payload is stored.
-- object_id NULL is the collection/create scope; NULLS NOT DISTINCT prevents duplicate scopes.
create table idempotency_results (
    organization_id uuid not null references organizations(id),
    actor_id uuid not null,
    operation varchar(128) not null check (length(trim(operation))>0),
    object_id uuid,
    idempotency_key varchar(128) collate "C" not null
        check (idempotency_key ~ '^[!-~]{1,128}$'),
    request_hash varchar(64) not null check (request_hash ~ '^[0-9a-f]{64}$'),
    response_json jsonb not null,
    created_at timestamptz not null,
    expires_at timestamptz not null check (expires_at>created_at),
    constraint idempotency_actor_tenant_fk foreign key (actor_id,organization_id)
        references app_users(id,organization_id),
    constraint idempotency_scope_key unique nulls not distinct
        (organization_id,actor_id,operation,object_id,idempotency_key)
);
create index idempotency_expiry on idempotency_results(expires_at);
comment on table idempotency_results is
    'Replay window: 24 hours from response persistence. Expired rows are replaced lazily under a transaction advisory lock; reusing an expired key may cause a new effect.';

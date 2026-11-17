alter table app_users drop constraint app_users_role_check;
alter table app_users add constraint app_users_role_check check (role in ('ADMIN','OPERATOR','VIEWER'));
alter table app_users alter column password_hash drop not null;
alter table app_users
    add column display_name varchar(200),
    add column created_at timestamptz not null default current_timestamp,
    add column updated_at timestamptz not null default current_timestamp,
    add column created_by uuid,
    add column password_changed_at timestamptz,
    add column credential_version bigint not null default 0,
    add column setup_token_hash varchar(64),
    add column setup_expires_at timestamptz,
    add constraint app_users_creator_fk foreign key (created_by,organization_id) references app_users(id,organization_id),
    add constraint app_users_setup_pair check ((setup_token_hash is null) = (setup_expires_at is null));
update app_users set display_name=username;
alter table app_users alter column display_name set not null;
create unique index app_users_setup_token on app_users(setup_token_hash) where setup_token_hash is not null;
create index app_users_tenant_username on app_users(organization_id,username,id);

-- Historical events retain their original contents; only new events carry these fields.
alter table audit_events add column result varchar(30), add column metadata jsonb;

-- Test data structures from 05fd37819f44a75250982c07748352556bcd8425.
-- V1 table definitions and V2 scope constraints needed by the archived V6 and V7 examples.
-- This projection is never installed by Flyway.
create table outbox_events (
    id varchar(64) primary key,
    aggregate_type varchar(100) not null,
    aggregate_id varchar(100) not null,
    event_type varchar(150) not null,
    event_version int not null,
    payload text not null,
    status varchar(50) not null,
    created_at timestamp not null,
    published_at timestamp,
    retry_count int not null default 0,
    next_attempt_at timestamp,
    idempotency_key varchar(255),
    locked_at TIMESTAMPTZ,
    locked_by VARCHAR(100),
    max_retries INTEGER NOT NULL DEFAULT 3,
    last_error_code varchar(100),
    last_error_message text
);

create table platform_job (
    id varchar(64) primary key,
    job_type varchar(64) not null,
    aggregate_type varchar(32) not null,
    aggregate_id varchar(64) not null,
    tenant_id varchar(64),
    project_id varchar(64),
    status varchar(32) not null default 'PENDING',
    required_mask int not null default 0,
    completed_mask int not null default 0,
    failed_mask int not null default 0,
    total_task_count int not null default 0,
    completed_task_count int not null default 0,
    failed_task_count int not null default 0,
    payload_json text,
    metadata_json text,
    created_at timestamp not null,
    updated_at timestamp,
    completed_at timestamp
);

create table platform_task (
    id varchar(64) primary key,
    job_id varchar(64) not null references platform_job(id),
    task_type varchar(64) not null,
    capability varchar(64) not null,
    provider varchar(64),
    status varchar(32) not null default 'PENDING',
    attempt_count int not null default 0,
    max_attempts int not null default 3,
    result_ref varchar(256),
    result_json text,
    error_message text,
    bit_position int not null default 0,
    started_at timestamp,
    completed_at timestamp,
    created_at timestamp not null,
    updated_at timestamp,
    constraint uq_platform_task_job_bit unique(job_id, bit_position)
);

create table tenant (
    id varchar(64) primary key,
    name varchar(255) not null,
    status varchar(32) not null default 'ACTIVE',
    created_at timestamp not null
);

create table project (
    id varchar(64) primary key,
    tenant_id varchar(64) not null,
    name varchar(255) not null,
    description text,
    status varchar(32) not null default 'ACTIVE',
    created_at timestamp not null,
    constraint fk_project_tenant foreign key (tenant_id) references tenant(id) on delete restrict,
    constraint uq_project_tenant_id unique (tenant_id, id)
);

create table workspace (
    id varchar(64) primary key,
    tenant_id varchar(64) not null,
    name varchar(255) not null,
    description text,
    plan_tier varchar(64) not null default 'FREE',
    status varchar(32) not null default 'ACTIVE',
    created_at timestamp not null,
    updated_at timestamp not null
);

create table permission (
    id varchar(64) primary key,
    permission_key varchar(128) not null unique,
    name varchar(255) not null,
    description text,
    resource_type varchar(128),
    created_at timestamp not null
);

create table timeline_review (
    id varchar(64) primary key,
    project_id varchar(64) not null,
    tenant_id varchar(64),
    revision_id varchar(64) not null,
    target_type varchar(32) not null default 'TIMELINE',
    author_user_id varchar(64),
    title varchar(256) not null,
    description text,
    status varchar(32) not null default 'OPEN',
    created_at timestamp not null,
    updated_at timestamp
);

create table media_asset (
    id varchar(64) primary key,
    tenant_id varchar(64) not null,
    project_id varchar(128) not null,
    storage_key text not null,
    media_type varchar(32) not null,
    filename varchar(256),
    size_bytes bigint,
    checksum varchar(128),
    media_version varchar(64),
    owner_id varchar(128),
    entity_ref text,
    classification varchar(64),
    license varchar(128),
    retention_policy varchar(128),
    security_level varchar(64),
    contains_pii boolean not null default false,
    ai_generated boolean not null default false,
    created_at timestamp not null,
    updated_at timestamp,
    publish_status varchar(32) not null default 'DRAFT'
);

create table marketplace_listing (
    id varchar(64) primary key,
    asset_id varchar(64) not null,
    tenant_id varchar(64),
    project_id varchar(64),
    listing_type varchar(32) not null,
    title varchar(256) not null,
    summary text,
    description text,
    preview_url varchar(512),
    cover_url varchar(512),
    version varchar(32) not null default '1.0',
    status varchar(32) not null default 'DRAFT',
    search_text text,
    search_vector tsvector,
    review_id varchar(64),
    created_at timestamp not null,
    updated_at timestamp not null,
    constraint uq_ml_asset unique(asset_id),
    constraint fk_ml_asset foreign key (asset_id) references media_asset(id)
);

alter table workspace add constraint ux_workspace_id_tenant unique(id, tenant_id);

alter table project add column workspace_id varchar(64);

alter table project add constraint fk_project_workspace_tenant foreign key(workspace_id, tenant_id) references workspace(id, tenant_id);

alter table project add constraint ux_project_scope unique(id,tenant_id,workspace_id);

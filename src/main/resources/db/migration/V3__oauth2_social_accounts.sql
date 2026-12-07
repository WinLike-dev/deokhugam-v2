alter table users alter column password drop not null;

create table user_social_accounts (
    id uuid not null,
    created_at timestamp(6) with time zone not null,
    user_id uuid not null,
    provider varchar(20) not null,
    provider_user_id varchar(255) not null,
    constraint pk_user_social_accounts primary key (id),
    constraint fk_user_social_accounts_user foreign key (user_id) references users (id) on delete cascade,
    constraint uk_user_social_accounts_provider_user unique (provider, provider_user_id)
);

create index idx_user_social_accounts_user_id on user_social_accounts (user_id);
